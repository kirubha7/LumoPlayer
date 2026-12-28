package com.lumo.player

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lumo.player.data.Entry
import com.lumo.player.data.FrameRates
import com.lumo.player.data.Library
import com.lumo.player.data.PlayQueue
import com.lumo.player.data.Prefs
import com.lumo.player.data.QueueItem
import com.lumo.player.data.Video
import com.lumo.player.data.VideoExtras
import com.lumo.player.data.VideoRepository
import com.lumo.player.data.ViewSettings
import com.lumo.player.player.PlayerActivity
import com.lumo.player.ui.LibraryAdapter
import com.lumo.player.ui.ViewSettingsDialog
import com.lumo.player.util.formatDuration
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The library. What it lists depends on the view mode:
 *  - All folders: every folder that holds videos, then the videos inside one
 *  - Files: every video in one list
 *  - Folders: the real folder tree, starting at the phone's storage
 * Favourites and playlists appear at the top of the first screen.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var list: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyText: TextView
    private lateinit var grantButton: Button
    private lateinit var loading: ProgressBar
    private lateinit var adapter: LibraryAdapter
    private lateinit var layoutManager: GridLayoutManager

    private var settings: ViewSettings? = null
    private var allVideos: List<Video> = emptyList()
    private var videos: List<Video> = emptyList() // after hidden / .nomedia filtering
    private var extras = VideoExtras(emptyMap(), emptyMap(), emptySet(), emptyMap())
    private var favourites: Set<String> = emptySet()
    private var playlists: Map<String, List<String>> = emptyMap()

    /** Where the user has navigated: keys such as "b:<bucket>", "d:<path>", "fav", "pl:<name>". */
    private val location = ArrayList<String>()
    private var shownVideos: List<Video> = emptyList()
    private var query: String = ""
    private var loadedOnce = false
    private var loadJob: Job? = null
    private var frameRateJob: Job? = null

    private var pendingDelete: Video? = null
    private var pendingRename: Pair<Video, String>? = null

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

    /** Android 9 and older: permission to change files, for delete and rename. */
    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) return@registerForActivityResult
            pendingDelete?.let { performDelete(it) }
            pendingRename?.let { (video, name) -> performRename(video, name) }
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

    private val renameLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val pending = pendingRename
            pendingRename = null
            if (result.resultCode == RESULT_OK && pending != null) {
                updateDisplayName(pending.first, pending.second)
            }
        }

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (location.isNotEmpty()) location.removeAt(location.size - 1)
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

        adapter = LibraryAdapter(
            scope = lifecycleScope,
            onGroupClick = { group ->
                location += group.key
                render()
                list.scrollToPosition(0)
            },
            onVideoClick = { video -> play(video) },
            onVideoMore = { video -> showVideoSheet(video) },
        )
        layoutManager = GridLayoutManager(this, 1)
        list.layoutManager = layoutManager
        list.adapter = adapter

        grantButton.setOnClickListener { requestReadPermission() }
        onBackPressedDispatcher.addCallback(this, back)

        savedInstanceState?.getStringArrayList(STATE_LOCATION)?.let { location.addAll(it) }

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
        outState.putStringArrayList(STATE_LOCATION, ArrayList(location))
    }

    // ---------------------------------------------------------------- permission

    private fun hasReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, readPermission) == PackageManager.PERMISSION_GRANTED

    private fun requestReadPermission() {
        openSettingsIfDenied = !shouldShowRequestPermissionRationale(readPermission)
        permissionLauncher.launch(readPermission)
    }

    // ---------------------------------------------------------------- loading

    private fun reload() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            if (!loadedOnce) loading.visibility = View.VISIBLE
            val s = Prefs.viewSettings(this@MainActivity)
            val loaded = withContext(Dispatchers.IO) {
                val all = VideoRepository.loadVideos(applicationContext)
                val noMedia = if (s.recognizeNoMedia) Library.findNoMediaDirs(all) else emptySet()
                val visible = Library.filter(all, s.showHidden, s.showAndroidFolder, noMedia)
                val history = Prefs.watchHistory(applicationContext)
                val fps = FrameRates.cached(applicationContext, visible)
                Triple(
                    all,
                    visible,
                    VideoExtras(Prefs.allPositions(applicationContext), history.lastPlayed, history.finished, fps),
                )
            }
            allVideos = loaded.first
            videos = loaded.second
            extras = loaded.third
            settings = s
            favourites = Prefs.favourites(this@MainActivity)
            playlists = Prefs.playlists(this@MainActivity)
            loadedOnce = true
            loading.visibility = View.GONE
            render()
            measureFrameRatesIfNeeded()
        }
    }

    /** Frame rates are slow to read, so they are measured only when shown or sorted by. */
    private fun measureFrameRatesIfNeeded() {
        val s = settings ?: return
        if (!s.has(Prefs.FIELD_FRAME_RATE) && s.sortKey != Prefs.SORT_FRAME_RATE) return
        if (frameRateJob?.isActive == true) return
        val targets = videos
        frameRateJob = lifecycleScope.launch {
            val updated = withContext(Dispatchers.IO) {
                if (!FrameRates.measureMissing(applicationContext, targets)) null
                else FrameRates.cached(applicationContext, targets)
            }
            if (updated != null) {
                extras = VideoExtras(extras.positions, extras.lastPlayed, extras.finished, updated)
                render()
            }
        }
    }

    // ---------------------------------------------------------------- building the list

    private class Screen(val title: String, val entries: List<Entry>, val canGoBack: Boolean)

    private fun render() {
        val s = settings ?: Prefs.viewSettings(this).also { settings = it }

        if (!hasReadPermission()) {
            back.isEnabled = false
            supportActionBar?.setDisplayHomeAsUpEnabled(false)
            supportActionBar?.title = getString(R.string.app_name)
            showEmpty(getString(R.string.permission_needed), showGrant = true)
            return
        }

        val screen = buildScreen(s)
        back.isEnabled = screen.canGoBack
        supportActionBar?.setDisplayHomeAsUpEnabled(screen.canGoBack)
        supportActionBar?.title = screen.title

        val columns = if (s.grid) (resources.configuration.screenWidthDp / 170).coerceAtLeast(2) else 1
        if (layoutManager.spanCount != columns) layoutManager.spanCount = columns

        shownVideos = screen.entries.filterIsInstance<Entry.Item>().map { it.video }
        adapter.submit(screen.entries, s, extras, favourites)

        if (loadedOnce && screen.entries.isEmpty()) {
            val message = when {
                query.isNotBlank() -> R.string.no_results
                location.isEmpty() -> R.string.no_videos
                else -> R.string.folder_empty
            }
            showEmpty(getString(message), showGrant = false)
        } else {
            emptyView.visibility = View.GONE
            list.visibility = View.VISIBLE
        }
    }

    private fun buildScreen(s: ViewSettings): Screen {
        val appName = getString(R.string.app_name)

        if (query.isNotBlank()) {
            val needle = query.trim()
            val matches = videos.filter { it.title.contains(needle, ignoreCase = true) }
            return Screen(appName, items(sort(matches, s)), canGoBack = false)
        }

        // Drop locations that no longer exist (folder emptied, playlist deleted, view mode changed).
        while (location.isNotEmpty() && groupVideos(location.last(), s) == null) {
            location.removeAt(location.size - 1)
        }

        val here = location.lastOrNull()
        if (here == null) {
            return Screen(appName, specialGroups() + rootEntries(s), canGoBack = false)
        }
        val title = titleFor(here)
        val entries: List<Entry> = when {
            here.startsWith("d:") -> {
                val dir = here.substring(2)
                Library.sortGroups(Library.childDirs(videos, dir), s.sortKey, s.descending, extras) +
                    items(sort(Library.videosDirectlyIn(videos, dir), s))
            }
            here.startsWith("pl:") -> items(groupVideos(here, s).orEmpty()) // keeps the playlist's order
            else -> items(sort(groupVideos(here, s).orEmpty(), s))
        }
        return Screen(title, entries, canGoBack = true)
    }

    private fun rootEntries(s: ViewSettings): List<Entry> = when (s.viewMode) {
        Prefs.VIEW_FILES -> items(sort(videos, s))
        Prefs.VIEW_FOLDERS -> {
            val roots = Library.roots(videos)
            if (roots.size == 1) {
                // Only the phone's own storage: open it directly.
                val dir = roots[0]
                Library.sortGroups(Library.childDirs(videos, dir), s.sortKey, s.descending, extras) +
                    items(sort(Library.videosDirectlyIn(videos, dir), s))
            } else {
                roots.map { root ->
                    Entry.Group(
                        "d:$root",
                        Library.rootName(root),
                        root,
                        videos.filter { it.path?.startsWith("$root/") == true },
                        Entry.KIND_FOLDER,
                    )
                }
            }
        }
        else -> Library.sortGroups(bucketGroups(), s.sortKey, s.descending, extras)
    }

    private fun bucketGroups(): List<Entry.Group> =
        VideoRepository.groupIntoFolders(videos).map {
            Entry.Group("b:${it.id}", it.name, it.path, it.videos, Entry.KIND_FOLDER)
        }

    /** Favourites and playlists, shown at the top of the first screen. */
    private fun specialGroups(): List<Entry> {
        val byKey = videos.associateBy { it.uri.toString() }
        val out = ArrayList<Entry>()
        val favVideos = favourites.mapNotNull { byKey[it] }
        if (favVideos.isNotEmpty()) {
            out += Entry.Group("fav", getString(R.string.favourites), null, favVideos, Entry.KIND_FAVOURITES)
        }
        for ((name, keys) in playlists) {
            out += Entry.Group("pl:$name", name, null, keys.mapNotNull { byKey[it] }, Entry.KIND_PLAYLIST)
        }
        return out
    }

    /** The videos behind a location key, or null when it no longer exists. */
    private fun groupVideos(key: String, s: ViewSettings): List<Video>? {
        val byKey by lazy { videos.associateBy { it.uri.toString() } }
        return when {
            key == "fav" -> favourites.mapNotNull { byKey[it] }.takeIf { it.isNotEmpty() }
            key.startsWith("pl:") -> playlists[key.substring(3)]?.mapNotNull { byKey[it] }
            key.startsWith("b:") -> videos.filter { it.folderId == key.substring(2) }.takeIf {
                it.isNotEmpty() && s.viewMode == Prefs.VIEW_ALL_FOLDERS
            }
            key.startsWith("d:") -> {
                val dir = key.substring(2)
                videos.filter { it.path?.startsWith("$dir/") == true }.takeIf {
                    it.isNotEmpty() && s.viewMode == Prefs.VIEW_FOLDERS
                }
            }
            else -> null
        }
    }

    private fun titleFor(key: String): String = when {
        key == "fav" -> getString(R.string.favourites)
        key.startsWith("pl:") -> key.substring(3)
        key.startsWith("b:") -> videos.firstOrNull { it.folderId == key.substring(2) }?.folderName ?: ""
        key.startsWith("d:") -> {
            val dir = key.substring(2)
            if (Library.storageRoot("$dir/x") == dir) Library.rootName(dir) else dir.substringAfterLast('/')
        }
        else -> getString(R.string.app_name)
    }

    private fun items(list: List<Video>): List<Entry> = list.map { Entry.Item(it) }

    private fun sort(list: List<Video>, s: ViewSettings): List<Video> =
        Library.sortVideos(list, s.sortKey, s.descending, extras)

    private fun showEmpty(message: String, showGrant: Boolean) {
        list.visibility = View.GONE
        emptyView.visibility = View.VISIBLE
        emptyText.text = message
        grantButton.visibility = if (showGrant) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- toolbar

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

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> onBackPressedDispatcher.onBackPressed()
            R.id.action_view_settings -> ViewSettingsDialog.show(this) { newSettings ->
                val needsReload = settings?.let {
                    it.showHidden != newSettings.showHidden ||
                        it.recognizeNoMedia != newSettings.recognizeNoMedia ||
                        it.showAndroidFolder != newSettings.showAndroidFolder
                } ?: true
                settings = newSettings
                if (needsReload) reload() else render()
                measureFrameRatesIfNeeded()
            }
            R.id.action_open_url -> showOpenUrlDialog()
            R.id.action_refresh -> if (hasReadPermission()) reload() else requestReadPermission()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showOpenUrlDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.open_url)
            .setView(padded(input))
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

    private fun padded(view: View): View {
        val margin = (20 * resources.displayMetrics.density).toInt()
        return FrameLayout(this).apply {
            setPadding(margin, margin / 2, margin, 0)
            addView(view)
        }
    }

    // ---------------------------------------------------------------- playing

    /** Plays [video] with the rest of the current list queued after it, like MX Player. */
    private fun play(video: Video) {
        val queue = shownVideos.ifEmpty { listOf(video) }
        val index = queue.indexOf(video).coerceAtLeast(0)
        PlayQueue.items = queue.map { QueueItem(it.uri, it.title, it.path) }
        PlayQueue.startIndex = index
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .setData(video.uri)
                .putExtra(PlayerActivity.EXTRA_FROM_LIBRARY, true)
        )
    }

    // ---------------------------------------------------------------- video menu (bottom sheet)

    private fun showVideoSheet(video: Video) {
        val key = video.uri.toString()
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_video, null)
        view.findViewById<TextView>(R.id.sheetTitle).text = Library.titleWithoutExtension(video)
        val rows = view.findViewById<LinearLayout>(R.id.sheetItems)

        fun row(icon: Int, label: Int, tint: Int? = null, action: () -> Unit) {
            val item = LayoutInflater.from(this).inflate(R.layout.item_sheet_row, rows, false)
            val iconView = item.findViewById<ImageView>(R.id.rowIcon)
            iconView.setImageResource(icon)
            iconView.imageTintList = ColorStateList.valueOf(
                tint ?: MaterialColors.getColor(item, com.google.android.material.R.attr.colorOnSurface)
            )
            item.findViewById<TextView>(R.id.rowLabel).setText(label)
            item.setOnClickListener {
                sheet.dismiss()
                action()
            }
            rows.addView(item)
        }

        val isFavourite = key in favourites
        if (isFavourite) {
            row(R.drawable.ic_favorite, R.string.remove_favourite, getColor(R.color.favourite)) { toggleFavourite(video) }
        } else {
            row(R.drawable.ic_favorite_border, R.string.favourite) { toggleFavourite(video) }
        }
        row(R.drawable.ic_playlist_add, R.string.add_to_playlist) { showAddToPlaylist(video) }
        val here = location.lastOrNull()
        if (here != null && here.startsWith("pl:") && query.isBlank()) {
            val name = here.substring(3)
            row(R.drawable.ic_remove, R.string.remove_from_playlist) {
                Prefs.removeFromPlaylist(this, name, key)
                playlists = Prefs.playlists(this)
                render()
            }
        }
        row(R.drawable.ic_share, R.string.share) { share(video) }
        row(R.drawable.ic_edit, R.string.rename) { showRenameDialog(video) }
        row(R.drawable.ic_info, R.string.properties) { showInfo(video) }
        row(R.drawable.ic_delete, R.string.delete) { confirmDelete(video) }

        sheet.setContentView(view)
        sheet.show()
    }

    private fun toggleFavourite(video: Video) {
        val added = Prefs.toggleFavourite(this, video.uri.toString())
        favourites = Prefs.favourites(this)
        toast(if (added) R.string.added_to_favourites else R.string.removed_from_favourites)
        render()
    }

    private fun showAddToPlaylist(video: Video) {
        val names = playlists.keys.toList()
        val labels = (names + getString(R.string.new_playlist)).toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.add_to_playlist)
            .setItems(labels) { _, which ->
                if (which == names.size) showNewPlaylistDialog(video) else addToPlaylist(names[which], video)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showNewPlaylistDialog(video: Video) {
        val input = EditText(this).apply {
            hint = getString(R.string.playlist_name)
            setSingleLine()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.new_playlist)
            .setView(padded(input))
            .setPositiveButton(R.string.create) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) addToPlaylist(name, video)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addToPlaylist(name: String, video: Video) {
        val added = Prefs.addToPlaylist(this, name, video.uri.toString())
        playlists = Prefs.playlists(this)
        Toast.makeText(
            this,
            getString(if (added) R.string.added_to_playlist else R.string.already_in_playlist, name),
            Toast.LENGTH_SHORT,
        ).show()
        render()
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
        val fps = extras.frameRate(video)
        if (fps > 0f) lines += getString(R.string.info_frame_rate, getString(R.string.fps_value, fps.roundToInt()))
        Library.extension(video).takeIf { it.isNotEmpty() }?.let {
            lines += getString(R.string.info_type, it.uppercase())
        }
        if (video.dateModifiedSec > 0L) {
            lines += getString(R.string.info_date, LibraryAdapter.shortDate(this, video.dateModifiedSec * 1000L))
        }
        val played = extras.lastPlayed(video)
        if (played > 0L) {
            lines += getString(
                R.string.info_last_played,
                DateUtils.getRelativeTimeSpanString(played, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
            )
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.properties)
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ---------------------------------------------------------------- rename

    private fun showRenameDialog(video: Video) {
        val extension = Library.extension(video)
        val input = EditText(this).apply {
            setText(Library.titleWithoutExtension(video))
            setSingleLine()
            selectAll()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename)
            .setView(padded(input))
            .setPositiveButton(R.string.rename) { _, _ ->
                val base = input.text.toString().trim()
                if (base.isEmpty() || base.contains('/') || base.startsWith(".")) {
                    toast(R.string.rename_invalid)
                    return@setPositiveButton
                }
                val newName = if (extension.isEmpty()) base else "$base.$extension"
                if (newName != video.title) performRename(video, newName)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        input.requestFocus()
    }

    private fun performRename(video: Video, newName: String) {
        pendingRename = video to newName
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                // Android 11+: ask once for permission to change this file, then rename.
                val request = MediaStore.createWriteRequest(contentResolver, listOf(video.uri))
                renameLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
            }
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                try {
                    pendingRename = null
                    updateDisplayName(video, newName)
                } catch (e: SecurityException) {
                    // Android 10 asks the user before letting the app change a file it didn't create.
                    if (e is RecoverableSecurityException) {
                        pendingRename = video to newName
                        renameLauncher.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
                    } else {
                        toast(R.string.rename_failed)
                    }
                }
            }
            else -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    return
                }
                pendingRename = null
                renameFileDirectly(video, newName)
            }
        }
    }

    /** Android 10+: changing the display name renames the file itself. */
    private fun updateDisplayName(video: Video, newName: String) {
        val values = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, newName) }
        val changed = try {
            contentResolver.update(video.uri, values, null, null) > 0
        } catch (e: SecurityException) {
            // Android 10 may ask for permission first; performRename handles that.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) throw e
            false
        } catch (e: Exception) {
            false
        }
        toast(if (changed) R.string.renamed else R.string.rename_failed)
        if (changed) reload()
    }

    /** Android 9 and older: rename on disk, then let the media index pick up the new name. */
    private fun renameFileDirectly(video: Video, newName: String) {
        val path = video.path
        if (path == null) {
            toast(R.string.rename_failed)
            return
        }
        val from = File(path)
        val to = File(from.parentFile, newName)
        if (to.exists() || !from.renameTo(to)) {
            toast(R.string.rename_failed)
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, newName)
            @Suppress("DEPRECATION")
            put(MediaStore.Video.Media.DATA, to.absolutePath)
        }
        try {
            contentResolver.update(video.uri, values, null, null)
        } catch (e: Exception) {
            MediaScannerConnection.scanFile(this, arrayOf(from.absolutePath, to.absolutePath), null, null)
        }
        toast(R.string.renamed)
        reload()
    }

    // ---------------------------------------------------------------- delete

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
        const val STATE_LOCATION = "location"
    }
}
