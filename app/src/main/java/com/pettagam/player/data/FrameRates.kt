package com.pettagam.player.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build

/**
 * MediaStore doesn't record frame rates, so they are measured from the file once
 * (frame count ÷ length) and remembered. Only Android 9+ reports the frame count.
 */
object FrameRates {

    private const val FILE = "frame_rates"

    private fun cacheKey(video: Video) = "${video.id}:${video.dateModifiedSec}"

    fun cached(context: Context, videos: List<Video>): Map<Long, Float> {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val out = HashMap<Long, Float>()
        for (video in videos) {
            val value = prefs.getFloat(cacheKey(video), -1f)
            if (value >= 0f) out[video.id] = value
        }
        return out
    }

    /** Measures the videos that have no cached value yet. Slow: call on a background thread. */
    fun measureMissing(context: Context, videos: List<Video>): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var measured = false
        for (video in videos) {
            val key = cacheKey(video)
            if (prefs.contains(key)) continue
            editor.putFloat(key, measure(context, video))
            measured = true
        }
        if (measured) editor.apply()
        return measured
    }

    private fun measure(context: Context, video: Video): Float {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, video.uri)
            val frames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toLongOrNull() ?: return 0f
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: video.durationMs
            if (frames <= 0L || duration <= 0L) 0f else frames * 1000f / duration
        } catch (e: Exception) {
            0f
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // Nothing to clean up.
            }
        }
    }
}
