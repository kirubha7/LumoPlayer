package com.pettagam.player.download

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
import com.pettagam.player.MainActivity
import com.pettagam.player.R
import com.pettagam.player.player.PlayerActivity
import com.pettagam.player.ui.FlowLayout
import com.pettagam.player.util.formatDuration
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
    /** Looks up each playlist video's size in the background. */
    private var playlistSizeJob: Job? = null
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
        com.pettagam.player.ui.AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        com.pettagam.player.ui.AppChrome.edgeToEdge(this)
        setContentView(R.layout.activity_download)
        com.pettagam.player.ui.AppChrome.attach(this, com.pettagam.player.ui.BottomTabs.Tab.DOWNLOADS, findViewById(R.id.scroll))
        supportActionBar?.setTitle(R.string.tab_downloads)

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


        buildSiteChips()
        // The box's end button: Paste while it is empty, Clear once it has a link.
        updateUrlEndIcon()
        urlInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = updateUrlEndIcon()
        })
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
        findViewById<Button>(R.id.pauseAllButton).setOnClickListener {
            val tasks = DownloadEngine.tasks.value
            val anyGoing = tasks.any { it.state == DownloadTask.State.RUNNING || it.state == DownloadTask.State.QUEUED }
            if (anyGoing) DownloadEngine.pauseAll() else DownloadEngine.resumeAll(this)
        }
        findViewById<View>(R.id.clipUse).setOnClickListener {
            val link = shownClip ?: return@setOnClickListener
            rememberClip(link)
            findViewById<View>(R.id.clipBanner).visibility = View.GONE
            urlInput.setText(link)
            fetch()
        }
        findViewById<View>(R.id.clipDismiss).setOnClickListener {
            shownClip?.let(::rememberClip)
            findViewById<View>(R.id.clipBanner).visibility = View.GONE
        }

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

    // ---------------------------------------------------------------- copied link

    /** The link shown in the banner, if any. */
    private var shownClip: String? = null

    /** Android only lets an app read the clipboard while its window has focus. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) offerCopiedLink()
    }

    /** Offers a link waiting on the clipboard, once per link, unless it's already in the box. */
    private fun offerCopiedLink() {
        val banner = findViewById<View>(R.id.clipBanner)
        if (!com.pettagam.player.data.Prefs.offerCopiedLinks(this)) {
            banner.visibility = View.GONE
            return
        }
        val link = try {
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            text?.let(::extractUrl)
        } catch (_: Exception) {
            null
        }
        val prefs = getSharedPreferences("downloader", MODE_PRIVATE)
        val show = link != null && link != prefs.getString(KEY_LAST_CLIP, null) &&
            link != urlInput.text?.toString()?.trim()
        if (show) {
            shownClip = link
            findViewById<TextView>(R.id.clipLink).text = link!!.removePrefix("https://").removePrefix("http://")
            banner.visibility = View.VISIBLE
        } else if (shownClip != link) {
            banner.visibility = View.GONE
        }
    }

    private fun rememberClip(link: String) {
        getSharedPreferences("downloader", MODE_PRIVATE).edit().putString(KEY_LAST_CLIP, link).apply()
        shownClip = null
    }

    private fun updateUrlEndIcon() {
        val empty = urlInput.text.isNullOrEmpty()
        val wasEmpty = urlLayout.tag as? Boolean
        if (wasEmpty == empty) return
        urlLayout.tag = empty
        if (empty) {
            urlLayout.setEndIconDrawable(R.drawable.ic_paste)
            urlLayout.endIconContentDescription = getString(R.string.paste)
            urlLayout.setEndIconOnClickListener { pasteFromClipboard() }
        } else {
            urlLayout.setEndIconDrawable(R.drawable.ic_close)
            urlLayout.endIconContentDescription = getString(R.string.clear_link)
            urlLayout.setEndIconOnClickListener {
                urlInput.setText("")
                urlLayout.error = null
                fetchError.visibility = View.GONE
                urlInput.requestFocus()
            }
        }
    }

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
        val sites = findViewById<LinearLayout>(R.id.sites)
        val names = listOf("YouTube", "Instagram", "Facebook", "X", "Vimeo", "Reddit", getString(R.string.download_more_sites))
        val density = resources.displayMetrics.density
        for (name in names) {
            sites.addView(TextView(this).apply {
                text = name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setBackgroundResource(R.drawable.bg_chip)
                setPadding((11 * density).toInt(), (5 * density).toInt(), (11 * density).toInt(), (5 * density).toInt())
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6 * density).toInt()
            })
        }
        findViewById<View>(R.id.downloadInfo).setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.download_note_title)
                .setMessage(R.string.download_note)
                .setPositiveButton(android.R.string.ok, null)
                .show()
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
        playlistSizeJob?.cancel()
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
                    showPreview(result.info, result.picks)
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

    private fun showPreview(video: VideoInfo, picks: Map<String, String> = emptyMap()) {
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
            picks,
        )
        // Default: 1080p when offered (a good size/quality balance), otherwise best.
        // Settings → Downloads → Default quality; the closest one on offer that isn't higher.
        val wanted = com.pettagam.player.data.Prefs.defaultQuality(this)
        selectedChoice = if (wanted <= 0) 0 else {
            choices.indexOfFirst { it.kind == QualityChoice.Kind.VIDEO && it.height in 1..wanted }.takeIf { it >= 0 } ?: 0
        }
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
        val playlistFolder = DownloadEngine.folderName(playlist.title) ?: getString(R.string.playlist_folder_default)
        val totalSec = playlist.entries.sumOf { it.durationSec }
        val summary = if (totalSec > 0) {
            getString(R.string.playlist_info, playlist.entries.size, formatDuration(totalSec * 1000L))
        } else {
            getString(R.string.playlist_info_short, playlist.entries.size)
        }
        findViewById<TextView>(R.id.playlistInfo).text = summary + "\n" + getString(R.string.playlist_saves_to, playlistFolder)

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
        // Sizes arrive one video at a time; null = not known yet (or the video couldn't be read).
        val precise = arrayOfNulls<List<QualityChoice>>(playlist.entries.size)
        var checkedSizes = 0
        fun selectedIndex(): Int {
            val chip = chips.findViewById<com.google.android.material.chip.Chip>(chips.checkedChipId)
            return (chip?.tag as? Int ?: 0).coerceIn(0, choices.size - 1)
        }
        fun entryLabel(i: Int): String {
            val entry = playlist.entries[i]
            val length = if (entry.durationSec > 0) "  (" + formatDuration(entry.durationSec * 1000L) + ")" else ""
            val bytes = precise[i]?.getOrNull(selectedIndex())?.approxBytes ?: 0L
            val size = if (bytes > 0L) "  •  " + DownloadText.size(this, bytes) else ""
            return "${i + 1}. ${entry.title}$length$size"
        }
        fun refreshButton() {
            val picked = boxes.indices.filter { boxes[it].isChecked }
            val count = picked.size
            val sizes = picked.map { precise[it]?.getOrNull(selectedIndex())?.approxBytes ?: 0L }
            val known = sizes.count { it > 0L }
            button.text = when {
                count == 0 || known == 0 -> getString(R.string.playlist_download, count)
                // Every ticked video's size is known: the exact total. Otherwise: what is known so far.
                known == count -> getString(R.string.playlist_download_size, count, DownloadText.size(this, sizes.sum()))
                else -> getString(R.string.playlist_download_partial, count, DownloadText.size(this, sizes.sum()))
            }
            button.isEnabled = count > 0
            val done = checkedSizes >= playlist.entries.size
            findViewById<TextView>(R.id.playlistInfo).text = summary + "\n" +
                getString(R.string.playlist_saves_to, playlistFolder) +
                if (done) "" else "\n" + getString(R.string.playlist_sizes_progress, checkedSizes, playlist.entries.size)
        }
        fun refreshLabels() {
            boxes.forEachIndexed { i, box -> box.text = entryLabel(i) }
            refreshButton()
        }
        chips.setOnCheckedStateChangeListener { _, _ -> refreshLabels() }
        playlist.entries.forEachIndexed { i, _ ->
            val box = android.widget.CheckBox(this).apply {
                text = entryLabel(i)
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
            val index = selectedIndex()
            pendingPlaylist = playlist.entries.indices.filter { boxes[it].isChecked }.map { i ->
                val entry = playlist.entries[i]
                // With the video's real sizes when they are known, so totals and splitting are exact.
                val choice = precise[i]?.getOrNull(index) ?: choices[index]
                // Every video of the playlist goes into one folder named after it.
                DownloadEngine.newTask(entry.url, entry.title, entry.thumbnail, choice, fetchExtraArgs, playlistFolder)
            }
            pendingChoice = null
            requestPermissionsThen()
        }
        card.visibility = View.VISIBLE

        // Ask about each video, two at a time, and fill the sizes in as they arrive.
        playlistSizeJob?.cancel()
        playlistSizeJob = lifecycleScope.launch {
            val gate = kotlinx.coroutines.sync.Semaphore(2)
            playlist.entries.forEachIndexed { i, entry ->
                launch {
                    gate.acquire()
                    try {
                        precise[i] = DownloadEngine.preciseChoices(this@DownloadActivity, entry.url, choices)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Private or removed video: it simply has no size.
                    } finally {
                        gate.release()
                    }
                    checkedSizes++
                    boxes[i].text = entryLabel(i)
                    refreshButton()
                }
            }
        }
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
        // "Pause all" while anything is going; "Resume all" when only paused ones are left.
        val going = tasks.any { it.state == DownloadTask.State.RUNNING || it.state == DownloadTask.State.QUEUED }
        val anyPaused = tasks.any { it.state == DownloadTask.State.PAUSED }
        findViewById<Button>(R.id.pauseAllButton).apply {
            visibility = if (going || anyPaused) View.VISIBLE else View.GONE
            setText(if (going) R.string.download_pause_all else R.string.download_resume_all)
        }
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

    /** The parts popup that is open, kept up to date while its download runs. */
    private var partsDialog: PartsDialog? = null

    private fun showParts(task: DownloadTask) {
        partsDialog?.dismiss()
        val dialog = PartsDialog(this, task.id) { DownloadEngine.cancel(task.id) }
        dialog.setOnDismiss { if (partsDialog === dialog) partsDialog = null }
        partsDialog = dialog
        dialog.show(task)
    }

    /** Called with every update: refreshes an open popup. */
    private fun updatePartsDialog(task: DownloadTask) {
        val dialog = partsDialog ?: return
        if (dialog.taskId != task.id) return
        // Keeps updating through joining and saving, and shows "complete" instead of closing.
        dialog.update(task)
    }

    private fun bindTask(row: View, task: DownloadTask) {
        updatePartsDialog(task)
        val bar = row.findViewById<ProgressBar>(R.id.dlProgress)
        val partsBar = row.findViewById<PartsBar>(R.id.dlPartsBar)
        val numbers = row.findViewById<View>(R.id.dlNumbers)
        val percent = row.findViewById<TextView>(R.id.dlPercent)
        val size = row.findViewById<TextView>(R.id.dlSize)
        val info = row.findViewById<ImageButton>(R.id.dlInfo)
        val status = row.findViewById<TextView>(R.id.dlStatus)
        val action = row.findViewById<ImageButton>(R.id.dlAction)
        val paused = task.state == DownloadTask.State.PAUSED
        val active = task.state == DownloadTask.State.QUEUED || task.state == DownloadTask.State.RUNNING || paused
        val afterDownload = task.stage == DownloadTask.Stage.JOINING || task.stage == DownloadTask.Stage.CONVERTING ||
            task.stage == DownloadTask.Stage.SAVING
        val withParts = task.state == DownloadTask.State.RUNNING && task.parts.size > 1 && !afterDownload
        val known = task.state == DownloadTask.State.RUNNING && task.totalBytes > 0L && !afterDownload

        // Bar: one segment per part while splitting, else one bar (moving while waiting or joining).
        partsBar.visibility = if (withParts) View.VISIBLE else View.GONE
        bar.visibility = if (active && !withParts) View.VISIBLE else View.GONE
        if (withParts) partsBar.set(task.parts)
        // Paused or held for Wi-Fi: the bar stands still at what has been fetched.
        val held = paused || (task.state == DownloadTask.State.QUEUED && task.waitingForWifi)
        val waiting = !known && !held
        if (bar.isIndeterminate != waiting) bar.isIndeterminate = waiting
        if (held) bar.setProgress((task.progress * 10f).toInt(), false)
        if (!waiting) bar.setProgress((task.progress * 10f).toInt(), true)

        // 45%                158 MB of 352 MB
        numbers.visibility = if (known) View.VISIBLE else View.GONE
        if (known) {
            percent.text = getString(R.string.download_percent, task.progress.toInt())
            size.text = getString(
                R.string.download_size_of,
                DownloadText.size(this, task.downloadedBytes),
                DownloadText.size(this, task.totalBytes),
            )
        }
        info.visibility = if (withParts) View.VISIBLE else View.GONE
        info.setOnClickListener { DownloadEngine.tasks.value.firstOrNull { it.id == task.id }?.let(::showParts) }

        val quality = task.choice.label
        status.text = when (task.state) {
            DownloadTask.State.QUEUED -> if (task.waitingForWifi) {
                getString(R.string.download_waiting_wifi_size, quality)
            } else {
                getString(R.string.download_state_queued, quality)
            }
            DownloadTask.State.PAUSED -> if (task.totalBytes > 0L) {
                getString(
                    R.string.download_paused_size,
                    DownloadText.size(this, task.downloadedBytes), DownloadText.size(this, task.totalBytes),
                )
            } else {
                getString(R.string.download_paused)
            }
            DownloadTask.State.RUNNING -> if (known) {
                DownloadText.detailLine(this, task.speedBytesPerSec, task.etaSeconds, task.stage, task.parts.size)
            } else {
                DownloadText.progressLine(
                    this, task.downloadedBytes, task.totalBytes, task.speedBytesPerSec, task.etaSeconds, task.stage,
                    task.connections,
                )
            }
            DownloadTask.State.DONE -> getString(
                R.string.download_saved_size, quality, DownloadText.size(this, task.totalBytes),
            )
            DownloadTask.State.FAILED -> getString(R.string.download_state_failed, task.error.orEmpty())
            DownloadTask.State.CANCELLED -> getString(R.string.download_state_cancelled)
        }

        // Where it goes: playlist downloads share one folder named after the playlist.
        if (task.folder != null && task.state != DownloadTask.State.FAILED) {
            status.text = getString(R.string.download_in_folder, status.text, DownloadEngine.folderName(task.folder) ?: task.folder)
        }

        // Delete: for anything that hasn't finished. Removes it from the list and its partial file.
        val delete = row.findViewById<ImageButton>(R.id.dlDelete)
        delete.visibility = if (task.state == DownloadTask.State.DONE) View.GONE else View.VISIBLE
        delete.setOnClickListener {
            if (active) confirmDelete(task) else DownloadEngine.remove(task.id)
        }

        row.setOnClickListener(null)
        when (task.state) {
            DownloadTask.State.RUNNING -> {
                // While joining or saving there is nothing left to pause.
                if (afterDownload) {
                    action.setImageResource(R.drawable.ic_close)
                    action.contentDescription = getString(R.string.cancel_download)
                    action.setOnClickListener { confirmCancel(task) }
                } else {
                    action.setImageResource(R.drawable.ic_pause)
                    action.contentDescription = getString(R.string.download_pause)
                    action.setOnClickListener { DownloadEngine.pause(task.id) }
                }
            }
            DownloadTask.State.PAUSED -> {
                action.setImageResource(R.drawable.ic_play_arrow)
                action.contentDescription = getString(R.string.download_resume)
                action.setOnClickListener { DownloadEngine.resume(this, task.id) }
            }
            DownloadTask.State.QUEUED -> {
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
        // Long-press: cancel a download that is still going, or remove a finished one from the list.
        row.setOnLongClickListener {
            if (active) confirmDelete(task) else DownloadEngine.remove(task.id)
            true
        }
    }

    /** Stops the download and takes it off the list; the service clears its partial file. */
    private fun confirmDelete(task: DownloadTask) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.download_delete_title)
            .setMessage(getString(R.string.download_delete_message, task.title))
            .setNegativeButton(R.string.download_cancel_keep, null)
            .setPositiveButton(R.string.download_delete_confirm) { _, _ -> DownloadEngine.delete(this, task.id) }
            .show()
    }

    private fun confirmCancel(task: DownloadTask) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.download_cancel_title)
            .setMessage(task.title)
            .setNegativeButton(R.string.download_cancel_keep, null)
            .setPositiveButton(R.string.cancel_download) { _, _ -> DownloadEngine.cancel(task.id) }
            .show()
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
        const val KEY_LAST_CLIP = "last_clip"
    }
}
