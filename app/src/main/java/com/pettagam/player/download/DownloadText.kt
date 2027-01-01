package com.pettagam.player.download

import android.content.Context
import android.text.format.Formatter
import com.pettagam.player.R
import com.pettagam.player.util.formatDuration

/** Wording shared by the download screen and the notification. */
object DownloadText {

    /** "Video • 3.1 MB of 23.9 MB • 1.2 MB/s • 0:16 left", or the current step after downloading. */
    fun progressLine(
        context: Context,
        downloaded: Long,
        total: Long,
        speed: Long,
        etaSeconds: Long,
        stage: DownloadTask.Stage,
        connections: Int = 0,
    ): String {
        when (stage) {
            DownloadTask.Stage.JOINING -> return context.getString(R.string.download_stage_joining)
            DownloadTask.Stage.CONVERTING -> return context.getString(R.string.download_stage_converting)
            DownloadTask.Stage.SAVING -> return context.getString(R.string.download_stage_saving)
            else -> Unit
        }
        val parts = ArrayList<String>()
        when (stage) {
            DownloadTask.Stage.DOWNLOADING_VIDEO -> parts += context.getString(R.string.download_part_video)
            DownloadTask.Stage.DOWNLOADING_AUDIO -> parts += context.getString(R.string.download_part_audio)
            else -> Unit
        }
        if (downloaded > 0L || total > 0L) {
            parts += if (total > 0L) {
                context.getString(R.string.download_bytes_of, size(context, downloaded), size(context, total))
            } else {
                size(context, downloaded)
            }
        } else {
            parts += context.getString(R.string.download_starting)
        }
        if (speed > 0L) parts += context.getString(R.string.download_speed, size(context, speed))
        if (connections > 1) parts += context.getString(R.string.download_parts_label, connections)
        if (etaSeconds > 0L) parts += context.getString(R.string.download_eta, formatDuration(etaSeconds * 1000L))
        return parts.joinToString("  •  ")
    }

    /** The line under "45%  158 MB of 352 MB": "Video • 4.2 MB/s • 0:42 left • 8 parts". */
    fun detailLine(context: Context, speed: Long, etaSeconds: Long, stage: DownloadTask.Stage, parts: Int): String {
        val items = ArrayList<String>()
        when (stage) {
            DownloadTask.Stage.DOWNLOADING_VIDEO -> items += context.getString(R.string.download_part_video)
            DownloadTask.Stage.DOWNLOADING_AUDIO -> items += context.getString(R.string.download_part_audio)
            else -> Unit
        }
        if (speed > 0L) items += context.getString(R.string.download_speed, size(context, speed))
        if (etaSeconds > 0L) items += context.getString(R.string.download_eta, formatDuration(etaSeconds * 1000L))
        if (parts > 1) items += context.getString(R.string.download_parts_label, parts)
        return items.joinToString("  •  ")
    }

    fun size(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)
}
