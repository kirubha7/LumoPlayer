package com.pettagam.player.cast

import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * The plain HTTP part of casting: serves one file under a secret path, with byte ranges (TVs need
 * them to seek) and the headers DLNA TVs expect. It knows nothing about Android.
 */
class RangeServer {

    /** An open file: its size, and a stream positioned at a byte offset. */
    interface Source : Closeable {
        val size: Long
        fun streamAt(start: Long): InputStream
    }

    class Served(val token: String, val mime: String, val open: () -> Source?)

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    @Volatile var current: Served? = null

    /** Starts listening (once) and returns the port. */
    fun start(): Int {
        val socket = server ?: ServerSocket(0).also {
            server = it
            pool.execute { acceptLoop(it) }
        }
        return socket.localPort
    }

    fun stop() {
        current = null
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                return
            }
            pool.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        client.use { s ->
            try {
                s.soTimeout = 30_000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                val parts = requestLine.split(' ')
                val method = parts.getOrNull(0).orEmpty()
                val path = parts.getOrNull(1).orEmpty()
                val out = s.getOutputStream()
                val served = current
                if (served == null || !path.startsWith("/video/${served.token}/") || (method != "GET" && method != "HEAD")) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return
                }
                send(out, served, method == "HEAD", headers["range"])
            } catch (_: Exception) {
                // The TV closed the connection (it does this often while seeking).
            }
        }
    }

    private fun send(out: OutputStream, served: Served, headOnly: Boolean, range: String?) {
        val source = served.open() ?: return
        source.use { file ->
            val size = file.size
            var start = 0L
            var end = size - 1
            var partial = false
            if (range != null && size > 0) {
                Regex("""bytes=(\d*)-(\d*)""").find(range)?.let { m ->
                    val a = m.groupValues[1]
                    val b = m.groupValues[2]
                    if (a.isNotEmpty()) {
                        start = a.toLong()
                        if (b.isNotEmpty()) end = minOf(b.toLong(), size - 1)
                    } else if (b.isNotEmpty()) {
                        start = maxOf(0L, size - b.toLong()) // the last N bytes
                    }
                    partial = true
                }
            }
            if (size > 0 && (start >= size || start > end)) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val length = if (size > 0) end - start + 1 else 0
            val head = buildString {
                append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: ${served.mime}\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $length\r\n")
                if (partial) append("Content-Range: bytes $start-$end/$size\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("transferMode.dlna.org: Streaming\r\n")
                append("contentFeatures.dlna.org: ${DLNA_FEATURES}\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            if (headOnly || length <= 0) return
            file.streamAt(start).use { input ->
                val buffer = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (n <= 0) break
                    out.write(buffer, 0, n)
                    left -= n
                }
                out.flush()
            }
        }
    }

    companion object {
        /** "Can seek by bytes, streaming", the usual answer for a plain video file. */
        const val DLNA_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
    }
}
