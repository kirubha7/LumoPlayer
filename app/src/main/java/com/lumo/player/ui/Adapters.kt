package com.lumo.player.ui

import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.lumo.player.R
import com.lumo.player.data.Folder
import com.lumo.player.data.Video
import com.lumo.player.util.formatDuration
import kotlinx.coroutines.CoroutineScope

class FolderAdapter(
    private val onClick: (Folder) -> Unit,
) : RecyclerView.Adapter<FolderAdapter.Holder>() {

    private var items: List<Folder> = emptyList()

    fun submit(list: List<Folder>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_folder, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val folder = items[position]
        val context = holder.itemView.context
        holder.name.text = folder.name
        val count = folder.videos.size
        holder.count.text = context.resources.getQuantityString(R.plurals.video_count, count, count)
        holder.path.text = folder.path.orEmpty()
        holder.path.visibility = if (folder.path.isNullOrEmpty()) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener { onClick(folder) }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.folderName)
        val count: TextView = view.findViewById(R.id.folderCount)
        val path: TextView = view.findViewById(R.id.folderPath)
    }
}

class VideoAdapter(
    private val scope: CoroutineScope,
    private val onClick: (List<Video>, Int) -> Unit,
    private val onMore: (View, Video) -> Unit,
) : RecyclerView.Adapter<VideoAdapter.Holder>() {

    private var items: List<Video> = emptyList()
    private var grid: Boolean = false
    private var positions: Map<String, Long> = emptyMap()

    fun submit(list: List<Video>, grid: Boolean, positions: Map<String, Long>) {
        this.items = list
        this.grid = grid
        this.positions = positions
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = if (grid) TYPE_GRID else TYPE_LIST

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val layout = if (viewType == TYPE_GRID) R.layout.item_video_grid else R.layout.item_video
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val video = items[position]
        val context = holder.itemView.context

        holder.title.text = video.title
        holder.duration.text = formatDuration(video.durationMs)
        holder.duration.visibility = if (video.durationMs > 0L) View.VISIBLE else View.GONE

        val size = Formatter.formatShortFileSize(context, video.sizeBytes)
        holder.info.text = if (video.width > 0 && video.height > 0) {
            "$size  •  ${video.width}×${video.height}"
        } else {
            size
        }

        // Thin bar under the thumbnail showing how far this video was watched.
        val watched = positions[video.uri.toString()] ?: 0L
        if (watched > 0L && video.durationMs > 0L) {
            holder.progress.visibility = View.VISIBLE
            holder.progress.max = 1000
            holder.progress.progress = (watched * 1000L / video.durationMs).toInt().coerceIn(0, 1000)
        } else {
            holder.progress.visibility = View.GONE
        }

        ThumbnailLoader.load(scope, holder.thumb, video)

        holder.itemView.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index != RecyclerView.NO_POSITION) onClick(items, index)
        }
        holder.itemView.setOnLongClickListener {
            onMore(holder.more, video)
            true
        }
        holder.more.setOnClickListener { onMore(holder.more, video) }
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbFrame: View = view.findViewById(R.id.thumbFrame)
        val thumb: ImageView = view.findViewById(R.id.thumb)
        val duration: TextView = view.findViewById(R.id.duration)
        val progress: ProgressBar = view.findViewById(R.id.watchProgress)
        val title: TextView = view.findViewById(R.id.title)
        val info: TextView = view.findViewById(R.id.info)
        val more: View = view.findViewById(R.id.more)

        init {
            // Rounds the thumbnail corners (the frame's background is a rounded rectangle).
            thumbFrame.clipToOutline = true
        }
    }

    private companion object {
        const val TYPE_LIST = 0
        const val TYPE_GRID = 1
    }
}
