package com.pettagam.player.player

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pettagam.player.cast.CastDevice
import com.pettagam.player.cast.CastManager
import com.pettagam.player.cast.CastSheet
import com.pettagam.player.cast.CastThumbs
import kotlinx.coroutines.launch
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pettagam.player.R
import com.pettagam.player.data.PlayQueue
import com.pettagam.player.data.Prefs
import com.pettagam.player.data.QueueItem
import com.pettagam.player.ui.LevelIndicator
import com.pettagam.player.util.formatDuration
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The video player screen.
 *
 * Touch controls:
 *  - tap: show or hide the controls
 *  - double tap left / right: jump 10 seconds back / forward; double tap centre: play or pause
 *  - swipe sideways: seek
 *  - swipe up or down on the left half: brightness; on the right half: volume
 *  - pinch: zoom
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private enum class Gesture { NONE, SEEK, BRIGHTNESS, VOLUME }

    private class TrackOption(val label: String, val group: Tracks.Group?, val trackIndex: Int)

    // ---- views
    private lateinit var playerView: PlayerView
    private lateinit var gestureLayer: View
    private lateinit var controls: View
    private lateinit var topBar: View
    private lateinit var centerControls: View
    private lateinit var bottomBar: View
    private lateinit var titleText: TextView
    private lateinit var positionText: TextView
    private lateinit var durationText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnPrev: ImageButton
    private lateinit var btnNext: ImageButton
    private lateinit var btnMore: ImageButton
    private lateinit var btnUnlock: ImageButton
    private lateinit var btnSpeed: TextView
    private lateinit var btnAb: TextView
    private lateinit var infoText: TextView
    private lateinit var brightnessLevel: LevelIndicator
    private lateinit var volumeLevel: LevelIndicator

    // ---- player
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    // ---- what to play, and where to (re)start after the player is rebuilt
    private var queue: List<QueueItem> = emptyList()
    private val addedSubtitles = HashMap<Int, ArrayList<MediaItem.SubtitleConfiguration>>()
    private val skipSidecarFor = HashSet<Int>()
    private var startIndex = 0
    private var startPositionMs = C.TIME_UNSET
    private var playWhenReady = true
    private var trackParameters: TrackSelectionParameters? = null

    // ---- options
    private var speed = 1f
    private var repeatMode = Player.REPEAT_MODE_OFF
    private var pauseAtEnd = false
    private var softwareDecoder = false
    private var resizeIndex = 0
    private var zoom = 1f

    // ---- screen state
    private var locked = false
    private var inPip = false
    private var pipSupported = false
    private var userChoseOrientation = false
    private var scrubbing = false
    private var abStartMs = C.TIME_UNSET
    private var abEndMs = C.TIME_UNSET

    // ---- resume bookkeeping
    private var currentKey: String? = null
    private var lastPositionMs = 0L
    private var lastDurationMs = 0L

    // ---- gesture state
    private var gesture = Gesture.NONE
    private var pinched = false
    private var gestureStartPositionMs = 0L
    private var gestureSeekTargetMs = 0L
    private var gestureStartBrightness = 0.5f
    private var gestureStartVolume = 0
    private var gestureVolumeStep = 0
    private var lastBrightnessSet = -1f

    private val handler = Handler(Looper.getMainLooper())
    private val hideControls = Runnable { setControlsVisible(false) }
    private val hideInfo = Runnable { infoText.visibility = View.GONE }
    private val hideUnlock = Runnable { btnUnlock.visibility = View.GONE }
    private val sleepNow = Runnable {
        player?.pause()
        toast(getString(R.string.sleep_timer_done))
    }
    private val progressTick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500L)
        }
    }

    private val subtitlePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) addSubtitleFile(uri)
        }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        bindViews()
        setUpWindow()

        if (!loadQueue(intent, savedInstanceState)) {
            toast(getString(R.string.nothing_to_play))
            finish()
            return
        }

        pipSupported = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        softwareDecoder = Prefs.softwareDecoder(this)
        seekStepMs = Prefs.seekStepSeconds(this) * 1000L
        resizeIndex = Prefs.resizeMode(this).coerceIn(0, RESIZE_MODES.size - 1)
        playerView.resizeMode = RESIZE_MODES[resizeIndex]
        applySubtitleSize()

        setUpButtons()
        setUpGestures()
        setUpCast()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (locked && !remoteShown) showUnlockButton() else finish()
            }
        })
    }

    override fun onStart() {
        super.onStart()
        // While a TV is playing, this screen is its remote; the phone's own player stays off.
        if (queue.isNotEmpty()) {
            if (CastManager.isCasting) enterRemote() else initPlayer()
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onPause() {
        super.onPause()
        persistPosition()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
        // Coming back later should not start blasting audio on its own.
        playWhenReady = false
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        releasePlayer()
        if (!loadQueue(intent, null)) return
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            if (CastManager.isCasting) enterRemote() else initPlayer()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val p = player
        outState.putInt(STATE_INDEX, p?.currentMediaItemIndex ?: startIndex)
        outState.putLong(STATE_POSITION, p?.currentPosition ?: startPositionMs)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Dialogs bring the system bars back; hide them again when we regain focus.
        if (hasFocus) hideSystemBars()
    }

    // ================================================================ setup

    private fun bindViews() {
        playerView = findViewById(R.id.playerView)
        gestureLayer = findViewById(R.id.gestureLayer)
        controls = findViewById(R.id.controls)
        topBar = findViewById(R.id.topBar)
        centerControls = findViewById(R.id.centerControls)
        bottomBar = findViewById(R.id.bottomBar)
        titleText = findViewById(R.id.titleText)
        positionText = findViewById(R.id.positionText)
        durationText = findViewById(R.id.durationText)
        seekBar = findViewById(R.id.seekBar)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnMore = findViewById(R.id.btnMore)
        btnUnlock = findViewById(R.id.btnUnlock)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnAb = findViewById(R.id.btnAb)
        infoText = findViewById(R.id.infoText)
        brightnessLevel = findViewById(R.id.brightnessLevel)
        volumeLevel = findViewById(R.id.volumeLevel)
        brightnessLevel.setIcons(R.drawable.ic_brightness_low, R.drawable.ic_brightness_low, R.drawable.ic_brightness_medium, R.drawable.ic_brightness_high)
        brightnessLevel.contentDescription = getString(R.string.brightness)
        volumeLevel.setIcons(R.drawable.ic_volume_off, R.drawable.ic_volume_mute, R.drawable.ic_volume_down, R.drawable.ic_volume_up)
        volumeLevel.contentDescription = getString(R.string.volume)
    }

    private fun setUpWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Let the video use the area next to a camera notch.
            val attrs = window.attributes
            attrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attrs
        }
        // ...but keep the buttons clear of the notch.
        ViewCompat.setOnApplyWindowInsetsListener(controls) { view, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            view.setPadding(cutout.left, cutout.top, cutout.right, cutout.bottom)
            insets
        }
        val savedBrightness = Prefs.brightness(this)
        if (savedBrightness > 0f) setWindowBrightness(savedBrightness)
        hideSystemBars()
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    /** Works out what to play from the launching intent. Returns false if there is nothing. */
    private fun loadQueue(intent: Intent, savedState: Bundle?): Boolean {
        val fromLibrary = intent.getBooleanExtra(EXTRA_FROM_LIBRARY, false)
        val casting = CastManager.state.value?.item
        if (intent.getBooleanExtra(EXTRA_CAST_REMOTE, false) && casting != null) {
            // Opened from the mini controller or the notification: show the remote for the TV's video.
            queue = listOf(casting)
            startIndex = 0
        } else if (fromLibrary && PlayQueue.items.isNotEmpty()) {
            queue = PlayQueue.items
            startIndex = PlayQueue.startIndex
        } else {
            // Opened from another app ("Open with"), a link, or restored after the app was killed.
            val uri = intent.data ?: return false
            queue = listOf(QueueItem(uri, displayName(uri), null))
            startIndex = 0
        }
        startPositionMs = C.TIME_UNSET
        if (savedState != null) {
            startIndex = savedState.getInt(STATE_INDEX, startIndex)
            startPositionMs = savedState.getLong(STATE_POSITION, C.TIME_UNSET)
        }
        startIndex = startIndex.coerceIn(0, queue.size - 1)

        addedSubtitles.clear()
        skipSidecarFor.clear()
        trackParameters = null
        playWhenReady = true
        currentKey = null
        clearAbRepeat()
        return true
    }

    // ================================================================ casting to a TV

    /** How far a double tap jumps; set in Settings → Video. */
    private var seekStepMs = DEFAULT_SEEK_STEP_MS

    private var remoteShown = false
    private var remoteSeeking = false
    private var lastTvPositionMs = 0L
    private var lastTvDurationMs = 0L
    private val castRemote: View by lazy { findViewById(R.id.castRemote) }

    private fun setUpCast() {
        findViewById<View>(R.id.btnCast).setOnClickListener {
            CastSheet.show(this) { device -> startCast(device) }
        }
        findViewById<View>(R.id.castPosterFrame).clipToOutline = true
        findViewById<View>(R.id.castBack).setOnClickListener { finish() }
        findViewById<View>(R.id.castDevices).setOnClickListener {
            CastSheet.show(this) { device ->
                val item = CastManager.state.value?.item ?: queue.getOrNull(startIndex) ?: return@show
                CastManager.start(this, device, item, lastTvPositionMs)
            }
        }
        findViewById<View>(R.id.castPlayPause).setOnClickListener { CastManager.togglePlay() }
        findViewById<View>(R.id.castReplay).setOnClickListener { CastManager.seekBy(-seekStepMs) }
        findViewById<View>(R.id.castForward).setOnClickListener { CastManager.seekBy(seekStepMs) }
        findViewById<View>(R.id.castStop).setOnClickListener { CastManager.stop() } // the collector below returns to the phone
        findViewById<View>(R.id.castVolume).setOnClickListener { showCastVolume() }
        findViewById<SeekBar>(R.id.castSeek).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && lastTvDurationMs > 0) {
                    findViewById<TextView>(R.id.castPosition).text = formatDuration(lastTvDurationMs * progress / 1000L)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                remoteSeeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                remoteSeeking = false
                if (lastTvDurationMs > 0) CastManager.seekTo(lastTvDurationMs * bar.progress / 1000L)
            }
        })
        // Keep the remote clear of the camera cut-out and status bar area.
        ViewCompat.setOnApplyWindowInsetsListener(castRemote) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                CastManager.state.collect { cast ->
                    if (cast == null) {
                        if (remoteShown) leaveRemote()
                    } else if (remoteShown) {
                        bindRemote(cast)
                    }
                }
            }
        }
    }

    /** Sends the video on screen to [device], from where the phone had got to. */
    private fun startCast(device: CastDevice) {
        val p = player
        val index = p?.currentMediaItemIndex ?: startIndex
        val item = queue.getOrNull(index) ?: return
        val position = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
        releasePlayer()
        startIndex = index
        lastTvPositionMs = position
        CastManager.start(this, device, item, position)
        showRemote()
    }

    /** Opening a video while a TV is casting plays it on the TV. */
    private fun enterRemote() {
        val cast = CastManager.state.value ?: return
        val item = queue.getOrNull(startIndex) ?: return
        releasePlayer()
        if (cast.item.uri != item.uri) {
            CastManager.load(this, item, Prefs.position(this, item.uri.toString()))
            Prefs.markPlayed(this, item.uri.toString())
        }
        showRemote()
    }

    private fun showRemote() {
        remoteShown = true
        handler.removeCallbacks(progressTick)
        castRemote.visibility = View.VISIBLE
        CastManager.state.value?.let(::bindRemote)
    }

    private fun bindRemote(cast: CastManager.Cast) {
        findViewById<TextView>(R.id.castTitle).text = cast.item.title
        findViewById<TextView>(R.id.castDeviceName).text = cast.device.name
        CastThumbs.load(lifecycleScope, findViewById(R.id.castPoster), cast.item.uri)
        val message = findViewById<TextView>(R.id.castMessage)
        val text = cast.error ?: if (cast.starting) getString(R.string.cast_connecting, cast.device.name) else null
        message.text = text
        message.visibility = if (text == null) View.GONE else View.VISIBLE

        val status = cast.status
        val busy = cast.starting || status == null || status.buffering
        findViewById<View>(R.id.castBusy).visibility = if (busy && cast.error == null) View.VISIBLE else View.GONE
        val playing = status?.playing == true
        findViewById<ImageButton>(R.id.castPlayPause).apply {
            setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow)
            contentDescription = getString(if (playing) R.string.pause else R.string.play)
        }
        if (status != null) {
            lastTvPositionMs = status.positionMs
            if (status.durationMs > 0) lastTvDurationMs = status.durationMs
            if (!remoteSeeking) {
                findViewById<SeekBar>(R.id.castSeek).progress =
                    if (lastTvDurationMs > 0) (status.positionMs * 1000L / lastTvDurationMs).toInt().coerceIn(0, 1000) else 0
                findViewById<TextView>(R.id.castPosition).text = formatDuration(status.positionMs)
            }
            findViewById<TextView>(R.id.castDuration).text = if (lastTvDurationMs > 0) formatDuration(lastTvDurationMs) else ""
            // Remember the TV's position, so the video resumes from there later.
            if (status.positionMs > 0) {
                Prefs.savePosition(this, cast.item.uri.toString(), status.positionMs, lastTvDurationMs)
            }
        }
    }

    /** Casting ended: carry on here, paused, from where the TV stopped. */
    private fun leaveRemote() {
        remoteShown = false
        castRemote.visibility = View.GONE
        startPositionMs = lastTvPositionMs
        playWhenReady = false
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) initPlayer()
    }

    private fun showCastVolume() {
        val bar = SeekBar(this).apply {
            max = 100
            progress = ((CastManager.state.value?.status?.volume ?: 0.5f) * 100).toInt()
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad / 2)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar, progress: Int, fromUser: Boolean) = Unit
                override fun onStartTrackingTouch(b: SeekBar) = Unit
                override fun onStopTrackingTouch(b: SeekBar) {
                    CastManager.setVolume(b.progress / 100f)
                }
            })
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cast_volume)
            .setView(bar)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun setUpButtons() {
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnSubtitle).setOnClickListener { showTrackDialog(C.TRACK_TYPE_TEXT) }
        findViewById<View>(R.id.btnAudio).setOnClickListener { showTrackDialog(C.TRACK_TYPE_AUDIO) }
        findViewById<View>(R.id.btnLock).setOnClickListener { setLocked(true) }
        findViewById<View>(R.id.btnRotate).setOnClickListener { rotateScreen() }
        findViewById<View>(R.id.btnResize).setOnClickListener { nextResizeMode() }
        findViewById<View>(R.id.btnPip).setOnClickListener { enterPip() }
        btnMore.setOnClickListener { showMoreMenu() }
        btnUnlock.setOnClickListener { setLocked(false) }
        btnSpeed.setOnClickListener { showSpeedDialog() }
        btnAb.setOnClickListener { stepAbRepeat() }

        btnPlayPause.setOnClickListener {
            togglePlayPause()
            scheduleHideControls()
        }
        btnPrev.setOnClickListener {
            player?.seekToPrevious()
            scheduleHideControls()
        }
        btnNext.setOnClickListener {
            player?.seekToNext()
            scheduleHideControls()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) positionText.text = formatDuration(progress.toLong())
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                scrubbing = true
                handler.removeCallbacks(hideControls)
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                scrubbing = false
                player?.seekTo(bar.progress.toLong())
                scheduleHideControls()
            }
        })
    }

    // ================================================================ player

    private fun initPlayer() {
        if (player != null || queue.isEmpty()) return

        // Hardware decoders first, FFmpeg (software) when the phone can't decode a format.
        // "Software decoder" in the menu flips the priority.
        val renderersFactory = NextRenderersFactory(applicationContext)
            .setExtensionRendererMode(
                if (softwareDecoder) {
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                } else {
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                }
            )
            .setEnableDecoderFallback(true)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(seekStepMs)
            .setSeekForwardIncrementMs(seekStepMs)
            .build()

        trackParameters?.let { exo.trackSelectionParameters = it }
        exo.addListener(listener)
        exo.repeatMode = repeatMode
        exo.setPlaybackSpeed(speed)
        exo.pauseAtEndOfMediaItems = pauseAtEnd
        playerView.player = exo

        val index = startIndex.coerceIn(0, queue.size - 1)
        val key = queue[index].uri.toString()
        var position = startPositionMs
        if (position == C.TIME_UNSET) {
            // First time this video is opened in this session: continue where it was left.
            position = if (Prefs.resumePlayback(this)) Prefs.position(this, key) else 0L
            if (position > 0L) flash(getString(R.string.resumed_from, formatDuration(position)))
        }
        currentKey = key
        Prefs.markPlayed(this, key)
        lastPositionMs = position
        lastDurationMs = 0L
        titleText.text = queue[index].title

        exo.setMediaItems(buildMediaItems(), index, position)
        exo.playWhenReady = playWhenReady
        exo.prepare()

        player = exo
        mediaSession = MediaSession.Builder(this, exo).build()

        val single = queue.size <= 1
        btnPrev.visibility = if (single) View.INVISIBLE else View.VISIBLE
        btnNext.visibility = if (single) View.INVISIBLE else View.VISIBLE

        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
        updatePlayPauseIcon()
        setControlsVisible(!locked && !inPip)
    }

    private fun releasePlayer() {
        val p = player ?: return
        persistPosition()
        startIndex = p.currentMediaItemIndex
        startPositionMs = p.currentPosition.coerceAtLeast(0L)
        playWhenReady = p.playWhenReady
        trackParameters = p.trackSelectionParameters

        handler.removeCallbacks(progressTick)
        mediaSession?.release()
        mediaSession = null
        p.removeListener(listener)
        playerView.player = null
        p.release()
        player = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Rebuilds the player (for a decoder change or after an error) and carries on playing. */
    private fun restartPlayer() {
        if (player == null) return
        releasePlayer()
        playWhenReady = true
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) initPlayer()
    }

    private fun buildMediaItems(): List<MediaItem> {
        // Checking for subtitle files touches the disk; skip it for very large folders.
        val checkAllSidecars = queue.size <= 300
        return queue.mapIndexed { index, item ->
            val subtitles = ArrayList<MediaItem.SubtitleConfiguration>()
            if ((checkAllSidecars || index == startIndex) && index !in skipSidecarFor) {
                subtitles += sidecarSubtitles(item.path)
            }
            addedSubtitles[index]?.let { subtitles += it }
            MediaItem.Builder()
                .setUri(item.uri)
                .setMediaId(item.uri.toString())
                .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
                .setSubtitleConfigurations(subtitles)
                .build()
        }
    }

    /** "movie.mkv" automatically picks up "movie.srt" from the same folder, when readable. */
    private fun sidecarSubtitles(videoPath: String?): List<MediaItem.SubtitleConfiguration> {
        if (videoPath == null) return emptyList()
        val base = videoPath.substringBeforeLast('.', videoPath)
        val found = ArrayList<MediaItem.SubtitleConfiguration>()
        for ((extension, mimeType) in SUBTITLE_TYPES) {
            val file = File("$base.$extension")
            val readable = try {
                file.isFile && file.canRead()
            } catch (e: SecurityException) {
                false
            }
            if (readable) {
                found += MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
                    .setMimeType(mimeType)
                    .setLabel(file.name)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
            }
        }
        return found
    }

    private val listener = object : Player.Listener {

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayPauseIcon()
            if (isPlaying) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                scheduleHideControls()
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                handler.removeCallbacks(hideControls)
            }
            updatePipParams()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            updatePlayPauseIcon()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updatePlayPauseIcon()
            updateProgress()
            if (playbackState == Player.STATE_ENDED) {
                currentKey?.let {
                    Prefs.clearPosition(this@PlayerActivity, it)
                    Prefs.markFinished(this@PlayerActivity, it)
                }
                // Last video finished: go back to the list, like MX Player does.
                if (!inPip) finish()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val newKey = mediaItem?.mediaId
            val oldKey = currentKey
            if (oldKey != null && oldKey != newKey) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    // Played to the end.
                    Prefs.clearPosition(this@PlayerActivity, oldKey)
                    Prefs.markFinished(this@PlayerActivity, oldKey)
                } else {
                    Prefs.savePosition(this@PlayerActivity, oldKey, lastPositionMs, lastDurationMs)
                }
            }
            val movedToOtherVideo = oldKey != newKey
            currentKey = newKey
            titleText.text = mediaItem?.mediaMetadata?.title ?: ""

            if (movedToOtherVideo) {
                newKey?.let { Prefs.markPlayed(this@PlayerActivity, it) }
                lastPositionMs = 0L
                lastDurationMs = 0L
                clearAbRepeat()
                setZoom(1f)
                val p = player
                if (p != null && newKey != null &&
                    (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
                ) {
                    val saved = Prefs.position(this@PlayerActivity, newKey)
                    if (saved > 0L) {
                        p.seekTo(saved)
                        flash(getString(R.string.resumed_from, formatDuration(saved)))
                    }
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0 && !userChoseOrientation && !inPip) {
                val displayWidth = videoSize.width * videoSize.pixelWidthHeightRatio
                requestedOrientation = if (displayWidth >= videoSize.height) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            }
            updatePipParams()
        }

        override fun onPlayerError(error: PlaybackException) {
            handlePlayerError(error)
        }
    }

    private fun handlePlayerError(error: PlaybackException) {
        val p = player ?: return
        val index = p.currentMediaItemIndex

        // A hardware decoder gave up: retry this video with the software decoder.
        val decoderError = error.errorCode in 4000..4999
        if (decoderError && !softwareDecoder) {
            softwareDecoder = true
            flash(getString(R.string.switching_to_software))
            handler.post { restartPlayer() }
            return
        }

        // An automatically attached subtitle file could not be read: retry without it.
        val ioError = error.errorCode in 2000..2999
        if (ioError && index !in skipSidecarFor && sidecarSubtitles(queue.getOrNull(index)?.path).isNotEmpty()) {
            skipSidecarFor += index
            handler.post { restartPlayer() }
            return
        }

        if (isFinishing || isDestroyed) return
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cant_play)
            .setMessage(getString(R.string.cant_play_detail, error.errorCodeName))
            .setCancelable(false)
            .setNegativeButton(R.string.close) { _, _ -> finish() }
        if (p.hasNextMediaItem()) {
            builder.setPositiveButton(R.string.play_next) { _, _ ->
                player?.let {
                    it.seekToNextMediaItem()
                    it.prepare()
                    it.play()
                }
            }
        }
        builder.show()
    }

    private fun persistPosition() {
        val p = player ?: return
        val key = p.currentMediaItem?.mediaId ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            Prefs.clearPosition(this, key)
            Prefs.markFinished(this, key)
        } else {
            val duration = p.duration
            Prefs.savePosition(this, key, p.currentPosition, if (duration == C.TIME_UNSET) 0L else duration)
        }
    }

    private fun togglePlayPause() {
        val p = player ?: return
        when {
            p.playbackState == Player.STATE_IDLE -> {
                p.prepare()
                p.play()
            }
            p.playbackState == Player.STATE_ENDED -> {
                p.seekTo(0L)
                p.play()
            }
            p.playWhenReady -> p.pause()
            else -> p.play()
        }
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val duration = p.duration
        var target = p.currentPosition + deltaMs
        if (target < 0L) target = 0L
        if (duration != C.TIME_UNSET && target > duration) target = duration
        p.seekTo(target)
        val sign = if (deltaMs < 0L) "−" else "+"
        flash("$sign${abs(deltaMs) / 1000L}s\n${formatDuration(target)}")
    }

    // ================================================================ controls on screen

    private fun updatePlayPauseIcon() {
        val p = player
        val showPause = p != null && p.playWhenReady &&
            p.playbackState != Player.STATE_ENDED && p.playbackState != Player.STATE_IDLE
        btnPlayPause.setImageResource(if (showPause) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun updateProgress() {
        val p = player ?: return
        val position = p.currentPosition.coerceAtLeast(0L)
        val rawDuration = p.duration
        val duration = if (rawDuration == C.TIME_UNSET || rawDuration < 0L) 0L else rawDuration

        if (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING) {
            lastPositionMs = position
            lastDurationMs = duration
        }

        seekBar.max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        seekBar.secondaryProgress = p.bufferedPosition.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        durationText.text = formatDuration(duration)
        if (!scrubbing) {
            seekBar.progress = position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            positionText.text = formatDuration(position)
        }

        // A-B repeat: jump back to A when playback reaches B.
        if (abStartMs != C.TIME_UNSET && abEndMs != C.TIME_UNSET && position >= abEndMs) {
            p.seekTo(abStartMs)
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        val show = visible && !locked && !inPip
        val visibility = if (show) View.VISIBLE else View.GONE
        topBar.visibility = visibility
        centerControls.visibility = visibility
        bottomBar.visibility = visibility
        handler.removeCallbacks(hideControls)
        if (show) {
            updateProgress()
            scheduleHideControls()
        }
    }

    private fun controlsVisible(): Boolean = topBar.visibility == View.VISIBLE

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControls)
        if (player?.isPlaying == true && !scrubbing) {
            handler.postDelayed(hideControls, CONTROLS_TIMEOUT_MS)
        }
    }

    /** Shows a short message in the middle of the screen (seek amount, brightness, ...). */
    private fun flash(text: String, stayMs: Long = 1200L) {
        if (inPip) return
        infoText.text = text
        infoText.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, stayMs)
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun setLocked(value: Boolean) {
        locked = value
        if (value) {
            setControlsVisible(false)
            showUnlockButton()
            flash(getString(R.string.screen_locked))
        } else {
            handler.removeCallbacks(hideUnlock)
            btnUnlock.visibility = View.GONE
            setControlsVisible(true)
        }
    }

    private fun showUnlockButton() {
        btnUnlock.visibility = View.VISIBLE
        handler.removeCallbacks(hideUnlock)
        handler.postDelayed(hideUnlock, 3000L)
    }

    private fun rotateScreen() {
        userChoseOrientation = true
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        scheduleHideControls()
    }

    private fun nextResizeMode() {
        resizeIndex = (resizeIndex + 1) % RESIZE_MODES.size
        playerView.resizeMode = RESIZE_MODES[resizeIndex]
        Prefs.setResizeMode(this, resizeIndex)
        setZoom(1f)
        flash(getString(RESIZE_NAMES[resizeIndex]))
        scheduleHideControls()
    }

    private fun setZoom(value: Float) {
        zoom = value.coerceIn(0.5f, 4f)
        // Scaling Media3's content frame zooms the video without re-creating the surface.
        val frame: View? = playerView.findViewById(androidx.media3.ui.R.id.exo_content_frame)
        frame?.scaleX = zoom
        frame?.scaleY = zoom
    }

    private fun applySubtitleSize() {
        val index = Prefs.subtitleSize(this).coerceIn(0, SUBTITLE_SIZES.size - 1)
        playerView.subtitleView?.setFractionalTextSize(SUBTITLE_SIZES[index])
    }

    // ================================================================ gestures

    private fun setUpGestures() {
        val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val edge = 40f * resources.displayMetrics.density

        val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {

            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) showUnlockButton() else setControlsVisible(!controlsVisible())
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val width = gestureLayer.width
                when {
                    e.x < width * 0.35f -> seekBy(-seekStepMs)
                    e.x > width * 0.65f -> seekBy(seekStepMs)
                    else -> togglePlayPause()
                }
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                if (locked || pinched || e1 == null || e2.pointerCount > 1) return false
                val width = gestureLayer.width.toFloat()
                val height = gestureLayer.height.toFloat()
                if (width <= 0f || height <= 0f) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y

                if (gesture == Gesture.NONE) {
                    // Leave the screen edges to Android's own swipe gestures.
                    if (e1.y < edge || e1.y > height - edge) return false
                    if (abs(dx) > abs(dy)) {
                        val p = player ?: return false
                        gesture = Gesture.SEEK
                        gestureStartPositionMs = p.currentPosition
                        gestureSeekTargetMs = gestureStartPositionMs
                    } else if (e1.x < width / 2f) {
                        gesture = Gesture.BRIGHTNESS
                        gestureStartBrightness = currentBrightness()
                    } else {
                        gesture = Gesture.VOLUME
                        gestureStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        gestureVolumeStep = gestureStartVolume
                    }
                }

                when (gesture) {
                    Gesture.SEEK -> {
                        val p = player ?: return true
                        val rawDuration = p.duration
                        val duration = if (rawDuration == C.TIME_UNSET) 0L else rawDuration
                        // A full-width swipe covers the whole video, but at most 10 minutes.
                        val range = if (duration > 0L) duration.coerceIn(60_000L, 600_000L) else 120_000L
                        val delta = (dx / width * range).toLong()
                        var target = gestureStartPositionMs + delta
                        if (target < 0L) target = 0L
                        if (duration > 0L && target > duration) target = duration
                        gestureSeekTargetMs = target
                        val moved = target - gestureStartPositionMs
                        val sign = if (moved < 0L) "−" else "+"
                        flash("${formatDuration(target)}\n[$sign${formatDuration(abs(moved))}]", 3000L)
                    }
                    Gesture.BRIGHTNESS -> {
                        val value = (gestureStartBrightness - dy / (height * 0.8f)).coerceIn(0.01f, 1f)
                        // Changing the window's brightness is costly; skip changes too small to see.
                        if (abs(value - lastBrightnessSet) >= 0.004f) {
                            setWindowBrightness(value)
                            lastBrightnessSet = value
                        }
                        if (volumeLevel.visibility == View.VISIBLE) volumeLevel.hideNow()
                        brightnessLevel.show(value)
                    }
                    Gesture.VOLUME -> {
                        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        // The bar follows the finger smoothly; Android's volume has only about 15
                        // steps, so the system volume changes only when the nearest step changes.
                        val level = if (max > 0) {
                            (gestureStartVolume.toFloat() / max - dy / (height * 0.8f)).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val step = (level * max).roundToInt().coerceIn(0, max)
                        if (step != gestureVolumeStep) {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
                            gestureVolumeStep = step
                        }
                        if (brightnessLevel.visibility == View.VISIBLE) brightnessLevel.hideNow()
                        volumeLevel.show(level)
                    }
                    Gesture.NONE -> Unit
                }
                return true
            }
        })

        val pinch = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    if (locked) return false
                    pinched = true
                    gesture = Gesture.NONE
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    setZoom(zoom * detector.scaleFactor)
                    flash(getString(R.string.zoom_value, (zoom * 100f).roundToInt()))
                    return true
                }
            },
        )

        gestureLayer.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                gesture = Gesture.NONE
                pinched = false
            }
            pinch.onTouchEvent(event)
            taps.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                finishGesture(event.actionMasked == MotionEvent.ACTION_UP)
            }
            true
        }
    }

    private fun finishGesture(completed: Boolean) {
        when (gesture) {
            Gesture.SEEK -> {
                if (completed) player?.seekTo(gestureSeekTargetMs)
                flash(infoText.text.toString(), 400L)
            }
            Gesture.BRIGHTNESS -> {
                Prefs.setBrightness(this, currentBrightness())
                brightnessLevel.hideSoon()
            }
            Gesture.VOLUME -> volumeLevel.hideSoon()
            Gesture.NONE -> Unit
        }
        gesture = Gesture.NONE
    }

    private fun currentBrightness(): Float {
        val chosen = window.attributes.screenBrightness
        if (chosen >= 0f) return chosen
        // Not set by us yet: start from the phone's current brightness.
        return try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (e: Settings.SettingNotFoundException) {
            0.5f
        }.coerceIn(0.01f, 1f)
    }

    private fun setWindowBrightness(value: Float) {
        val attrs = window.attributes
        attrs.screenBrightness = value.coerceIn(0.01f, 1f)
        window.attributes = attrs
    }

    // ================================================================ dialogs and menus

    private fun showSpeedDialog() {
        val labels = SPEEDS.map { speedLabel(it) }.toTypedArray()
        val checked = SPEEDS.indexOfFirst { abs(it - speed) < 0.01f }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.playback_speed)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                speed = SPEEDS[which]
                player?.setPlaybackSpeed(speed)
                btnSpeed.text = speedLabel(speed)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun speedLabel(value: Float): String = value.toString().removeSuffix(".0") + "x"

    /** Lets the user pick the audio track or the subtitle track. */
    private fun showTrackDialog(trackType: Int) {
        val p = player ?: return
        val isText = trackType == C.TRACK_TYPE_TEXT
        val options = ArrayList<TrackOption>()
        var checked = -1

        if (isText) options += TrackOption(getString(R.string.off), null, -1)
        for (group in p.currentTracks.groups) {
            if (group.type != trackType) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                options += TrackOption(trackLabel(group.getTrackFormat(i), trackType, options.size), group, i)
                if (group.isTrackSelected(i)) checked = options.size - 1
            }
        }
        if (isText && checked == -1) checked = 0

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (isText) R.string.subtitles else R.string.audio_track)
            .setNegativeButton(android.R.string.cancel, null)
        if (options.isEmpty()) {
            builder.setMessage(R.string.no_tracks)
        } else {
            val labels = options.map { it.label }.toTypedArray()
            builder.setSingleChoiceItems(labels, checked) { dialog, which ->
                selectTrack(trackType, options[which])
                dialog.dismiss()
            }
        }
        if (isText) {
            builder.setNeutralButton(R.string.open_subtitle_file) { _, _ ->
                try {
                    subtitlePicker.launch(arrayOf("*/*"))
                } catch (e: Exception) {
                    toast(getString(R.string.no_file_picker))
                }
            }
        }
        builder.show()
    }

    private fun selectTrack(trackType: Int, option: TrackOption) {
        val p = player ?: return
        val builder = p.trackSelectionParameters.buildUpon()
        val group = option.group
        if (group == null) {
            builder.setTrackTypeDisabled(trackType, true)
        } else {
            builder.setTrackTypeDisabled(trackType, false)
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
        }
        p.trackSelectionParameters = builder.build()
    }

    private fun trackLabel(format: Format, trackType: Int, number: Int): String {
        val parts = ArrayList<String>()
        format.label?.takeIf { it.isNotBlank() }?.let { parts += it }
        format.language?.takeIf { it.isNotBlank() && it != "und" }?.let { code ->
            val name = Locale.forLanguageTag(code).displayLanguage
            parts += name.ifBlank { code }
        }
        if (trackType == C.TRACK_TYPE_AUDIO) {
            when (format.channelCount) {
                1 -> parts += "Mono"
                2 -> parts += "Stereo"
                6 -> parts += "5.1"
                8 -> parts += "7.1"
            }
            format.sampleMimeType?.let { parts += it.substringAfter('/').uppercase(Locale.US) }
        }
        if (parts.isEmpty()) parts += getString(R.string.track_number, number + 1)
        return parts.joinToString("  •  ")
    }

    private fun addSubtitleFile(uri: Uri) {
        val name = displayName(uri)
        val extension = name.substringAfterLast('.', "").lowercase(Locale.US)
        val mimeType = SUBTITLE_TYPES.firstOrNull { it.first == extension }?.second
        if (mimeType == null) {
            toast(getString(R.string.subtitle_unsupported))
            return
        }
        val config = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(mimeType)
            .setLabel(name)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()

        // The file picker covers this screen, so the player may be stopped right now.
        // Either way the new subtitle becomes part of the item and text tracks get switched on.
        val p = player
        val index = p?.currentMediaItemIndex ?: startIndex
        addedSubtitles.getOrPut(index) { ArrayList() }.add(0, config)

        if (p == null) {
            trackParameters = trackParameters?.buildUpon()
                ?.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                ?.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                ?.build()
        } else {
            val position = p.currentPosition
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
            p.setMediaItems(buildMediaItems(), index, position)
            p.prepare()
        }
        toast(getString(R.string.subtitle_added, name))
    }

    private fun showMoreMenu() {
        handler.removeCallbacks(hideControls)
        val popup = PopupMenu(this, btnMore)
        popup.menuInflater.inflate(R.menu.player_more, popup.menu)

        val repeatName = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> R.string.repeat_one
            Player.REPEAT_MODE_ALL -> R.string.repeat_all
            else -> R.string.repeat_off
        }
        popup.menu.findItem(R.id.more_repeat).title =
            getString(R.string.repeat_with_value, getString(repeatName))
        popup.menu.findItem(R.id.more_decoder).title = getString(
            R.string.decoder_with_value,
            getString(if (softwareDecoder) R.string.decoder_software else R.string.decoder_hardware),
        )
        popup.menu.findItem(R.id.more_auto_pip).isChecked = Prefs.autoPip(this)

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.more_repeat -> cycleRepeatMode()
                R.id.more_sleep -> showSleepTimerDialog()
                R.id.more_decoder -> toggleDecoder()
                R.id.more_subtitle_size -> showSubtitleSizeDialog()
                R.id.more_auto_pip -> {
                    Prefs.setAutoPip(this, !Prefs.autoPip(this))
                    updatePipParams()
                }
                R.id.more_info -> showVideoInfo()
            }
            true
        }
        popup.setOnDismissListener { scheduleHideControls() }
        popup.show()
    }

    private fun cycleRepeatMode() {
        repeatMode = when (repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
        player?.repeatMode = repeatMode
        val name = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> R.string.repeat_one
            Player.REPEAT_MODE_ALL -> R.string.repeat_all
            else -> R.string.repeat_off
        }
        flash(getString(R.string.repeat_with_value, getString(name)))
    }

    private fun toggleDecoder() {
        softwareDecoder = !softwareDecoder
        Prefs.setSoftwareDecoder(this, softwareDecoder)
        flash(getString(if (softwareDecoder) R.string.decoder_software else R.string.decoder_hardware))
        restartPlayer()
    }

    private fun showSleepTimerDialog() {
        val labels = arrayOf(
            getString(R.string.off),
            getString(R.string.minutes_value, 15),
            getString(R.string.minutes_value, 30),
            getString(R.string.minutes_value, 45),
            getString(R.string.minutes_value, 60),
            getString(R.string.sleep_end_of_video),
        )
        val minutes = intArrayOf(0, 15, 30, 45, 60, 0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer)
            .setItems(labels) { _, which ->
                handler.removeCallbacks(sleepNow)
                pauseAtEnd = which == labels.size - 1
                player?.pauseAtEndOfMediaItems = pauseAtEnd
                if (minutes[which] > 0) {
                    handler.postDelayed(sleepNow, minutes[which] * 60_000L)
                }
                flash(getString(R.string.sleep_timer_set, labels[which]))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSubtitleSizeDialog() {
        val labels = arrayOf(
            getString(R.string.size_small),
            getString(R.string.size_normal),
            getString(R.string.size_large),
            getString(R.string.size_extra_large),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtitle_size)
            .setSingleChoiceItems(labels, Prefs.subtitleSize(this)) { dialog, which ->
                Prefs.setSubtitleSize(this, which)
                applySubtitleSize()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showVideoInfo() {
        val p = player ?: return
        val item = queue.getOrNull(p.currentMediaItemIndex)
        val lines = ArrayList<String>()
        lines += getString(R.string.info_file, item?.title ?: titleText.text.toString())
        item?.path?.let { lines += getString(R.string.info_location, it.substringBeforeLast('/')) }
        val duration = p.duration
        if (duration != C.TIME_UNSET && duration > 0L) {
            lines += getString(R.string.info_length, formatDuration(duration))
        }
        p.videoFormat?.let { video ->
            if (video.width > 0 && video.height > 0) {
                lines += getString(R.string.info_resolution, "${video.width}×${video.height}")
            }
            val codec = video.sampleMimeType?.substringAfter('/')?.uppercase(Locale.US)
            val fps = if (video.frameRate > 0f) "  •  ${video.frameRate.roundToInt()} fps" else ""
            if (codec != null) lines += getString(R.string.info_video, codec + fps)
        }
        p.audioFormat?.let { audio ->
            val codec = audio.sampleMimeType?.substringAfter('/')?.uppercase(Locale.US)
            val channels = if (audio.channelCount > 0) "  •  ${audio.channelCount} ch" else ""
            val rate = if (audio.sampleRate > 0) "  •  ${audio.sampleRate} Hz" else ""
            if (codec != null) lines += getString(R.string.info_audio, codec + channels + rate)
        }
        lines += getString(
            R.string.info_decoder,
            getString(if (softwareDecoder) R.string.decoder_software else R.string.decoder_hardware),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.properties)
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ================================================================ A-B repeat

    private fun stepAbRepeat() {
        val p = player ?: return
        val position = p.currentPosition
        when {
            abStartMs == C.TIME_UNSET -> {
                abStartMs = position
                btnAb.setText(R.string.ab_a_set)
                flash(getString(R.string.ab_point_a, formatDuration(position)))
            }
            abEndMs == C.TIME_UNSET -> {
                if (position > abStartMs + 1000L) {
                    abEndMs = position
                    btnAb.setText(R.string.ab_on)
                    flash(getString(R.string.ab_point_b, formatDuration(position)))
                    p.seekTo(abStartMs)
                } else {
                    flash(getString(R.string.ab_too_short))
                }
            }
            else -> {
                clearAbRepeat()
                flash(getString(R.string.ab_cleared))
            }
        }
        scheduleHideControls()
    }

    private fun clearAbRepeat() {
        abStartMs = C.TIME_UNSET
        abEndMs = C.TIME_UNSET
        btnAb.setText(R.string.ab_off)
    }

    // ================================================================ picture-in-picture

    private fun buildPipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        val size = player?.videoSize
        if (size != null && size.width > 0 && size.height > 0) {
            // Android only accepts shapes between 1:2.39 and 2.39:1.
            val ratio = size.width.toFloat() / size.height.toFloat()
            builder.setAspectRatio(
                when {
                    ratio > 2.39f -> Rational(239, 100)
                    ratio < 1f / 2.39f -> Rational(100, 239)
                    else -> Rational(size.width, size.height)
                }
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+: slide into a floating window when the user goes Home while playing.
            builder.setAutoEnterEnabled(Prefs.autoPip(this) && player?.isPlaying == true && !locked)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (!pipSupported) return
        try {
            setPictureInPictureParams(buildPipParams())
        } catch (e: RuntimeException) {
            // Some devices report the feature but reject the call; PiP just stays unavailable.
        }
    }

    private fun enterPip() {
        if (!pipSupported) {
            toast(getString(R.string.pip_unsupported))
            return
        }
        setControlsVisible(false)
        try {
            enterPictureInPictureMode(buildPipParams())
        } catch (e: RuntimeException) {
            toast(getString(R.string.pip_unsupported))
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Before Android 12 there is no auto-enter flag, so do it by hand.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !remoteShown &&
            pipSupported && Prefs.autoPip(this) && player?.isPlaying == true && !locked
        ) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            setControlsVisible(false)
            infoText.visibility = View.GONE
            brightnessLevel.hideNow()
            volumeLevel.hideNow()
            btnUnlock.visibility = View.GONE
        } else if (lifecycle.currentState == Lifecycle.State.CREATED) {
            // The floating window was closed with its X button (the activity is already stopped).
            finish()
        } else {
            setControlsVisible(true)
        }
    }

    // ================================================================ helpers

    /** File name for a content:// or file:// address, used as the title. */
    private fun displayName(uri: Uri): String {
        if (uri.scheme == "content") {
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val name: String? = cursor.getString(0)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
            } catch (e: Exception) {
                // Some apps don't answer this query; fall back to the address itself.
            }
        }
        return uri.lastPathSegment ?: uri.toString()
    }

    companion object {
        const val EXTRA_FROM_LIBRARY = "com.pettagam.player.FROM_LIBRARY"
        /** Open as the remote for the video that is casting. */
        const val EXTRA_CAST_REMOTE = "com.pettagam.player.CAST_REMOTE"

        private const val STATE_INDEX = "index"
        private const val STATE_POSITION = "position"
        private const val DEFAULT_SEEK_STEP_MS = 10_000L
        private const val CONTROLS_TIMEOUT_MS = 4_000L

        private val SPEEDS = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f, 4f)

        private val RESIZE_MODES = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        )
        private val RESIZE_NAMES = intArrayOf(
            R.string.resize_fit,
            R.string.resize_stretch,
            R.string.resize_crop,
        )

        private val SUBTITLE_SIZES = floatArrayOf(0.04f, 0.0533f, 0.07f, 0.09f)

        private val SUBTITLE_TYPES = listOf(
            "srt" to MimeTypes.APPLICATION_SUBRIP,
            "ass" to MimeTypes.TEXT_SSA,
            "ssa" to MimeTypes.TEXT_SSA,
            "vtt" to MimeTypes.TEXT_VTT,
        )
    }
}
