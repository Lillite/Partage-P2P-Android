package fr.lillite.partage

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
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
    /** Transfers paused by a rule (Wi-Fi only, battery), resumed once no rule applies. */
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
        fr.lillite.partage.core.Journal.i("Service", "Service de transfert lancé")
        // A start that never ends (a lock, a native call stuck) is reported with every thread's stack.
        lifecycleScope.launch {
            delay(45_000)
            val t = app.engines.startingThread ?: return@launch
            val dump = Thread.getAllStackTraces().entries.joinToString("\n\n") { (th, st) ->
                "Fil « ${th.name} » (${th.state})" + (if (th == t) " ← démarrage" else "") + "\n" + st.joinToString("\n") { "    at $it" }
            }
            fr.lillite.partage.core.Journal.e("Service", "Démarrage des réseaux bloqué depuis 45 s\n$dump")
            app.crashes.record("demarrage-bloque", dump)
        }
        lifecycleScope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.engines.start() } }
                .onFailure { fr.lillite.partage.core.Journal.e("Service", "Démarrage des réseaux", it) }
            var n = 0
            while (isActive) {
                runCatching { update(app) }.onFailure { if (n % 30 == 0) fr.lillite.partage.core.Journal.e("Service", "Mise à jour", it) }
                if (n % 30 == 29) launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.engines.retryFailed() } }
                if (n % 30 == 0 && rssRunning.compareAndSet(false, true)) launch(kotlinx.coroutines.Dispatchers.IO) { try { runCatching { app.engines.checkRss() } } finally { rssRunning.set(false) } } // every minute; each feed keeps its own interval
                if (n % 30 == 15 && savedRunning.compareAndSet(false, true)) launch(kotlinx.coroutines.Dispatchers.IO) { try { runCatching { app.engines.checkSavedSearches() } } finally { savedRunning.set(false) } } // each saved search keeps its own interval
                if (n % 5 == 0) runCatching { SpeedWidget.refresh(this@TransferService) }
                n++
                delay(2000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_ALT_RATES) {
            val app = application as PartageApp
            app.prefs.update { it.copy(emule = it.emule.copy(altRates = !it.emule.altRates)) }
            fr.lillite.partage.core.Journal.i("Service", "Débits alternatifs eMule : " + if (app.prefs.settings.value.emule.altRates) "activés" else "désactivés")
            runCatching { update(app) }
        }
        if (intent?.action == ACTION_STOP) {
            fr.lillite.partage.core.Journal.i("Service", "« Tout arrêter » touché")
            // Stopping waits for resume data (up to several seconds): never on the main thread.
            val app = application as PartageApp
            app.io.launch { runCatching { app.engines.stop() }; kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { stopSelf() } }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        fr.lillite.partage.core.Journal.i("Service", "Service arrêté")
        if (wake.isHeld) wake.release()
        if (wifi.isHeld) wifi.release()
        val app = application as PartageApp
        app.io.launch { runCatching { app.engines.stop() }.onFailure { fr.lillite.partage.core.Journal.e("Service", "Arrêt des réseaux", it) } }
        super.onDestroy()
    }

    private fun update(app: PartageApp) {
        val list = app.engines.transfers.value
        val active = list.filter { it.state in ACTIVE }
        val prefs = app.prefs.settings.value
        val battery = battery()
        val blockedBy = when {
            prefs.wifiOnly && app.link.value == Link.MOBILE -> "Wi-Fi uniquement"
            prefs.chargingOnly && !battery.charging -> "en attente du chargeur"
            prefs.lowBatteryPercent > 0 && !battery.charging && battery.percent in 0 until prefs.lowBatteryPercent -> "batterie sous ${prefs.lowBatteryPercent} %"
            else -> null
        }
        val wifiOnlyBlocked = blockedBy != null
        if (blockedBy != lastBlocked) {
            fr.lillite.partage.core.Journal.i("Service", if (blockedBy == null) "Transferts autorisés" else "Transferts en pause : $blockedBy (batterie ${battery.percent} %, en charge ${battery.charging})")
            lastBlocked = blockedBy
        }
        // Every change of state of a transfer (started, paused, finished, error…).
        val now = list.associate { (it.network to it.id) to it }
        now.forEach { (k, t) ->
            val before = lastStates[k]
            if (before != t.state) fr.lillite.partage.core.Journal.i("Transferts", "${t.network.label} « ${t.name.take(80)} » : ${before ?: "nouveau"} → ${t.state}" + (t.error?.let { " · $it" } ?: ""))
        }
        (lastStates.keys - now.keys).forEach { k -> fr.lillite.partage.core.Journal.i("Transferts", "${k.first.label} ${k.second} retiré") }
        lastStates.clear(); now.forEach { (k, t) -> lastStates[k] = t.state }
        // Pause and resume take the session lock: off the main thread.
        if (wifiOnlyBlocked && active.isNotEmpty()) {
            active.forEach { autoPaused += it.network to it.id }
            app.io.launch { active.forEach { t -> runCatching { app.engines.engineFor(t).pause(t.id) } } }
        }
        if (!wifiOnlyBlocked && autoPaused.isNotEmpty()) {
            val back = list.filter { (it.network to it.id) in autoPaused }
            autoPaused.clear()
            app.io.launch { back.forEach { t -> runCatching { app.engines.engineFor(t).resume(t.id) } } }
        }
        val busy = active.isNotEmpty() && !wifiOnlyBlocked
        if (busy && !wake.isHeld) wake.acquire(6 * 3600_000L)
        if (!busy && wake.isHeld) wake.release()
        if (busy && app.link.value == Link.WIFI && !wifi.isHeld) wifi.acquire()
        if ((!busy || app.link.value != Link.WIFI) && wifi.isHeld) wifi.release()

        val down = list.sumOf { it.downRate }
        val up = list.sumOf { it.upRate }
        val text = when {
            wifiOnlyBlocked -> "En pause : $blockedBy"
            active.isEmpty() -> "Aucun téléchargement en cours"
            else -> "${active.size} en cours · ↓ ${Format.rate(down)} · ↑ ${Format.rate(up)}"
        }
        // Rebuilding the notification every 2 s wakes the system UI for nothing: only on change.
        if (text != lastText) {
            lastText = text
            getSystemService(NotificationManager::class.java).notify(ID, build(text))
        }
    }

    private var lastBlocked: String? = null
    private var lastText: String? = null
    private val rssRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val savedRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val lastStates = HashMap<Pair<fr.lillite.partage.core.NetworkId, String>, fr.lillite.partage.core.TransferState>()

    private class Battery(val percent: Int, val charging: Boolean)

    private fun battery(): Battery {
        val bm = getSystemService(BatteryManager::class.java)
        return Battery(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), bm.isCharging)
    }

    private fun build(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TransferService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val app = application as PartageApp
        val e = app.prefs.settings.value
        val alt = PendingIntent.getService(this, 2, Intent(this, TransferService::class.java).setAction(ACTION_ALT_RATES), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Partage P2P")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Tout arrêter", stop)
        // eMule's alternative rates, one tap away (Réglages › eMule › Débits)
        if (e.ed2k) b.addAction(0, if (e.emule.altRates) "Débits normaux" else "Débits réduits (${e.emule.altPercent} %)", alt)
        return b.build()
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Transferts", NotificationManager.IMPORTANCE_LOW))
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "transferts"
        private const val ACTION_STOP = "arreter"
        private const val ACTION_ALT_RATES = "debits-alternatifs"
        private val ACTIVE = setOf(TransferState.DOWNLOADING, TransferState.METADATA, TransferState.STALLED, TransferState.CHECKING, TransferState.QUEUED)

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
        }
    }
}
