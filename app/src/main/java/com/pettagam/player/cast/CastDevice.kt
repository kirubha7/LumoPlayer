package com.pettagam.player.cast

/** A TV found on the Wi-Fi: a DLNA smart TV or a Chromecast / Google TV. */
sealed class CastDevice(val id: String, val name: String, val model: String) {

    /** A UPnP MediaRenderer: [avTransport] plays and seeks, [rendering] sets the volume. */
    class Dlna(
        id: String,
        name: String,
        model: String,
        val avTransport: String,
        val rendering: String?,
    ) : CastDevice(id, name, model)

    /** A Cast receiver (Chromecast, Google TV, TVs with Chromecast built in). */
    class Chromecast(id: String, name: String, model: String, val host: String, val port: Int) :
        CastDevice(id, name, model)
}

/** What a connected TV is doing. Times in milliseconds; duration 0 while unknown. */
data class TvStatus(val playing: Boolean, val buffering: Boolean, val positionMs: Long, val durationMs: Long, val volume: Float?)

/** Controls for one cast on one TV. All calls block on the network, so run them off the main thread. */
interface CastSession {
    /** Starts [url] on the TV at [startMs]. */
    fun load(url: String, mime: String, title: String, startMs: Long)
    fun play()
    fun pause()
    fun seek(positionMs: Long)
    /** 0..1 */
    fun setVolume(level: Float)
    /** Current state, or null if the TV didn't answer. */
    fun status(): TvStatus?
    /** Stops playback on the TV and disconnects. */
    fun stop()
}
