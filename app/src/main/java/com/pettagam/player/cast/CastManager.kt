package com.pettagam.player.cast

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import androidx.core.content.ContextCompat
import com.pettagam.player.data.QueueItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The one place that knows about casting: finding TVs, the cast in progress, and its live status.
 * Screens observe [state] and [devices]; every network call runs here, off the main thread.
 */
object CastManager {

    /** The cast in progress. [error] is set when the TV refused or stopped answering. */
    data class Cast(
        val device: CastDevice,
        val item: QueueItem,
        val status: TvStatus? = null,
        val starting: Boolean = true,
        val error: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<Cast?>(null)
    val state: StateFlow<Cast?> = _state.asStateFlow()
    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())
    val devices: StateFlow<List<CastDevice>> = _devices.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private var session: CastSession? = null
    private var server: MediaServer? = null
    private var poller: Job? = null
    private var scanJob: Job? = null

    val isCasting: Boolean get() = _state.value != null

    /** Looks for TVs (DLNA and Chromecast at the same time) and updates [devices]. */
    fun scan(context: Context) {
        if (scanJob?.isActive == true) return
        val app = context.applicationContext
        scanJob = scope.launch {
            _scanning.value = true
            val lock = (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createMulticastLock("pettagam-cast")?.apply { setReferenceCounted(false) }
            try {
                lock?.acquire()
                val dlna = async { runCatching { Dlna.discover() }.getOrDefault(emptyList()) }
                val cast = async { runCatching { Chromecast.discover(app) }.getOrDefault(emptyList()) }
                _devices.value = (cast.await() + dlna.await()).sortedBy { it.name.lowercase() }
            } finally {
                try {
                    lock?.release()
                } catch (_: Exception) {
                }
                _scanning.value = false
            }
        }
    }

    /** Starts casting [item] on [device] from [startMs]. */
    fun start(context: Context, device: CastDevice, item: QueueItem, startMs: Long) {
        val app = context.applicationContext
        stopInternal(sendStop = true)
        _state.value = Cast(device, item)
        ContextCompat.startForegroundService(app, Intent(app, CastService::class.java))
        scope.launch {
            try {
                val s = when (device) {
                    is CastDevice.Dlna -> Dlna.Session(device)
                    is CastDevice.Chromecast -> Chromecast.Session(device)
                }
                session = s
                loadOn(app, s, item, startMs)
                startPolling()
            } catch (e: Exception) {
                _state.value = _state.value?.copy(starting = false, error = e.message ?: "The TV didn't respond")
            }
        }
    }

    /** Plays another video on the TV that is already casting. */
    fun load(context: Context, item: QueueItem, startMs: Long = 0L) {
        val s = session ?: return
        val app = context.applicationContext
        _state.value = _state.value?.copy(item = item, status = null, starting = true, error = null)
        scope.launch {
            try {
                loadOn(app, s, item, startMs)
            } catch (e: Exception) {
                _state.value = _state.value?.copy(starting = false, error = e.message ?: "The TV didn't respond")
            }
        }
    }

    private fun loadOn(context: Context, s: CastSession, item: QueueItem, startMs: Long) {
        val mime = mimeOf(context, item.uri, item.path)
        val srv = server ?: MediaServer(context).also { server = it }
        val url = srv.serve(item.uri, mime)
        s.load(url, mime, item.title, startMs)
        _state.value = _state.value?.copy(starting = false, error = null)
    }

    private fun startPolling() {
        poller?.cancel()
        poller = scope.launch {
            var misses = 0
            while (isActive) {
                val s = session ?: break
                val status = s.status()
                if (status == null) {
                    if (++misses >= 5) {
                        _state.value = _state.value?.copy(error = "Lost the connection to the TV")
                    }
                } else {
                    misses = 0
                    _state.value = _state.value?.copy(status = status, error = null)
                }
                delay(1000L)
            }
        }
    }

    fun togglePlay() {
        val playing = _state.value?.status?.playing ?: return
        command { if (playing) it.pause() else it.play() }
        _state.value = _state.value?.let { c -> c.copy(status = c.status?.copy(playing = !playing)) }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        command { it.seek(target) }
        _state.value = _state.value?.let { c -> c.copy(status = c.status?.copy(positionMs = target)) }
    }

    fun seekBy(deltaMs: Long) {
        val status = _state.value?.status ?: return
        val max = if (status.durationMs > 0) status.durationMs else Long.MAX_VALUE
        seekTo((status.positionMs + deltaMs).coerceIn(0L, max))
    }

    fun setVolume(level: Float) {
        command { it.setVolume(level) }
        _state.value = _state.value?.let { c -> c.copy(status = c.status?.copy(volume = level)) }
    }

    private fun command(action: (CastSession) -> Unit) {
        val s = session ?: return
        scope.launch {
            try {
                action(s)
            } catch (_: Exception) {
            }
        }
    }

    /** Stops casting. Returns where the TV had got to, so the phone can carry on from there. */
    fun stop(): Long {
        val position = _state.value?.status?.positionMs ?: 0L
        stopInternal(sendStop = true)
        return position
    }

    private fun stopInternal(sendStop: Boolean) {
        poller?.cancel()
        poller = null
        val s = session
        session = null
        val srv = server
        server = null
        _state.value = null
        if (s != null || srv != null) {
            scope.launch {
                if (sendStop) s?.stop()
                srv?.stop()
            }
        }
    }

    private fun mimeOf(context: Context, uri: Uri, path: String?): String {
        context.contentResolver.getType(uri)?.takeIf { it.startsWith("video/") || it.startsWith("audio/") }?.let { return it }
        return when ((path ?: uri.lastPathSegment.orEmpty()).substringAfterLast('.', "").lowercase()) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            else -> "video/mp4"
        }
    }
}
