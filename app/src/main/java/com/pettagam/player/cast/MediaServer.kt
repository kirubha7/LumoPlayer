package com.pettagam.player.cast

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import java.io.FileInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.util.UUID

/**
 * Lets a TV fetch the video being cast from the phone. One video at a time, under a random
 * address that changes with every cast. It only runs while something is casting.
 */
class MediaServer(private val context: Context) {

    private val server = RangeServer()

    /** Starts serving [uri] and returns the address a TV on the same Wi-Fi can open. */
    fun serve(uri: Uri, mime: String): String {
        val host = wifiAddress() ?: throw IllegalStateException(context.getString(com.pettagam.player.R.string.cast_no_wifi))
        val port = server.start()
        val token = UUID.randomUUID().toString().replace("-", "")
        server.current = RangeServer.Served(token, mime) { open(uri) }
        val ext = when {
            mime.contains("webm") -> "webm"
            mime.contains("matroska") || mime.contains("mkv") -> "mkv"
            else -> "mp4"
        }
        return "http://${host.hostAddress}:$port/video/$token/video.$ext"
    }

    fun stop() = server.stop()

    private fun open(uri: Uri): RangeServer.Source? {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        return object : RangeServer.Source {
            override val size: Long = descriptor.statSize
            override fun streamAt(start: Long): InputStream =
                FileInputStream(descriptor.fileDescriptor).also { it.channel.position(start) }
            override fun close() = descriptor.close()
        }
    }

    /** The phone's address on the current Wi-Fi (or Ethernet) network. */
    private fun wifiAddress(): InetAddress? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = cm.activeNetwork ?: return null
        val props = cm.getLinkProperties(network) ?: return null
        return props.linkAddresses.map { it.address }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
    }
}
