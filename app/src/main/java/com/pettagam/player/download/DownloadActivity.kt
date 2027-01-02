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
    private var selectedChoice = 0
    /** The previews open as sheets over this screen; what they show is kept here so they can reopen. */
    private var videoSheet: VideoSheet? = null
    private var playlistSheet: PlaylistSheet? = null
    private var playlistState: PlaylistState? = null
    private var playlistUrl: String? = null
    /** True while a video's playlist is still being read in the background. */
    private var playlistLoading = false
    /** The two tabs: false = "Paste link", true = "Search songs". Each keeps its own text. */
    private var songMode = false
    private var otherTabText = ""
    private var searchQuery = ""
    private var fetchExtraArgs: List<String> = emptyList()
    /** Download rows by task id, updated in place so progress moves smoothly. */
    private val taskRows = LinkedHashMap<String, View>()
    private lateinit var downloadRows: LinearLayout
    private lateinit var downloadsHeader: View

    private var fetchJob: Job? = null
    /** Looks up each playlist video's size in the background. */
    private var playlistSizeJob: Job? = null
    private var sizeGate = kotlinx.coroutines.sync.Semaphore(2)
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
        findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.modeToggle)
            .addOnButtonCheckedListener { _, id, checked -> if (checked) setMode(id == R.id.modeSongs) }
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                fetch()
                true
            } else {
                false
            }
        }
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
            showLinkTab()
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

    override fun onDestroy() {
        dismissSheets()
        super.onDestroy()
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
        showLinkTab()
        urlInput.setText(url)
        fetch()
    }

    private fun showLinkTab() {
        findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.modeToggle).check(R.id.modeLink)
    }

    /** Switches between "Paste link" and "Search songs"; each tab keeps what was typed in it. */
    private fun setMode(songs: Boolean) {
        if (songs == songMode) return
        songMode = songs
        val typed = urlInput.text?.toString().orEmpty()
        urlInput.setText(otherTabText)
        urlInput.setSelection(urlInput.text?.length ?: 0)
        otherTabText = typed
        urlLayout.hint = getString(if (songs) R.string.song_search_hint else R.string.download_hint)
        urlInput.inputType = if (songs) {
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        } else {
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        urlLayout.error = null
        fetchError.visibility = View.GONE
        fetchButton.setText(if (songs) R.string.mode_search_songs else R.string.download_fetch)
        findViewById<View>(R.id.songNote).visibility = if (songs) View.VISIBLE else View.GONE
        // The site chips and the copied-link banner are about links.
        findViewById<View>(R.id.sitesScroll).visibility = if (songs) View.GONE else View.VISIBLE
        if (songs) findViewById<View>(R.id.clipBanner).visibility = View.GONE else offerCopiedLink()
        updateUrlEndIcon()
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
        val look = if (empty) (if (songMode) "none" else "paste") else "clear"
        if (urlLayout.tag == look) return
        urlLayout.tag = look
        // Nothing to paste into a song search: the box has no button until there is text to clear.
        urlLayout.isEndIconVisible = look != "none"
        if (look == "none") return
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
        val text = urlInput.text?.toString().orEmpty().trim()
        val url = extractUrl(text)
        if (songMode) {
            if (text.length >= 2) search(text) else urlLayout.error = getString(R.string.search_type_name)
            return
        }
        if (url == null) {
            urlLayout.error = getString(R.string.download_bad_link)
            return
        }
        urlLayout.error = null
        hideKeyboard()
        // The same link again: its preview is already here, so just open it.
        if (reopenPreview(url)) return
        fetchJob?.cancel()
        playlistSizeJob?.cancel()
        dismissSheets()
        info = null
        infoUrl = null
        playlistState = null
        playlistUrl = null
        fetchError.visibility = View.GONE
        fetchingText.setText(R.string.download_fetching)
        fetching.visibility = View.VISIBLE
        fetchButton.isEnabled = false
        val playlist = DownloadEngine.looksLikePlaylist(url)
        // A pure playlist link has no single video to preview.
        val playlistOnly = playlist && !url.contains("v=") && !url.contains("youtu.be/")
        playlistLoading = playlist && !playlistOnly
        var job: Job? = null
        job = lifecycleScope.launch {
            var shown = false
            var error: Exception? = null
            try {
                if (!playlistOnly) {
                    try {
                        val result = DownloadEngine.fetchInfo(this@DownloadActivity, url)
                        info = result.info
                        infoUrl = url
                        fetchExtraArgs = result.extraArgs
                        prepareChoices(result.info, result.picks)
                        // The video is ready; its playlist, if any, keeps loading behind the sheet.
                        fetching.visibility = View.GONE
                        fetchButton.isEnabled = true
                        showVideoSheet()
                        shown = true
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e
                    }
                }
                if (playlist) {
                    try {
                        if (!shown) fetchingText.setText(R.string.playlist_reading)
                        val list = DownloadEngine.fetchPlaylist(this@DownloadActivity, url, fetchExtraArgs)
                        if (list.entries.isNotEmpty()) {
                            setPlaylist(list, url)
                            if (!shown) showPlaylistSheet()
                            shown = true
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (error == null) error = e
                    }
                    playlistLoading = false
                    videoSheet?.setPlaylist(false, playlistState?.playlist?.entries?.size ?: 0)
                }
                if (!shown && error != null) {
                    fetchError.text = getString(R.string.download_fetch_failed, shortError(error.message))
                    fetchError.visibility = View.VISIBLE
                }
            } finally {
                // A newer "Get video" owns the spinner and the button by now.
                if (fetchJob === job) {
                    fetching.visibility = View.GONE
                    fetchButton.isEnabled = true
                }
            }
        }
        fetchJob = job
    }

    /** "Load more" in the song results: the next page, added to the end of the list. */
    private fun loadMore(state: PlaylistState) {
        val parent = playlistSizeJob ?: return
        if (state.loadingMore || state.noMore) return
        state.loadingMore = true
        playlistSheet?.moreArrived()
        lifecycleScope.launch(parent) {
            try {
                val more = DownloadEngine.search(this@DownloadActivity, searchQuery, state.fetched)
                state.fetched += DownloadEngine.SEARCH_PAGE
                val added = state.append(more)
                // Nothing new, or plenty already: the list ends here.
                if (added == 0 || state.fetched >= SEARCH_LIMIT) state.noMore = true
                if (added == 0) toast(getString(R.string.search_no_more))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(getString(R.string.download_fetch_failed, shortError(e.message)))
            } finally {
                state.loadingMore = false
                if (playlistState === state) playlistSheet?.moreArrived()
            }
        }
    }

    /** Looks for songs by name and shows them like a playlist, with nothing ticked yet. */
    private fun search(query: String) {
        urlLayout.error = null
        hideKeyboard()
        val key = "search:$query"
        if (reopenPreview(key)) return
        fetchJob?.cancel()
        playlistSizeJob?.cancel()
        dismissSheets()
        info = null
        infoUrl = null
        playlistState = null
        playlistUrl = null
        playlistLoading = false
        fetchExtraArgs = emptyList()
        fetchError.visibility = View.GONE
        fetchingText.setText(R.string.search_searching)
        fetching.visibility = View.VISIBLE
        fetchButton.isEnabled = false
        var job: Job? = null
        job = lifecycleScope.launch {
            try {
                val results = DownloadEngine.search(this@DownloadActivity, query)
                val found = DownloadEngine.Playlist(title = query, uploader = null, entries = results)
                if (found.entries.isEmpty()) {
                    fetchError.text = getString(R.string.search_no_results, query)
                    fetchError.visibility = View.VISIBLE
                } else {
                    val choices = DownloadEngine.searchChoices()
                    playlistState = PlaylistState(
                        playlist = found,
                        choices = choices,
                        folder = DownloadEngine.folderName(query) ?: getString(R.string.playlist_folder_default),
                        quality = DownloadEngine.SEARCH_DEFAULT_CHOICE,
                        search = true,
                    ).also { it.fetched = DownloadEngine.SEARCH_PAGE }
                    searchQuery = query
                    playlistUrl = key
                    newSizeLookups()
                    showPlaylistSheet()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                fetchError.text = getString(R.string.download_fetch_failed, shortError(e.message))
                fetchError.visibility = View.VISIBLE
            } finally {
                if (fetchJob === job) {
                    fetching.visibility = View.GONE
                    fetchButton.isEnabled = true
                }
            }
        }
        fetchJob = job
    }

    // ---------------------------------------------------------------- preview sheets

    /** Opens the preview already loaded for [url]; false when there is none. */
    private fun reopenPreview(url: String): Boolean = when {
        info != null && infoUrl == url -> {
            showVideoSheet()
            true
        }
        playlistState != null && playlistUrl == url -> {
            showPlaylistSheet()
            true
        }
        else -> false
    }

    private fun dismissSheets() {
        videoSheet?.dismiss()
        videoSheet = null
        playlistSheet?.dismiss()
        playlistSheet = null
    }

    /** The qualities of the video, and the one picked by default. */
    private fun prepareChoices(video: VideoInfo, picks: Map<String, String>) {
        choices = DownloadEngine.choicesFor(
            video,
            DownloadEngine.Labels(
                getString(R.string.quality_best),
                getString(R.string.quality_audio_m4a),
                getString(R.string.quality_audio_mp3),
            ),
            picks,
        )
        // Settings → Downloads → Default quality; the closest one on offer that isn't higher.
        selectedChoice = defaultIndex(choices)
    }

    private fun defaultIndex(list: List<QualityChoice>): Int {
        val wanted = com.pettagam.player.data.Prefs.defaultQuality(this)
        if (wanted <= 0) return 0
        return list.indexOfFirst { it.kind == QualityChoice.Kind.VIDEO && it.height in 1..wanted }.takeIf { it >= 0 } ?: 0
    }

    private fun showVideoSheet() {
        val video = info ?: return
        dismissSheets()
        videoSheet = VideoSheet(
            activity = this,
            video = video,
            fallbackTitle = infoUrl.orEmpty(),
            choices = choices,
            selected = selectedChoice,
            onSelect = { selectedChoice = it },
            onDownload = { startDownload() },
            onOpenPlaylist = { showPlaylistSheet() },
        ).also {
            it.setPlaylist(playlistLoading, playlistState?.playlist?.entries?.size ?: 0)
            it.show()
        }
    }

    private fun showPlaylistSheet() {
        val state = playlistState ?: return
        dismissSheets()
        playlistSheet = PlaylistSheet(
            this,
            state,
            onTicked = { lookUpSizes(state, it) },
            onLoadMore = { loadMore(state) },
        ) {
            val choice = state.choice
            pendingPlaylist = state.picked.map { i ->
                val entry = state.entries[i]
                // With the video's real sizes when they are known, so totals and splitting are exact.
                val precise = state.precise[i]?.getOrNull(state.quality) ?: choice
                // Every video of the playlist goes into one folder named after it.
                DownloadEngine.newTask(entry.url, entry.title, entry.thumbnail, precise, fetchExtraArgs, state.folder)
            }
            pendingChoice = null
            requestPermissionsThen()
        }.also { it.show() }
    }

    /** Keeps the playlist for its sheet and starts looking up each video's sizes. */
    private fun setPlaylist(playlist: DownloadEngine.Playlist, url: String) {
        // One quality for every video in the playlist.
        val generic = DownloadEngine.playlistChoices(
            DownloadEngine.Labels(
                getString(R.string.quality_best),
                getString(R.string.quality_audio_m4a),
                getString(R.string.quality_audio_mp3),
            ),
        )
        val state = PlaylistState(
            playlist = playlist,
            choices = generic,
            folder = DownloadEngine.folderName(playlist.title) ?: getString(R.string.playlist_folder_default),
            quality = defaultIndex(generic),
        )
        playlistState = state
        playlistUrl = url

        // A playlist's sizes are all looked up straight away.
        newSizeLookups()
        lookUpSizes(state, playlist.entries.indices.toList())
    }

    /** Starts afresh for a new playlist or search: earlier lookups stop. */
    private fun newSizeLookups() {
        playlistSizeJob?.cancel()
        playlistSizeJob = kotlinx.coroutines.SupervisorJob(lifecycleScope.coroutineContext[Job])
        sizeGate = kotlinx.coroutines.sync.Semaphore(2)
    }

    /** Asks about each of these videos, two at a time, and fills the sizes in as they arrive. */
    private fun lookUpSizes(state: PlaylistState, indices: List<Int>) {
        val parent = playlistSizeJob ?: return
        val gate = sizeGate
        indices.filter { state.asked.add(it) }.forEach { i ->
            lifecycleScope.launch(parent) {
                gate.acquire()
                try {
                    state.precise[i] = DownloadEngine.preciseChoices(this@DownloadActivity, state.entries[i].url, state.choices)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Private or removed video: it simply has no size.
                } finally {
                    gate.release()
                }
                state.sizesChecked++
                if (playlistState === state) playlistSheet?.sizeArrived(i)
            }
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
            clearPreview()
            return
        }
        val choice = pendingChoice ?: return
        val video = info ?: return
        val url = infoUrl ?: return
        pendingChoice = null
        DownloadEngine.enqueue(this, url, video.title ?: url, video.thumbnail, choice, fetchExtraArgs)
        toast(getString(R.string.download_started))
        clearPreview()
    }

    /** After a download starts: close the sheet and forget the link. */
    private fun clearPreview() {
        fetchJob?.cancel()
        playlistSizeJob?.cancel()
        dismissSheets()
        info = null
        infoUrl = null
        playlistState = null
        playlistUrl = null
        playlistLoading = false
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
        /** The most results a song search keeps loading. */
        const val SEARCH_LIMIT = 150
        val URL_PATTERN = Regex("""https?://[^\s"'<>]+""")
        const val KEY_LAST_CLIP = "last_clip"
    }
}
