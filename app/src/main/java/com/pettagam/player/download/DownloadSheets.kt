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
    /** True for the results of a song search: nothing ticked to begin with, sizes looked up on ticking. */
    val search: Boolean = false,
) {
    /** The videos; a search grows with "Load more". */
    val entries = ArrayList(playlist.entries)
    /** Each video's real sizes, filled in as they arrive; null = not known (yet). */
    val precise = ArrayList<List<QualityChoice>?>(List(entries.size) { null })
    val checked = ArrayList<Boolean>(List(entries.size) { !search })
    var sizesChecked = 0
    /** The videos whose sizes have been asked for. */
    val asked = HashSet<Int>()

    /** Search only: keep to verified channels. Off to begin with if there are none to show. */
    var officialOnly = search && entries.any { it.verified }
    /** Search only: how many results have been asked for, a page being fetched, and the end. */
    var fetched = entries.size
    var loadingMore = false
    var noMore = false

    val choice: QualityChoice get() = choices[quality.coerceIn(0, choices.size - 1)]

    /** How many results the official-only switch hides as repeats of a song already listed. */
    var repeatsHidden = 0
        private set

    /**
     * The videos on show, by their place in [entries]. With the switch on, a search keeps to
     * verified channels and shows each song once: the first (best-ranked) copy of it.
     */
    fun visible(): List<Int> {
        repeatsHidden = 0
        if (!officialOnly) return entries.indices.toList()
        val kept = ArrayList<Int>()
        for (i in entries.indices) {
            if (!entries[i].verified) continue
            if (kept.any { SongMatch.same(entries[it], entries[i]) }) repeatsHidden++ else kept += i
        }
        return kept
    }
    val picked: List<Int> get() = checked.indices.filter { checked[it] }

    /** The size of video [i] at the picked quality; 0 when it isn't known. */
    fun bytes(i: Int): Long {
        val picked = choice
        val seconds = entries[i].durationSec
        // A converted MP3's size follows from its bitrate and length alone.
        if (picked.kind == QualityChoice.Kind.AUDIO_MP3 && seconds > 0) return picked.mp3Kbps * 125L * seconds
        val known = precise[i]?.getOrNull(quality)?.approxBytes ?: 0L
        if (known > 0L) return known
        // Until the real size arrives: M4A audio is about 128 kbps.
        return if (picked.kind == QualityChoice.Kind.AUDIO_M4A && seconds > 0) 128 * 125L * seconds else 0L
    }

    /** Adds a page of results, leaving out any that are already listed. Returns how many were new. */
    fun append(more: List<DownloadEngine.PlaylistEntry>): Int {
        val have = entries.mapTo(HashSet()) { it.url }
        val fresh = more.filter { have.add(it.url) }
        entries += fresh
        repeat(fresh.size) {
            precise += null
            checked += false
        }
        return fresh.size
    }
}

/** A playlist, or the songs a search found: one quality for all, the videos to tick, a running total. */
class PlaylistSheet(
    private val activity: AppCompatActivity,
    private val state: PlaylistState,
    /** Videos that were just ticked, so their sizes can be looked up. */
    private val onTicked: (List<Int>) -> Unit,
    /** Search only: fetch the next page; [moreArrived] follows. */
    private val onLoadMore: () -> Unit,
    onDownload: () -> Unit,
) {
    private val dialog: BottomSheetDialog
    private val view: View
    private val rows = Rows()
    private val selectAll: CheckBox
    /** The rows on show, by their place in the state's entries. */
    private var shown: List<Int> = state.visible()

    init {
        val made = sheet(activity, R.layout.sheet_download_playlist)
        dialog = made.first
        view = made.second
        selectAll = view.findViewById(R.id.sheetSelectAll)

        view.findViewById<TextView>(R.id.sheetLabel).setText(
            if (state.search) R.string.search_results_label else R.string.sheet_playlist_label,
        )
        view.findViewById<TextView>(R.id.sheetTitle).text = state.playlist.title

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
            rows.notifyItemRangeChanged(0, shown.size, CHANGED)
            refresh()
        }

        view.findViewById<View>(R.id.sheetOfficialRow).visibility = if (state.search) View.VISIBLE else View.GONE
        view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.sheetOfficialSwitch).apply {
            isChecked = state.officialOnly
            setOnCheckedChangeListener { _, on ->
                state.officialOnly = on
                relist()
            }
        }

        view.findViewById<View>(R.id.sheetSelectAllRow).setOnClickListener {
            val all = shown.isNotEmpty() && shown.all { state.checked[it] }
            shown.forEach { state.checked[it] = !all }
            rows.notifyItemRangeChanged(0, shown.size, CHANGED)
            refresh()
            if (!all) onTicked(shown)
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
        val row = shown.indexOf(index)
        if (row >= 0) rows.notifyItemChanged(row, CHANGED)
        refresh()
    }

    /** "Load more" finished, with new results or without. */
    fun moreArrived() = relist()

    /** The list itself changed: the official-only switch, or another page of results. */
    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun relist() {
        shown = state.visible()
        // What is no longer on show can't stay ticked: it would download unseen.
        val onShow = shown.toHashSet()
        state.checked.indices.forEach { if (it !in onShow) state.checked[it] = false }
        rows.notifyDataSetChanged()
        refresh()
    }

    private fun refresh() {
        val picked = state.picked
        val count = picked.size
        val sizes = picked.map { state.bytes(it) }
        val known = sizes.count { it > 0L }
        val choice = state.choice
        // What a song search finds as audio is "songs"; everything else is "videos".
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
        selectAll.isChecked = shown.isNotEmpty() && shown.all { state.checked[it] }

        val total = state.entries.size
        val totalSec = state.entries.sumOf { it.durationSec }
        view.findViewById<TextView>(R.id.sheetMeta).text = when {
            state.search && state.officialOnly ->
                activity.resources.getQuantityString(R.plurals.search_official_count, shown.size, shown.size)
            state.search -> activity.getString(R.string.search_results_count, total)
            totalSec > 0 -> activity.getString(R.string.playlist_info, total, formatDuration(totalSec * 1000L))
            else -> activity.getString(R.string.playlist_info_short, total)
        }
        val repeats = state.repeatsHidden
        val others = total - shown.size - repeats
        view.findViewById<TextView>(R.id.sheetOfficialHidden).text = when {
            !state.officialOnly -> activity.getString(R.string.official_off)
            others == 0 && repeats == 0 -> activity.getString(R.string.official_nothing_hidden)
            repeats == 0 -> activity.resources.getQuantityString(R.plurals.official_hidden, others, others)
            others == 0 -> activity.resources.getQuantityString(R.plurals.repeats_hidden, repeats, repeats)
            else -> activity.resources.getQuantityString(R.plurals.official_hidden, others, others) + " • " +
                activity.resources.getQuantityString(R.plurals.repeats_hidden, repeats, repeats)
        }
        view.findViewById<TextView>(R.id.sheetStatus).text = if (!state.search && state.sizesChecked < total) {
            activity.getString(R.string.playlist_sizes_progress, state.sizesChecked, total)
        } else {
            activity.getString(R.string.sheet_selected, count)
        }
    }

    fun show() = dialog.show()
    fun dismiss() = dialog.dismiss()

    private class Row(view: View) : RecyclerView.ViewHolder(view) {
        val check: CheckBox? = view.findViewById(R.id.videoCheck)
        val thumb: ImageView? = view.findViewById<ImageView>(R.id.videoThumb)?.apply { clipToOutline = true }
        val title: TextView? = view.findViewById(R.id.videoTitle)
        val meta: TextView? = view.findViewById(R.id.videoMeta)
        val size: TextView? = view.findViewById(R.id.videoSize)
        val more: Button? = view.findViewById(R.id.loadMore)
        val moreBusy: View? = view.findViewById(R.id.loadMoreBusy)
    }

    private inner class Rows : RecyclerView.Adapter<Row>() {
        /** A search ends with a "Load more" row until there is nothing more to load. */
        private val footer: Boolean get() = state.search && !state.noMore

        override fun getItemCount(): Int = shown.size + if (footer) 1 else 0

        override fun getItemViewType(position: Int): Int = if (position < shown.size) VIDEO else MORE

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val inflater = LayoutInflater.from(parent.context)
            if (viewType == MORE) {
                val row = Row(inflater.inflate(R.layout.item_load_more, parent, false))
                row.more?.setOnClickListener { onLoadMore() }
                return row
            }
            val row = Row(inflater.inflate(R.layout.item_playlist_video, parent, false))
            row.itemView.setOnClickListener {
                val at = row.bindingAdapterPosition
                val i = shown.getOrNull(at) ?: return@setOnClickListener
                state.checked[i] = !state.checked[i]
                notifyItemChanged(at, CHANGED)
                refresh()
                if (state.checked[i]) onTicked(listOf(i))
            }
            return row
        }

        override fun onBindViewHolder(holder: Row, position: Int) {
            val i = shown.getOrNull(position)
            if (i == null) {
                holder.more?.visibility = if (state.loadingMore) View.INVISIBLE else View.VISIBLE
                holder.moreBusy?.visibility = if (state.loadingMore) View.VISIBLE else View.GONE
                return
            }
            val entry = state.entries[i]
            holder.title?.text = activity.getString(R.string.playlist_entry_title, position + 1, entry.title)
            holder.thumb?.let { UrlImages.load(activity.lifecycleScope, it, entry.thumbnail) }
            bindState(holder, i)
        }

        override fun onBindViewHolder(holder: Row, position: Int, payloads: MutableList<Any>) {
            val i = shown.getOrNull(position)
            // Only the tick or the size changed: leave the title and thumbnail alone.
            if (payloads.isEmpty() || i == null) onBindViewHolder(holder, position) else bindState(holder, i)
        }

        private fun bindState(holder: Row, i: Int) {
            val entry = state.entries[i]
            holder.check?.isChecked = state.checked[i]
            // Search results say whose video it is, with a tick for verified channels.
            val channel = entry.uploader?.takeIf { state.search }?.let {
                if (entry.verified) activity.getString(R.string.official_tick, it) else it
            }
            val text = listOfNotNull(
                channel,
                if (entry.durationSec > 0) formatDuration(entry.durationSec * 1000L) else null,
            ).joinToString(" • ")
            holder.meta?.text = text
            holder.meta?.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            val bytes = state.bytes(i)
            holder.size?.text = if (bytes > 0L) DownloadText.size(activity, bytes) else ""
            holder.itemView.alpha = if (state.checked[i]) 1f else 0.55f
        }
    }

    private companion object {
        /** Payload for "tick or size changed". */
        val CHANGED = Any()
        const val VIDEO = 0
        const val MORE = 1
    }
}

/**
 * Tells when two search results are the same song from different uploads, such as
 * "Song X Video Song | Movie" and "Song X HD Video Song | Movie" from two label channels.
 */
internal object SongMatch {
    /** Words that say what kind of upload it is, not which song. */
    private val NOISE = setOf(
        "video", "song", "songs", "hd", "4k", "8k", "1080p", "720p", "full", "lyric", "lyrical", "lyrics",
        "official", "audio", "remastered", "digital", "dts", "hit", "hits", "super", "tamil", "movie", "film",
        "with", "from", "the", "of", "in", "ft", "feat", "new", "old", "version", "hq", "5", "1", "k",
    )
    private val SPLIT = Regex("""[^\p{L}\p{N}\p{M}]+""")
    private val FIRST_PART = Regex("""[|\-–(\[]""")

    private fun words(text: String): List<String> =
        text.lowercase().split(SPLIT).filter { it.isNotEmpty() && it !in NOISE }

    /** The song's name: the title up to the first "|", "-" or bracket. */
    private fun name(title: String): List<String> = words(title.split(FIRST_PART, limit = 2)[0])

    fun same(a: DownloadEngine.PlaylistEntry, b: DownloadEngine.PlaylistEntry): Boolean {
        // Different lengths are different songs (or a jukebox against one song).
        if (a.durationSec > 0 && b.durationSec > 0 && kotlin.math.abs(a.durationSec - b.durationSec) > 12) return false
        val nameA = name(a.title)
        if (nameA.size >= 2 && nameA == name(b.title)) return true
        val wa = words(a.title).toSet()
        val wb = words(b.title).toSet()
        if (wa.size < 2 || wb.size < 2) return false
        return (wa intersect wb).size.toDouble() / minOf(wa.size, wb.size) >= 0.75
    }
}
