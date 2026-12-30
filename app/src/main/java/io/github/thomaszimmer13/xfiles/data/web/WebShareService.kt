package io.github.thomaszimmer13.xfiles.data.web

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.thomaszimmer13.xfiles.MainActivity
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Garde l'accès depuis l'ordinateur ouvert quand on quitte XFiles ou que l'écran s'éteint ; la notification permet d'arrêter. */
class WebShareService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val share by lazy { (application as XFilesApplication).container.webShare }
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.web_title), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        startForeground(ID, notification(share.state.value.address), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        // Écran éteint, un envoi en cours doit aller au bout ; relâchés à l'arrêt, au plus tard après une demi-heure sans visite.
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xfiles:web").apply { setReferenceCounted(false); acquire(MAX_MS) }
        @Suppress("DEPRECATION")
        wifi = getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "xfiles:web")?.apply { setReferenceCounted(false); acquire() }
        scope.launch {
            share.awaitStopped()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) share.stop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        // Service arrêté par Android : le serveur ne doit pas rester ouvert sans que rien ne le montre.
        share.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(address: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, WebShareService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        // Sans le code : il ne se montre pas sur l'écran verrouillé.
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_server)
            .setContentTitle(getString(R.string.web_title))
            .setContentText(getString(R.string.web_notification, address))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.web_stop), stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "ordinateur"
        private const val ID = 10
        private const val ACTION_STOP = "io.github.thomaszimmer13.xfiles.ARRETER_WEB"
        private const val MAX_MS = 12 * 60 * 60 * 1000L

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, WebShareService::class.java)) }
        }
    }
}
