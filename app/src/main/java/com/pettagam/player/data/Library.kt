package com.pettagam.player.data

import java.io.File

/** One row in the library list: a folder-like group, or a single video. */
sealed class Entry {
    /**
     * A folder, a directory in the folder tree, Favourites, or a playlist.
     * [key] identifies it for navigation: "b:<bucket>", "d:<path>", "fav" or "pl:<name>".
     */
    data class Group(
        val key: String,
        val name: String,
        val path: String?,
        val videos: List<Video>,
        val kind: Int,
    ) : Entry()

    data class Item(val video: Video) : Entry()

    /** The "Continue watching" row at the top of Home. */
    data class Recent(val videos: List<Video>) : Entry()

    companion object {
        const val KIND_FOLDER = 0
        const val KIND_FAVOURITES = 1
        const val KIND_PLAYLIST = 2
    }
}

/** Per-video data that is not in MediaStore: watch history and measured frame rates. */
class VideoExtras(
    val positions: Map<String, Long>,
    val lastPlayed: Map<String, Long>,
    val finished: Set<String>,
    val frameRates: Map<Long, Float>,
) {
    fun key(video: Video) = video.uri.toString()

    /** 0 = new, 1 = in progress, 2 = finished. */
    fun status(video: Video): Int {
        val k = key(video)
        return when {
            (positions[k] ?: 0L) > 0L -> 1
            k in finished -> 2
            else -> 0
        }
    }

    fun lastPlayed(video: Video): Long = lastPlayed[key(video)] ?: 0L

    /** "NEW": arrived on the phone in the last [NEW_DAYS] days and never opened in the app. */
    fun isNew(video: Video, nowSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        val k = key(video)
        if (k in lastPlayed || k in finished || (positions[k] ?: 0L) > 0L) return false
        return video.dateAddedSec > 0L && nowSec - video.dateAddedSec <= NEW_DAYS * 24L * 3600L
    }

    companion object {
        const val NEW_DAYS = 7
    }
    fun frameRate(video: Video): Float = frameRates[video.id] ?: 0f
}

object Library {

    fun extension(video: Video): String =
        (video.path ?: video.title).substringAfterLast('.', "").lowercase()

    fun titleWithoutExtension(video: Video): String {
        val dot = video.title.lastIndexOf('.')
        return if (dot > 0) video.title.substring(0, dot) else video.title
    }

    /** True for files inside a storage's "Android" folder (app data, caches, app media). */
    fun inAndroidFolder(path: String): Boolean {
        val root = storageRoot(path)
        if (root == "/") return path.contains("/Android/data/") || path.contains("/Android/obb/") || path.contains("/Android/media/")
        return path.startsWith("$root/Android/")
    }

    /** Applies the "Show hidden files", "Android folder" and ".nomedia" options. */
    fun filter(
        videos: List<Video>,
        showHidden: Boolean,
        showAndroidFolder: Boolean,
        noMediaDirs: Set<String>,
    ): List<Video> =
        videos.filter { video ->
            val path = video.path ?: return@filter true
            if (!showAndroidFolder && inAndroidFolder(path)) return@filter false
            if (!showHidden && path.split('/').any { it.startsWith(".") }) return@filter false
            if (noMediaDirs.isNotEmpty() && ancestors(path).any { it in noMediaDirs }) return@filter false
            true
        }

    /** Every folder above a file, nearest first. */
    fun ancestors(path: String): List<String> {
        val out = ArrayList<String>()
        var dir = File(path).parent
        while (dir != null && dir != "/") {
            out += dir
            dir = File(dir).parent
        }
        return out
    }

    /** Finds folders containing a ".nomedia" marker file. Call on a background thread. */
    fun findNoMediaDirs(videos: List<Video>): Set<String> {
        val checked = HashMap<String, Boolean>()
        for (video in videos) {
            val path = video.path ?: continue
            for (dir in ancestors(path)) {
                checked.getOrPut(dir) {
                    try {
                        File(dir, ".nomedia").exists()
                    } catch (e: SecurityException) {
                        false
                    }
                }
            }
        }
        return checked.filterValues { it }.keys
    }

    // ---------------------------------------------------------------- folder tree ("Folders" mode)

    /** The storage a file lives on: "/storage/emulated/0" for the phone, "/storage/XXXX-XXXX" for an SD card. */
    fun storageRoot(path: String): String {
        val parts = path.split('/')
        return when {
            parts.size > 4 && parts[1] == "storage" && parts[2] == "emulated" -> "/storage/emulated/${parts[3]}"
            parts.size > 3 && parts[1] == "storage" -> "/storage/${parts[2]}"
            else -> "/"
        }
    }

    fun roots(videos: List<Video>): List<String> =
        videos.mapNotNull { it.path }.map { storageRoot(it) }.distinct().sorted()

    fun rootName(root: String): String = when {
        root == "/storage/emulated/0" -> "Internal storage"
        root.startsWith("/storage/emulated/") -> "Internal storage (${root.substringAfterLast('/')})"
        root.startsWith("/storage/") -> "SD card (${root.substringAfterLast('/')})"
        else -> "Device"
    }

    /** Sub-folders of [dir] that contain videos somewhere below them, with all those videos. */
    fun childDirs(videos: List<Video>, dir: String): List<Entry.Group> {
        val prefix = if (dir.endsWith("/")) dir else "$dir/"
        val byChild = LinkedHashMap<String, ArrayList<Video>>()
        for (video in videos) {
            val path = video.path ?: continue
            if (!path.startsWith(prefix)) continue
            val rest = path.substring(prefix.length)
            val slash = rest.indexOf('/')
            if (slash <= 0) continue // the file sits directly in [dir]
            byChild.getOrPut(prefix + rest.substring(0, slash)) { ArrayList() } += video
        }
        return byChild.map { (childPath, list) ->
            Entry.Group("d:$childPath", childPath.substringAfterLast('/'), childPath, list, Entry.KIND_FOLDER)
        }
    }

    fun videosDirectlyIn(videos: List<Video>, dir: String): List<Video> =
        videos.filter { it.path != null && File(it.path).parent == dir }

    // ---------------------------------------------------------------- sorting

    fun sortVideos(videos: List<Video>, key: Int, descending: Boolean, extras: VideoExtras): List<Video> {
        val comparator: Comparator<Video> = when (key) {
            Prefs.SORT_DATE -> compareBy { it.dateModifiedSec }
            Prefs.SORT_PLAYED -> compareBy { extras.lastPlayed(it) }
            Prefs.SORT_STATUS -> compareBy { extras.status(it) }
            Prefs.SORT_LENGTH -> compareBy { it.durationMs }
            Prefs.SORT_SIZE -> compareBy { it.sizeBytes }
            Prefs.SORT_RESOLUTION -> compareBy { it.width.toLong() * it.height }
            Prefs.SORT_PATH -> compareBy { it.path?.lowercase() ?: "" }
            Prefs.SORT_FRAME_RATE -> compareBy { extras.frameRate(it) }
            Prefs.SORT_TYPE -> compareBy { extension(it) }
            else -> compareBy { it.title.lowercase() }
        }
        // Equal values fall back to the title so the order is stable and predictable.
        val full = comparator.thenBy { it.title.lowercase() }
        return videos.sortedWith(if (descending) full.reversed() else full)
    }

    fun sortGroups(groups: List<Entry.Group>, key: Int, descending: Boolean, extras: VideoExtras): List<Entry.Group> {
        val comparator: Comparator<Entry.Group> = when (key) {
            Prefs.SORT_DATE -> compareBy { g -> g.videos.maxOfOrNull { it.dateModifiedSec } ?: 0L }
            Prefs.SORT_PLAYED -> compareBy { g -> g.videos.maxOfOrNull { extras.lastPlayed(it) } ?: 0L }
            Prefs.SORT_LENGTH -> compareBy { g -> g.videos.sumOf { it.durationMs } }
            Prefs.SORT_SIZE -> compareBy { g -> g.videos.sumOf { it.sizeBytes } }
            Prefs.SORT_PATH -> compareBy { it.path?.lowercase() ?: it.name.lowercase() }
            else -> compareBy { it.name.lowercase() }
        }
        val full = comparator.thenBy { it.name.lowercase() }
        return groups.sortedWith(if (descending) full.reversed() else full)
    }
}
