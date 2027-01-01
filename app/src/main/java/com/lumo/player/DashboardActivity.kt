package com.lumo.player

import android.app.usage.StorageStatsManager
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.lumo.player.data.Library
import com.lumo.player.data.LibraryLoader
import com.lumo.player.data.PlayQueue
import com.lumo.player.data.Prefs
import com.lumo.player.data.QueueItem
import com.lumo.player.data.Video
import com.lumo.player.data.VideoExtras
import com.lumo.player.data.VideoRepository
import com.lumo.player.player.PlayerActivity
import com.lumo.player.ui.AppChrome
import com.lumo.player.ui.BottomTabs
import com.lumo.player.ui.FileTypeIcon
import com.lumo.player.ui.FlowLayout
import com.lumo.player.ui.ThumbnailLoader
import com.lumo.player.ui.TreemapView
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Storage: how much of the phone videos take, three small numbers, the folders as a treemap
 * sized by space (tap one to open it), file types, and the largest videos (tap one to play it).
 */
class DashboardActivity : AppCompatActivity() {

    private class FolderStat(val bucket: String, val name: String, val path: String?, val count: Int, val bytes: Long)

    /** The phone's storage: its full size, and the space still free. */
    private class PhoneStorage(val total: Long, val free: Long)

    private lateinit var content: View
    private lateinit var loading: ProgressBar
    private lateinit var emptyText: TextView

    private val seriesColors by lazy {
        intArrayOf(
            getColor(R.color.series_1), getColor(R.color.series_2), getColor(R.color.series_3),
            getColor(R.color.series_4), getColor(R.color.series_5), getColor(R.color.series_6),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.lumo.player.ui.AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        AppChrome.edgeToEdge(this)
        setContentView(R.layout.activity_dashboard)
        content = findViewById(R.id.scroll)
        loading = findViewById(R.id.loading)
        emptyText = findViewById(R.id.emptyText)
        AppChrome.attach(this, BottomTabs.Tab.STORAGE, content)
        supportActionBar?.setTitle(R.string.tab_storage)
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            content.visibility = View.INVISIBLE
            val (loaded, phone) = withContext(Dispatchers.IO) {
                LibraryLoader.load(applicationContext, Prefs.viewSettings(applicationContext)) to phoneStorage()
            }
            loading.visibility = View.GONE
            val videos = loaded.visible
            if (videos.isEmpty()) {
                emptyText.visibility = View.VISIBLE
                return@launch
            }
            emptyText.visibility = View.GONE
            content.visibility = View.VISIBLE
            show(videos, loaded.extras, phone)
        }
    }

    private fun show(videos: List<Video>, extras: VideoExtras, phone: PhoneStorage?) {
        val totalBytes = videos.sumOf { it.sizeBytes }
        val folders = VideoRepository.groupIntoFolders(videos).map { f ->
            FolderStat(f.id, f.name, f.path, f.videos.size, f.videos.sumOf { it.sizeBytes })
        }.sortedByDescending { it.bytes }

        supportActionBar?.subtitle = getString(
            R.string.storage_summary,
            resources.getQuantityString(R.plurals.video_count, videos.size, videos.size),
            folders.size,
        )
        showPhone(totalBytes, phone)
        showStats(videos, extras, totalBytes)
        showTreemap(folders)
        showTypes(videos, totalBytes)
        showLargest(videos)
    }

    // ---------------------------------------------------------------- phone storage

    /**
     * The full size Android reports for the phone (for example 128 GB) and the free space.
     * Falls back to the size of the user storage area when the full size is not available.
     */
    private fun phoneStorage(): PhoneStorage? = try {
        val stats = getSystemService(StorageStatsManager::class.java)
        PhoneStorage(stats.getTotalBytes(StorageManager.UUID_DEFAULT), stats.getFreeBytes(StorageManager.UUID_DEFAULT))
    } catch (_: Exception) {
        try {
            val fs = StatFs(Environment.getDataDirectory().path)
            PhoneStorage(fs.totalBytes, fs.availableBytes)
        } catch (_: Exception) {
            null
        }
    }

    private fun showPhone(videoBytes: Long, phone: PhoneStorage?) {
        val card = findViewById<View>(R.id.phoneCard)
        if (phone == null || phone.total <= 0L) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        val videos = videoBytes.coerceAtMost(phone.total)
        val free = phone.free.coerceIn(0L, phone.total - videos)
        val other = (phone.total - free - videos).coerceAtLeast(0L)
        val percent = videos * 100.0 / phone.total
        findViewById<TextView>(R.id.phonePercent).text =
            if (percent in 0.0..0.99 && videos > 0) "<1%" else "${percent.roundToInt()}%"
        findViewById<TextView>(R.id.phoneTotal).text =
            getString(R.string.storage_of_total, size(videos), size(phone.total))

        val videoColor = getColor(R.color.brand)
        val otherColor = getColor(R.color.storage_other)
        val bar = findViewById<LinearLayout>(R.id.phoneBar)
        bar.removeAllViews()
        bar.clipToOutline = true
        addSegment(bar, videos.toFloat(), videoColor)
        addSegment(bar, other.toFloat(), otherColor)
        addSegment(bar, free.toFloat(), Color.TRANSPARENT)
        growIn(bar)

        val legend = findViewById<FlowLayout>(R.id.phoneLegend)
        legend.removeAllViews()
        legend.addView(legendItem(getString(R.string.storage_videos, size(videos)), videoColor))
        legend.addView(legendItem(getString(R.string.storage_other, size(other)), otherColor))
        legend.addView(legendItem(getString(R.string.storage_free, size(free)), getColor(R.color.chip_background), outlined = true))
    }

    // ---------------------------------------------------------------- numbers

    private fun showStats(videos: List<Video>, extras: VideoExtras, totalBytes: Long) {
        val row = findViewById<LinearLayout>(R.id.stats)
        row.removeAllViews()
        val watched = videos.count { extras.status(it) == 2 }
        val stats = listOf(
            size(totalBytes) to resources.getQuantityString(R.plurals.video_count, videos.size, videos.size),
            videos.count { extras.isNew(it) }.toString() to getString(R.string.stat_new_week),
            "${if (videos.isNotEmpty()) watched * 100 / videos.size else 0}%" to getString(R.string.stat_watched).lowercase(),
        )
        stats.forEachIndexed { i, (value, label) ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_stat_chip)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            chip.addView(TextView(this).apply {
                text = value
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
            })
            chip.addView(TextView(this).apply {
                text = label
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(MaterialColors.getColor(this, android.R.attr.textColorSecondary))
            })
            row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(8)
            })
        }
    }

    // ---------------------------------------------------------------- treemap

    private fun showTreemap(folders: List<FolderStat>) {
        val top = folders.filter { it.bytes > 0L }.take(TREEMAP_FOLDERS)
        val rest = folders.filter { it !in top }
        val blocks = top.mapIndexed { i, f ->
            TreemapView.Block(
                f.name,
                "${size(f.bytes)} • ${f.count}",
                f.bytes.toDouble(),
                seriesColors[i % seriesColors.size],
            )
        }.toMutableList()
        if (rest.isNotEmpty()) {
            blocks += TreemapView.Block(
                getString(R.string.others),
                "${size(rest.sumOf { it.bytes })} • ${rest.sumOf { it.count }}",
                rest.sumOf { it.bytes }.toDouble(),
                getColor(R.color.series_others),
            )
        }
        val view = findViewById<TreemapView>(R.id.treemap)
        view.set(blocks)
        // Block i is top[i]; the last block, "Others", is not a folder to open.
        view.onBlockClick = { index -> top.getOrNull(index)?.let(::openFolder) }
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(300L).start()
    }

    private fun openFolder(f: FolderStat) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(MainActivity.EXTRA_OPEN_BUCKET, f.bucket)
                .putExtra(MainActivity.EXTRA_OPEN_PATH, f.path),
            android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle(),
        )
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    // ---------------------------------------------------------------- file types

    private fun showTypes(videos: List<Video>, totalBytes: Long) {
        val byType = videos.groupBy { Library.extension(it).ifEmpty { "?" }.uppercase(Locale.US) }
            .map { (ext, list) -> ext to list.sumOf { it.sizeBytes } }
            .sortedByDescending { it.second }
        val bar = findViewById<LinearLayout>(R.id.typeBar)
        val legend = findViewById<FlowLayout>(R.id.typeLegend)
        bar.removeAllViews()
        legend.removeAllViews()
        bar.clipToOutline = true
        val shown = byType.take(5)
        for ((ext, bytes) in shown) {
            val color = FileTypeIcon.colorFor(ext)
            addSegment(bar, bytes.toFloat(), color)
            legend.addView(legendItem(getString(R.string.storage_type_item, ext, size(bytes)), color))
        }
        val rest = totalBytes - shown.sumOf { it.second }
        if (rest > 0L) {
            addSegment(bar, rest.toFloat(), getColor(R.color.series_others))
            legend.addView(legendItem(getString(R.string.storage_type_item, getString(R.string.others), size(rest)), getColor(R.color.series_others)))
        }
        growIn(bar)
    }

    // ---------------------------------------------------------------- largest videos

    private fun showLargest(videos: List<Video>) {
        val rows = findViewById<LinearLayout>(R.id.largestRows)
        rows.removeAllViews()
        for (video in videos.sortedByDescending { it.sizeBytes }.take(LARGEST)) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_largest, rows, false)
            row.findViewById<View>(R.id.thumbFrame).clipToOutline = true
            ThumbnailLoader.load(lifecycleScope, row.findViewById(R.id.thumb), video)
            row.findViewById<TextView>(R.id.largestTitle).text = Library.titleWithoutExtension(video)
            row.findViewById<TextView>(R.id.largestFolder).text = video.folderName
            row.findViewById<TextView>(R.id.largestSize).apply {
                text = size(video.sizeBytes)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(sizeColor(video.sizeBytes))
                    cornerRadius = dp(6).toFloat()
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

    private fun addSegment(bar: LinearLayout, weight: Float, color: Int) {
        if (weight <= 0f) return
        val gap = if (bar.childCount > 0) dp(2) else 0
        bar.addView(View(this).apply { setBackgroundColor(color) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { marginStart = gap })
    }

    private fun growIn(bar: View) {
        bar.pivotX = 0f
        bar.scaleX = 0f
        bar.animate().scaleX(1f).setDuration(500L).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun legendItem(text: String, color: Int, outlined: Boolean = false): View {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), dp(12), dp(2))
        }
        item.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                if (outlined) setStroke(dp(1), getColor(R.color.storage_other))
            }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(5) })
        item.addView(TextView(this).apply {
            this.text = text
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(MaterialColors.getColor(this, android.R.attr.textColorSecondary))
        })
        return item
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    private fun sizeColor(bytes: Long): Int = getColor(
        when {
            bytes >= 5L * GB -> R.color.size_large
            bytes >= 1L * GB -> R.color.size_medium
            else -> R.color.size_small
        }
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val TREEMAP_FOLDERS = 7
        const val LARGEST = 5
        const val GB = 1_000_000_000L
    }
}
