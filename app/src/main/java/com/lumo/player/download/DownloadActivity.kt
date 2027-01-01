package com.lumo.player.download

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.lumo.player.MainActivity
import com.lumo.player.R
import com.lumo.player.player.PlayerActivity
import com.lumo.player.ui.FlowLayout
import com.lumo.player.util.formatDuration
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * "Download video": paste or share a link from YouTube, Instagram, Facebook, X and other sites,
 * pick a quality, and the video is saved to Movies/Pettagam, where it shows in the library.
 */
class DownloadActivity : AppCompatActivity() {

    private lateinit var urlLayout: TextInputLayout
    private lateinit var urlInput: TextInputEditText
    private lateinit var fetchButton: Button
    private lateinit var fetching: View
    private lateinit var fetchingText: TextView
    private lateinit var fetchError: TextView
    private lateinit var previewCard: MaterialCardView
    private lateinit var qualityList: LinearLayout
    private var selectedChoice = 0
    private var fetchExtraArgs: List<String> = emptyList()
    /** Download rows by task id, updated in place so progress moves smoothly. */
    private val taskRows = LinkedHashMap<String, View>()
    private lateinit var downloadRows: LinearLayout
    private lateinit var downloadsHeader: View

    private var fetchJob: Job? = null
    private var info: VideoInfo? = null
    private var infoUrl: String? = null
    private var choices: List<QualityChoice> = emptyList()
    private var pendingChoice: QualityChoice? = null
    private var pendingPlaylist: List<DownloadTask>? = null

    /** Android 13+: ask once for notifications so progress shows outside the app. */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startPendingDownload() }

    /** Android 8–9: writing into Movies needs the storage permission. */
    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startPendingDownload() else toast(getString(R.string.download_needs_storage))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.lumo.player.ui.AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_download)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        urlLayout = findViewById(R.id.urlLayout)
        urlInput = findViewById(R.id.urlInput)
        fetchButton = findViewById(R.id.fetchButton)
        fetching = findViewById(R.id.fetching)
        fetchingText = findViewById(R.id.fetchingText)
        fetchError = findViewById(R.id.fetchError)
        previewCard = findViewById(R.id.previewCard)
        qualityList = findViewById(R.id.qualityList)
        downloadRows = findViewById(R.id.downloadRows)
        downloadsHeader = findViewById(R.id.downloadsHeader)

        val root: View = findViewById(R.id.root)
        val scroll: View = findViewById(R.id.scroll)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(0, 0, 0, bars.bottom)
            insets
        }

        buildSiteChips()
        urlLayout.setEndIconOnClickListener { pasteFromClipboard() }
        fetchButton.setOnClickListener { fetch() }
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                fetch()
                true
            } else {
                false
            }
        }
        findViewById<Button>(R.id.downloadButton).setOnClickListener { startDownload() }
        findViewById<Button>(R.id.clearButton).setOnClickListener { DownloadEngine.clearFinished() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadEngine.tasks.collect { showTasks(it) }
            }
        }
        // Say what's happening while the engine starts or updates itself.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadEngine.status.collect { status ->
                    fetchingText.setText(
                        when (status) {
                            DownloadEngine.Status.Starting -> R.string.download_engine_starting
                            DownloadEngine.Status.Updating -> R.string.download_engine_updating
                            DownloadEngine.Status.Idle -> R.string.download_fetching
                        }
                    )
                }
            }
        }

        handleSharedLink(intent)
        // Warm up the engine (unpacks yt-dlp the first time) while the user pastes a link.
        lifecycleScope.launch {
            try {
                DownloadEngine.ensureReady(this@DownloadActivity)
            } catch (e: Exception) {
                // Reported when the user tries to fetch.
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSharedLink(intent)
    }

    /** "Share → Pettagam" from Instagram, YouTube etc. sends the link as text. */
    private fun handleSharedLink(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return
        val url = extractUrl(text) ?: return
        urlInput.setText(url)
        fetch()
    }

    private fun extractUrl(text: String): String? =
        URL_PATTERN.find(text)?.value?.trimEnd('.', ',', ')', '!', '?')

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val url = text?.let { extractUrl(it) }
        if (url == null) {
            toast(getString(R.string.download_no_link_in_clipboard))
            return
        }
        urlInput.setText(url)
        fetch()
    }

    private fun buildSiteChips() {
        val sites = findViewById<FlowLayout>(R.id.sites)
        val names = listOf("YouTube", "Instagram", "Facebook", "X (Twitter)", getString(R.string.download_more_sites))
        val density = resources.displayMetrics.density
        for (name in names) {
            sites.addView(TextView(this).apply {
                text = name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setBackgroundResource(R.drawable.bg_chip)
                setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            })
        }
    }

    // ---------------------------------------------------------------- fetching details

    private fun fetch() {
        val url = extractUrl(urlInput.text?.toString().orEmpty())
        if (url == null) {
            urlLayout.error = getString(R.string.download_bad_link)
            return
        }
        urlLayout.error = null
        hideKeyboard()
        fetchJob?.cancel()
        previewCard.visibility = View.GONE
        findViewById<View>(R.id.playlistCard).visibility = View.GONE
        fetchError.visibility = View.GONE
        fetching.visibility = View.VISIBLE
        fetchButton.isEnabled = false
        fetchJob = lifecycleScope.launch {
            var shown = false
            var error: Exception? = null
            val playlist = DownloadEngine.looksLikePlaylist(url)
            // A pure playlist link has no single video to preview.
            val playlistOnly = playlist && !url.contains("v=") && !url.contains("youtu.be/")
            try {
                if (!playlistOnly) {
                    val result = DownloadEngine.fetchInfo(this@DownloadActivity, url)
                    info = result.info
                    infoUrl = url
                    fetchExtraArgs = result.extraArgs
                    showPreview(result.info)
                    shown = true
                }
            } catch (e: Exception) {
                error = e
            }
            if (playlist) {
                try {
                    fetchingText.setText(R.string.playlist_reading)
                    showPlaylist(DownloadEngine.fetchPlaylist(this@DownloadActivity, url, fetchExtraArgs))
                    shown = true
                } catch (e: Exception) {
                    if (error == null) error = e
                }
            }
            try {
                if (!shown && error != null) {
                    fetchError.text = getString(R.string.download_fetch_failed, shortError(error.message))
                    fetchError.visibility = View.VISIBLE
                }
            } finally {
                fetching.visibility = View.GONE
                fetchButton.isEnabled = true
            }
        }
    }

    private fun showPreview(video: VideoInfo) {
        UrlImages.load(lifecycleScope, findViewById(R.id.previewThumb), video.thumbnail)
        findViewById<TextView>(R.id.previewTitle).text = video.title ?: video.fulltitle ?: infoUrl
        findViewById<TextView>(R.id.previewUploader).text = video.uploader.orEmpty()
        findViewById<TextView>(R.id.previewDuration).apply {
            text = formatDuration(video.duration * 1000L)
            visibility = if (video.duration > 0) View.VISIBLE else View.GONE
        }
        findViewById<TextView>(R.id.previewSite).apply {
            text = (video.extractorKey ?: video.extractor).orEmpty()
            visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        choices = DownloadEngine.choicesFor(
            video,
            DownloadEngine.Labels(
                getString(R.string.quality_best),
                getString(R.string.quality_audio_m4a),
                getString(R.string.quality_audio_mp3),
            ),
        )
        // Default: 1080p when offered (a good size/quality balance), otherwise best.
        selectedChoice = choices.indexOfFirst { it.height == 1080 }.takeIf { it >= 0 } ?: 0
        qualityList.removeAllViews()
        choices.forEachIndexed { index, choice ->
            val row = LayoutInflater.from(this).inflate(R.layout.item_quality, qualityList, false)
            row.findViewById<TextView>(R.id.qualityType).apply {
                text = choice.container
                if (choice.audioOnly) backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.type_tag_audio))
            }
            row.findViewById<TextView>(R.id.qualityLabel).text = choice.label
            row.findViewById<TextView>(R.id.qualitySize).text = if (choice.approxBytes > 0) {
                // Exact sizes for most YouTube formats; an estimate from the bitrate otherwise.
                getString(R.string.download_approx_size, DownloadText.size(this, choice.approxBytes))
            } else {
                getString(R.string.download_size_unknown)
            }
            row.setOnClickListener {
                selectedChoice = index
                refreshQualitySelection()
            }
            qualityList.addView(row)
        }
        refreshQualitySelection()
        previewCard.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- playlists

    private fun showPlaylist(playlist: DownloadEngine.Playlist) {
        if (playlist.entries.isEmpty()) return
        val card = findViewById<View>(R.id.playlistCard)
        findViewById<TextView>(R.id.playlistTitle).text = playlist.title
        val totalSec = playlist.entries.sumOf { it.durationSec }
        findViewById<TextView>(R.id.playlistInfo).text = if (totalSec > 0) {
            getString(R.string.playlist_info, playlist.entries.size, formatDuration(totalSec * 1000L))
        } else {
            getString(R.string.playlist_info_short, playlist.entries.size)
        }

        // One quality for every video in the playlist.
        val choices = DownloadEngine.playlistChoices(
            DownloadEngine.Labels(
                getString(R.string.quality_best),
                getString(R.string.quality_audio_m4a),
                getString(R.string.quality_audio_mp3),
            ),
        )
        val chips = findViewById<com.google.android.material.chip.ChipGroup>(R.id.playlistQuality)
        chips.removeAllViews()
        choices.forEachIndexed { index, choice ->
            chips.addView(com.google.android.material.chip.Chip(this).apply {
                id = View.generateViewId()
                tag = index
                text = if (choice.audioOnly) choice.container else choice.label
                isCheckable = true
                isChecked = choice.height == 1080
            })
        }

        // Tick the videos to download (all by default).
        val items = findViewById<LinearLayout>(R.id.playlistItems)
        items.removeAllViews()
        val boxes = ArrayList<android.widget.CheckBox>()
        val button = findViewById<Button>(R.id.playlistDownload)
        fun refreshButton() {
            val count = boxes.count { it.isChecked }
            button.text = getString(R.string.playlist_download, count)
            button.isEnabled = count > 0
        }
        playlist.entries.forEachIndexed { i, entry ->
            val length = if (entry.durationSec > 0) "  (" + formatDuration(entry.durationSec * 1000L) + ")" else ""
            val box = android.widget.CheckBox(this).apply {
                text = "${i + 1}. ${entry.title}$length"
                isChecked = true
                maxLines = 2
                setOnCheckedChangeListener { _, _ -> refreshButton() }
            }
            boxes += box
            items.addView(box)
        }
        val selectAll = findViewById<android.widget.CheckBox>(R.id.playlistSelectAll)
        selectAll.setOnCheckedChangeListener(null)
        selectAll.isChecked = true
        selectAll.setOnCheckedChangeListener { _, checked -> boxes.forEach { it.isChecked = checked } }
        refreshButton()

        button.setOnClickListener {
            val checkedChip = chips.findViewById<com.google.android.material.chip.Chip>(chips.checkedChipId)
            val choice = choices.getOrNull(checkedChip?.tag as? Int ?: 0) ?: choices[0]
            val picked = playlist.entries.filterIndexed { i, _ -> boxes[i].isChecked }
            pendingPlaylist = picked.map {
                DownloadEngine.newTask(it.url, it.title, it.thumbnail, choice, fetchExtraArgs, playlist.title)
            }
            pendingChoice = null
            requestPermissionsThen()
        }
        card.visibility = View.VISIBLE
    }

    private fun refreshQualitySelection() {
        for (i in 0 until qualityList.childCount) {
            val row = qualityList.getChildAt(i)
            val picked = i == selectedChoice
            row.isActivated = picked
            row.findViewById<com.google.android.material.radiobutton.MaterialRadioButton>(R.id.qualityRadio).isChecked = picked
        }
    }

    // ---------------------------------------------------------------- downloading

    private fun startDownload() {
        pendingChoice = choices.getOrNull(selectedChoice) ?: return
        pendingPlaylist = null
        requestPermissionsThen()
    }

    /** Asks for storage (Android 8–9) or notifications (Android 13+) if needed, then starts. */
    private fun requestPermissionsThen() {
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED ->
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED ->
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> startPendingDownload()
        }
    }

    private fun startPendingDownload() {
        pendingPlaylist?.let { tasks ->
            pendingPlaylist = null
            DownloadEngine.enqueueAll(this, tasks)
            toast(getString(R.string.playlist_queued, tasks.size))
            findViewById<View>(R.id.playlistCard).visibility = View.GONE
            previewCard.visibility = View.GONE
            urlInput.setText("")
            return
        }
        val choice = pendingChoice ?: return
        val video = info ?: return
        val url = infoUrl ?: return
        pendingChoice = null
        DownloadEngine.enqueue(this, url, video.title ?: url, video.thumbnail, choice, fetchExtraArgs)
        toast(getString(R.string.download_started))
        previewCard.visibility = View.GONE
        urlInput.setText("")
    }

    private fun showTasks(tasks: List<DownloadTask>) {
        downloadsHeader.visibility = if (tasks.isEmpty()) View.GONE else View.VISIBLE
        val ids = tasks.map { it.id }
        if (ids != taskRows.keys.toList()) {
            // Downloads were added or removed: rebuild the list once.
            downloadRows.removeAllViews()
            taskRows.clear()
            for (task in tasks) {
                val row = LayoutInflater.from(this).inflate(R.layout.item_download, downloadRows, false)
                row.findViewById<View>(R.id.thumbFrame).clipToOutline = true
                UrlImages.load(lifecycleScope, row.findViewById(R.id.thumb), task.thumbnail)
                row.findViewById<TextView>(R.id.dlTitle).text = task.title
                downloadRows.addView(row)
                taskRows[task.id] = row
            }
        }
        // Otherwise just update each row, so the bar and the numbers move smoothly.
        for (task in tasks) taskRows[task.id]?.let { bindTask(it, task) }
    }

    /** Download ids whose parts are collapsed (parts show by default while downloading). */
    private val collapsedParts = HashSet<String>()

    /** IDM-style: a bar of the whole file with each part's start, then each part's size and progress. */
    private fun bindParts(row: View, task: DownloadTask) {
        val toggle = row.findViewById<TextView>(R.id.dlPartsToggle)
        val box = row.findViewById<View>(R.id.dlPartsBox)
        val pieces = task.pieces
        val show = task.state == DownloadTask.State.RUNNING && task.parts.size > 1 && pieces != null
        if (!show) {
            toggle.visibility = View.GONE
            box.visibility = View.GONE
            return
        }
        val open = task.id !in collapsedParts
        toggle.visibility = View.VISIBLE
        toggle.text = if (open) getString(R.string.download_parts_hide) else getString(R.string.download_parts_show, task.parts.size)
        toggle.setOnClickListener {
            if (!collapsedParts.remove(task.id)) collapsedParts += task.id
            bindParts(row, task)
        }
        box.visibility = if (open) View.VISIBLE else View.GONE
        if (!open) return

        row.findViewById<SegmentBar>(R.id.dlSegments).set(pieces!!, task.parts)
        val grid = row.findViewById<android.widget.GridLayout>(R.id.dlPartsGrid)
        if (grid.childCount != task.parts.size) {
            grid.removeAllViews()
            repeat(task.parts.size) {
                grid.addView(
                    TextView(this).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTextColor(getColor(android.R.color.darker_gray))
                        typeface = android.graphics.Typeface.MONOSPACE
                        maxLines = 1
                        setPadding(0, 2, 8, 2)
                    },
                    android.widget.GridLayout.LayoutParams(
                        android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                        android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f),
                    ).apply { width = 0 },
                )
            }
        }
        task.parts.forEachIndexed { i, part ->
            (grid.getChildAt(i) as TextView).text = getString(
                R.string.download_part_row,
                i + 1,
                DownloadText.size(this, part.done),
                DownloadText.size(this, part.total),
                (part.fraction * 100f).toInt(),
            )
        }
    }

    private fun bindTask(row: View, task: DownloadTask) {
        bindParts(row, task)
        val bar = row.findViewById<ProgressBar>(R.id.dlProgress)
        val status = row.findViewById<TextView>(R.id.dlStatus)
        val action = row.findViewById<ImageButton>(R.id.dlAction)
        val active = task.state == DownloadTask.State.QUEUED || task.state == DownloadTask.State.RUNNING

        bar.visibility = if (active) View.VISIBLE else View.GONE
        val waiting = task.state == DownloadTask.State.QUEUED ||
            (task.state == DownloadTask.State.RUNNING && task.totalBytes <= 0L && task.downloadedBytes <= 0L) ||
            task.stage == DownloadTask.Stage.JOINING || task.stage == DownloadTask.Stage.CONVERTING ||
            task.stage == DownloadTask.Stage.SAVING
        if (bar.isIndeterminate != waiting) bar.isIndeterminate = waiting
        if (!waiting) bar.setProgress((task.progress * 10f).toInt(), true)

        val quality = task.choice.label
        status.text = when (task.state) {
            DownloadTask.State.QUEUED -> getString(R.string.download_state_queued, quality)
            DownloadTask.State.RUNNING -> DownloadText.progressLine(
                this, task.downloadedBytes, task.totalBytes, task.speedBytesPerSec, task.etaSeconds, task.stage,
                task.connections,
            )
            DownloadTask.State.DONE -> getString(
                R.string.download_saved_size, quality, DownloadText.size(this, task.totalBytes),
            )
            DownloadTask.State.FAILED -> getString(R.string.download_state_failed, task.error.orEmpty())
            DownloadTask.State.CANCELLED -> getString(R.string.download_state_cancelled)
        }

        row.setOnClickListener(null)
        when (task.state) {
            DownloadTask.State.QUEUED, DownloadTask.State.RUNNING -> {
                action.setImageResource(R.drawable.ic_close)
                action.contentDescription = getString(R.string.cancel_download)
                action.setOnClickListener { DownloadEngine.cancel(task.id) }
            }
            DownloadTask.State.DONE -> {
                action.setImageResource(R.drawable.ic_play_arrow)
                action.contentDescription = getString(R.string.play)
                val open = View.OnClickListener { play(task) }
                action.setOnClickListener(open)
                row.setOnClickListener(open)
            }
            DownloadTask.State.FAILED, DownloadTask.State.CANCELLED -> {
                action.setImageResource(R.drawable.ic_replay)
                action.contentDescription = getString(R.string.retry)
                action.setOnClickListener { DownloadEngine.retry(this, task.id) }
            }
        }
        row.setOnLongClickListener {
            if (!active) DownloadEngine.remove(task.id)
            true
        }
    }

    private fun play(task: DownloadTask) {
        val uri = task.savedUri?.let { Uri.parse(it) } ?: return
        if (task.choice.audioOnly) {
            // Audio opens in the phone's music app.
            try {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: Exception) {
                toast(getString(R.string.download_saved_music))
            }
            return
        }
        startActivity(Intent(Intent.ACTION_VIEW, uri, this, PlayerActivity::class.java))
    }

    // ---------------------------------------------------------------- menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.download, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_update_engine -> updateEngine()
            R.id.action_parts -> showPartsPicker()
            R.id.action_open_folder -> {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showPartsPicker() {
        val choices = DownloadEngine.PART_CHOICES
        val labels = choices.map {
            if (it <= 1) getString(R.string.download_parts_off) else getString(R.string.download_parts_value, it)
        }.toTypedArray()
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.download_parts)
            .setSingleChoiceItems(labels, choices.indexOf(DownloadEngine.parts(this)).coerceAtLeast(0)) { dialog, which ->
                DownloadEngine.setParts(this, choices[which])
                dialog.dismiss()
                toast(getString(R.string.download_parts_note))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateEngine() {
        toast(getString(R.string.download_updating))
        lifecycleScope.launch {
            try {
                val version = DownloadEngine.updateEngine(this@DownloadActivity)
                toast(
                    if (version != null) getString(R.string.download_updated, version)
                    else getString(R.string.download_up_to_date, DownloadEngine.engineVersion(this@DownloadActivity) ?: "")
                )
            } catch (e: Exception) {
                toast(getString(R.string.download_update_failed))
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun shortError(message: String?): String {
        val text = message.orEmpty()
        return when {
            text.contains("login", true) || text.contains("cookies", true) || text.contains("private", true) ->
                getString(R.string.download_error_login)
            text.contains("Unsupported URL", true) -> getString(R.string.download_error_unsupported)
            text.contains("Unable to resolve host", true) -> getString(R.string.download_error_network)
            else -> text.lineSequence().lastOrNull { it.contains("ERROR") }?.substringAfter("ERROR:")?.trim()
                ?: text.take(200).ifBlank { getString(R.string.download_error_generic) }
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(urlInput.windowToken, 0)
        urlInput.clearFocus()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        val URL_PATTERN = Regex("""https?://[^\s"'<>]+""")
    }
}
