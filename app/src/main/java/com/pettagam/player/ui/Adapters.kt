package com.pettagam.player.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.pettagam.player.R
import com.pettagam.player.data.Entry
import com.pettagam.player.data.Library
import com.pettagam.player.data.Prefs
import com.pettagam.player.data.Video
import com.pettagam.player.data.VideoExtras
import com.pettagam.player.data.ViewSettings
import com.pettagam.player.util.formatDuration
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope

/** The library list: folders / playlists and videos, as a list or a grid. */
class LibraryAdapter(
    private val scope: CoroutineScope,
    private val onGroupClick: (Entry.Group) -> Unit,
    private val onVideoClick: (Video) -> Unit,
    private val onVideoMore: (Video) -> Unit,
    private val onVideoLongClick: (Video) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var entries: List<Entry> = emptyList()
    private lateinit var settings: ViewSettings
    private lateinit var extras: VideoExtras
    private var favourites: Set<String> = emptySet()
    private var selected: Set<String> = emptySet()
    private var look: Look = Look.MATERIAL

    fun setLook(look: Look) {
        this.look = look
    }

    fun submit(
        entries: List<Entry>,
        settings: ViewSettings,
        extras: VideoExtras,
        favourites: Set<String>,
        selected: Set<String>,
    ) {
        this.entries = entries
        this.settings = settings
        this.extras = extras
        this.favourites = favourites
        this.selected = selected
        notifyDataSetChanged()
    }

    /** Redraws only the selection marks, without rebuilding the list. */
    fun updateSelection(selected: Set<String>) {
        this.selected = selected
        notifyItemRangeChanged(0, entries.size, PAYLOAD_SELECTION)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        val entry = entries[position]
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_SELECTION } &&
            holder is VideoHolder && entry is Entry.Item
        ) {
            bindSelection(holder, entry.video)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun getItemCount(): Int = entries.size

    fun entryAt(position: Int): Entry? = entries.getOrNull(position)

    override fun getItemViewType(position: Int): Int {
        val grid = settings.grid
        return when (entries[position]) {
            is Entry.Group -> if (grid) TYPE_GROUP_GRID else TYPE_GROUP_LIST
            is Entry.Item -> if (grid) TYPE_VIDEO_GRID else TYPE_VIDEO_LIST
            is Entry.Recent -> TYPE_RECENT
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_GROUP_LIST -> GroupHolder(inflater.inflate(R.layout.item_folder, parent, false))
            TYPE_GROUP_GRID -> GroupHolder(inflater.inflate(R.layout.item_folder_grid, parent, false))
            TYPE_VIDEO_GRID -> VideoHolder(inflater.inflate(R.layout.item_video_grid, parent, false))
            TYPE_RECENT -> RecentHolder(inflater.inflate(R.layout.item_recent_row, parent, false))
            else -> VideoHolder(inflater.inflate(R.layout.item_video, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = entries[position]) {
            is Entry.Group -> bindGroup(holder as GroupHolder, entry)
            is Entry.Item -> bindVideo(holder as VideoHolder, entry.video)
            is Entry.Recent -> bindRecent(holder as RecentHolder, entry.videos)
        }
    }

    /** Thumbnails with a red line for how far you got, and the time left. */
    private fun bindRecent(holder: RecentHolder, videos: List<Video>) {
        val row = holder.items
        val inflater = LayoutInflater.from(row.context)
        row.removeAllViews()
        for (video in videos) {
            val item = inflater.inflate(R.layout.item_recent, row, false)
            item.findViewById<View>(R.id.recentThumbFrame).clipToOutline = true
            ThumbnailLoader.load(scope, item.findViewById(R.id.recentThumb), video)
            item.findViewById<TextView>(R.id.recentTitle).text = Library.titleWithoutExtension(video)
            val position = extras.positions[extras.key(video)] ?: 0L
            item.findViewById<android.widget.ProgressBar>(R.id.recentProgress).progress =
                if (video.durationMs > 0) (position * 1000L / video.durationMs).toInt().coerceIn(0, 1000) else 0
            item.findViewById<TextView>(R.id.recentLeft).apply {
                val left = video.durationMs - position
                visibility = if (video.durationMs > 0 && left > 0) View.VISIBLE else View.GONE
                text = com.pettagam.player.util.formatDuration(left)
            }
            item.setOnClickListener { onVideoClick(video) }
            item.setOnLongClickListener {
                onVideoMore(video)
                true
            }
            row.addView(item)
        }
    }

    class RecentHolder(view: View) : RecyclerView.ViewHolder(view) {
        val items: LinearLayout = view.findViewById(R.id.recentItems)
    }

    private fun bindGroup(holder: GroupHolder, group: Entry.Group) {
        val context = holder.itemView.context
        holder.name.text = group.name
        val count = group.videos.size
        val countText = context.resources.getQuantityString(R.plurals.video_count, count, count)
        val totalBytes = group.videos.sumOf { it.sizeBytes }
        // Count as a plain grey label, size as a coloured label (green / amber / red by size).
        holder.chips?.removeAllViews()
        // New videos: a round count badge on the folder icon (99+ when there are many).
        val newCount = group.videos.count { extras.isNew(it) }
        holder.newBadge.visibility = if (newCount > 0) View.VISIBLE else View.GONE
        holder.newBadge.text = if (newCount > 99) "99+" else newCount.toString()
        holder.newBadge.contentDescription = context.getString(R.string.new_count, newCount)
        holder.chips?.addView(chip(context, countText))
        holder.chips?.addView(sizeChip(context, totalBytes))
        // Folder card: the count and the size on their own lines, the size in its colour.
        holder.count?.text = countText
        holder.size?.apply {
            text = android.text.format.Formatter.formatShortFileSize(context, totalBytes)
            setTextColor(sizeColor(context, totalBytes))
        }
        // The app the folder belongs to (Instagram, WhatsApp, Camera…), as a small icon on the folder.
        holder.appBadge?.let { badge ->
            val appIcon = if (group.kind == Entry.KIND_FOLDER) AppIcons.forFolder(context, group.name, group.path) else null
            badge.setImageDrawable(appIcon)
            badge.visibility = if (appIcon != null) View.VISIBLE else View.GONE
            badge.clipToOutline = true
        }
        val isFolder = group.kind == Entry.KIND_FOLDER
        holder.icon.setImageResource(
            when (group.kind) {
                Entry.KIND_FAVOURITES -> R.drawable.ic_favorite
                Entry.KIND_PLAYLIST -> R.drawable.ic_playlist
                else -> AppTheme.folderIcon(look)
            }
        )
        // Desktop-style folders have their own colours; Material's is tinted with the accent.
        androidx.core.widget.ImageViewCompat.setImageTintList(
            holder.icon,
            if (isFolder && !AppTheme.tintFolder(look)) null else android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(holder.icon, androidx.appcompat.R.attr.colorPrimary)
            ),
        )
        // The folder's location is shown only when the "Path" field is switched on.
        val showPath = settings.has(Prefs.FIELD_PATH) && !group.path.isNullOrEmpty()
        holder.path?.text = group.path.orEmpty()
        holder.path?.visibility = if (showPath) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener { onGroupClick(group) }
    }

    private fun bindVideo(holder: VideoHolder, video: Video) {
        val context = holder.itemView.context
        val s = settings
        val key = video.uri.toString()

        holder.title.text = Library.titleWithoutExtension(video)

        // Thumbnail, with the length drawn over it when that option is on.
        val showThumb = s.has(Prefs.FIELD_THUMBNAIL)
        holder.thumbFrame.visibility = if (showThumb) View.VISIBLE else View.GONE
        // Without thumbnails, show a desktop-style file icon for the file type instead.
        holder.fileIcon.visibility = if (showThumb) View.GONE else View.VISIBLE
        if (!showThumb) {
            holder.fileIcon.look = look
            holder.fileIcon.extension = Library.extension(video)
        }
        val lengthOnThumb = showThumb && s.has(Prefs.FIELD_LENGTH) && s.lengthOverThumbnail && video.durationMs > 0L
        holder.duration.visibility = if (lengthOnThumb) View.VISIBLE else View.GONE
        holder.duration.text = formatDuration(video.durationMs)
        if (showThumb) ThumbnailLoader.load(scope, holder.thumb, video)

        val watched = extras.positions[key] ?: 0L
        if (showThumb && watched > 0L && video.durationMs > 0L) {
            holder.progress.visibility = View.VISIBLE
            holder.progress.max = 1000
            holder.progress.progress = (watched * 1000L / video.durationMs).toInt().coerceIn(0, 1000)
        } else {
            holder.progress.visibility = View.GONE
        }

        // Info chips, in the order of the Fields section.
        holder.chips.removeAllViews()
        // NEW: a rounded badge on the thumbnail, or a label in the details when thumbnails are off.
        val isNew = extras.isNew(video)
        holder.newBadge.visibility = if (isNew && showThumb) View.VISIBLE else View.GONE
        if (isNew && !showThumb) holder.chips.addView(newChip(context, context.getString(R.string.new_label)))
        if (key in favourites) holder.chips.addView(favouriteMark(context))
        if (s.has(Prefs.FIELD_LENGTH) && !lengthOnThumb && video.durationMs > 0L) {
            holder.chips.addView(chip(context, formatDuration(video.durationMs)))
        }
        if (s.has(Prefs.FIELD_EXTENSION)) {
            Library.extension(video).takeIf { it.isNotEmpty() }?.let {
                holder.chips.addView(typeTag(context, it))
            }
        }
        if (s.has(Prefs.FIELD_PLAYED)) {
            val played = extras.lastPlayed(video)
            if (played > 0L) {
                val ago = DateUtils.getRelativeTimeSpanString(
                    played, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
                )
                holder.chips.addView(chip(context, context.getString(R.string.played_ago, ago)))
            }
        }
        if (s.has(Prefs.FIELD_RESOLUTION) && video.width > 0 && video.height > 0) {
            holder.chips.addView(chip(context, resolutionLabel(video.width, video.height)))
        }
        if (s.has(Prefs.FIELD_FRAME_RATE)) {
            val fps = extras.frameRate(video)
            if (fps > 0f) holder.chips.addView(chip(context, context.getString(R.string.fps_value, fps.roundToInt())))
        }
        if (s.has(Prefs.FIELD_SIZE) && video.sizeBytes > 0L) {
            holder.chips.addView(chip(context, Formatter.formatShortFileSize(context, video.sizeBytes)))
        }
        if (s.has(Prefs.FIELD_DATE) && video.dateModifiedSec > 0L) {
            holder.chips.addView(chip(context, shortDate(context, video.dateModifiedSec * 1000L)))
        }
        holder.chips.visibility = if (holder.chips.childCount > 0) View.VISIBLE else View.GONE

        val showPath = s.has(Prefs.FIELD_PATH) && video.path != null
        holder.path.text = video.path?.substringBeforeLast('/').orEmpty()
        holder.path.visibility = if (showPath) View.VISIBLE else View.GONE

        holder.itemView.setOnClickListener { onVideoClick(video) }
        holder.itemView.setOnLongClickListener {
            onVideoLongClick(video)
            true
        }
        holder.more.setOnClickListener { onVideoMore(video) }
        bindSelection(holder, video)
    }

    private fun bindSelection(holder: VideoHolder, video: Video) {
        val isSelected = video.uri.toString() in selected
        val selecting = selected.isNotEmpty()
        holder.itemView.isActivated = isSelected
        holder.selectedMark.visibility = if (isSelected) View.VISIBLE else View.GONE
        holder.thumbShade.visibility = if (isSelected) View.VISIBLE else View.GONE
        // While selecting, the menu button would only get in the way.
        holder.more.visibility = if (selecting) View.INVISIBLE else View.VISIBLE
    }

    /** The file extension as a small tag, coloured by file type (MP4 blue, MKV purple, ...). */
    private fun typeTag(context: Context, extension: String): TextView {
        val density = context.resources.displayMetrics.density
        return TextView(context).apply {
            text = extension.uppercase(Locale.US)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(FileTypeIcon.colorFor(extension))
                cornerRadius = 4f * density
            }
            val h = (6 * density).toInt()
            val v = (2 * density).toInt()
            setPadding(h, v, h, v)
            maxLines = 1
        }
    }

    /** A bold red "NEW" label. */
    private fun newChip(context: Context, text: String): TextView {
        val density = context.resources.displayMetrics.density
        return TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(android.graphics.Color.WHITE)
            letterSpacing = 0.05f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(context.getColor(R.color.new_label))
                cornerRadius = 100f * density
            }
            val h = (6 * density).toInt()
            val v = (2 * density).toInt()
            setPadding(h, v, h, v)
            maxLines = 1
        }
    }

    private fun chip(context: Context, text: String): TextView {
        val density = context.resources.displayMetrics.density
        return TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setBackgroundResource(R.drawable.bg_chip)
            val h = (7 * density).toInt()
            val v = (2 * density).toInt()
            setPadding(h, v, h, v)
            maxLines = 1
        }
    }

    private fun sizeColor(context: Context, bytes: Long): Int = context.getColor(
        when {
            bytes >= 5L * GB -> R.color.size_large
            bytes >= 1L * GB -> R.color.size_medium
            else -> R.color.size_small
        }
    )

    /** A filled, coloured label for a folder's total size. */
    private fun sizeChip(context: Context, bytes: Long): TextView {
        val density = context.resources.displayMetrics.density
        val color = context.getColor(
            when {
                bytes >= 5L * GB -> R.color.size_large
                bytes >= 1L * GB -> R.color.size_medium
                else -> R.color.size_small
            }
        )
        return TextView(context).apply {
            text = Formatter.formatShortFileSize(context, bytes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = 4f * density
            }
            val h = (7 * density).toInt()
            val v = (2 * density).toInt()
            setPadding(h, v, h, v)
            maxLines = 1
        }
    }

    private fun favouriteMark(context: Context): ImageView {
        val size = (18 * context.resources.displayMetrics.density).toInt()
        return ImageView(context).apply {
            setImageResource(R.drawable.ic_favorite)
            imageTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.favourite))
            layoutParams = ViewGroup.LayoutParams(size, size)
            contentDescription = context.getString(R.string.favourite)
        }
    }

    class GroupHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.folderIcon)
        val name: TextView = view.findViewById(R.id.folderName)
        val chips: FlowLayout? = view.findViewById(R.id.folderChips)
        val path: TextView? = view.findViewById(R.id.folderPath)
        val newBadge: TextView = view.findViewById(R.id.newBadge)
        val count: TextView? = view.findViewById(R.id.folderCount)
        val size: TextView? = view.findViewById(R.id.folderSize)
        val appBadge: ImageView? = view.findViewById(R.id.appBadge)
    }

    class VideoHolder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbFrame: View = view.findViewById(R.id.thumbFrame)
        val thumb: ImageView = view.findViewById(R.id.thumb)
        val duration: TextView = view.findViewById(R.id.duration)
        val progress: ProgressBar = view.findViewById(R.id.watchProgress)
        val title: TextView = view.findViewById(R.id.title)
        val chips: FlowLayout = view.findViewById(R.id.chips)
        val path: TextView = view.findViewById(R.id.path)
        val more: View = view.findViewById(R.id.more)
        val selectedMark: View = view.findViewById(R.id.selectedMark)
        val newBadge: TextView = view.findViewById(R.id.newBadge)
        val fileIcon: FileTypeIcon = view.findViewById(R.id.fileIcon)
        val thumbShade: View = view.findViewById(R.id.thumbShade)

        init {
            // Rounds the thumbnail corners (the frame's background is a rounded rectangle).
            thumbFrame.clipToOutline = true
        }
    }

    companion object {
        private const val TYPE_GROUP_LIST = 0
        private const val TYPE_GROUP_GRID = 1
        private const val TYPE_VIDEO_LIST = 2
        private const val TYPE_VIDEO_GRID = 3
        private const val TYPE_RECENT = 4
        private const val GB = 1_000_000_000L
        private const val PAYLOAD_SELECTION = "selection"

        /** 1920×1080 -> "1080p", 3840×2160 -> "4K". */
        fun resolutionLabel(width: Int, height: Int): String {
            val lines = min(width, height)
            return when {
                lines >= 4320 -> "8K"
                lines >= 2160 -> "4K"
                else -> "${lines}p"
            }
        }

        /** "24 Nov" this year, "24 Nov 2025" otherwise. */
        fun shortDate(context: Context, millis: Long): String {
            val locale = context.resources.configuration.locales[0]
            val then = Calendar.getInstance().apply { timeInMillis = millis }
            val sameYear = then.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR)
            val pattern = DateFormat.getBestDateTimePattern(locale, if (sameYear) "dMMM" else "dMMMyyyy")
            return DateFormat.format(pattern, Date(millis)).toString()
        }
    }
}
