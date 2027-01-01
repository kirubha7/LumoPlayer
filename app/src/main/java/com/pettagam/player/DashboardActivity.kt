package com.pettagam.player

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
import com.pettagam.player.data.Library
import com.pettagam.player.data.LibraryLoader
import com.pettagam.player.data.PlayQueue
import com.pettagam.player.data.Prefs
import com.pettagam.player.data.QueueItem
import com.pettagam.player.data.Video
import com.pettagam.player.data.VideoExtras
import com.pettagam.player.data.VideoRepository
import com.pettagam.player.player.PlayerActivity
import com.pettagam.player.ui.AppChrome
import com.pettagam.player.ui.BottomTabs
import com.pettagam.player.ui.FlowLayout
import com.pettagam.player.ui.ThumbnailLoader
import com.pettagam.player.ui.DonutView
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Storage: how much of the phone videos take, a strip of four numbers, a donut of space per
 * folder, the top folders by size or count (tap one to open it), and the largest videos.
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
        com.pettagam.player.ui.AppTheme.apply(this)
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
        folderStats = folders
        showPhone(totalBytes, phone)
        showStats(videos, extras, totalBytes, folders.size)
        showDonut(folders, totalBytes)
        showFolders()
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

    // ---------------------------------------------------------------- stat strip

    private fun showStats(videos: List<Video>, extras: VideoExtras, totalBytes: Long, folderCount: Int) {
        val row = findViewById<LinearLayout>(R.id.stats)
        row.removeAllViews()
        val stats = listOf(
            videos.size.toString() to getString(R.string.stat_videos),
            size(totalBytes) to getString(R.string.stat_size),
            folderCount.toString() to getString(R.string.stat_folders),
            videos.count { extras.isNew(it) }.toString() to getString(R.string.stat_new_week),
        )
        stats.forEachIndexed { i, (value, label) ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_stat_chip)
                setPadding(dp(10), dp(8), dp(8), dp(8))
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
                maxLines = 2
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(MaterialColors.getColor(this, android.R.attr.textColorSecondary))
            })
            row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(8)
            })
        }
    }

    // ---------------------------------------------------------------- donut

    /** Space per folder: the top five in colour, the rest as "Others". */
    private fun showDonut(folders: List<FolderStat>, totalBytes: Long) {
        val whole = totalBytes.coerceAtLeast(1L).toDouble()
        val top = folders.take(DONUT_FOLDERS)
        val rest = totalBytes - top.sumOf { it.bytes }
        val parts = top.map { it.name to it.bytes }.toMutableList()
        if (rest > 0L) parts += getString(R.string.others) to rest
        val colors = IntArray(parts.size) { i -> if (i < top.size) seriesColors[i] else getColor(R.color.series_others) }
        findViewById<DonutView>(R.id.donut).set(
            FloatArray(parts.size) { (parts[it].second / whole).toFloat() },
            colors,
            size(totalBytes),
            getString(R.string.stat_videos).lowercase(),
        )
        val legend = findViewById<LinearLayout>(R.id.donutLegend)
        legend.removeAllViews()
        parts.forEachIndexed { i, (name, bytes) ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
            item.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(colors[i])
                }
            }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
            item.addView(TextView(this).apply {
                text = name
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            item.addView(TextView(this).apply {
                // Just the share ("33%"): the card already says it is space used by videos.
                text = getString(R.string.download_percent, (bytes * 100.0 / whole).roundToInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(MaterialColors.getColor(this, android.R.attr.textColorSecondary))
            })
            legend.addView(item)
        }
    }

    // ---------------------------------------------------------------- top folders

    private var folderStats: List<FolderStat> = emptyList()
    private var bySize = true

    private fun showFolders() {
        val sizeTab = findViewById<TextView>(R.id.metricSize)
        val countTab = findViewById<TextView>(R.id.metricCount)
        fun style(tab: TextView, on: Boolean) {
            tab.setBackgroundResource(if (on) R.drawable.bg_card_soft else 0)
            tab.setTextColor(if (on) getColor(R.color.brand) else MaterialColors.getColor(tab, android.R.attr.textColorSecondary))
        }
        style(sizeTab, bySize)
        style(countTab, !bySize)
        sizeTab.setOnClickListener { if (!bySize) { bySize = true; showFolders() } }
        countTab.setOnClickListener { if (bySize) { bySize = false; showFolders() } }

        val ranked = if (bySize) folderStats.sortedByDescending { it.bytes } else folderStats.sortedByDescending { it.count }
        val top = ranked.take(TOP_FOLDERS)
        fun valueOf(f: FolderStat) = if (bySize) f.bytes.toDouble() else f.count.toDouble()
        val max = top.maxOfOrNull { valueOf(it) }?.coerceAtLeast(1.0) ?: 1.0
        val colorFor = folderStats.sortedByDescending { it.bytes }.take(DONUT_FOLDERS)
            .mapIndexed { i, f -> f.bucket to seriesColors[i] }.toMap()
        val rows = findViewById<LinearLayout>(R.id.folderRows)
        rows.removeAllViews()
        top.forEachIndexed { i, f ->
            val row = LayoutInflater.from(this).inflate(R.layout.item_folder_bar, rows, false)
            val countText = resources.getQuantityString(R.plurals.video_count, f.count, f.count)
            row.findViewById<TextView>(R.id.fbName).text = f.name
            row.findViewById<TextView>(R.id.fbOther).text = if (bySize) countText else size(f.bytes)
            row.findViewById<TextView>(R.id.fbValue).text = if (bySize) size(f.bytes) else countText
            row.findViewById<View>(R.id.fbBar).clipToOutline = true
            val fraction = (valueOf(f) / max).toFloat().coerceIn(0.02f, 1f)
            val fill = row.findViewById<View>(R.id.fbFill)
            fill.setBackgroundColor(colorFor[f.bucket] ?: getColor(R.color.series_others))
            fill.layoutParams = (fill.layoutParams as LinearLayout.LayoutParams).apply { weight = fraction }
            val rest = row.findViewById<View>(R.id.fbRest)
            rest.layoutParams = (rest.layoutParams as LinearLayout.LayoutParams).apply { weight = 1f - fraction }
            fill.pivotX = 0f
            fill.scaleX = 0f
            fill.animate().scaleX(1f).setStartDelay(50L * i).setDuration(400L).setInterpolator(DecelerateInterpolator()).start()
            row.setOnClickListener { openFolder(f) }
            rows.addView(row)
        }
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

    // ---------------------------------------------------------------- largest videos

    private fun showLargest(videos: List<Video>) {
        val row = findViewById<LinearLayout>(R.id.largestRows)
        row.removeAllViews()
        for (video in videos.sortedByDescending { it.sizeBytes }.take(LARGEST)) {
            val tile = LayoutInflater.from(this).inflate(R.layout.item_largest_tile, row, false)
            tile.findViewById<View>(R.id.tileThumbFrame).clipToOutline = true
            ThumbnailLoader.load(lifecycleScope, tile.findViewById(R.id.tileThumb), video)
            tile.findViewById<TextView>(R.id.tileTitle).text = Library.titleWithoutExtension(video)
            tile.findViewById<TextView>(R.id.tileSize).apply {
                text = size(video.sizeBytes)
                background = GradientDrawable().apply {
                    setColor(sizeColor(video.sizeBytes))
                    cornerRadius = dp(6).toFloat()
                }
            }
            tile.setOnClickListener {
                PlayQueue.items = listOf(QueueItem(video.uri, video.title, video.path))
                PlayQueue.startIndex = 0
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .setData(video.uri)
                        .putExtra(PlayerActivity.EXTRA_FROM_LIBRARY, true)
                )
            }
            row.addView(tile)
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
        const val DONUT_FOLDERS = 5
        const val TOP_FOLDERS = 6
        const val LARGEST = 10
        const val GB = 1_000_000_000L
    }
}
