package com.pettagam.player.download

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pettagam.player.R
import com.pettagam.player.util.formatDuration

/**
 * Tapping ⓘ on a multi-part download: a compact popup with what is happening now, a short summary,
 * a map of the file being fetched and a ring for each part. It stays open and keeps updating
 * through joining and saving, and shows when the download is complete.
 */
class PartsDialog(private val context: Context, val taskId: String, onCancel: () -> Unit) {

    // A dialog's content has no parent yet; the dialog gives it its size.
    @android.annotation.SuppressLint("InflateParams")
    private val root: View = LayoutInflater.from(context).inflate(R.layout.dialog_parts, null)
    private val title: TextView = root.findViewById(R.id.partsTitle)
    private val subtitle: TextView = root.findViewById(R.id.partsSubtitle)
    private val status: TextView = root.findViewById(R.id.partsStatus)
    private val statusSpinner: View = root.findViewById(R.id.partsStatusSpinner)
    private val summary: GridLayout = root.findViewById(R.id.partsSummary)
    private val mapSize: TextView = root.findViewById(R.id.partsMapSize)
    private val map: FileMapView = root.findViewById(R.id.partsMap)
    private val grid: GridLayout = root.findViewById(R.id.partsGrid)
    private val note: TextView = root.findViewById(R.id.partsNote)
    private val values = ArrayList<TextView>()
    private val dialog: AlertDialog

    /** Last parts and map seen while downloading, shown complete once the download moves on. */
    private var lastParts: List<PartProgress> = emptyList()
    private var lastPieces: FloatArray? = null

    init {
        val labels = listOf(R.string.parts_downloaded, R.string.parts_speed, R.string.parts_time_left, R.string.parts_total_size)
        for (label in labels) {
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, dp(8), dp(8))
            }
            cell.addView(TextView(context).apply {
                setText(label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(context.getColor(android.R.color.darker_gray))
            })
            val value = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
            }
            values += value
            cell.addView(value)
            summary.addView(cell, cellParams())
        }
        val legend: LinearLayout = root.findViewById(R.id.partsLegend)
        listOf(
            map.doneColor to R.string.parts_legend_done,
            map.partialColor to R.string.parts_legend_receiving,
            map.waitingColor to R.string.parts_legend_waiting,
        ).forEach { (color, label) -> legend.addView(legendItem(color, label)) }

        dialog = MaterialAlertDialogBuilder(context)
            .setView(root)
            .setNegativeButton(R.string.parts_cancel) { _, _ -> onCancel() }
            .setPositiveButton(R.string.close, null)
            .create()
    }

    fun show(task: DownloadTask) {
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(context.getColor(R.color.size_large))
        update(task)
    }

    fun dismiss() = dialog.dismiss()

    fun setOnDismiss(listener: () -> Unit) = dialog.setOnDismissListener { listener() }

    fun update(task: DownloadTask) {
        val size = { bytes: Long -> DownloadText.size(context, bytes) }
        val dash = context.getString(R.string.parts_dash)
        val running = task.state == DownloadTask.State.RUNNING
        val afterDownload = task.stage == DownloadTask.Stage.JOINING || task.stage == DownloadTask.Stage.CONVERTING ||
            task.stage == DownloadTask.Stage.SAVING
        val finished = task.state == DownloadTask.State.DONE || (running && afterDownload)
        if (running && !afterDownload && task.parts.isNotEmpty()) {
            lastParts = task.parts
            lastPieces = task.pieces
        }

        title.text = task.title
        val fileCount = task.plannedFiles.size.coerceAtLeast(if (task.choice.audioOnly) 1 else 2)
        val isAudioFile = task.stage == DownloadTask.Stage.DOWNLOADING_AUDIO && !task.choice.audioOnly
        val fileName = context.getString(if (isAudioFile) R.string.parts_current_file_audio else R.string.parts_current_file_video)
        val fileLabel = if (fileCount > 1) context.getString(R.string.parts_file_of, fileName, task.fileIndex + 1, fileCount) else fileName
        val active = if (running && !afterDownload) task.connections else 0
        subtitle.text = if (active in 1 until lastParts.size) {
            context.getString(R.string.parts_subtitle_active, fileLabel, lastParts.size, active)
        } else {
            context.getString(R.string.parts_subtitle_n, fileLabel, lastParts.size)
        }

        // Status line.
        statusSpinner.visibility = if (running && afterDownload) View.VISIBLE else View.GONE
        status.setTextColor(
            when (task.state) {
                DownloadTask.State.DONE -> context.getColor(R.color.size_small)
                DownloadTask.State.FAILED -> context.getColor(R.color.size_large)
                else -> com.google.android.material.color.MaterialColors.getColor(status, com.google.android.material.R.attr.colorOnSurface)
            }
        )
        status.text = when (task.state) {
            DownloadTask.State.DONE -> context.getString(R.string.parts_status_done, size(task.totalBytes))
            DownloadTask.State.FAILED -> context.getString(R.string.parts_status_failed, task.error.orEmpty())
            DownloadTask.State.CANCELLED -> context.getString(R.string.parts_status_cancelled)
            else -> context.getString(
                when (task.stage) {
                    DownloadTask.Stage.JOINING -> R.string.parts_status_joining
                    DownloadTask.Stage.CONVERTING -> R.string.parts_status_converting
                    DownloadTask.Stage.SAVING -> R.string.parts_status_saving
                    DownloadTask.Stage.DOWNLOADING_AUDIO -> R.string.parts_status_audio
                    else -> R.string.parts_status_video
                }
            )
        }
        // Cancel makes sense only while the download is still going.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.visibility = if (running) View.VISIBLE else View.GONE

        // Summary.
        values[0].text = if (task.totalBytes > 0) "${size(task.downloadedBytes)} (${task.progress.toInt()}%)" else dash
        values[1].text = if (running && !afterDownload && task.speedBytesPerSec > 0) {
            context.getString(R.string.download_speed, size(task.speedBytesPerSec))
        } else {
            dash
        }
        values[2].text = if (running && !afterDownload && task.etaSeconds > 0) formatDuration(task.etaSeconds * 1000L) else dash
        values[3].text = if (task.totalBytes > 0) size(task.totalBytes) else dash

        // File map and rings: the file aria2c is fetching now; all full once it is done.
        val parts = if (finished) lastParts.map { PartProgress(it.total, it.total) } else lastParts
        val fileDone = parts.sumOf { it.done }
        val fileTotal = parts.sumOf { it.total }
        mapSize.text = context.getString(R.string.parts_map_title, fileName, size(fileDone), size(fileTotal))
        val pieces = lastPieces
        if (pieces != null) map.set(if (finished) FloatArray(pieces.size) { 1f } else pieces)

        if (grid.childCount != parts.size) {
            grid.removeAllViews()
            repeat(parts.size) {
                grid.addView(LayoutInflater.from(context).inflate(R.layout.item_part_ring, grid, false), cellParams())
            }
        }
        parts.forEachIndexed { i, part ->
            val cell = grid.getChildAt(i)
            cell.findViewById<PartRing>(R.id.ring).set(part.fraction)
            cell.findViewById<TextView>(R.id.ringLabel).text = context.getString(R.string.parts_label, i + 1)
            cell.findViewById<TextView>(R.id.ringSize).text = ringSize(part.done, part.total)
        }

        // Why the parts add up to less than the total: they split one file; the other comes after.
        // And why there can be more parts than connections: aria2c splits slow ranges in two.
        val planned = task.plannedFiles
        note.visibility = View.GONE
        val notes = ArrayList<String>()
        if (running && !afterDownload && active in 1 until lastParts.size) {
            notes += context.getString(R.string.parts_note_resplit, active)
        }
        if (running && !afterDownload && planned.size == 2) {
            notes += if (task.fileIndex == 0) {
                context.getString(R.string.parts_note_audio_next, size(planned[1]))
            } else {
                context.getString(R.string.parts_note_audio, size(planned[0]))
            }
        }
        if (notes.isNotEmpty()) {
            note.text = notes.joinToString("\n\n")
            note.visibility = View.VISIBLE
        }
    }

    /** "9.0/47 MB": one unit, short enough for four rings per row. */
    private fun ringSize(done: Long, total: Long): String {
        val mb = 1_000_000.0
        return if (total >= 10_000_000L) {
            val d = done / mb
            context.getString(R.string.parts_ring_short, if (d < 10) "%.1f".format(d) else "%.0f".format(d), "%.0f MB".format(total / mb))
        } else {
            context.getString(R.string.parts_ring_short, DownloadText.size(context, done), DownloadText.size(context, total))
        }
    }

    private fun legendItem(color: Int, label: Int): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, dp(14), 0)
        addView(View(context).apply {
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(2).toFloat()
            }
        }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(5) })
        addView(TextView(context).apply {
            setText(label)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(context.getColor(android.R.color.darker_gray))
        })
    }

    private fun cellParams() = GridLayout.LayoutParams(
        GridLayout.spec(GridLayout.UNDEFINED),
        GridLayout.spec(GridLayout.UNDEFINED, 1f),
    ).apply { width = 0 }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
}
