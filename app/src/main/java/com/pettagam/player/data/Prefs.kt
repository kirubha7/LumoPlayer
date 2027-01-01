package com.pettagam.player.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** How the library is shown: chosen in the View settings dialog. */
data class ViewSettings(
    val viewMode: Int,
    val grid: Boolean,
    val sortKey: Int,
    val descending: Boolean,
    val fields: Int,
    val lengthOverThumbnail: Boolean,
    val showHidden: Boolean,
    val recognizeNoMedia: Boolean,
    val showAndroidFolder: Boolean,
) {
    fun has(field: Int): Boolean = fields and field != 0
}

/** Small settings store: user options, watch history, favourites and playlists. */
object Prefs {

    // View modes
    const val VIEW_ALL_FOLDERS = 0
    const val VIEW_FILES = 1
    const val VIEW_FOLDERS = 2

    // Sort keys
    const val SORT_TITLE = 0
    const val SORT_DATE = 1
    const val SORT_PLAYED = 2
    const val SORT_STATUS = 3
    const val SORT_LENGTH = 4
    const val SORT_SIZE = 5
    const val SORT_RESOLUTION = 6
    const val SORT_PATH = 7
    const val SORT_FRAME_RATE = 8
    const val SORT_TYPE = 9

    // Fields shown on each video row (bit flags)
    const val FIELD_THUMBNAIL = 1
    const val FIELD_LENGTH = 1 shl 1
    const val FIELD_EXTENSION = 1 shl 2
    const val FIELD_PLAYED = 1 shl 3
    const val FIELD_RESOLUTION = 1 shl 4
    const val FIELD_FRAME_RATE = 1 shl 5
    const val FIELD_PATH = 1 shl 6
    const val FIELD_SIZE = 1 shl 7
    const val FIELD_DATE = 1 shl 8
    const val DEFAULT_FIELDS = FIELD_THUMBNAIL or FIELD_LENGTH or FIELD_EXTENSION or FIELD_SIZE or FIELD_DATE

    private const val SETTINGS = "settings"
    private const val POSITIONS = "positions"
    private const val HISTORY = "history"
    private const val LIBRARY = "library"

    private const val KEY_VIEW_MODE = "view_mode"
    private const val KEY_GRID = "grid"
    private const val KEY_SORT = "sort_key"
    private const val KEY_DESCENDING = "sort_descending"
    private const val KEY_FIELDS = "fields"
    private const val KEY_LENGTH_OVER_THUMB = "length_over_thumb"
    private const val KEY_SHOW_HIDDEN = "show_hidden"
    private const val KEY_NOMEDIA = "recognize_nomedia"
    private const val KEY_ANDROID_FOLDER = "show_android_folder"
    private const val KEY_BRIGHTNESS = "brightness"
    private const val KEY_RESIZE = "resize_mode"
    private const val KEY_SUBTITLE_SIZE = "subtitle_size"
    private const val KEY_SOFTWARE_DECODER = "software_decoder"
    private const val KEY_AUTO_PIP = "auto_pip"
    private const val KEY_RESUME = "resume_playback"
    private const val KEY_SEEK_STEP = "seek_step_seconds"
    private const val KEY_DEFAULT_QUALITY = "default_quality"
    private const val KEY_OFFER_COPIED = "offer_copied_links"
    private const val KEY_FAVOURITES = "favourites"
    private const val KEY_PLAYLISTS = "playlists"

    private fun settings(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)

    private fun positions(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(POSITIONS, Context.MODE_PRIVATE)

    private fun history(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(HISTORY, Context.MODE_PRIVATE)

    private fun library(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(LIBRARY, Context.MODE_PRIVATE)

    // ---- View settings

    fun viewSettings(context: Context): ViewSettings {
        val s = settings(context)
        return ViewSettings(
            viewMode = s.getInt(KEY_VIEW_MODE, VIEW_ALL_FOLDERS),
            grid = s.getBoolean(KEY_GRID, false),
            sortKey = s.getInt(KEY_SORT, SORT_TITLE),
            descending = s.getBoolean(KEY_DESCENDING, false),
            fields = s.getInt(KEY_FIELDS, DEFAULT_FIELDS),
            lengthOverThumbnail = s.getBoolean(KEY_LENGTH_OVER_THUMB, true),
            showHidden = s.getBoolean(KEY_SHOW_HIDDEN, false),
            recognizeNoMedia = s.getBoolean(KEY_NOMEDIA, true),
            showAndroidFolder = s.getBoolean(KEY_ANDROID_FOLDER, false),
        )
    }

    fun setViewSettings(context: Context, v: ViewSettings) {
        settings(context).edit()
            .putInt(KEY_VIEW_MODE, v.viewMode)
            .putBoolean(KEY_GRID, v.grid)
            .putInt(KEY_SORT, v.sortKey)
            .putBoolean(KEY_DESCENDING, v.descending)
            .putInt(KEY_FIELDS, v.fields)
            .putBoolean(KEY_LENGTH_OVER_THUMB, v.lengthOverThumbnail)
            .putBoolean(KEY_SHOW_HIDDEN, v.showHidden)
            .putBoolean(KEY_NOMEDIA, v.recognizeNoMedia)
            .putBoolean(KEY_ANDROID_FOLDER, v.showAndroidFolder)
            .apply()
    }

    // ---- Player options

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

    /** Continue a video from where it was stopped (on by default). */
    fun resumePlayback(context: Context): Boolean = settings(context).getBoolean(KEY_RESUME, true)
    fun setResumePlayback(context: Context, value: Boolean) =
        settings(context).edit().putBoolean(KEY_RESUME, value).apply()

    /** Seconds skipped by a double tap (and by the ±10 buttons while casting). */
    fun seekStepSeconds(context: Context): Int = settings(context).getInt(KEY_SEEK_STEP, 10)
    fun setSeekStepSeconds(context: Context, value: Int) =
        settings(context).edit().putInt(KEY_SEEK_STEP, value).apply()

    /** Quality preselected in the download list, as a height; 0 means best. */
    fun defaultQuality(context: Context): Int = settings(context).getInt(KEY_DEFAULT_QUALITY, 1080)
    fun setDefaultQuality(context: Context, value: Int) =
        settings(context).edit().putInt(KEY_DEFAULT_QUALITY, value).apply()

    /** Show the "Copied link found" banner on the Downloads screen. */
    fun offerCopiedLinks(context: Context): Boolean = settings(context).getBoolean(KEY_OFFER_COPIED, true)
    fun setOfferCopiedLinks(context: Context, value: Boolean) =
        settings(context).edit().putBoolean(KEY_OFFER_COPIED, value).apply()

    // ---- Resume positions, keyed by the video's URI

    fun position(context: Context, key: String): Long = positions(context).getLong(key, 0L)

    /** Saves a position worth resuming from; forgets it near the start or the end of the video. */
    fun savePosition(context: Context, key: String, positionMs: Long, durationMs: Long) {
        val editor = positions(context).edit()
        val nearStart = positionMs < 3_000L
        val nearEnd = durationMs > 0L && positionMs > durationMs - 5_000L
        if (nearEnd) {
            editor.remove(key)
            markFinished(context, key)
        } else if (nearStart) {
            editor.remove(key)
        } else {
            editor.putLong(key, positionMs)
        }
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

    // ---- Watch history: when each video was last played, and whether it was finished

    fun markPlayed(context: Context, key: String) =
        history(context).edit().putLong("p:$key", System.currentTimeMillis()).apply()

    fun markFinished(context: Context, key: String) =
        history(context).edit().putBoolean("f:$key", true).apply()

    class History(val lastPlayed: Map<String, Long>, val finished: Set<String>)

    fun watchHistory(context: Context): History {
        val played = HashMap<String, Long>()
        val finished = HashSet<String>()
        for ((key, value) in history(context).all) {
            when {
                key.startsWith("p:") && value is Long -> played[key.substring(2)] = value
                key.startsWith("f:") && value == true -> finished += key.substring(2)
            }
        }
        return History(played, finished)
    }

    // ---- Favourites (video URIs)

    fun favourites(context: Context): Set<String> =
        library(context).getStringSet(KEY_FAVOURITES, emptySet())?.toSet() ?: emptySet()

    fun toggleFavourite(context: Context, key: String): Boolean {
        val set = favourites(context).toMutableSet()
        val nowFavourite = set.add(key) || run { set.remove(key); false }
        library(context).edit().putStringSet(KEY_FAVOURITES, set).apply()
        return nowFavourite
    }

    // ---- Playlists: name -> ordered list of video URIs

    fun playlists(context: Context): LinkedHashMap<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        val raw = library(context).getString(KEY_PLAYLISTS, null) ?: return out
        try {
            val json = JSONObject(raw)
            val names = json.keys()
            while (names.hasNext()) {
                val name = names.next()
                val array = json.getJSONArray(name)
                out[name] = (0 until array.length()).map { array.getString(it) }
            }
        } catch (e: Exception) {
            // Corrupt data: start over rather than crash.
        }
        return out
    }

    private fun savePlaylists(context: Context, playlists: Map<String, List<String>>) {
        val json = JSONObject()
        for ((name, items) in playlists) json.put(name, JSONArray(items))
        library(context).edit().putString(KEY_PLAYLISTS, json.toString()).apply()
    }

    /** Adds a video to a playlist, creating the playlist if needed. False if it was already there. */
    fun addToPlaylist(context: Context, name: String, key: String): Boolean {
        val all = playlists(context)
        val items = all[name].orEmpty()
        if (key in items) return false
        all[name] = items + key
        savePlaylists(context, all)
        return true
    }

    fun removeFromPlaylist(context: Context, name: String, key: String) {
        val all = playlists(context)
        all[name] = all[name].orEmpty() - key
        savePlaylists(context, all)
    }

    fun deletePlaylist(context: Context, name: String) {
        val all = playlists(context)
        all.remove(name)
        savePlaylists(context, all)
    }
}
