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
import android.widget.RadioButton
import android.widget.RadioGroup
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
 * pick a quality, and the video is saved to Movies/LumoPlayer, where it shows in the library.
 */
class DownloadActivity : AppCompatActivity() {

    private lateinit var urlLayout: TextInputLayout
    private lateinit var urlInput: TextInputEditText
    private lateinit var fetchButton: Button
    private lateinit var fetching: View
    private lateinit var fetchingText: TextView
    private lateinit var fetchError: TextView
    private lateinit var previewCard: MaterialCardView
    private lateinit var qualityGroup: RadioGroup
    private lateinit var downloadRows: LinearLayout
    private lateinit var downloadsHeader: View

    private var fetchJob: Job? = null
    private var info: VideoInfo? = null
    private var infoUrl: String? = null
    private var choices: List<QualityChoice> = emptyList()
    private var pendingChoice: QualityChoice? = null

    /** Android 13+: ask once for notifications so progress shows outside the app. */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startPendingDownload() }

    /** Android 8–9: writing into Movies needs the storage permission. */
    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startPendingDownload() else toast(getString(R.string.download_needs_storage))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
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
        qualityGroup = findViewById(R.id.qualityGroup)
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

    /** "Share → Lumo Player" from Instagram, YouTube etc. sends the link as text. */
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
        fetchError.visibility = View.GONE
        fetching.visibility = View.VISIBLE
        fetchButton.isEnabled = false
        fetchJob = lifecycleScope.launch {
            try {
                fetchingText.setText(R.string.download_fetching)
                val result = DownloadEngine.fetchInfo(this@DownloadActivity, url)
                info = result
                infoUrl = url
                showPreview(result)
            } catch (e: Exception) {
                fetchError.text = getString(R.string.download_fetch_failed, shortError(e.message))
                fetchError.visibility = View.VISIBLE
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

        choices = DownloadEngine.choicesFor(video, getString(R.string.quality_best), getString(R.string.quality_audio))
        qualityGroup.removeAllViews()
        choices.forEachIndexed { index, choice ->
            val size = if (choice.approxBytes > 0) "   ≈ " + Formatter.formatShortFileSize(this, choice.approxBytes) else ""
            qualityGroup.addView(RadioButton(this).apply {
                id = View.generateViewId()
                tag = index
                text = choice.label + size
                minHeight = (48 * resources.displayMetrics.density).toInt()
            })
        }
        // Default: 1080p when offered (a good size/quality balance), otherwise best.
        val preferred = choices.indexOfFirst { it.height == 1080 }.takeIf { it >= 0 } ?: 0
        (qualityGroup.getChildAt(preferred) as? RadioButton)?.isChecked = true
        previewCard.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- downloading

    private fun startDownload() {
        val checked = qualityGroup.findViewById<RadioButton>(qualityGroup.checkedRadioButtonId) ?: return
        pendingChoice = choices.getOrNull(checked.tag as Int) ?: return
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
        val choice = pendingChoice ?: return
        val video = info ?: return
        val url = infoUrl ?: return
        pendingChoice = null
        DownloadEngine.enqueue(this, url, video.title ?: url, video.thumbnail, choice)
        toast(getString(R.string.download_started))
        previewCard.visibility = View.GONE
        urlInput.setText("")
    }

    private fun showTasks(tasks: List<DownloadTask>) {
        downloadsHeader.visibility = if (tasks.isEmpty()) View.GONE else View.VISIBLE
        downloadRows.removeAllViews()
        for (task in tasks) downloadRows.addView(taskRow(task))
    }

    private fun taskRow(task: DownloadTask): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_download, downloadRows, false)
        row.findViewById<View>(R.id.thumbFrame).clipToOutline = true
        UrlImages.load(lifecycleScope, row.findViewById(R.id.thumb), task.thumbnail)
        row.findViewById<TextView>(R.id.dlTitle).text = task.title
        val bar = row.findViewById<ProgressBar>(R.id.dlProgress)
        val status = row.findViewById<TextView>(R.id.dlStatus)
        val action = row.findViewById<ImageButton>(R.id.dlAction)

        bar.isIndeterminate = task.state == DownloadTask.State.QUEUED ||
            (task.state == DownloadTask.State.RUNNING && task.progress <= 0f)
        bar.progress = (task.progress * 10f).toInt()
        bar.visibility = if (task.state == DownloadTask.State.QUEUED || task.state == DownloadTask.State.RUNNING) {
            View.VISIBLE
        } else {
            View.GONE
        }

        val quality = task.choice.label
        status.text = when (task.state) {
            DownloadTask.State.QUEUED -> getString(R.string.download_state_queued, quality)
            DownloadTask.State.RUNNING -> {
                val eta = if (task.etaSeconds > 0) " • " + getString(R.string.download_eta, formatDuration(task.etaSeconds * 1000L)) else ""
                getString(R.string.download_state_running, quality, task.progress.toInt()) + eta
            }
            DownloadTask.State.DONE -> getString(R.string.download_state_done, quality)
            DownloadTask.State.FAILED -> getString(R.string.download_state_failed, task.error.orEmpty())
            DownloadTask.State.CANCELLED -> getString(R.string.download_state_cancelled)
        }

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
            if (task.state != DownloadTask.State.RUNNING && task.state != DownloadTask.State.QUEUED) {
                DownloadEngine.remove(task.id)
            }
            true
        }
        return row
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
            R.id.action_open_folder -> {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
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
