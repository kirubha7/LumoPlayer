package com.lumo.player.data

import android.content.Context
import android.content.SharedPreferences

/** Small settings store: user options plus the "resume from where I stopped" positions. */
object Prefs {

    const val SORT_NAME = 0
    const val SORT_DATE = 1
    const val SORT_SIZE = 2
    const val SORT_DURATION = 3

    private const val SETTINGS = "settings"
    private const val POSITIONS = "positions"

    private const val KEY_SORT = "sort"
    private const val KEY_GRID = "grid"
    private const val KEY_BRIGHTNESS = "brightness"
    private const val KEY_RESIZE = "resize_mode"
    private const val KEY_SUBTITLE_SIZE = "subtitle_size"
    private const val KEY_SOFTWARE_DECODER = "software_decoder"
    private const val KEY_AUTO_PIP = "auto_pip"

    private fun settings(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)

    private fun positions(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(POSITIONS, Context.MODE_PRIVATE)

    fun sortMode(context: Context): Int = settings(context).getInt(KEY_SORT, SORT_NAME)
    fun setSortMode(context: Context, value: Int) =
        settings(context).edit().putInt(KEY_SORT, value).apply()

    fun gridMode(context: Context): Boolean = settings(context).getBoolean(KEY_GRID, false)
    fun setGridMode(context: Context, value: Boolean) =
        settings(context).edit().putBoolean(KEY_GRID, value).apply()

    /** Screen brightness chosen in the player, 0.01..1. A negative value means "follow the system". */
    fun brightness(context: Context): Float = settings(context).getFloat(KEY_BRIGHTNESS, -1f)
    fun setBrightness(context: Context, value: Float) =
        settings(context).edit().putFloat(KEY_BRIGHTNESS, value).apply()

    fun resizeMode(context: Context): Int = settings(context).getInt(KEY_RESIZE, 0)
    fun setResizeMode(context: Context, value: Int) =
        settings(context).edit().putInt(KEY_RESIZE, value).apply()

    /** Index into the subtitle size list (0 small .. 3 extra large). */
    fun subtitleSize(context: Context): Int = settings(context).getInt(KEY_SUBTITLE_SIZE, 1)
    fun setSubtitleSize(context: Context, value: Int) =
        settings(context).edit().putInt(KEY_SUBTITLE_SIZE, value).apply()

    fun softwareDecoder(context: Context): Boolean =
        settings(context).getBoolean(KEY_SOFTWARE_DECODER, false)
    fun setSoftwareDecoder(context: Context, value: Boolean) =
        settings(context).edit().putBoolean(KEY_SOFTWARE_DECODER, value).apply()

    fun autoPip(context: Context): Boolean = settings(context).getBoolean(KEY_AUTO_PIP, false)
    fun setAutoPip(context: Context, value: Boolean) =
        settings(context).edit().putBoolean(KEY_AUTO_PIP, value).apply()

    // ---- Resume positions, keyed by the video's URI ----

    fun position(context: Context, key: String): Long = positions(context).getLong(key, 0L)

    /** Saves a position worth resuming from; forgets it near the start or the end of the video. */
    fun savePosition(context: Context, key: String, positionMs: Long, durationMs: Long) {
        val editor = positions(context).edit()
        val nearStart = positionMs < 3_000L
        val nearEnd = durationMs > 0L && positionMs > durationMs - 5_000L
        if (nearStart || nearEnd) editor.remove(key) else editor.putLong(key, positionMs)
        editor.apply()
    }

    fun clearPosition(context: Context, key: String) =
        positions(context).edit().remove(key).apply()

    /** All saved positions at once, for drawing progress bars in the library list. */
    fun allPositions(context: Context): Map<String, Long> {
        val out = HashMap<String, Long>()
        for ((key, value) in positions(context).all) {
            if (value is Long) out[key] = value
        }
        return out
    }
}
