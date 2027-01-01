package com.lumo.player.download

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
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
    val state: State = State.QUEUED,
    val progress: Float = 0f,
    val etaSeconds: Long = -1L,
    val error: String? = null,
    /** Where the finished file was saved (content:// address). */
    val savedUri: String? = null,
) {
    enum class State { QUEUED, RUNNING, DONE, FAILED, CANCELLED }
}

/** A quality the user can pick: best video, a maximum height, or audio only. */
data class QualityChoice(
    val label: String,
    val height: Int,
    val audioOnly: Boolean,
    val approxBytes: Long,
) {
    /** yt-dlp format selector for this choice. */
    fun formatSelector(): String = when {
        audioOnly -> "ba[ext=m4a]/ba"
        height > 0 -> "bv*[height<=$height]+ba/b[height<=$height]/bv*+ba/b"
        else -> "bv*+ba/b"
    }

    companion object {
        const val BEST = 0
    }
}

/**
 * Wraps yt-dlp (bundled through the youtubedl-android library): reading a link's details,
 * keeping the download queue, and updating yt-dlp itself when sites change.
 */
object DownloadEngine {

    private val initLock = Mutex()
    @Volatile private var ready = false

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    /** Unpacks Python, yt-dlp and FFmpeg on first use (takes a few seconds once). */
    suspend fun ensureReady(context: Context) {
        if (ready) return
        initLock.withLock {
            if (ready) return
            withContext(Dispatchers.IO) {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
            }
            ready = true
        }
    }

    /** Reads the title, thumbnail and available qualities of a link. */
    suspend fun fetchInfo(context: Context, url: String): VideoInfo {
        ensureReady(context)
        return withContext(Dispatchers.IO) {
            val request = YoutubeDLRequest(url)
            request.addOption("--no-playlist")
            YoutubeDL.getInstance().getInfo(request)
        }
    }

    /** The qualities worth offering for this video, best first, with rough sizes when known. */
    fun choicesFor(info: VideoInfo, bestLabel: String, audioLabel: String): List<QualityChoice> {
        val formats = info.formats.orEmpty()
        val videoFormats = formats.filter { it.height > 0 && it.vcodec != null && it.vcodec != "none" }
        val audioFormats = formats.filter { (it.vcodec == null || it.vcodec == "none") && it.acodec != null && it.acodec != "none" }
        fun size(f: com.yausername.youtubedl_android.mapper.VideoFormat) =
            if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate
        val bestAudio = audioFormats.maxOfOrNull { size(it) } ?: 0L

        val heights = videoFormats.map { it.height }.distinct().sortedDescending()
        val standard = listOf(2160, 1440, 1080, 720, 480, 360)
        val offered = standard.filter { h -> heights.any { it >= h - 20 && it <= h + 20 } }
            .ifEmpty { heights.take(3) }

        val out = ArrayList<QualityChoice>()
        val maxVideo = videoFormats.maxOfOrNull { size(it) } ?: 0L
        out += QualityChoice(bestLabel, QualityChoice.BEST, false, if (maxVideo > 0) maxVideo + bestAudio else 0L)
        for (h in offered) {
            val atHeight = videoFormats.filter { it.height in (h - 20)..(h + 20) }.maxOfOrNull { size(it) } ?: 0L
            val label = if (h >= 2160) "4K" else "${h}p"
            out += QualityChoice(label, h, false, if (atHeight > 0) atHeight + bestAudio else 0L)
        }
        if (audioFormats.isNotEmpty() || formats.isEmpty()) {
            out += QualityChoice(audioLabel, 0, true, bestAudio)
        }
        return out
    }

    /** Adds a download to the queue and makes sure the background service is running. */
    fun enqueue(context: Context, url: String, title: String, thumbnail: String?, choice: QualityChoice) {
        val task = DownloadTask(UUID.randomUUID().toString(), url, title, thumbnail, choice)
        _tasks.update { listOf(task) + it }
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun retry(context: Context, id: String) {
        update(id) { it.copy(state = DownloadTask.State.QUEUED, progress = 0f, error = null, etaSeconds = -1L) }
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun cancel(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        if (task.state == DownloadTask.State.RUNNING) {
            YoutubeDL.getInstance().destroyProcessById(id)
        }
        update(id) { it.copy(state = DownloadTask.State.CANCELLED) }
    }

    fun remove(id: String) {
        _tasks.update { list -> list.filterNot { it.id == id } }
    }

    fun clearFinished() {
        _tasks.update { list ->
            list.filter { it.state == DownloadTask.State.QUEUED || it.state == DownloadTask.State.RUNNING }
        }
    }

    internal fun nextQueued(): DownloadTask? =
        _tasks.value.lastOrNull { it.state == DownloadTask.State.QUEUED } // oldest first

    internal fun update(id: String, change: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) change(it) else it } }
    }

    /** Downloads the newest yt-dlp from GitHub. Returns its version, or null when already current. */
    suspend fun updateEngine(context: Context): String? {
        ensureReady(context)
        return withContext(Dispatchers.IO) {
            val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
            if (status == YoutubeDL.UpdateStatus.DONE) YoutubeDL.getInstance().versionName(context.applicationContext) else null
        }
    }

    fun engineVersion(context: Context): String? =
        if (ready) YoutubeDL.getInstance().versionName(context.applicationContext) else null
}
