package com.lumo.player.download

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
import com.lumo.player.R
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
 * and saves each finished file into Movies/LumoPlayer (or Music/LumoPlayer for audio),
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
            while (true) {
                val task = DownloadEngine.nextQueued() ?: break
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

    private fun runTask(task: DownloadTask) {
        DownloadEngine.update(task.id) { it.copy(state = DownloadTask.State.RUNNING, progress = 0f) }
        val workDir = File(cacheDir, "downloads/${task.id}")
        workDir.deleteRecursively()
        workDir.mkdirs()
        try {
            val request = YoutubeDLRequest(task.url).apply {
                addOption("--no-playlist")
                addOption("--no-mtime")
                addOption("-f", task.choice.formatSelector())
                if (!task.choice.audioOnly) addOption("--merge-output-format", "mp4")
                // Short, safe file names: title (trimmed) plus the site's video id.
                addOption("-o", File(workDir, "%(title).80B [%(id)s].%(ext)s").absolutePath)
            }
            YoutubeDL.getInstance().execute(request, task.id) { progress, eta, _ ->
                DownloadEngine.update(task.id) { it.copy(progress = progress.coerceIn(0f, 100f), etaSeconds = eta) }
                notifyProgress(task.title, progress)
            }
            val file = workDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                ?.maxByOrNull { it.length() }
                ?: throw IllegalStateException(getString(R.string.download_no_file))
            val saved = saveToLibrary(file, task.choice.audioOnly)
            DownloadEngine.update(task.id) {
                it.copy(state = DownloadTask.State.DONE, progress = 100f, savedUri = saved.toString())
            }
            notifyDone(task, saved)
        } catch (e: YoutubeDL.CanceledException) {
            DownloadEngine.update(task.id) { it.copy(state = DownloadTask.State.CANCELLED) }
        } catch (e: Exception) {
            val current = DownloadEngine.tasks.value.firstOrNull { it.id == task.id }
            if (current?.state != DownloadTask.State.CANCELLED) {
                DownloadEngine.update(task.id) {
                    it.copy(state = DownloadTask.State.FAILED, error = friendlyError(e.message))
                }
                notifyFailed(task)
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- saving

    /** Copies the file into the shared Movies (or Music) folder so every app, and the library, sees it. */
    private fun saveToLibrary(file: File, audio: Boolean): Uri {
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
            val folder = (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/" + FOLDER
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
        val dir = File(base, FOLDER).apply { mkdirs() }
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

    private fun progressNotification(title: String, progress: Int, indeterminate: Boolean) =
        NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(if (indeterminate) getString(R.string.download_preparing) else "$progress%")
            .setProgress(100, progress, indeterminate)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openScreen())
            .build()

    private fun notifyProgress(title: String, progress: Float) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify < 700L) return // the system drops updates that come too fast
        lastNotify = now
        post(NOTIFY_PROGRESS, progressNotification(title, progress.toInt(), progress <= 0f))
    }

    private fun notifyDone(task: DownloadTask, saved: Uri) {
        val play = PendingIntent.getActivity(
            this, task.id.hashCode(),
            Intent(Intent.ACTION_VIEW, saved, this, com.lumo.player.player.PlayerActivity::class.java)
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
        const val FOLDER = "LumoPlayer"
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
