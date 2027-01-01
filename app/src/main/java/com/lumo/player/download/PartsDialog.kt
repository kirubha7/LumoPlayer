package com.lumo.player.download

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
import com.lumo.player.R
import com.lumo.player.util.formatDuration

/**
 * Tapping ⓘ on a multi-part download: a compact popup with a short summary, a map of the whole
 * file (downloaded / receiving / waiting) and a small ring for each part. It updates live.
 */
class PartsDialog(private val context: Context, val taskId: String, onCancel: () -> Unit) {

    // A dialog's content has no parent yet; the dialog gives it its size.
    @android.annotation.SuppressLint("InflateParams")
    private val root: View = LayoutInflater.from(context).inflate(R.layout.dialog_parts, null)
    private val title: TextView = root.findViewById(R.id.partsTitle)
    private val subtitle: TextView = root.findViewById(R.id.partsSubtitle)
    private val summary: GridLayout = root.findViewById(R.id.partsSummary)
    private val mapSize: TextView = root.findViewById(R.id.partsMapSize)
    private val map: FileMapView = root.findViewById(R.id.partsMap)
    private val grid: GridLayout = root.findViewById(R.id.partsGrid)
    private val values = ArrayList<TextView>()
    private val dialog: AlertDialog

    init {
        // Summary: four label/value pairs in two columns.
        val labels = listOf(R.string.parts_downloaded, R.string.parts_speed, R.string.parts_time_left, R.string.parts_file_size)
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
        // Legend under the map.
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
        update(task)
        dialog.show()
        // Cancel reads as a destructive action.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(context.getColor(R.color.size_large))
    }

    fun dismiss() = dialog.dismiss()

    val isShowing: Boolean get() = dialog.isShowing

    fun setOnDismiss(listener: () -> Unit) = dialog.setOnDismissListener { listener() }

    fun update(task: DownloadTask) {
        title.text = task.title
        val file = if (task.stage == DownloadTask.Stage.DOWNLOADING_AUDIO && !task.choice.audioOnly) {
            context.getString(R.string.parts_current_file_audio)
        } else {
            context.getString(R.string.parts_current_file_video)
        }
        subtitle.text = context.getString(R.string.parts_subtitle, file, task.parts.size)

        val size = { bytes: Long -> DownloadText.size(context, bytes) }
        val dash = context.getString(R.string.parts_dash)
        values[0].text = if (task.totalBytes > 0) "${size(task.downloadedBytes)} (${task.progress.toInt()}%)" else dash
        values[1].text = if (task.speedBytesPerSec > 0) context.getString(R.string.download_speed, size(task.speedBytesPerSec)) else dash
        values[2].text = if (task.etaSeconds > 0) formatDuration(task.etaSeconds * 1000L) else dash
        values[3].text = if (task.totalBytes > 0) size(task.totalBytes) else dash

        // The map and the rings describe the file aria2c is fetching now (video, then audio).
        val fileDone = task.parts.sumOf { it.done }
        val fileTotal = task.parts.sumOf { it.total }
        mapSize.text = context.getString(R.string.parts_map_size, size(fileDone), size(fileTotal))
        task.pieces?.let { map.set(it) }

        if (grid.childCount != task.parts.size) {
            grid.removeAllViews()
            repeat(task.parts.size) {
                grid.addView(LayoutInflater.from(context).inflate(R.layout.item_part_ring, grid, false), cellParams())
            }
        }
        task.parts.forEachIndexed { i, part ->
            val cell = grid.getChildAt(i)
            cell.findViewById<PartRing>(R.id.ring).set(part.fraction)
            cell.findViewById<TextView>(R.id.ringLabel).text = context.getString(R.string.parts_label, i + 1)
            cell.findViewById<TextView>(R.id.ringSize).text =
                context.getString(R.string.parts_ring_size, shortSize(part.done), shortSize(part.total))
        }
    }

    /** "31 MB" without decimals keeps four rings per row readable. */
    private fun shortSize(bytes: Long): String =
        if (bytes >= 10_000_000L) "${bytes / 1_000_000L} MB" else DownloadText.size(context, bytes)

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
