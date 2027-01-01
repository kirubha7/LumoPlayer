package com.pettagam.player.cast

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Chromecast / Google TV without Google's closed-source SDK. Devices are found with Android's
 * own network service discovery ("_googlecast._tcp"); casting speaks the open Cast v2 protocol:
 * a TLS connection to port 8009 carrying small protobuf-framed JSON messages. It launches Google's
 * Default Media Receiver on the TV and asks it to play the phone's video address.
 */
object Chromecast {

    private const val SERVICE = "_googlecast._tcp."
    private const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    private const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    private const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
    private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"
    private const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"

    /** Looks for Cast devices for about [seconds] seconds. */
    @Suppress("DEPRECATION") // resolveService: its replacement needs Android 14
    fun discover(context: Context, seconds: Int = 3): List<CastDevice.Chromecast> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val found = ConcurrentHashMap<String, NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                found[info.serviceName] = info
            }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
        }
        try {
            nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
            Thread.sleep(seconds * 1000L)
        } finally {
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
        // Resolve one at a time: older Android versions allow only one resolve in flight.
        return found.values.mapNotNull { info ->
            val latch = CountDownLatch(1)
            var resolved: NsdServiceInfo? = null
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = latch.countDown()
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    resolved = serviceInfo
                    latch.countDown()
                }
            })
            latch.await(3, TimeUnit.SECONDS)
            resolved?.let { r ->
                val host = r.host?.hostAddress ?: return@let null
                val attrs = r.attributes
                fun attr(key: String) = attrs[key]?.toString(Charsets.UTF_8).orEmpty()
                CastDevice.Chromecast(
                    id = attr("id").ifEmpty { r.serviceName },
                    name = attr("fn").ifEmpty { r.serviceName },
                    model = attr("md").ifEmpty { "Chromecast" },
                    host = host,
                    port = if (r.port > 0) r.port else 8009,
                )
            }
        }.distinctBy { it.id }
    }

    // ---------------------------------------------------------------- Cast v2 framing

    /** CastMessage: protocol_version, source_id, destination_id, namespace, payload_type, payload_utf8. */
    internal fun encode(source: String, destination: String, namespace: String, payload: String): ByteArray {
        val out = ByteArrayOutputStream()
        fun varint(value: Int) {
            var v = value
            while (v and 0x7F.inv() != 0) {
                out.write((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            out.write(v)
        }
        fun string(field: Int, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            varint((field shl 3) or 2)
            varint(bytes.size)
            out.write(bytes)
        }
        varint((1 shl 3) or 0); varint(0) // CASTV2_1_0
        string(2, source)
        string(3, destination)
        string(4, namespace)
        varint((5 shl 3) or 0); varint(0) // STRING payload
        string(6, payload)
        return out.toByteArray()
    }

    /** Reads namespace (4), source (2) and the UTF-8 payload (6) from a CastMessage. */
    internal fun decode(bytes: ByteArray): Triple<String, String, String> {
        var i = 0
        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                val b = bytes[i++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        var namespace = ""
        var source = ""
        var payload = ""
        while (i < bytes.size) {
            val key = varint().toInt()
            val field = key ushr 3
            when (key and 7) {
                0 -> varint()
                2 -> {
                    val length = varint().toInt()
                    val text = String(bytes, i, length, Charsets.UTF_8)
                    i += length
                    when (field) {
                        2 -> source = text
                        4 -> namespace = text
                        6 -> payload = text
                    }
                }
                else -> return Triple(namespace, source, payload) // a field we don't use
            }
        }
        return Triple(namespace, source, payload)
    }

    /** Cast devices use self-signed certificates; the connection stays inside the home network. */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    class Session(private val device: CastDevice.Chromecast) : CastSession {
        private val socket: SSLSocket
        private val output: DataOutputStream
        private val requestId = AtomicInteger(1)
        @Volatile private var transportId: String? = null
        @Volatile private var sessionId: String? = null
        @Volatile private var mediaSessionId: Int? = null
        @Volatile private var lastMedia: JSONObject? = null
        @Volatile private var volume: Float? = null
        @Volatile private var closed = false
        @Volatile private var launched = CountDownLatch(1)
        @Volatile private var loaded = CountDownLatch(1)
        private val sender = "sender-pettagam"

        init {
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustAll), null) }
            socket = ssl.socketFactory.createSocket(device.host, device.port) as SSLSocket
            socket.soTimeout = 0
            output = DataOutputStream(socket.outputStream)
            send("receiver-0", NS_CONNECTION, JSONObject().put("type", "CONNECT"))
            Thread({ readLoop() }, "cast-read").apply { isDaemon = true }.start()
            Thread({ heartbeat() }, "cast-ping").apply { isDaemon = true }.start()
        }

        @Synchronized
        private fun send(destination: String, namespace: String, payload: JSONObject) {
            val bytes = encode(sender, destination, namespace, payload.toString())
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
        }

        private fun readLoop() {
            val input = DataInputStream(socket.inputStream)
            try {
                while (!closed) {
                    val length = input.readInt()
                    if (length <= 0 || length > 1_000_000) break
                    val bytes = ByteArray(length).also { input.readFully(it) }
                    val (namespace, source, text) = decode(bytes)
                    val message = try {
                        JSONObject(text)
                    } catch (_: Exception) {
                        continue
                    }
                    when (message.optString("type")) {
                        "PING" -> send(source, NS_HEARTBEAT, JSONObject().put("type", "PONG"))
                        "RECEIVER_STATUS" -> onReceiverStatus(message)
                        "MEDIA_STATUS" -> onMediaStatus(message)
                        "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> loaded.countDown()
                        "CLOSE" -> if (namespace == NS_CONNECTION) break
                    }
                }
            } catch (_: Exception) {
            }
            closed = true
        }

        private fun heartbeat() {
            while (!closed) {
                try {
                    Thread.sleep(5000)
                    send("receiver-0", NS_HEARTBEAT, JSONObject().put("type", "PING"))
                } catch (_: Exception) {
                    return
                }
            }
        }

        private fun onReceiverStatus(message: JSONObject) {
            val status = message.optJSONObject("status") ?: return
            status.optJSONObject("volume")?.let { v -> volume = v.optDouble("level", 1.0).toFloat() }
            val apps = status.optJSONArray("applications") ?: return
            for (i in 0 until apps.length()) {
                val app = apps.getJSONObject(i)
                if (app.optString("appId") == DEFAULT_MEDIA_RECEIVER) {
                    val transport = app.optString("transportId")
                    if (transport.isNotEmpty() && transport != transportId) {
                        transportId = transport
                        sessionId = app.optString("sessionId")
                        send(transport, NS_CONNECTION, JSONObject().put("type", "CONNECT"))
                    }
                    launched.countDown()
                }
            }
        }

        private fun onMediaStatus(message: JSONObject) {
            val list = message.optJSONArray("status") ?: return
            if (list.length() == 0) return
            val media = list.getJSONObject(0)
            mediaSessionId = media.optInt("mediaSessionId")
            lastMedia = media
            loaded.countDown()
        }

        override fun load(url: String, mime: String, title: String, startMs: Long) {
            if (transportId == null) {
                launched = CountDownLatch(1)
                send("receiver-0", NS_RECEIVER, JSONObject().put("type", "LAUNCH").put("appId", DEFAULT_MEDIA_RECEIVER).put("requestId", requestId.getAndIncrement()))
                if (!launched.await(15, TimeUnit.SECONDS) || transportId == null) throw IllegalStateException("The TV didn't start the player")
            }
            loaded = CountDownLatch(1)
            val media = JSONObject()
                .put("contentId", url)
                .put("contentType", mime)
                .put("streamType", "BUFFERED")
                .put("metadata", JSONObject().put("metadataType", 0).put("title", title))
            send(transportId!!, NS_MEDIA, JSONObject().put("type", "LOAD").put("requestId", requestId.getAndIncrement())
                .put("media", media).put("autoplay", true).put("currentTime", startMs / 1000.0))
            lastMedia = null
            loaded.await(20, TimeUnit.SECONDS)
            // No media status back means the TV rejected the file (often MKV or HEVC on older Chromecasts).
            if (lastMedia == null) throw IllegalStateException("This TV couldn't play the video. Its format may not be supported.")
        }

        private fun mediaCommand(type: String, extra: JSONObject.() -> Unit = {}) {
            val transport = transportId ?: return
            val id = mediaSessionId ?: return
            send(transport, NS_MEDIA, JSONObject().put("type", type).put("mediaSessionId", id).put("requestId", requestId.getAndIncrement()).apply(extra))
        }

        override fun play() = mediaCommand("PLAY")
        override fun pause() = mediaCommand("PAUSE")
        override fun seek(positionMs: Long) = mediaCommand("SEEK") { put("currentTime", positionMs / 1000.0) }

        override fun setVolume(level: Float) {
            send("receiver-0", NS_RECEIVER, JSONObject().put("type", "SET_VOLUME").put("requestId", requestId.getAndIncrement())
                .put("volume", JSONObject().put("level", level.coerceIn(0f, 1f).toDouble())))
            volume = level
        }

        override fun status(): TvStatus? {
            if (closed) return null
            transportId?.let { send(it, NS_MEDIA, JSONObject().put("type", "GET_STATUS").put("requestId", requestId.getAndIncrement())) }
            val media = lastMedia ?: return TvStatus(false, true, 0L, 0L, volume)
            val state = media.optString("playerState")
            val duration = media.optJSONObject("media")?.optDouble("duration", 0.0) ?: 0.0
            return TvStatus(
                playing = state == "PLAYING",
                buffering = state == "BUFFERING",
                positionMs = (media.optDouble("currentTime", 0.0) * 1000).toLong(),
                durationMs = (duration * 1000).toLong(),
                volume = volume,
            )
        }

        override fun stop() {
            try {
                sessionId?.let { send("receiver-0", NS_RECEIVER, JSONObject().put("type", "STOP").put("sessionId", it).put("requestId", requestId.getAndIncrement())) }
                send("receiver-0", NS_CONNECTION, JSONObject().put("type", "CLOSE"))
            } catch (_: Exception) {
            }
            closed = true
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}
