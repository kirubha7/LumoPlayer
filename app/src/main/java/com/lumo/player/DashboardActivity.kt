package com.lumo.player

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.format.Formatter
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.lumo.player.data.Library
import com.lumo.player.data.LibraryLoader
import com.lumo.player.data.PlayQueue
import com.lumo.player.data.Prefs
import com.lumo.player.data.QueueItem
import com.lumo.player.data.Video
import com.lumo.player.data.VideoExtras
import com.lumo.player.data.VideoRepository
import com.lumo.player.player.PlayerActivity
import com.lumo.player.ui.FileTypeIcon
import com.lumo.player.ui.FlowLayout
import com.lumo.player.ui.ThumbnailLoader
import com.lumo.player.util.formatDuration
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Storage dashboard: how many videos there are and how much space they use,
 * which folders hold the most (by size or by count), file types, and the largest videos.
 * Tapping a folder opens it in the library; tapping a video plays it.
 */
class DashboardActivity : AppCompatActivity() {

    private class FolderStat(
        val bucket: String,
        val name: String,
        val path: String?,
        val count: Int,
        val bytes: Long,
        val newCount: Int,
    )

    private lateinit var content: View
    private lateinit var loading: ProgressBar
    private lateinit var emptyText: TextView

    private var folders: List<FolderStat> = emptyList()
    private var totalBytes = 0L
    private var totalCount = 0
    private var bySize = true

    private val seriesColors by lazy {
        intArrayOf(
            getColor(R.color.series_1), getColor(R.color.series_2), getColor(R.color.series_3),
            getColor(R.color.series_4), getColor(R.color.series_5), getColor(R.color.series_6),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.lumo.player.ui.AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_dashboard)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        content = findViewById(R.id.scroll)
        loading = findViewById(R.id.loading)
        emptyText = findViewById(R.id.emptyText)

        val root: View = findViewById(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, 0)
            content.setPadding(0, 0, 0, bars.bottom)
            insets
        }

        findViewById<MaterialButtonToggleGroup>(R.id.folderMetric).apply {
            check(R.id.metricSize)
            addOnButtonCheckedListener { _, id, checked ->
                if (checked) {
                    bySize = id == R.id.metricSize
                    showFolders(animate = true)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            content.visibility = View.INVISIBLE
            val loaded = withContext(Dispatchers.IO) {
                LibraryLoader.load(applicationContext, Prefs.viewSettings(applicationContext))
            }
            loading.visibility = View.GONE
            val videos = loaded.visible
            if (videos.isEmpty()) {
                emptyText.visibility = View.VISIBLE
                return@launch
            }
            emptyText.visibility = View.GONE
            content.visibility = View.VISIBLE
            show(videos, loaded.extras)
        }
    }

    private fun show(videos: List<Video>, extras: VideoExtras) {
        totalBytes = videos.sumOf { it.sizeBytes }
        totalCount = videos.size
        folders = VideoRepository.groupIntoFolders(videos).map { folder ->
            FolderStat(
                bucket = folder.id,
                name = folder.name,
                path = folder.path,
                count = folder.videos.size,
                bytes = folder.videos.sumOf { it.sizeBytes },
                newCount = folder.videos.count { extras.isNew(it) },
            )
        }
        showStats(videos, extras)
        showFolders(animate = true)
        showTypes(videos)
        showLargest(videos)
    }

    // ---------------------------------------------------------------- summary numbers

    private fun showStats(videos: List<Video>, extras: VideoExtras) {
        val grid = findViewById<GridLayout>(R.id.stats)
        grid.removeAllViews()
        val watched = videos.count { extras.status(it) == 2 }
        val stats = listOf(
            totalCount.toString() to R.string.stat_videos,
            Formatter.formatShortFileSize(this, totalBytes) to R.string.stat_size,
            folders.size.toString() to R.string.stat_folders,
            formatDuration(videos.sumOf { it.durationMs }) to R.string.stat_length,
            videos.count { extras.isNew(it) }.toString() to R.string.stat_new,
            "${if (totalCount > 0) watched * 100 / totalCount else 0}%" to R.string.stat_watched,
        )
        val gap = dp(6)
        stats.forEachIndexed { index, (value, label) ->
            val card = LayoutInflater.from(this).inflate(R.layout.item_stat, grid, false)
            card.findViewById<TextView>(R.id.statValue).text = value
            card.findViewById<TextView>(R.id.statLabel).setText(label)
            val params = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, 1f),
            ).apply {
                width = 0
                setMargins(if (index % 2 == 0) 0 else gap, gap, if (index % 2 == 0) gap else 0, gap)
            }
            grid.addView(card, params)
        }
    }

    // ---------------------------------------------------------------- top folders

    private fun showFolders(animate: Boolean) {
        val ranked = if (bySize) folders.sortedByDescending { it.bytes } else folders.sortedByDescending { it.count }
        val top = ranked.take(TOP_FOLDERS)
        val whole = if (bySize) totalBytes.toDouble() else totalCount.toDouble()
        fun valueOf(f: FolderStat) = if (bySize) f.bytes.toDouble() else f.count.toDouble()

        // Stacked share bar: the top six folders in colour, everything else in grey.
        val shareBar = findViewById<LinearLayout>(R.id.shareBar)
        val legend = findViewById<FlowLayout>(R.id.shareLegend)
        shareBar.removeAllViews()
        legend.removeAllViews()
        shareBar.clipToOutline = true
        val coloured = top.take(seriesColors.size)
        coloured.forEachIndexed { i, f ->
            addSegment(shareBar, (valueOf(f) / whole).toFloat(), seriesColors[i])
            legend.addView(legendItem(f.name, seriesColors[i]))
        }
        val rest = whole - coloured.sumOf { valueOf(it) }
        if (rest > 0.0) {
            addSegment(shareBar, (rest / whole).toFloat(), getColor(R.color.series_others))
            legend.addView(legendItem(getString(R.string.others), getColor(R.color.series_others)))
        }
        if (animate) {
            shareBar.pivotX = 0f
            shareBar.scaleX = 0f
            shareBar.animate().scaleX(1f).setDuration(500L).setInterpolator(DecelerateInterpolator()).start()
        }

        // One row per folder with its own bar, scaled to the biggest folder.
        val rows = findViewById<LinearLayout>(R.id.folderRows)
        rows.removeAllViews()
        val max = top.maxOfOrNull { valueOf(it) } ?: 1.0
        top.forEachIndexed { i, f ->
            val color = if (i < seriesColors.size) seriesColors[i] else getColor(R.color.series_others)
            val value = if (bySize) {
                Formatter.formatShortFileSize(this, f.bytes)
            } else {
                resources.getQuantityString(R.plurals.video_count, f.count, f.count)
            }
            val other = if (bySize) {
                resources.getQuantityString(R.plurals.video_count, f.count, f.count)
            } else {
                Formatter.formatShortFileSize(this, f.bytes)
            }
            val percent = (valueOf(f) * 100.0 / whole).roundToInt()
            val detail = buildString {
                append(other)
                append("  •  ")
                append(getString(R.string.percent_of_total, percent))
                if (f.newCount > 0) {
                    append("  •  ")
                    append(getString(R.string.new_count, f.newCount))
                }
            }
            val row = barRow(rows, f.name, value, detail, (valueOf(f) / max).toFloat(), color, animate, i)
            row.setOnClickListener { openFolder(f) }
            rows.addView(row)
        }
    }

    private fun addSegment(bar: LinearLayout, weight: Float, color: Int) {
        if (weight <= 0f) return
        val segment = View(this)
        segment.setBackgroundColor(color)
        bar.addView(segment, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight))
    }

    private fun legendItem(name: String, color: Int): View {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
        }
        item.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(5) })
        item.addView(TextView(this).apply {
            text = name
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(getColor(android.R.color.darker_gray))
        })
        item.setPadding(0, 0, dp(8), 0)
        return item
    }

    private fun openFolder(f: FolderStat) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_BUCKET, f.bucket)
                .putExtra(MainActivity.EXTRA_OPEN_PATH, f.path)
        )
        finish()
    }

    // ---------------------------------------------------------------- file types

    private fun showTypes(videos: List<Video>) {
        val rows = findViewById<LinearLayout>(R.id.typeRows)
        rows.removeAllViews()
        val byType = videos.groupBy { Library.extension(it).ifEmpty { "?" } }
            .map { (ext, list) -> Triple(ext.uppercase(Locale.US), list.size, list.sumOf { it.sizeBytes }) }
            .sortedByDescending { it.third }
        val max = byType.maxOfOrNull { it.third }?.toFloat()?.coerceAtLeast(1f) ?: 1f
        byType.take(6).forEachIndexed { i, (ext, count, bytes) ->
            val detail = resources.getQuantityString(R.plurals.video_count, count, count) + "  •  " +
                getString(R.string.percent_of_total, (bytes * 100.0 / totalBytes.coerceAtLeast(1L)).roundToInt())
            val row = barRow(rows, ext, Formatter.formatShortFileSize(this, bytes), detail, bytes / max, FileTypeIcon.colorFor(ext), true, i)
            row.findViewById<View>(R.id.barDot).visibility = View.GONE
            row.findViewById<FileTypeIcon>(R.id.barIcon).apply {
                visibility = View.VISIBLE
                look = com.lumo.player.ui.AppTheme.look(this@DashboardActivity)
                extension = ext
            }
            rows.addView(row)
        }
    }

    // ---------------------------------------------------------------- largest videos

    private fun showLargest(videos: List<Video>) {
        val rows = findViewById<LinearLayout>(R.id.largestRows)
        rows.removeAllViews()
        val largest = videos.sortedByDescending { it.sizeBytes }.take(LARGEST)
        for (video in largest) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_largest, rows, false)
            row.findViewById<View>(R.id.thumbFrame).clipToOutline = true
            ThumbnailLoader.load(lifecycleScope, row.findViewById(R.id.thumb), video)
            row.findViewById<TextView>(R.id.largestTitle).text = Library.titleWithoutExtension(video)
            row.findViewById<TextView>(R.id.largestFolder).text = video.folderName
            row.findViewById<TextView>(R.id.largestSize).apply {
                text = Formatter.formatShortFileSize(this@DashboardActivity, video.sizeBytes)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(sizeColor(video.sizeBytes))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(7), dp(2), dp(7), dp(2))
            }
            row.setOnClickListener {
                PlayQueue.items = listOf(QueueItem(video.uri, video.title, video.path))
                PlayQueue.startIndex = 0
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .setData(video.uri)
                        .putExtra(PlayerActivity.EXTRA_FROM_LIBRARY, true)
                )
            }
            rows.addView(row)
        }
    }

    // ---------------------------------------------------------------- helpers

    /** A row with a name, a value, a coloured bar that grows in, and a detail line. */
    private fun barRow(
        parent: ViewGroup,
        name: String,
        value: String,
        detail: String,
        fraction: Float,
        color: Int,
        animate: Boolean,
        index: Int,
    ): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_bar_row, parent, false)
        row.findViewById<TextView>(R.id.barName).text = name
        row.findViewById<TextView>(R.id.barValue).text = value
        row.findViewById<TextView>(R.id.barDetail).text = detail
        row.findViewById<View>(R.id.barDot).backgroundTintList = ColorStateList.valueOf(color)
        val f = fraction.coerceIn(0.02f, 1f)
        val fill = row.findViewById<View>(R.id.barFill)
        fill.backgroundTintList = ColorStateList.valueOf(color)
        fill.layoutParams = (fill.layoutParams as LinearLayout.LayoutParams).apply { weight = f }
        val rest = row.findViewById<View>(R.id.barRest)
        rest.layoutParams = (rest.layoutParams as LinearLayout.LayoutParams).apply { weight = 1f - f }
        if (animate) {
            fill.pivotX = 0f
            fill.scaleX = 0f
            fill.animate().scaleX(1f).setStartDelay(60L * index).setDuration(450L)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        return row
    }

    private fun sizeColor(bytes: Long): Int = getColor(
        when {
            bytes >= 5L * GB -> R.color.size_large
            bytes >= 1L * GB -> R.color.size_medium
            else -> R.color.size_small
        }
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val TOP_FOLDERS = 8
        const val LARGEST = 10
        const val GB = 1_000_000_000L
    }
}
