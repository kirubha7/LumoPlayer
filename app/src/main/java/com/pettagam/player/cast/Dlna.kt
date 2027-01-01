package com.pettagam.player.cast

import java.io.StringReader
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale

/**
 * Smart TVs over DLNA / UPnP: finding them with an SSDP search on the Wi-Fi, reading each TV's
 * description for its AVTransport (play, pause, seek) and RenderingControl (volume) addresses,
 * and controlling it with small SOAP requests. Works with most Samsung, LG, Sony and Android TVs.
 */
object Dlna {

    private const val AV = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RC = "urn:schemas-upnp-org:service:RenderingControl:1"

    /** Searches for about [seconds] seconds and returns every media renderer that answered. */
    fun discover(seconds: Int = 3): List<CastDevice.Dlna> {
        val locations = LinkedHashSet<String>()
        MulticastSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.bind(null)
            socket.soTimeout = 500
            val group = InetAddress.getByName("239.255.255.250")
            for (target in listOf("urn:schemas-upnp-org:device:MediaRenderer:1", AV)) {
                val message = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\nST: $target\r\n\r\n"
                val bytes = message.toByteArray()
                repeat(2) { socket.send(DatagramPacket(bytes, bytes.size, group, 1900)) }
            }
            val until = System.currentTimeMillis() + seconds * 1000L
            val buffer = ByteArray(2048)
            while (System.currentTimeMillis() < until) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val text = String(packet.data, 0, packet.length)
                    Regex("(?im)^location:\\s*(\\S+)").find(text)?.let { locations += it.groupValues[1] }
                } catch (_: SocketTimeoutException) {
                }
            }
        }
        return locations.mapNotNull { describe(it) }.distinctBy { it.id }
    }

    /** Reads a TV's description XML. Returns null for devices that can't play media. */
    fun describe(location: String): CastDevice.Dlna? = try {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        val doc = factory.newDocumentBuilder().parse(org.xml.sax.InputSource(StringReader(httpGet(location))))
        fun first(tag: String): String = doc.getElementsByTagName(tag).item(0)?.textContent?.trim().orEmpty()
        val base = first("URLBase").ifEmpty { location }
        var av: String? = null
        var rc: String? = null
        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val children = services.item(i).childNodes
            var type = ""
            var control = ""
            for (j in 0 until children.length) {
                val node = children.item(j)
                when (node.nodeName.substringAfter(':')) {
                    "serviceType" -> type = node.textContent.trim()
                    "controlURL" -> control = node.textContent.trim()
                }
            }
            if (control.isEmpty()) continue
            val full = URL(URL(base), control).toString()
            if (type.startsWith("urn:schemas-upnp-org:service:AVTransport")) av = full
            if (type.startsWith("urn:schemas-upnp-org:service:RenderingControl")) rc = full
        }
        val manufacturer = first("manufacturer")
        av?.let {
            CastDevice.Dlna(
                id = first("UDN").ifEmpty { location },
                name = first("friendlyName").ifEmpty { manufacturer.ifEmpty { "TV" } },
                model = listOf(manufacturer, first("modelName")).filter { m -> m.isNotEmpty() }.joinToString(" "),
                avTransport = it,
                rendering = rc,
            )
        }
    } catch (_: Exception) {
        null
    }

    private fun httpGet(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 3000
        connection.readTimeout = 3000
        return connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** One SOAP call; returns the response body. */
    internal fun soap(controlUrl: String, service: String, action: String, args: List<Pair<String, String>>): String {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
            append("<u:$action xmlns:u=\"$service\">")
            for ((k, v) in args) append("<$k>${escape(v)}</$k>")
            append("</u:$action></s:Body></s:Envelope>")
        }.toByteArray(Charsets.UTF_8)
        val connection = URL(controlUrl).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 4000
        connection.readTimeout = 6000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        connection.setRequestProperty("SOAPACTION", "\"$service#$action\"")
        connection.setFixedLengthStreamingMode(body.size)
        connection.outputStream.use { it.write(body) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        if (code !in 200..299) throw IllegalStateException("TV refused $action ($code)")
        return text
    }

    internal fun value(xml: String, tag: String): String? =
        Regex("<(?:\\w+:)?$tag>([^<]*)</(?:\\w+:)?$tag>").find(xml)?.groupValues?.get(1)

    internal fun hms(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
    }

    internal fun parseHms(text: String?): Long {
        val parts = text?.substringBefore('.')?.split(':') ?: return 0L
        if (parts.size != 3) return 0L
        return try {
            (parts[0].toLong() * 3600 + parts[1].toLong() * 60 + parts[2].toLong()) * 1000L
        } catch (_: NumberFormatException) {
            0L
        }
    }

    class Session(private val device: CastDevice.Dlna) : CastSession {
        private var pendingSeekMs = 0L

        override fun load(url: String, mime: String, title: String, startMs: Long) {
            // Some TVs refuse a new video while one is playing.
            try {
                soap(device.avTransport, AV, "Stop", listOf("InstanceID" to "0"))
            } catch (_: Exception) {
            }
            val meta = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
                "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
                "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${escape(title)}</dc:title>" +
                "<upnp:class>object.item.videoItem</upnp:class>" +
                "<res protocolInfo=\"http-get:*:$mime:${RangeServer.DLNA_FEATURES}\">${escape(url)}</res></item></DIDL-Lite>"
            soap(device.avTransport, AV, "SetAVTransportURI", listOf("InstanceID" to "0", "CurrentURI" to url, "CurrentURIMetaData" to meta))
            soap(device.avTransport, AV, "Play", listOf("InstanceID" to "0", "Speed" to "1"))
            // Many TVs ignore a seek until the video is actually playing; status() sends it then.
            pendingSeekMs = startMs
        }

        override fun play() {
            soap(device.avTransport, AV, "Play", listOf("InstanceID" to "0", "Speed" to "1"))
        }

        override fun pause() {
            soap(device.avTransport, AV, "Pause", listOf("InstanceID" to "0"))
        }

        override fun seek(positionMs: Long) {
            soap(device.avTransport, AV, "Seek", listOf("InstanceID" to "0", "Unit" to "REL_TIME", "Target" to hms(positionMs)))
        }

        override fun setVolume(level: Float) {
            val rc = device.rendering ?: return
            soap(rc, RC, "SetVolume", listOf("InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to (level * 100).toInt().coerceIn(0, 100).toString()))
        }

        override fun status(): TvStatus? = try {
            val transport = soap(device.avTransport, AV, "GetTransportInfo", listOf("InstanceID" to "0"))
            val state = value(transport, "CurrentTransportState").orEmpty()
            val position = soap(device.avTransport, AV, "GetPositionInfo", listOf("InstanceID" to "0"))
            val playing = state == "PLAYING"
            if (playing && pendingSeekMs > 2000L) {
                val target = pendingSeekMs
                pendingSeekMs = 0L
                try {
                    seek(target)
                } catch (_: Exception) {
                }
            }
            val volume = device.rendering?.let { rc ->
                try {
                    value(soap(rc, RC, "GetVolume", listOf("InstanceID" to "0", "Channel" to "Master")), "CurrentVolume")?.toFloatOrNull()?.div(100f)
                } catch (_: Exception) {
                    null
                }
            }
            TvStatus(
                playing = playing,
                buffering = state == "TRANSITIONING",
                positionMs = parseHms(value(position, "RelTime")),
                durationMs = parseHms(value(position, "TrackDuration")),
                volume = volume,
            )
        } catch (_: Exception) {
            null
        }

        override fun stop() {
            try {
                soap(device.avTransport, AV, "Stop", listOf("InstanceID" to "0"))
            } catch (_: Exception) {
            }
        }
    }
}
