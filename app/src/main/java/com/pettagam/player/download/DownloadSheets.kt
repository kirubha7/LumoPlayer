package com.pettagam.player.download

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.radiobutton.MaterialRadioButton
import com.pettagam.player.R
import com.pettagam.player.util.formatDuration
import com.yausername.youtubedl_android.mapper.VideoInfo

/**
 * The previews that open from "Get video": a sheet that slides up over the Downloads screen, so
 * the screen itself stays the link box and the list of downloads. Each has a Download bar that
 * stays put at the bottom while the rest scrolls.
 */
private fun sheet(activity: AppCompatActivity, layout: Int): Pair<BottomSheetDialog, View> {
    val dialog = BottomSheetDialog(activity)
    val view = LayoutInflater.from(activity).inflate(layout, null)
    dialog.setContentView(view)
    dialog.behavior.apply {
        // Always fully open: half-open would push the Download bar off the screen.
        skipCollapsed = true
        state = BottomSheetBehavior.STATE_EXPANDED
        maxHeight = (activity.resources.displayMetrics.heightPixels * 0.9f).toInt()
    }
    view.findViewById<View>(R.id.sheetClose).setOnClickListener { dialog.dismiss() }
    return dialog to view
}

/** "Movies/Pettagam" or "Music/Pettagam", plus the playlist's folder. */
private fun savePath(audio: Boolean, folder: String?): String =
    (if (audio) "Music" else "Movies") + "/" + DownloadService.FOLDER + (folder?.let { "/$it" } ?: "")

/** One video: its qualities with sizes, one of them picked. */
class VideoSheet(
    private val activity: AppCompatActivity,
    video: VideoInfo,
    fallbackTitle: String,
    private val choices: List<QualityChoice>,
    private var selected: Int,
    private val onSelect: (Int) -> Unit,
    onDownload: () -> Unit,
    private val onOpenPlaylist: () -> Unit,
) {
    private val dialog: BottomSheetDialog
    private val view: View
    private val qualities: LinearLayout

    init {
        val made = sheet(activity, R.layout.sheet_download_video)
        dialog = made.first
        view = made.second
        qualities = view.findViewById(R.id.sheetQualities)

        UrlImages.load(activity.lifecycleScope, view.findViewById<ImageView>(R.id.sheetThumb).apply { clipToOutline = true }, video.thumbnail)
        view.findViewById<TextView>(R.id.sheetDuration).apply {
            text = formatDuration(video.duration * 1000L)
            visibility = if (video.duration > 0) View.VISIBLE else View.GONE
        }
        view.findViewById<TextView>(R.id.sheetLabel).text =
            (video.extractorKey ?: video.extractor).orEmpty().ifBlank { activity.getString(R.string.sheet_video_label) }
        view.findViewById<TextView>(R.id.sheetTitle).text = video.title ?: video.fulltitle ?: fallbackTitle
        view.findViewById<TextView>(R.id.sheetMeta).apply {
            text = video.uploader.orEmpty()
            visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        choices.forEachIndexed { index, choice ->
            val row = LayoutInflater.from(activity).inflate(R.layout.item_quality, qualities, false)
            row.findViewById<TextView>(R.id.qualityType).apply {
                text = choice.container
                if (choice.audioOnly) backgroundTintList = ColorStateList.valueOf(activity.getColor(R.color.type_tag_audio))
            }
            row.findViewById<TextView>(R.id.qualityLabel).text = choice.label
            row.findViewById<TextView>(R.id.qualitySize).text = sizeText(choice)
            row.setOnClickListener {
                selected = index
                onSelect(index)
                refresh()
            }
            qualities.addView(row)
        }
        view.findViewById<Button>(R.id.sheetDownload).setOnClickListener { onDownload() }
        refresh()
    }

    private fun sizeText(choice: QualityChoice): String = if (choice.approxBytes > 0) {
        // Exact for most YouTube formats; an estimate from the bitrate otherwise.
        activity.getString(R.string.download_approx_size, DownloadText.size(activity, choice.approxBytes))
    } else {
        activity.getString(R.string.download_size_unknown)
    }

    private fun refresh() {
        for (i in 0 until qualities.childCount) {
            val row = qualities.getChildAt(i)
            row.isActivated = i == selected
            row.findViewById<MaterialRadioButton>(R.id.qualityRadio).isChecked = i == selected
        }
        val choice = choices.getOrNull(selected) ?: return
        view.findViewById<TextView>(R.id.sheetTotal).text = sizeText(choice)
        view.findViewById<TextView>(R.id.sheetWhere).text =
            listOf(choice.label, choice.container, savePath(choice.audioOnly, null)).distinct().joinToString(" • ")
    }

    /** The row for a link that is one video of a playlist: hidden, still being read, or ready to open. */
    fun setPlaylist(loading: Boolean, count: Int) {
        val row = view.findViewById<View>(R.id.sheetPlaylistRow)
        row.visibility = if (loading || count > 0) View.VISIBLE else View.GONE
        view.findViewById<TextView>(R.id.sheetPlaylistText).text = if (loading) {
            activity.getString(R.string.sheet_checking_playlist)
        } else {
            activity.getString(R.string.sheet_part_of_playlist, count)
        }
        view.findViewById<View>(R.id.sheetPlaylistBusy).visibility = if (loading) View.VISIBLE else View.GONE
        view.findViewById<View>(R.id.sheetPlaylistArrow).visibility = if (loading) View.GONE else View.VISIBLE
        row.isEnabled = !loading
        row.setOnClickListener { onOpenPlaylist() }
    }

    fun show() = dialog.show()
    fun dismiss() = dialog.dismiss()
    val isShowing: Boolean get() = dialog.isShowing
}

/** What the playlist sheet shows; kept by the screen so closing and reopening loses nothing. */
class PlaylistState(
    val playlist: DownloadEngine.Playlist,
    val choices: List<QualityChoice>,
    val folder: String,
    var quality: Int,
    /** True for the results of a search by name: nothing ticked to begin with, sizes looked up on ticking. */
    val search: Boolean = false,
) {
    /** Each video's real sizes, filled in as they arrive; null = not known (yet). */
    val precise = arrayOfNulls<List<QualityChoice>>(playlist.entries.size)
    val checked = BooleanArray(playlist.entries.size) { !search }
    var sizesChecked = 0
    /** The videos whose sizes have been asked for. */
    val asked = HashSet<Int>()

    val choice: QualityChoice get() = choices[quality.coerceIn(0, choices.size - 1)]

    /** The size of video [i] at the picked quality; 0 when it isn't known. */
    fun bytes(i: Int): Long {
        val picked = choice
        val seconds = playlist.entries[i].durationSec
        // A converted MP3's size follows from its bitrate and length alone.
        if (picked.kind == QualityChoice.Kind.AUDIO_MP3 && seconds > 0) return picked.mp3Kbps * 125L * seconds
        val known = precise[i]?.getOrNull(quality)?.approxBytes ?: 0L
        if (known > 0L) return known
        // Until the real size arrives: M4A audio is about 128 kbps.
        return if (picked.kind == QualityChoice.Kind.AUDIO_M4A && seconds > 0) 128 * 125L * seconds else 0L
    }
    val picked: List<Int> get() = checked.indices.filter { checked[it] }
}

/** A playlist: one quality for all, the videos to tick, and a running total. */
class PlaylistSheet(
    private val activity: AppCompatActivity,
    private val state: PlaylistState,
    /** Videos that were just ticked, so their sizes can be looked up. */
    private val onTicked: (List<Int>) -> Unit,
    onDownload: () -> Unit,
) {
    private val dialog: BottomSheetDialog
    private val view: View
    private val rows = Rows()
    private val selectAll: CheckBox

    init {
        val made = sheet(activity, R.layout.sheet_download_playlist)
        dialog = made.first
        view = made.second
        selectAll = view.findViewById(R.id.sheetSelectAll)
        val entries = state.playlist.entries

        view.findViewById<TextView>(R.id.sheetLabel).setText(
            if (state.search) R.string.search_results_label else R.string.sheet_playlist_label,
        )
        view.findViewById<TextView>(R.id.sheetTitle).text = state.playlist.title
        val totalSec = entries.sumOf { it.durationSec }
        view.findViewById<TextView>(R.id.sheetMeta).text = if (state.search) {
            activity.getString(R.string.search_results_count, entries.size)
        } else if (totalSec > 0) {
            activity.getString(R.string.playlist_info, entries.size, formatDuration(totalSec * 1000L))
        } else {
            activity.getString(R.string.playlist_info_short, entries.size)
        }

        val chips = view.findViewById<ChipGroup>(R.id.sheetQuality)
        state.choices.forEachIndexed { index, choice ->
            val chip = LayoutInflater.from(activity).inflate(R.layout.chip_quality, chips, false) as Chip
            chip.id = View.generateViewId()
            chip.tag = index
            chip.text = if (choice.audioOnly && !state.search) choice.container else choice.label
            chips.addView(chip)
            if (index == state.quality) chips.check(chip.id)
        }
        chips.setOnCheckedStateChangeListener { group, ids ->
            val index = ids.firstOrNull()?.let { group.findViewById<Chip>(it)?.tag as? Int } ?: return@setOnCheckedStateChangeListener
            state.quality = index
            rows.notifyItemRangeChanged(0, entries.size, CHANGED)
            refresh()
        }

        view.findViewById<View>(R.id.sheetSelectAllRow).setOnClickListener {
            val all = state.checked.all { it }
            state.checked.fill(!all)
            rows.notifyItemRangeChanged(0, entries.size, CHANGED)
            refresh()
            if (!all) onTicked(entries.indices.toList())
        }
        view.findViewById<RecyclerView>(R.id.sheetVideos).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = rows
            itemAnimator = null
        }
        view.findViewById<Button>(R.id.sheetDownload).setOnClickListener { onDownload() }
        refresh()
    }

    /** One more video's sizes are in (or it turned out to have none). */
    fun sizeArrived(index: Int) {
        rows.notifyItemChanged(index, CHANGED)
        refresh()
    }

    private fun refresh() {
        val picked = state.picked
        val count = picked.size
        val sizes = picked.map { state.bytes(it) }
        val known = sizes.count { it > 0L }
        val choice = state.choice
        // Audio found by name is "songs"; everything else is "videos".
        val noun = if (state.search && choice.audioOnly) R.plurals.sheet_songs else R.plurals.sheet_videos
        val videos = activity.resources.getQuantityString(noun, count, count)
        view.findViewById<TextView>(R.id.sheetTotal).text = when {
            count == 0 -> activity.getString(R.string.sheet_nothing_selected)
            known == 0 -> videos
            // Every ticked video's size is known: the exact total. Otherwise what is known so far, with a plus.
            else -> videos + " • " + DownloadText.size(activity, sizes.sum()) + if (known == count) "" else "+"
        }
        view.findViewById<TextView>(R.id.sheetWhere).text =
            (if (choice.audioOnly && !state.search) choice.container else choice.label) + " • " + savePath(choice.audioOnly, state.folder)
        view.findViewById<Button>(R.id.sheetDownload).isEnabled = count > 0
        selectAll.isChecked = count == state.checked.size
        val total = state.playlist.entries.size
        view.findViewById<TextView>(R.id.sheetStatus).text = if (!state.search && state.sizesChecked < total) {
            activity.getString(R.string.playlist_sizes_progress, state.sizesChecked, total)
        } else {
            activity.getString(R.string.sheet_selected, count)
        }
    }

    fun show() = dialog.show()
    fun dismiss() = dialog.dismiss()

    private class Row(view: View) : RecyclerView.ViewHolder(view) {
        val check: CheckBox = view.findViewById(R.id.videoCheck)
        val thumb: ImageView = view.findViewById<ImageView>(R.id.videoThumb).apply { clipToOutline = true }
        val title: TextView = view.findViewById(R.id.videoTitle)
        val meta: TextView = view.findViewById(R.id.videoMeta)
        val size: TextView = view.findViewById(R.id.videoSize)
    }

    private inner class Rows : RecyclerView.Adapter<Row>() {
        override fun getItemCount(): Int = state.playlist.entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val row = Row(LayoutInflater.from(parent.context).inflate(R.layout.item_playlist_video, parent, false))
            row.itemView.setOnClickListener {
                val i = row.bindingAdapterPosition
                if (i == RecyclerView.NO_POSITION) return@setOnClickListener
                state.checked[i] = !state.checked[i]
                notifyItemChanged(i, CHANGED)
                refresh()
                if (state.checked[i]) onTicked(listOf(i))
            }
            return row
        }

        override fun onBindViewHolder(holder: Row, position: Int) {
            val entry = state.playlist.entries[position]
            holder.title.text = activity.getString(R.string.playlist_entry_title, position + 1, entry.title)
            UrlImages.load(activity.lifecycleScope, holder.thumb, entry.thumbnail)
            bindState(holder, position)
        }

        override fun onBindViewHolder(holder: Row, position: Int, payloads: MutableList<Any>) {
            // Only the tick or the size changed: leave the title and thumbnail alone.
            if (payloads.isEmpty()) onBindViewHolder(holder, position) else bindState(holder, position)
        }

        private fun bindState(holder: Row, position: Int) {
            val entry = state.playlist.entries[position]
            holder.check.isChecked = state.checked[position]
            // Search results say whose video it is; a playlist's videos only need their length.
            holder.meta.text = listOfNotNull(
                entry.uploader?.takeIf { state.search },
                if (entry.durationSec > 0) formatDuration(entry.durationSec * 1000L) else null,
            ).joinToString(" • ")
            holder.meta.visibility = if (holder.meta.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            val bytes = state.bytes(position)
            holder.size.text = if (bytes > 0L) DownloadText.size(activity, bytes) else ""
            holder.itemView.alpha = if (state.checked[position]) 1f else 0.55f
        }
    }

    private companion object {
        /** Payload for "tick or size changed". */
        val CHANGED = Any()
    }
}
