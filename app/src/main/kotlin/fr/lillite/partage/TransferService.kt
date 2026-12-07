package fr.lillite.partage

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the engines alive with the screen off. Holds a CPU wake lock and a
 * Wi-Fi lock only while something is actually downloading.
 */
class TransferService : LifecycleService() {
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock
    /** Transfers paused by the "Wi-Fi only" rule, resumed when Wi-Fi comes back. */
    private val autoPaused = mutableSetOf<Pair<fr.lillite.partage.core.NetworkId, String>>()

    override fun onCreate() {
        super.onCreate()
        val app = application as PartageApp
        channel()
        ServiceCompat.startForeground(this, ID, build("Démarrage des réseaux…"),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "partage:transferts")
        @Suppress("DEPRECATION")
        wifi = getSystemService(WifiManager::class.java).createWifiLock(
            if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "partage:wifi")
        lifecycleScope.launch {
            app.engines.start()
            while (isActive) {
                update(app)
                delay(2000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            (application as PartageApp).engines.stop()
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (wake.isHeld) wake.release()
        if (wifi.isHeld) wifi.release()
        (application as PartageApp).engines.stop()
        super.onDestroy()
    }

    private fun update(app: PartageApp) {
        val list = app.engines.transfers.value
        val active = list.filter { it.state in ACTIVE }
        val wifiOnlyBlocked = app.prefs.settings.value.wifiOnly && app.link.value == Link.MOBILE
        if (wifiOnlyBlocked) active.forEach { app.engines.engineFor(it).pause(it.id); autoPaused += it.network to it.id }
        if (!wifiOnlyBlocked && autoPaused.isNotEmpty()) {
            list.filter { (it.network to it.id) in autoPaused }.forEach { app.engines.engineFor(it).resume(it.id) }
            autoPaused.clear()
        }
        val busy = active.isNotEmpty() && !wifiOnlyBlocked
        if (busy && !wake.isHeld) wake.acquire(6 * 3600_000L)
        if (!busy && wake.isHeld) wake.release()
        if (busy && app.link.value == Link.WIFI && !wifi.isHeld) wifi.acquire()
        if ((!busy || app.link.value != Link.WIFI) && wifi.isHeld) wifi.release()

        val down = list.sumOf { it.downRate }
        val up = list.sumOf { it.upRate }
        val text = when {
            wifiOnlyBlocked -> "En pause : Wi-Fi uniquement"
            active.isEmpty() -> "Aucun téléchargement en cours"
            else -> "${active.size} en cours · ↓ ${Format.rate(down)} · ↑ ${Format.rate(up)}"
        }
        getSystemService(NotificationManager::class.java).notify(ID, build(text))
    }

    private fun build(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TransferService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Partage P2P")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Tout arrêter", stop)
            .build()
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Transferts", NotificationManager.IMPORTANCE_LOW))
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "transferts"
        private const val ACTION_STOP = "arreter"
        private val ACTIVE = setOf(TransferState.DOWNLOADING, TransferState.METADATA, TransferState.STALLED, TransferState.CHECKING, TransferState.QUEUED)

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
        }
    }
}
