package com.lumo.player

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lumo.player.data.Folder
import com.lumo.player.data.PlayQueue
import com.lumo.player.data.Prefs
import com.lumo.player.data.QueueItem
import com.lumo.player.data.Video
import com.lumo.player.data.VideoRepository
import com.lumo.player.player.PlayerActivity
import com.lumo.player.ui.FolderAdapter
import com.lumo.player.ui.VideoAdapter
import com.lumo.player.util.formatDuration
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The library: folders that contain videos, then the videos inside a folder. */
class MainActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var list: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyText: TextView
    private lateinit var grantButton: Button
    private lateinit var loading: ProgressBar

    private var allVideos: List<Video> = emptyList()
    private var folders: List<Folder> = emptyList()
    private var currentFolderId: String? = null
    private var query: String = ""
    private var loadedOnce = false
    private var loadJob: Job? = null
    private var pendingDelete: Video? = null

    /** What the list is showing right now, so we only swap adapter/layout when it changes. */
    private var shownMode = MODE_NONE

    private lateinit var folderAdapter: FolderAdapter
    private lateinit var videoAdapter: VideoAdapter

    private val readPermission: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    /** True when a denied request should fall back to the app's system settings page. */
    private var openSettingsIfDenied = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val fallback = openSettingsIfDenied
            openSettingsIfDenied = false
            if (granted) {
                reload()
            } else {
                // Denied without Android even showing its dialog ("don't ask again"):
                // the only way left is the app's page in system settings.
                if (fallback && !shouldShowRequestPermissionRationale(readPermission)) {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", packageName, null))
                    )
                }
                render()
            }
        }

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val video = pendingDelete
            if (granted && video != null) performDelete(video)
        }

    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val video = pendingDelete
            pendingDelete = null
            if (result.resultCode == RESULT_OK) {
                // Android 10 only grants access here; the delete itself still has to be done.
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && video != null) {
                    try {
                        contentResolver.delete(video.uri, null, null)
                    } catch (e: SecurityException) {
                        toast(R.string.delete_failed)
                    }
                }
                reload()
            }
        }

    private val backToFolders = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            currentFolderId = null
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        toolbar = findViewById(R.id.toolbar)
        list = findViewById(R.id.list)
        emptyView = findViewById(R.id.emptyView)
        emptyText = findViewById(R.id.emptyText)
        grantButton = findViewById(R.id.grantButton)
        loading = findViewById(R.id.loading)
        setSupportActionBar(toolbar)

        // The app draws behind the status and navigation bars; keep content clear of them.
        val root: View = findViewById(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, 0)
            list.setPadding(0, 0, 0, bars.bottom)
            insets
        }

        folderAdapter = FolderAdapter { folder ->
            currentFolderId = folder.id
            render()
        }
        videoAdapter = VideoAdapter(
            scope = lifecycleScope,
            onClick = { videos, index -> play(videos, index) },
            onMore = { anchor, video -> showVideoMenu(anchor, video) },
        )

        grantButton.setOnClickListener { requestReadPermission() }
        onBackPressedDispatcher.addCallback(this, backToFolders)

        currentFolderId = savedInstanceState?.getString(STATE_FOLDER)

        if (savedInstanceState == null && !hasReadPermission()) {
            permissionLauncher.launch(readPermission)
        }
    }

    override fun onStart() {
        super.onStart()
        // Reload every time the screen comes back: new downloads and watch progress show up.
        if (hasReadPermission()) reload() else render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_FOLDER, currentFolderId)
    }

    // ---------------------------------------------------------------- permission

    private fun hasReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, readPermission) == PackageManager.PERMISSION_GRANTED

    private fun requestReadPermission() {
        openSettingsIfDenied = !shouldShowRequestPermissionRationale(readPermission)
        permissionLauncher.launch(readPermission)
    }

    // ---------------------------------------------------------------- loading and showing

    private fun reload() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            if (!loadedOnce) loading.visibility = View.VISIBLE
            val videos = withContext(Dispatchers.IO) {
                VideoRepository.loadVideos(applicationContext)
            }
            allVideos = videos
            folders = VideoRepository.groupIntoFolders(videos)
            loadedOnce = true
            loading.visibility = View.GONE
            render()
        }
    }

    private fun render() {
        val folder = folders.firstOrNull { it.id == currentFolderId }
        if (loadedOnce && folder == null) currentFolderId = null
        val searching = query.isNotBlank()

        backToFolders.isEnabled = folder != null && !searching
        supportActionBar?.setDisplayHomeAsUpEnabled(folder != null && !searching)
        supportActionBar?.title = if (folder != null && !searching) folder.name else getString(R.string.app_name)

        if (!hasReadPermission()) {
            showEmpty(getString(R.string.permission_needed), showGrant = true)
            return
        }

        when {
            searching -> {
                val matches = allVideos.filter { it.title.contains(query.trim(), ignoreCase = true) }
                showVideos(sorted(matches))
                if (matches.isEmpty()) showEmpty(getString(R.string.no_results), showGrant = false)
            }
            folder != null -> showVideos(sorted(folder.videos))
            else -> {
                showFolders()
                if (loadedOnce && folders.isEmpty()) {
                    showEmpty(getString(R.string.no_videos), showGrant = false)
                }
            }
        }
    }

    private fun showEmpty(message: String, showGrant: Boolean) {
        list.visibility = View.GONE
        emptyView.visibility = View.VISIBLE
        emptyText.text = message
        grantButton.visibility = if (showGrant) View.VISIBLE else View.GONE
    }

    private fun showFolders() {
        emptyView.visibility = View.GONE
        list.visibility = View.VISIBLE
        if (shownMode != MODE_FOLDERS) {
            list.layoutManager = LinearLayoutManager(this)
            list.adapter = folderAdapter
            shownMode = MODE_FOLDERS
        }
        folderAdapter.submit(folders)
    }

    private fun showVideos(videos: List<Video>) {
        emptyView.visibility = View.GONE
        list.visibility = View.VISIBLE
        val grid = Prefs.gridMode(this)
        val mode = if (grid) MODE_VIDEO_GRID else MODE_VIDEO_LIST
        if (shownMode != mode) {
            list.layoutManager = if (grid) {
                val columns = (resources.configuration.screenWidthDp / 170).coerceAtLeast(2)
                GridLayoutManager(this, columns)
            } else {
                LinearLayoutManager(this)
            }
            list.adapter = videoAdapter
            shownMode = mode
        }
        videoAdapter.submit(videos, grid, Prefs.allPositions(this))
    }

    private fun sorted(videos: List<Video>): List<Video> = when (Prefs.sortMode(this)) {
        Prefs.SORT_DATE -> videos.sortedByDescending { it.dateModifiedSec }
        Prefs.SORT_SIZE -> videos.sortedByDescending { it.sizeBytes }
        Prefs.SORT_DURATION -> videos.sortedByDescending { it.durationMs }
        else -> videos.sortedBy { it.title.lowercase() }
    }

    // ---------------------------------------------------------------- toolbar menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        val searchItem = menu.findItem(R.id.action_search)
        val searchView = searchItem.actionView as SearchView
        searchView.queryHint = getString(R.string.search_hint)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(text: String?): Boolean {
                searchView.clearFocus()
                return true
            }

            override fun onQueryTextChange(text: String?): Boolean {
                query = text.orEmpty()
                render()
                return true
            }
        })
        searchItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean = true

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                query = ""
                render()
                return true
            }
        })
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val sortItem = when (Prefs.sortMode(this)) {
            Prefs.SORT_DATE -> R.id.sort_date
            Prefs.SORT_SIZE -> R.id.sort_size
            Prefs.SORT_DURATION -> R.id.sort_duration
            else -> R.id.sort_name
        }
        menu.findItem(sortItem)?.isChecked = true
        menu.findItem(R.id.action_view_mode)?.setTitle(
            if (Prefs.gridMode(this)) R.string.view_as_list else R.string.view_as_grid
        )
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> onBackPressedDispatcher.onBackPressed()
            R.id.sort_name -> setSort(Prefs.SORT_NAME)
            R.id.sort_date -> setSort(Prefs.SORT_DATE)
            R.id.sort_size -> setSort(Prefs.SORT_SIZE)
            R.id.sort_duration -> setSort(Prefs.SORT_DURATION)
            R.id.action_view_mode -> {
                Prefs.setGridMode(this, !Prefs.gridMode(this))
                invalidateOptionsMenu()
                render()
            }
            R.id.action_open_url -> showOpenUrlDialog()
            R.id.action_refresh -> if (hasReadPermission()) reload() else requestReadPermission()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun setSort(mode: Int) {
        Prefs.setSortMode(this, mode)
        invalidateOptionsMenu()
        render()
    }

    private fun showOpenUrlDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        val margin = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply {
            setPadding(margin, margin / 2, margin, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.open_url)
            .setView(container)
            .setPositiveButton(R.string.play) { _, _ ->
                val text = input.text.toString().trim()
                if (text.startsWith("http://") || text.startsWith("https://")) {
                    startActivity(Intent(this, PlayerActivity::class.java).setData(Uri.parse(text)))
                } else {
                    toast(R.string.url_invalid)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- video actions

    private fun play(videos: List<Video>, index: Int) {
        PlayQueue.items = videos.map { QueueItem(it.uri, it.title, it.path) }
        PlayQueue.startIndex = index
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .setData(videos[index].uri)
                .putExtra(PlayerActivity.EXTRA_FROM_LIBRARY, true)
        )
    }

    private fun showVideoMenu(anchor: View, video: Video) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.video_item, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.video_play -> play(listOf(video), 0)
                R.id.video_share -> share(video)
                R.id.video_info -> showInfo(video)
                R.id.video_delete -> confirmDelete(video)
            }
            true
        }
        popup.show()
    }

    private fun share(video: Video) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/*")
            .putExtra(Intent.EXTRA_STREAM, video.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun showInfo(video: Video) {
        val lines = ArrayList<String>()
        lines += getString(R.string.info_file, video.title)
        video.path?.let { lines += getString(R.string.info_location, it.substringBeforeLast('/')) }
        lines += getString(R.string.info_size, Formatter.formatFileSize(this, video.sizeBytes))
        if (video.durationMs > 0L) lines += getString(R.string.info_length, formatDuration(video.durationMs))
        if (video.width > 0 && video.height > 0) {
            lines += getString(R.string.info_resolution, "${video.width}×${video.height}")
        }
        if (video.dateModifiedSec > 0L) {
            val date = DateFormat.getMediumDateFormat(this).format(Date(video.dateModifiedSec * 1000L))
            lines += getString(R.string.info_date, date)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.properties)
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun confirmDelete(video: Video) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android 11+ shows its own confirmation dialog.
            performDelete(video)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.delete_confirm, video.title))
            .setPositiveButton(R.string.delete) { _, _ -> performDelete(video) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun performDelete(video: Video) {
        pendingDelete = video
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val request = MediaStore.createDeleteRequest(contentResolver, listOf(video.uri))
            deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        try {
            contentResolver.delete(video.uri, null, null)
            pendingDelete = null
            reload()
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                // Android 10: ask the user to allow changing this file, then delete (see deleteLauncher).
                deleteLauncher.launch(
                    IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                )
            } else {
                pendingDelete = null
                toast(R.string.delete_failed)
            }
        }
    }

    private fun toast(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val STATE_FOLDER = "folder"
        const val MODE_NONE = 0
        const val MODE_FOLDERS = 1
        const val MODE_VIDEO_LIST = 2
        const val MODE_VIDEO_GRID = 3
    }
}
