package com.pettagam.player.download

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pettagam.player.R
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs the download queue one video at a time in the background, with a progress notification,
 * and saves each finished file into Movies/Pettagam (or Music/Pettagam for audio),
 * where the library picks it up.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running = false
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground(getString(R.string.download_preparing), 0, indeterminate = true)
        if (!running) {
            running = true
            scope.launch { runQueue() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runQueue() {
        try {
            DownloadEngine.ensureReady(this)
            DownloadEngine.killHelpers() // nothing of ours should still be downloading
            cleanWorkDirs()
            while (true) {
                val task = DownloadEngine.nextQueued() ?: break
                // "Download on Wi-Fi only": hold the queue until the phone is back on Wi-Fi.
                if (DownloadEngine.wifiOnly(this) && !DownloadEngine.onWifi(this)) {
                    markWaitingForWifi(true)
                    post(NOTIFY_PROGRESS, progressNotification(task.title, 0, true, getString(R.string.download_waiting_wifi)))
                    kotlinx.coroutines.delay(2000L)
                    continue
                }
                markWaitingForWifi(false)
                runTask(task)
            }
        } catch (e: Exception) {
            // Engine failed to start: fail whatever is waiting so the user sees why.
            for (task in DownloadEngine.tasks.value) {
                if (task.state == DownloadTask.State.QUEUED) {
                    DownloadEngine.update(task.id) {
                        it.copy(state = DownloadTask.State.FAILED, error = e.message ?: e.javaClass.simpleName)
                    }
                }
            }
        } finally {
            running = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun markWaitingForWifi(waiting: Boolean) {
        for (t in DownloadEngine.tasks.value) {
            if (t.state == DownloadTask.State.QUEUED && t.waitingForWifi != waiting) {
                DownloadEngine.update(t.id) { it.copy(waitingForWifi = waiting) }
            }
        }
    }

    /** Removes leftovers of downloads that were cancelled or removed while paused. */
    private fun cleanWorkDirs() {
        val keep = DownloadEngine.tasks.value.filter {
            it.state == DownloadTask.State.PAUSED || it.state == DownloadTask.State.QUEUED || it.state == DownloadTask.State.RUNNING
        }.mapTo(HashSet()) { it.id }
        File(cacheDir, "downloads").listFiles()?.forEach { if (it.name !in keep) it.deleteRecursively() }
    }

    private fun runTask(task: DownloadTask) {
        // A resumed download keeps its numbers until fresh ones arrive.
        DownloadEngine.update(task.id) { it.copy(state = DownloadTask.State.RUNNING, waitingForWifi = false) }
        val workDir = File(cacheDir, "downloads/${task.id}")
        var keepFiles = false
        // "Wi-Fi only": if the phone drops to mobile data mid-download, stop and wait for Wi-Fi.
        val wifiWatch = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(2000L)
                if (DownloadEngine.wifiOnly(this@DownloadService) && !DownloadEngine.onWifi(this@DownloadService)) {
                    DownloadEngine.interruptForWifi(task.id)
                    break
                }
            }
        }
        try {
            var extra = task.extraArgs
            try {
                try {
                    download(task, extra, workDir)
                } catch (e: Exception) {
                    // YouTube asked to sign in: try again through other YouTube clients.
                    if (e is YoutubeDL.CanceledException || !DownloadEngine.isSignInError(e.message) ||
                        extra == DownloadEngine.YOUTUBE_FALLBACK
                    ) {
                        throw e
                    }
                    extra = DownloadEngine.YOUTUBE_FALLBACK
                    download(task, extra, workDir)
                }
            } catch (e: Exception) {
                // Adding the cover and artist failed after the song downloaded: keep the song without them.
                val tagsFailed = task.choice.audioOnly && e !is YoutubeDL.CanceledException &&
                    (e.message.orEmpty().contains("processing", ignoreCase = true) ||
                        e.message.orEmpty().contains("thumbnail", ignoreCase = true))
                if (!tagsFailed) throw e
                download(task, extra, workDir, tags = false)
            }
            val file = workDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                ?.maxByOrNull { it.length() }
                ?: throw IllegalStateException(getString(R.string.download_no_file))
            DownloadEngine.update(task.id) { it.copy(stage = DownloadTask.Stage.SAVING) }
            val saved = saveToLibrary(file, task.choice.audioOnly, task.folder)
            DownloadEngine.update(task.id) {
                it.copy(
                    state = DownloadTask.State.DONE, progress = 100f, savedUri = saved.toString(),
                    downloadedBytes = file.length(), totalBytes = file.length(), speedBytesPerSec = 0L,
                )
            }
            notifyDone(task, saved)
        } catch (e: YoutubeDL.CanceledException) {
            when (DownloadEngine.takeInterruption(task.id)) {
                DownloadEngine.Interruption.PAUSE -> {
                    keepFiles = true
                    DownloadEngine.update(task.id) { it.copy(state = DownloadTask.State.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L) }
                }
                DownloadEngine.Interruption.WIFI -> {
                    keepFiles = true
                    DownloadEngine.update(task.id) {
                        it.copy(state = DownloadTask.State.QUEUED, waitingForWifi = true, speedBytesPerSec = 0L, etaSeconds = -1L)
                    }
                }
                null -> DownloadEngine.update(task.id) { it.copy(state = DownloadTask.State.CANCELLED) }
            }
        } catch (e: Exception) {
            val current = DownloadEngine.tasks.value.firstOrNull { it.id == task.id }
            // A stopped process can also surface as a plain error; treat a pause as a pause.
            val interrupted = DownloadEngine.takeInterruption(task.id)
            if (interrupted != null) {
                keepFiles = true
                DownloadEngine.update(task.id) {
                    if (interrupted == DownloadEngine.Interruption.PAUSE) {
                        it.copy(state = DownloadTask.State.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L)
                    } else {
                        it.copy(state = DownloadTask.State.QUEUED, waitingForWifi = true, speedBytesPerSec = 0L, etaSeconds = -1L)
                    }
                }
            } else if (current?.state != DownloadTask.State.CANCELLED) {
                DownloadEngine.update(task.id) {
                    it.copy(state = DownloadTask.State.FAILED, error = friendlyError(e.message))
                }
                notifyFailed(task)
            }
        } finally {
            wifiWatch.cancel()
            if (!keepFiles) workDir.deleteRecursively()
        }
    }

    /** One yt-dlp run. Reports exact bytes, speed and stage as it goes. */
    private fun download(task: DownloadTask, extraArgs: List<String>, workDir: File, tags: Boolean = true) {
        // Split by the size of the biggest file to fetch (usually the video; the audio is small).
        val choice = task.choice
        val fileSizes = choice.pickedIds.split('+').mapNotNull { choice.formatSizes[it] }
        val biggest = fileSizes.maxOrNull() ?: choice.approxBytes
        val parts = DownloadEngine.partsFor(biggest)
        workDir.mkdirs() // a paused download's partial files are still here, and are continued
        val request = YoutubeDLRequest(task.url).apply {
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--newline")
            // One machine-readable line per progress update: downloaded|total|estimate|speed|eta|vcodec
            addOption("--progress-template", "download:$PROGRESS_TAG%(progress.downloaded_bytes)s|" +
                "%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|" +
                "%(progress.eta)s|%(info.vcodec)s|%(info.format_id)s")
            DownloadEngine.addOptions(this, task.choice.options(tags))
            DownloadEngine.addOptions(this, extraArgs)
            DownloadEngine.addOptions(this, DownloadEngine.multipartOptions(parts, biggest))
            // Short, safe file names: title (trimmed) plus the site's video id.
            addOption("-o", File(workDir, "%(title).80B [%(id)s].%(ext)s").absolutePath)
        }
        val tracker = ProgressTracker(task.choice)
        // While aria2c works, read its progress file every second to show each part, like IDM.
        val splitBytes = DownloadEngine.splitMiB(parts, biggest) * 1024L * 1024L
        val partsWatcher = if (parts > 1) scope.launch { watchParts(task, workDir, parts, splitBytes) } else null
        try {
            runRequest(task, request, tracker)
        } finally {
            partsWatcher?.cancel()
        }
    }

    /**
     * Multi-part downloads: reads aria2c's progress file every 0.8 s for the parts, the file map and the
     * overall numbers (done, total, speed, time left), so progress never depends on parsing its console output.
     * The newest progress file is the one aria2c is working on: video first, then audio.
     */
    private suspend fun watchParts(task: DownloadTask, workDir: File, parts: Int, splitBytes: Long) {
        var currentFile: String? = null
        var fileIndex = -1
        var finishedBytes = 0L // files (video, then audio) already completed
        var lastFileTotal = 0L
        var lastDone = -1L
        var lastTime = 0L
        var speed = 0.0
        while (true) {
            kotlinx.coroutines.delay(500L)
            val control = Aria2Parts.currentControlFile(workDir) ?: continue
            val map = Aria2Parts.read(control) ?: continue
            if (control.name != currentFile) {
                if (currentFile != null) finishedBytes += lastFileTotal
                currentFile = control.name
                fileIndex++
                lastDone = -1L
                speed = 0.0
            }
            lastFileTotal = map.total
            val done = map.doneInPiece.sum()
            val now = SystemClock.elapsedRealtime()
            if (lastDone >= 0 && now > lastTime) {
                val instant = (done - lastDone).coerceAtLeast(0L) * 1000.0 / (now - lastTime)
                speed = if (speed == 0.0) instant else speed * 0.6 + instant * 0.4 // smoothed
            }
            lastDone = done
            lastTime = now

            // Total: exact once yt-dlp has said which files it picked (real size of this file,
            // plus the listed sizes of the files still to come); before that, the estimate.
            val planned = DownloadEngine.tasks.value.firstOrNull { it.id == task.id }?.plannedFiles.orEmpty()
            val overallDone = finishedBytes + done
            val overallTotal = if (planned.size > fileIndex) {
                finishedBytes + map.total + planned.drop(fileIndex + 1).sum()
            } else {
                maxOf(finishedBytes + map.total, task.choice.approxBytes, overallDone)
            }
            val percent = if (overallTotal > 0) (overallDone * 100f / overallTotal).coerceIn(0f, 100f) else 0f
            val eta = if (speed > 1.0) ((overallTotal - overallDone) / speed).toLong() else -1L
            val stage = when {
                task.choice.kind != QualityChoice.Kind.VIDEO -> DownloadTask.Stage.DOWNLOADING_AUDIO
                fileIndex == 0 -> DownloadTask.Stage.DOWNLOADING_VIDEO
                else -> DownloadTask.Stage.DOWNLOADING_AUDIO
            }
            // aria2c splits a file into as many parts as fit at one minimum split size each (at most
            // [parts]) and never splits them again, so the parts are known exactly. A connection that
            // YouTube drops leaves a half-done piece behind; it stays inside its part.
            val fileParts = if (splitBytes > 0L) (map.total / splitBytes).toInt().coerceIn(1, parts) else parts
            val partList = Aria2Parts.parts(map, fileParts)
            val mapBlocks = Aria2Parts.buckets(map, 64)
            val index = fileIndex
            DownloadEngine.update(task.id) {
                val busyAfter = it.stage == DownloadTask.Stage.JOINING || it.stage == DownloadTask.Stage.CONVERTING ||
                    it.stage == DownloadTask.Stage.SAVING
                if (it.state != DownloadTask.State.RUNNING || busyAfter) {
                    it
                } else {
                    it.copy(
                        // connections comes from aria2c's own live "CN:" count (see runRequest).
                        parts = partList, pieces = mapBlocks,
                        downloadedBytes = overallDone, totalBytes = overallTotal, progress = percent,
                        speedBytesPerSec = speed.toLong(), etaSeconds = eta, stage = stage, fileIndex = index,
                    )
                }
            }
            notifyProgress(
                task.title,
                ProgressTracker.Snapshot(percent, overallDone, overallTotal, speed.toLong(), eta, stage, partList.size),
            )
        }
    }

    private fun runRequest(task: DownloadTask, request: YoutubeDLRequest, tracker: ProgressTracker) {
        YoutubeDL.getInstance().execute(request, task.id) { _, _, line ->
            // "[info] <id>: Downloading 1 format(s): 401+140" names the files; their listed sizes
            // give the exact total before any byte arrives.
            FORMATS_LINE.find(line)?.let { match ->
                val ids = match.groupValues[1].split('+')
                val sizes = ids.map { task.choice.formatSizes[it] ?: 0L }
                if (sizes.all { it > 0L }) DownloadEngine.update(task.id) { it.copy(plannedFiles = sizes) }
            }
            val snapshot = tracker.onLine(line) ?: return@execute
            val afterDownload = snapshot.stage == DownloadTask.Stage.JOINING || snapshot.stage == DownloadTask.Stage.CONVERTING
            DownloadEngine.update(task.id) {
                if (it.state != DownloadTask.State.RUNNING) return@update it
                // With parts, the progress file is the source of truth for the numbers; only keep
                // aria2c's live connection count from its console line.
                if (it.parts.isNotEmpty() && !afterDownload) {
                    return@update if (snapshot.connections > 0) it.copy(connections = snapshot.connections) else it
                }
                it.copy(
                    progress = snapshot.percent,
                    downloadedBytes = snapshot.downloaded,
                    totalBytes = snapshot.total,
                    speedBytesPerSec = snapshot.speed,
                    etaSeconds = snapshot.eta,
                    stage = snapshot.stage,
                    connections = snapshot.connections,
                )
            }
            notifyProgress(task.title, snapshot)
        }
    }

    /**
     * Turns yt-dlp's output into one overall progress figure. Video and audio arrive as separate
     * files (each with its own size), so finished parts are added up with the current one.
     */
    private class ProgressTracker(private val choice: QualityChoice) {
        class Snapshot(
            val percent: Float,
            val downloaded: Long,
            val total: Long,
            val speed: Long,
            val eta: Long,
            val stage: DownloadTask.Stage,
            val connections: Int = 0,
        )

        private val partTotals = LinkedHashMap<String, Long>()
        private var finishedBytes = 0L
        private var currentPart: String? = null
        private var stage = DownloadTask.Stage.DOWNLOADING
        private var last: Snapshot? = null

        private var partIndex = -1

        fun onLine(line: String): Snapshot? {
            ARIA2_LINE.find(line)?.let { return onAria2(it) }
            when {
                line.startsWith("[Merger]") -> return snapshotFor(DownloadTask.Stage.JOINING)
                line.startsWith("[ExtractAudio]") -> return snapshotFor(DownloadTask.Stage.CONVERTING)
                !line.startsWith(PROGRESS_TAG) -> return null
            }
            val fields = line.removePrefix(PROGRESS_TAG).split('|')
            if (fields.size < 7) return null
            val downloaded = fields[0].toDoubleOrNull()?.toLong() ?: return null
            val total = fields[1].toDoubleOrNull()?.toLong() ?: fields[2].toDoubleOrNull()?.toLong() ?: 0L
            val speed = fields[3].toDoubleOrNull()?.toLong() ?: 0L
            val eta = fields[4].toDoubleOrNull()?.toLong() ?: -1L
            val vcodec = fields[5]
            val part = fields[6]

            if (part != currentPart) {
                // A new file started: the previous one is complete.
                currentPart?.let { finishedBytes += partTotals[it] ?: 0L }
                currentPart = part
            }
            if (total > 0) partTotals[part] = total
            stage = when {
                choice.kind != QualityChoice.Kind.VIDEO -> DownloadTask.Stage.DOWNLOADING_AUDIO
                vcodec == "none" -> DownloadTask.Stage.DOWNLOADING_AUDIO
                else -> DownloadTask.Stage.DOWNLOADING_VIDEO
            }

            val doneBytes = finishedBytes + downloaded
            // Until every part has reported its size, use the estimate shown before the download.
            val known = partTotals.values.sum()
            val overall = maxOf(known, choice.approxBytes, doneBytes)
            val percent = if (overall > 0) (doneBytes * 100f / overall).coerceIn(0f, 100f) else 0f
            return Snapshot(percent, doneBytes, overall, speed, eta, stage).also { last = it }
        }

        /**
         * aria2c (multi-part) prints "[#2089b0 12MiB/40MiB(30%) CN:8 DL:2.1MiB ETA:13s]".
         * Each file has its own id (#2089b0); for a video choice the first file is the video, the second the audio.
         */
        private fun onAria2(m: MatchResult): Snapshot {
            val (gid, done, total, conns, speed) = m.destructured
            val eta = m.groupValues[6]
            if (gid != currentPart) {
                currentPart?.let { finishedBytes += partTotals[it] ?: 0L }
                currentPart = gid
                partIndex++
            }
            val downloaded = bytes(done)
            val totalBytes = bytes(total)
            if (totalBytes > 0) partTotals[gid] = totalBytes
            stage = when {
                choice.kind != QualityChoice.Kind.VIDEO -> DownloadTask.Stage.DOWNLOADING_AUDIO
                partIndex == 0 -> DownloadTask.Stage.DOWNLOADING_VIDEO
                else -> DownloadTask.Stage.DOWNLOADING_AUDIO
            }
            val doneBytes = finishedBytes + downloaded
            val overall = maxOf(partTotals.values.sum(), choice.approxBytes, doneBytes)
            val percent = if (overall > 0) (doneBytes * 100f / overall).coerceIn(0f, 100f) else 0f
            return Snapshot(percent, doneBytes, overall, bytes(speed), seconds(eta), stage, conns.toIntOrNull() ?: 0)
                .also { last = it }
        }

        private fun bytes(value: String): Long {
            val m = SIZE.matchEntire(value.trim()) ?: return 0L
            val number = m.groupValues[1].toDoubleOrNull() ?: return 0L
            val factor = when (m.groupValues[2].uppercase()) {
                "K", "KI" -> 1024.0
                "M", "MI" -> 1024.0 * 1024
                "G", "GI" -> 1024.0 * 1024 * 1024
                else -> 1.0
            }
            return (number * factor).toLong()
        }

        private fun seconds(value: String): Long {
            if (value.isEmpty()) return -1L
            var total = 0L
            Regex("""(\d+)([hms])""").findAll(value).forEach {
                val n = it.groupValues[1].toLong()
                total += when (it.groupValues[2]) {
                    "h" -> n * 3600
                    "m" -> n * 60
                    else -> n
                }
            }
            return total
        }

        private fun snapshotFor(newStage: DownloadTask.Stage): Snapshot {
            stage = newStage
            val previous = last
            val total = previous?.total ?: 0L
            return Snapshot(100f, total, total, 0L, -1L, newStage).also { last = it }
        }
    }

    // ---------------------------------------------------------------- saving

    /** Copies the file into the shared Movies (or Music) folder so every app, and the library, sees it. */
    private fun saveToLibrary(file: File, audio: Boolean, subFolder: String?): Uri {
        // Playlists get their own folder; keep the name safe for every file system.
        val extra = DownloadEngine.folderName(subFolder)
        val folderName = if (extra != null) "$FOLDER/$extra" else FOLDER
        val mime = when (file.extension.lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> if (audio) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "opus", "ogg" -> "audio/ogg"
            else -> if (audio) "audio/*" else "video/*"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (audio) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val folder = (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/" + folderName
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(collection, values)
                ?: throw IllegalStateException(getString(R.string.download_save_failed))
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(file).use { it.copyTo(out, 256 * 1024) }
                } ?: throw IllegalStateException(getString(R.string.download_save_failed))
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                contentResolver.delete(uri, null, null)
                throw e
            }
            return uri
        }
        // Android 8 and 9: write straight into the public folder, then let the media index find it.
        @Suppress("DEPRECATION")
        val base = Environment.getExternalStoragePublicDirectory(
            if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        )
        val dir = File(base, folderName).apply { mkdirs() }
        var target = File(dir, file.name)
        var n = 1
        while (target.exists()) target = File(dir, "${file.nameWithoutExtension} ($n).${file.extension}").also { n++ }
        file.copyTo(target)
        MediaScannerConnection.scanFile(this, arrayOf(target.absolutePath), arrayOf(mime), null)
        return Uri.fromFile(target)
    }

    private fun friendlyError(message: String?): String {
        val text = message.orEmpty()
        return when {
            text.contains("login", true) || text.contains("cookies", true) ||
                text.contains("private", true) || text.contains("rate-limit", true) ->
                getString(R.string.download_error_login)
            text.contains("Unsupported URL", true) -> getString(R.string.download_error_unsupported)
            text.contains("Unable to resolve host", true) || text.contains("network", true) ->
                getString(R.string.download_error_network)
            else -> text.lineSequence().lastOrNull { it.contains("ERROR") }?.substringAfter("ERROR:")?.trim()
                ?: text.take(200).ifBlank { getString(R.string.download_error_generic) }
        }
    }

    // ---------------------------------------------------------------- notifications

    private fun openScreen(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, DownloadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun startInForeground(title: String, progress: Int, indeterminate: Boolean) {
        val notification = progressNotification(title, progress, indeterminate)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFY_PROGRESS, notification, type)
    }

    private fun progressNotification(title: String, progress: Int, indeterminate: Boolean, text: String? = null) =
        NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text ?: if (indeterminate) getString(R.string.download_preparing) else "$progress%")
            .setProgress(100, progress, indeterminate)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openScreen())
            .build()

    private fun notifyProgress(title: String, snapshot: ProgressTracker.Snapshot) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify < 700L) return // the system drops updates that come too fast
        lastNotify = now
        val text = DownloadText.progressLine(this, snapshot.downloaded, snapshot.total, snapshot.speed, snapshot.eta, snapshot.stage, snapshot.connections)
        post(NOTIFY_PROGRESS, progressNotification(title, snapshot.percent.toInt(), snapshot.total <= 0L, text))
    }

    private fun notifyDone(task: DownloadTask, saved: Uri) {
        val play = PendingIntent.getActivity(
            this, task.id.hashCode(),
            Intent(Intent.ACTION_VIEW, saved, this, com.pettagam.player.player.PlayerActivity::class.java)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            PendingIntent.FLAG_IMMUTABLE,
        )
        post(
            task.id.hashCode(),
            NotificationCompat.Builder(this, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle(getString(R.string.download_done))
                .setContentText(task.title)
                .setAutoCancel(true)
                .setContentIntent(if (task.choice.audioOnly) openScreen() else play)
                .build(),
        )
    }

    private fun notifyFailed(task: DownloadTask) {
        post(
            task.id.hashCode(),
            NotificationCompat.Builder(this, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle(getString(R.string.download_failed))
                .setContentText(task.title)
                .setAutoCancel(true)
                .setContentIntent(openScreen())
                .build(),
        )
    }

    /** Shows a notification if the user allowed notifications (Android 13+ asks). */
    private fun post(id: Int, notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(this).notify(id, notification)
        } catch (e: SecurityException) {
            // Notifications were turned off in the meantime.
        }
    }

    companion object {
        /** yt-dlp's "[info] <id>: Downloading 1 format(s): 401+140" line. */
        private val FORMATS_LINE = Regex("""Downloading \d+ format\(s\): ([\w-]+(?:\+[\w-]+)*)""")
        const val FOLDER = "Pettagam"
        private const val PROGRESS_TAG = "LUMO|"
        private val ARIA2_LINE = Regex(
            """\[#(\w+)\s+([\d.]+[KMG]?i?B)/([\d.]+[KMG]?i?B)\(\d+%\)\s+CN:(\d+)(?:\s+SD:\d+)?\s+DL:([\d.]+[KMG]?i?B)(?:\s+ETA:(\w+))?"""
        )
        private val SIZE = Regex("""([\d.]+)\s*([KMG]?i?)B""", RegexOption.IGNORE_CASE)
        private const val CHANNEL_PROGRESS = "downloads_progress"
        private const val CHANNEL_DONE = "downloads_done"
        private const val NOTIFY_PROGRESS = 4201

        fun createChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROGRESS, context.getString(R.string.channel_download_progress), NotificationManager.IMPORTANCE_LOW,
                )
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_DONE, context.getString(R.string.channel_download_done), NotificationManager.IMPORTANCE_DEFAULT,
                )
            )
        }
    }
}
