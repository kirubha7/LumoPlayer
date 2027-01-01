package com.pettagam.player.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pettagam.player.R
import com.pettagam.player.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the phone's video server running while casting, even with the screen off or the app in
 * the background, and shows a notification with play/pause and stop. Ends itself when casting stops.
 */
class CastService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.cast_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> CastManager.togglePlay()
            ACTION_STOP -> CastManager.stop()
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, build(CastManager.state.value), type)
        if (!watching) watching = true else return START_NOT_STICKY
        scope.launch {
            CastManager.state.collectLatest { cast ->
                if (cast == null) {
                    ServiceCompat.stopForeground(this@CastService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else if (ContextCompat.checkSelfPermission(this@CastService, android.Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                ) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(cast))
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun build(cast: CastManager.Cast?): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_CAST_REMOTE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun action(name: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, CastService::class.java).setAction(name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val playing = cast?.status?.playing == true
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cast)
            .setContentTitle(cast?.item?.title ?: getString(R.string.cast_title))
            .setContentText(cast?.let { getString(R.string.cast_playing_on, it.device.name) })
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow,
                getString(if (playing) R.string.pause else R.string.play),
                action(ACTION_TOGGLE, 1),
            )
            .addAction(R.drawable.ic_close, getString(R.string.cast_stop), action(ACTION_STOP, 2))
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "cast"
        private const val NOTIFICATION_ID = 4101
        const val ACTION_TOGGLE = "com.pettagam.player.cast.TOGGLE"
        const val ACTION_STOP = "com.pettagam.player.cast.STOP"
    }
}
