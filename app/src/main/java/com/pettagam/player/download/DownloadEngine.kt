package com.pettagam.player.download

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import com.yausername.youtubedl_android.mapper.VideoInfo
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One download and where it is up to. */
data class DownloadTask(
    val id: String,
    val url: String,
    val title: String,
    val thumbnail: String?,
    val choice: QualityChoice,
    /** Extra yt-dlp options that made the link work when it was read (for example another YouTube client). */
    val extraArgs: List<String> = emptyList(),
    val state: State = State.QUEUED,
    /** 0..100 across all parts (video and audio are downloaded separately, then joined). */
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val stage: Stage = Stage.DOWNLOADING,
    val error: String? = null,
    /** Where the finished file was saved (content:// address). */
    val savedUri: String? = null,
    /** Sub-folder under Movies/Pettagam, used for playlists. */
    val folder: String? = null,
    /** How many connections the file is being fetched over (multi-part downloads). */
    val connections: Int = 0,
    /** Multi-part downloads: progress of each part, and how full each slice of the file is. */
    val parts: List<PartProgress> = emptyList(),
    val pieces: FloatArray? = null,
    /** Exact sizes of the files yt-dlp picked (video, then audio), once it says which. */
    val plannedFiles: List<Long> = emptyList(),
    /** Which of those files is downloading now (0 = first). */
    val fileIndex: Int = 0,
    /** Queued, but held back because "Download on Wi-Fi only" is on and the phone isn't on Wi-Fi. */
    val waitingForWifi: Boolean = false,
) {
    enum class State { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELLED }
    enum class Stage { DOWNLOADING_VIDEO, DOWNLOADING_AUDIO, DOWNLOADING, JOINING, CONVERTING, SAVING }
}

/** A quality the user can pick. */
data class QualityChoice(
    val label: String,
    /** What the file will be, shown as a small tag: MP4, M4A, MP3. */
    val container: String,
    val height: Int,
    val kind: Kind,
    val approxBytes: Long,
    /** Size of every format the site listed, by format id, to know exact sizes once yt-dlp picks. */
    val formatSizes: Map<String, Long> = emptyMap(),
    /** The formats yt-dlp said it will download for this quality, such as "401+140" (empty if unknown). */
    val pickedIds: String = "",
    /** MP3 only: the bitrate to convert to; 0 = the usual 192 kbps. */
    val audioKbps: Int = 0,
) {
    enum class Kind { VIDEO, AUDIO_M4A, AUDIO_MP3 }

    val audioOnly: Boolean get() = kind != Kind.VIDEO

    /** The bitrate an MP3 is converted to. */
    val mp3Kbps: Int get() = if (audioKbps > 0) audioKbps else 192

    /** yt-dlp options for this choice. */
    fun options(tags: Boolean = true): List<String> = when (kind) {
        // Prefer MP4/H.264 so the file plays everywhere; fall back to whatever is best.
        Kind.VIDEO -> listOf("-f", videoSelector(height), "--merge-output-format", "mp4")
        Kind.AUDIO_M4A -> listOf("-f", M4A_SELECTOR) + if (tags) AUDIO_TAGS else emptyList()
        Kind.AUDIO_MP3 -> listOf("-f", MP3_SELECTOR, "-x", "--audio-format", "mp3", "--audio-quality", "${mp3Kbps}K") +
            if (tags) AUDIO_TAGS else emptyList()
    }

    companion object {
        /**
         * Music apps show a song's cover, title, artist and album from tags inside the file: the
         * video's thumbnail, cropped square like album art, and the artist (else the channel).
         */
        val AUDIO_TAGS = listOf(
            "--embed-metadata",
            "--embed-thumbnail",
            "--convert-thumbnails", "jpg",
            "--ppa", """ThumbnailsConvertor+FFmpeg_o:-c:v mjpeg -qmin 1 -qscale:v 1 -vf crop="'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'"""",
            "--parse-metadata", "%(artist,creator,channel,uploader)s:%(artist)s",
            "--parse-metadata", "%(album,playlist_title,title)s:%(album)s",
        )
        const val M4A_SELECTOR = "ba[ext=m4a]/ba"
        const val MP3_SELECTOR = "ba/b"

        /** The yt-dlp format rule for a video quality (0 = best). Used to download and to size. */
        fun videoSelector(height: Int): String {
            val h = if (height > 0) "[height<=$height]" else ""
            return "bv*$h[ext=mp4]+ba[ext=m4a]/bv*$h+ba/b$h/bv*+ba/b"
        }
    }
}

/**
 * Wraps yt-dlp (bundled through the youtubedl-android library): reading a link's details,
 * keeping the download queue, and keeping yt-dlp itself up to date, because sites such as
 * YouTube change often and an old yt-dlp is the usual cause of "Sign in to confirm you're
 * not a bot" errors.
 */
object DownloadEngine {

    private const val PREFS = "downloader"
    private const val MB = 1_000_000L
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_LAST_UPDATE = "last_update"
    private const val UPDATE_EVERY_MS = 24L * 60 * 60 * 1000
    private const val RECENT_UPDATE_MS = 60L * 60 * 1000

    /**
     * Tried when YouTube asks to sign in: these YouTube apps' interfaces are often let through
     * without a login. yt-dlp tries each in turn and uses the first that works.
     */
    val YOUTUBE_FALLBACK = listOf("--extractor-args", "youtube:player_client=tv_simply,android_vr,mweb,default")

    private val initLock = Mutex()
    private val updateLock = Mutex()
    @Volatile private var ready = false

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    /** Shown on the download screen while the engine starts or updates itself. */
    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    sealed class Status {
        object Idle : Status()
        object Starting : Status()
        object Updating : Status()
    }

    /** Unpacks Python, yt-dlp and FFmpeg on first use, then updates yt-dlp if it is old. */
    suspend fun ensureReady(context: Context) {
        if (!ready) {
            initLock.withLock {
                if (!ready) {
                    _status.value = Status.Starting
                    try {
                        withContext(Dispatchers.IO) {
                            YoutubeDL.getInstance().init(context.applicationContext)
                            FFmpeg.getInstance().init(context.applicationContext)
                            Aria2c.getInstance().init(context.applicationContext)
                        }
                        ready = true
                    } finally {
                        _status.value = Status.Idle
                    }
                }
            }
        }
        // The yt-dlp inside the app is as old as the app; replace it before first use, then daily.
        if (System.currentTimeMillis() - lastUpdate(context) > UPDATE_EVERY_MS) {
            try {
                updateEngine(context)
            } catch (e: Exception) {
                // Offline or GitHub unreachable: carry on with the current version.
            }
        }
    }

    private fun lastUpdate(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_UPDATE, 0L)

    /** Downloads the newest yt-dlp from GitHub. Returns its version, or null when already current. */
    suspend fun updateEngine(context: Context): String? = updateLock.withLock {
        if (!ready) ensureReady(context)
        _status.value = Status.Updating
        try {
            withContext(Dispatchers.IO) {
                // The nightly channel is what yt-dlp recommends for everyday use: YouTube fixes land there first.
                val result = YoutubeDL.getInstance()
                    .updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.NIGHTLY)
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
                if (result == YoutubeDL.UpdateStatus.DONE) {
                    YoutubeDL.getInstance().versionName(context.applicationContext)
                } else {
                    null
                }
            }
        } finally {
            _status.value = Status.Idle
        }
    }

    /**
     * How many parts a file is split into, by its size: under 25 MB it isn't split, up to 200 MB it
     * is split into 4, and bigger files into 8.
     */
    fun partsFor(bytes: Long): Int = when {
        bytes <= 0L -> 4 // size unknown
        bytes < 25L * MB -> 1
        bytes <= 200L * MB -> 4
        else -> 8
    }

    /**
     * Multi-part options for a file of [bytes] split into [parts]. aria2c's minimum split size is set
     * to one part's size (rounded down), so it makes exactly [parts] ranges and never splits them
     * again when a connection finishes early. Streamed formats (HLS) fetch [parts] pieces at once.
     */
    /** aria2c's minimum split size for a file of [bytes] in [parts]: one part, rounded down to whole MiB. */
    fun splitMiB(parts: Int, bytes: Long): Long =
        if (bytes > 0L && parts > 1) (bytes / parts / (1024L * 1024L)).coerceIn(1L, 1024L) else 1L

    fun multipartOptions(parts: Int, bytes: Long): List<String> {
        if (parts <= 1) return emptyList()
        val splitMiB = splitMiB(parts, bytes)
        return listOf(
            "--downloader", "libaria2c.so",
            // -x/-s/-k come after yt-dlp's own -x16 -s16, so aria2c uses these.
            // --auto-save-interval=1 keeps aria2c's progress file fresh for the parts view.
            "--downloader-args", "aria2c:-x $parts -s $parts -k ${splitMiB}M --auto-save-interval=1",
            "--downloader", "m3u8:native",
            "--concurrent-fragments", parts.toString(),
        )
    }

    // ---------------------------------------------------------------- playlists

    class PlaylistEntry(
        val url: String,
        val title: String,
        val durationSec: Long,
        val thumbnail: String?,
        /** The channel, shown in search results. */
        val uploader: String? = null,
        /** True when YouTube marks the channel as verified: a label's or an artist's own channel. */
        val verified: Boolean = false,
    )
    class Playlist(val title: String, val uploader: String?, val entries: List<PlaylistEntry>)

    /** True for links that point at a playlist (a YouTube "list=" link or a playlist page). */
    fun looksLikePlaylist(url: String): Boolean =
        url.contains("list=") || url.contains("/playlist") || url.contains("/sets/")

    /** Lists the videos in a playlist without downloading them. */
    suspend fun fetchPlaylist(context: Context, url: String, extra: List<String> = emptyList()): Playlist {
        ensureReady(context)
        return withContext(Dispatchers.IO) {
            val request = YoutubeDLRequest(url)
            request.addOption("--yes-playlist")
            request.addOption("--flat-playlist")
            request.addOption("-J")
            addOptions(request, extra)
            val json = org.json.JSONObject(YoutubeDL.getInstance().execute(request).out)
            val entries = ArrayList<PlaylistEntry>()
            val array = json.optJSONArray("entries")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val e = array.optJSONObject(i) ?: continue
                    val id = e.optString("id")
                    val entryUrl = e.optString("webpage_url").ifEmpty { e.optString("url") }.let {
                        when {
                            it.startsWith("http") -> it
                            e.optString("ie_key") == "Youtube" && id.isNotEmpty() -> "https://www.youtube.com/watch?v=$id"
                            else -> it
                        }
                    }
                    if (!entryUrl.startsWith("http")) continue
                    val thumbs = e.optJSONArray("thumbnails")
                    val thumb = e.optString("thumbnail").ifEmpty {
                        if (thumbs != null && thumbs.length() > 0) thumbs.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty() else ""
                    }
                    entries += PlaylistEntry(
                        url = entryUrl,
                        title = e.optString("title").ifEmpty { id },
                        durationSec = e.optDouble("duration", 0.0).toLong(),
                        thumbnail = thumb.ifEmpty { null },
                        uploader = e.optString("channel").ifEmpty { e.optString("uploader") }.ifEmpty { null },
                        verified = e.optBoolean("channel_is_verified", false),
                    )
                }
            }
            Playlist(
                title = json.optString("title").ifEmpty { "Playlist" },
                uploader = json.optString("uploader").ifEmpty { json.optString("channel") }.ifEmpty { null },
                entries = entries,
            )
        }
    }

    /** Quality choices for a whole playlist (sizes differ per video, so none are shown). */
    fun playlistChoices(labels: Labels): List<QualityChoice> = listOf(
        QualityChoice(labels.best, "MP4", 0, QualityChoice.Kind.VIDEO, 0L),
        QualityChoice("1080p", "MP4", 1080, QualityChoice.Kind.VIDEO, 0L),
        QualityChoice("720p", "MP4", 720, QualityChoice.Kind.VIDEO, 0L),
        QualityChoice("480p", "MP4", 480, QualityChoice.Kind.VIDEO, 0L),
        QualityChoice("360p", "MP4", 360, QualityChoice.Kind.VIDEO, 0L),
        QualityChoice(labels.audioM4a, "M4A", 0, QualityChoice.Kind.AUDIO_M4A, 0L),
        QualityChoice(labels.audioMp3, "MP3", 0, QualityChoice.Kind.AUDIO_MP3, 0L),
    )

    /**
     * Finds songs by name: yt-dlp's own YouTube search, run on the phone. Returns results
     * [start]+1 to [start]+[count]; each says whether its channel is a verified one.
     */
    suspend fun search(context: Context, query: String, start: Int = 0, count: Int = SEARCH_PAGE): List<PlaylistEntry> {
        // A movie or singer name alone also brings trailers and scenes; "songs" keeps it to music.
        val words = if (query.contains("song", ignoreCase = true)) query else "$query songs"
        val found = fetchPlaylist(context, "ytsearch${start + count}:$words", listOf("-I", "${start + 1}:${start + count}"))
        return found.entries
    }

    /** How many results one search, or one "Load more", asks for. */
    const val SEARCH_PAGE = 30

    /** One quality for everything ticked in a song search: MP3 first. */
    fun searchChoices(): List<QualityChoice> = listOf(
        QualityChoice("MP3 128", "MP3", 0, QualityChoice.Kind.AUDIO_MP3, 0L, audioKbps = 128),
        QualityChoice("MP3 192", "MP3", 0, QualityChoice.Kind.AUDIO_MP3, 0L, audioKbps = 192),
        QualityChoice("MP3 320", "MP3", 0, QualityChoice.Kind.AUDIO_MP3, 0L, audioKbps = 320),
        // YouTube's M4A audio is about 128 kbps; it is saved as it is, with no conversion.
        QualityChoice("M4A 128 kbps", "M4A", 0, QualityChoice.Kind.AUDIO_M4A, 0L),
        QualityChoice("360p", "MP4", 360, QualityChoice.Kind.VIDEO, 0L),
        QualityChoice("720p", "MP4", 720, QualityChoice.Kind.VIDEO, 0L),
        QualityChoice("1080p", "MP4", 1080, QualityChoice.Kind.VIDEO, 0L),
    )

    /** The chip picked to begin with in a song search: MP3 192. */
    const val SEARCH_DEFAULT_CHOICE = 1

    /**
     * The playlist's generic qualities, filled in for one of its videos: the real size of what
     * yt-dlp will download at each quality, and which formats those are. A flat playlist listing
     * has no sizes, so each video is asked about separately.
     */
    suspend fun preciseChoices(context: Context, url: String, generic: List<QualityChoice>): List<QualityChoice> {
        val result = fetchInfo(context, url)
        val formats = result.info.formats.orEmpty()
        val duration = result.info.duration.toLong()
        fun size(f: VideoFormat): Long = when {
            f.fileSize > 0 -> f.fileSize
            f.fileSizeApproximate > 0 -> f.fileSizeApproximate
            f.tbr > 0 && duration > 0 -> f.tbr * 1000L / 8L * duration
            else -> 0L
        }
        val byId = formats.filter { it.formatId != null }.associateBy { it.formatId!! }
        val listed = byId.mapValues { (_, f) -> if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate }.filterValues { it > 0 }
        return generic.map { g ->
            val key = when (g.kind) {
                QualityChoice.Kind.VIDEO -> "v${g.height}"
                QualityChoice.Kind.AUDIO_M4A -> "m4a"
                QualityChoice.Kind.AUDIO_MP3 -> "mp3"
            }
            val ids = result.picks[key].orEmpty()
            val bytes = if (g.kind == QualityChoice.Kind.AUDIO_MP3) {
                if (duration > 0) g.mp3Kbps * 125L * duration else 0L // the size after converting to MP3
            } else {
                val parts = ids.split('+').filter { it.isNotEmpty() }.map { id -> byId[id]?.let(::size) ?: 0L }
                if (parts.isNotEmpty() && parts.all { it > 0L }) parts.sum() else 0L
            }
            g.copy(approxBytes = bytes, formatSizes = listed, pickedIds = ids)
        }
    }

    fun engineVersion(context: Context): String? =
        if (ready) YoutubeDL.getInstance().versionName(context.applicationContext) else null

    /** True for the errors YouTube gives when it wants a login or thinks the request is automated. */
    fun isSignInError(message: String?): Boolean {
        val text = message.orEmpty()
        return text.contains("Sign in to confirm", true) || text.contains("not a bot", true) ||
            text.contains("--cookies", true) || text.contains("LOGIN_REQUIRED", true)
    }

    /**
     * A link's details, the options that made it work, and [picks]: for each quality key ("v0" for
     * best, "v1080", "m4a", …) the format ids yt-dlp will download, such as "401+140".
     */
    class FetchResult(val info: VideoInfo, val extraArgs: List<String>, val picks: Map<String, String> = emptyMap())

    /**
     * Reads the title, thumbnail and available qualities of a link. If YouTube asks to sign in,
     * retries through other YouTube clients, and then once more after updating yt-dlp.
     */
    suspend fun fetchInfo(context: Context, url: String): FetchResult {
        ensureReady(context)
        val attempts = ArrayList<List<String>>()
        attempts += emptyList<String>()
        attempts += YOUTUBE_FALLBACK
        var lastError: Exception? = null
        for ((index, extra) in attempts.withIndex()) {
            try {
                return getInfo(url, extra)
            } catch (e: Exception) {
                lastError = e
                if (!isSignInError(e.message)) throw e
                // Before the last attempt, make sure yt-dlp is the newest version.
                if (index == attempts.size - 1) break
            }
        }
        if (System.currentTimeMillis() - lastUpdate(context) > RECENT_UPDATE_MS) {
            try {
                updateEngine(context)
                return getInfo(url, YOUTUBE_FALLBACK)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException()
    }

    /** Heights asked about when reading a link, so each offered quality gets yt-dlp's own pick. */
    private val PROBE_HEIGHTS = listOf(0, 4320, 2160, 1440, 1080, 720, 480, 360, 240, 144)

    private suspend fun getInfo(url: String, extra: List<String>): FetchResult = withContext(Dispatchers.IO) {
        // Ask yt-dlp which files it would download for every quality, in the same run: with
        // comma-separated rules it prints one line per rule, naming the chosen formats. The list
        // then shows the size of exactly what gets downloaded, not a guess.
        val keys = PROBE_HEIGHTS.map { "v$it" } + listOf("m4a", "mp3")
        val rules = PROBE_HEIGHTS.map { QualityChoice.videoSelector(it) } +
            listOf(QualityChoice.M4A_SELECTOR, QualityChoice.MP3_SELECTOR)
        try {
            val request = YoutubeDLRequest(url)
            request.addOption("--no-playlist")
            request.addOption("--dump-json")
            request.addOption("-f", rules.joinToString(","))
            addOptions(request, extra)
            val out = YoutubeDL.getInstance().execute(request, null, null).out
            val lines = out.lines().filter { it.startsWith("{") }
            val mapper = YoutubeDL.getInstance().objectMapper
            val info = mapper.readValue(lines.first(), VideoInfo::class.java)
            val picks = if (lines.size == keys.size) {
                keys.zip(lines).mapNotNull { (key, line) ->
                    mapper.readTree(line).path("format_id").asText("").takeIf { it.isNotEmpty() }?.let { key to it }
                }.toMap()
            } else {
                emptyMap()
            }
            FetchResult(info, extra, picks)
        } catch (e: Exception) {
            if (e is YoutubeDL.CanceledException || isSignInError(e.message)) throw e
            // Some sites reject the combined rules; read the details plainly and estimate sizes.
            val request = YoutubeDLRequest(url)
            request.addOption("--no-playlist")
            addOptions(request, extra)
            FetchResult(YoutubeDL.getInstance().getInfo(request), extra)
        }
    }

    internal fun addOptions(request: YoutubeDLRequest, options: List<String>) {
        var i = 0
        while (i < options.size) {
            val option = options[i]
            val next = options.getOrNull(i + 1)
            if (next != null && !next.startsWith("-")) {
                request.addOption(option, next)
                i += 2
            } else {
                request.addOption(option)
                i += 1
            }
        }
    }

    // ---------------------------------------------------------------- qualities and sizes

    /** The qualities worth offering for this video, with sizes (exact when the site gives them). */
    fun choicesFor(info: VideoInfo, labels: Labels, picks: Map<String, String> = emptyMap()): List<QualityChoice> {
        val formats = info.formats.orEmpty()
        val duration = info.duration.toLong()
        fun isVideo(f: VideoFormat) = f.height > 0 && f.vcodec != null && f.vcodec != "none"
        fun isAudio(f: VideoFormat) = (f.vcodec == null || f.vcodec == "none") && f.acodec != null && f.acodec != "none"
        fun hasAudio(f: VideoFormat) = f.acodec != null && f.acodec != "none"
        fun size(f: VideoFormat): Long = when {
            f.fileSize > 0 -> f.fileSize
            f.fileSizeApproximate > 0 -> f.fileSizeApproximate
            f.tbr > 0 && duration > 0 -> f.tbr * 1000L / 8L * duration // bitrate × length
            else -> 0L
        }

        val videos = formats.filter(::isVideo)
        val audios = formats.filter(::isAudio)
        // The audio track that gets joined with the video: prefer M4A, as the format selector does.
        val audio = audios.filter { it.ext == "m4a" }.maxByOrNull { it.abr }
            ?: audios.maxByOrNull { it.abr }
        val audioBytes = audio?.let(::size) ?: 0L

        val byId = formats.filter { it.formatId != null }.associateBy { it.formatId!! }

        /** Size of the formats yt-dlp said it will download for [key] ("401+140"), or 0 if unknown. */
        fun pickedBytes(key: String): Long {
            val ids = picks[key]?.split('+') ?: return 0L
            val sizes = ids.map { id -> byId[id]?.let(::size) ?: 0L }
            return if (sizes.isNotEmpty() && sizes.all { it > 0L }) sizes.sum() else 0L
        }

        /** Size for this height: yt-dlp's own pick when known, else an estimate (MP4 video + M4A audio). */
        fun videoBytes(maxHeight: Int): Long {
            pickedBytes("v$maxHeight").takeIf { it > 0L }?.let { return it }
            val fitting = videos.filter { maxHeight <= 0 || it.height <= maxHeight + 20 }
            val best = fitting.filter { it.ext == "mp4" }.maxWithOrNull(compareBy({ it.height }, { it.tbr }))
                ?: fitting.maxWithOrNull(compareBy({ it.height }, { it.tbr }))
                ?: return 0L
            val v = size(best)
            if (v <= 0L) return 0L
            return if (hasAudio(best)) v else v + audioBytes
        }

        val heights = videos.map { it.height }.distinct()
        val standard = listOf(2160, 1440, 1080, 720, 480, 360, 240, 144)
        val offered = standard.filter { h -> heights.any { it in (h - 20)..(h + 20) } }
            .ifEmpty { heights.sortedDescending().take(3) }

        val out = ArrayList<QualityChoice>()
        if (videos.isEmpty() && formats.isNotEmpty()) {
            // Some sites (e.g. Instagram posts) list only combined files without heights.
            out += QualityChoice(labels.best, "MP4", 0, QualityChoice.Kind.VIDEO, formats.maxOfOrNull(::size) ?: 0L)
        } else {
            out += QualityChoice(labels.best, "MP4", 0, QualityChoice.Kind.VIDEO, videoBytes(0))
            for (h in offered) {
                val label = when {
                    h >= 2160 -> "4K"
                    h >= 1440 -> "2K"
                    else -> "${h}p"
                }
                out += QualityChoice(label, "MP4", h, QualityChoice.Kind.VIDEO, videoBytes(h))
            }
        }
        if (audios.isNotEmpty() || formats.isEmpty()) {
            out += QualityChoice(labels.audioM4a, "M4A", 0, QualityChoice.Kind.AUDIO_M4A, pickedBytes("m4a").takeIf { it > 0L } ?: audioBytes)
            val mp3Bytes = if (duration > 0) 192_000L / 8L * duration else 0L
            out += QualityChoice(labels.audioMp3, "MP3", 0, QualityChoice.Kind.AUDIO_MP3, mp3Bytes)
        }
        val sizes = formats.mapNotNull { f ->
            val id = f.formatId ?: return@mapNotNull null
            val bytes = if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate
            if (bytes > 0) id to bytes else null
        }.toMap()
        fun keyFor(c: QualityChoice) = when (c.kind) {
            QualityChoice.Kind.VIDEO -> "v${c.height}"
            QualityChoice.Kind.AUDIO_M4A -> "m4a"
            QualityChoice.Kind.AUDIO_MP3 -> "mp3"
        }
        return out.map { it.copy(formatSizes = sizes, pickedIds = picks[keyFor(it)].orEmpty()) }
    }

    class Labels(val best: String, val audioM4a: String, val audioMp3: String)

    // ---------------------------------------------------------------- queue

    /** Adds a download to the queue and makes sure the background service is running. */
    fun enqueue(
        context: Context,
        url: String,
        title: String,
        thumbnail: String?,
        choice: QualityChoice,
        extraArgs: List<String>,
        folder: String? = null,
    ) {
        enqueueAll(context, listOf(DownloadTask(UUID.randomUUID().toString(), url, title, thumbnail, choice, extraArgs, folder = folder)))
    }

    /** Queues several downloads at once (a playlist); they run one after another in this order. */
    fun enqueueAll(context: Context, newTasks: List<DownloadTask>) {
        if (newTasks.isEmpty()) return
        _tasks.update { newTasks.reversed() + it } // newest on top; the queue runs oldest first
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun newTask(url: String, title: String, thumbnail: String?, choice: QualityChoice, extraArgs: List<String>, folder: String?) =
        DownloadTask(UUID.randomUUID().toString(), url, title, thumbnail, choice, extraArgs, folder = folder)

    fun retry(context: Context, id: String) {
        update(id) {
            it.copy(
                state = DownloadTask.State.QUEUED, progress = 0f, error = null, etaSeconds = -1L,
                downloadedBytes = 0L, totalBytes = 0L, speedBytesPerSec = 0L,
            )
        }
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun cancel(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        if (task.state == DownloadTask.State.RUNNING) stopProcess(id)
        update(id) { it.copy(state = DownloadTask.State.CANCELLED, waitingForWifi = false) }
    }

    /** Why a running download was stopped on purpose, so the service keeps its partial file. */
    enum class Interruption { PAUSE, WIFI }

    private val interruptions = java.util.concurrent.ConcurrentHashMap<String, Interruption>()

    internal fun takeInterruption(id: String): Interruption? = interruptions.remove(id)

    /** Pauses a download; what it has fetched so far is kept and Resume carries on from there. */
    fun pause(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        when (task.state) {
            DownloadTask.State.RUNNING -> {
                interruptions[id] = Interruption.PAUSE
                stopProcess(id)
                update(id) { it.copy(state = DownloadTask.State.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L) }
            }
            DownloadTask.State.QUEUED -> update(id) { it.copy(state = DownloadTask.State.PAUSED, waitingForWifi = false) }
            else -> Unit
        }
    }

    fun resume(context: Context, id: String) {
        update(id) { if (it.state == DownloadTask.State.PAUSED) it.copy(state = DownloadTask.State.QUEUED) else it }
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun pauseAll() {
        _tasks.value.filter { it.state == DownloadTask.State.RUNNING || it.state == DownloadTask.State.QUEUED }
            .forEach { pause(it.id) }
    }

    fun resumeAll(context: Context) {
        _tasks.update { list -> list.map { if (it.state == DownloadTask.State.PAUSED) it.copy(state = DownloadTask.State.QUEUED) else it } }
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    /** The phone left Wi-Fi while "Wi-Fi only" is on: stop, keep the partial file, and wait. */
    internal fun interruptForWifi(id: String) {
        interruptions[id] = Interruption.WIFI
        stopProcess(id)
    }

    /**
     * Stops yt-dlp for [id], and aria2c with it. Ending yt-dlp alone leaves its aria2c helper
     * running in the background (still downloading), so any aria2c of ours is ended too; downloads
     * run one at a time, so it can only belong to this download.
     */
    private fun stopProcess(id: String) {
        YoutubeDL.getInstance().destroyProcessById(id)
        Thread {
            try {
                Thread.sleep(300)
                killHelpers()
            } catch (_: Exception) {
            }
        }.start()
    }

    internal fun killHelpers() {
        val me = android.os.Process.myPid()
        java.io.File("/proc").listFiles { f -> f.isDirectory && f.name.all(Char::isDigit) }?.forEach { dir ->
            try {
                val pid = dir.name.toInt()
                if (pid != me && java.io.File(dir, "cmdline").readText().contains("libaria2c.so")) {
                    android.os.Process.killProcess(pid)
                }
            } catch (_: Exception) {
                // Not ours, or already gone.
            }
        }
    }

    fun wifiOnly(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WIFI_ONLY, on).apply()
    }

    /** True on Wi-Fi or Ethernet (anything that isn't mobile data). */
    fun onWifi(context: Context): Boolean {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** A playlist's name as a folder name that every file system accepts, or null if nothing is left. */
    fun folderName(title: String?): String? =
        title?.replace(Regex("[\\\\/:*?\"<>|]"), "_")?.trim()?.trimEnd('.')?.take(80)?.trim()?.takeIf { it.isNotEmpty() }

    /** Cancels a download if it is still going, removes it from the list and deletes its partial file. */
    fun delete(context: Context, id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        val wasRunning = task.state == DownloadTask.State.RUNNING
        if (wasRunning) stopProcess(id)
        remove(id)
        // A running download's folder is cleared by the service when its process ends; a paused or
        // queued one has no process, so clear it here.
        if (!wasRunning) {
            val dir = java.io.File(context.cacheDir, "downloads/$id")
            Thread { dir.deleteRecursively() }.start()
        }
    }

    fun remove(id: String) {
        _tasks.update { list -> list.filterNot { it.id == id } }
    }

    fun clearFinished() {
        _tasks.update { list ->
            list.filter {
                it.state == DownloadTask.State.QUEUED || it.state == DownloadTask.State.RUNNING ||
                    it.state == DownloadTask.State.PAUSED
            }
        }
    }

    internal fun nextQueued(): DownloadTask? =
        _tasks.value.lastOrNull { it.state == DownloadTask.State.QUEUED } // oldest first

    internal fun update(id: String, change: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) change(it) else it } }
    }
}
