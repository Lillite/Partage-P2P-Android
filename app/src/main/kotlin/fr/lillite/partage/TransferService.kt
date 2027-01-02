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
import fr.lillite.partage.i18n.appText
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
    /** Transfers already paused during the current hold (see [update]). */
    private val pausedThisHold = mutableSetOf<Pair<fr.lillite.partage.core.NetworkId, String>>()

    /** PN-21: started again by Android after a third crash in a row: it stops at once. */
    private val rescue by lazy { Rescue.active(this) }

    /** Android refused the notification of a service it started again by itself from the background: it stops. */
    private var refused = false

    /** Nothing of the service runs: neither its loop nor its locks. */
    private val asleep get() = rescue || refused

    private fun showForeground(text: String): Boolean = allowed {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, ID, build(text), type)
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as PartageApp
        channel()
        // Android asks every service started this way to show its notification, even one that stops
        refused = !showForeground(if (rescue) appText(R.string.prot_secours_titre) else appText(R.string.sv_demarrage_reseaux))
        if (asleep) {
            stopSelf()
            return
        }
        running = true
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "partage:transferts")
        @Suppress("DEPRECATION")
        wifi = getSystemService(WifiManager::class.java).createWifiLock(
            if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "partage:wifi")
        fr.lillite.partage.core.Journal.i("Service", "Service de transfert lancé")
        runCatching { ContextCompat.registerReceiver(this, screenReceiver, android.content.IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED) }
        // A start that never ends (a lock, a native call stuck) is reported with every thread's stack.
        lifecycleScope.launch {
            delay(45_000)
            val t = app.engines.startingThread ?: return@launch
            val helpers = fr.lillite.partage.core.ParallelStart.helpers
            val dump = Thread.getAllStackTraces().entries.joinToString("\n\n") { (th, st) ->
                "Fil « ${th.name} » (${th.state})" + (if (th == t) " ← démarrage" else if (th in helpers) " ← démarrage en parallèle" else "") + "\n" + st.joinToString("\n") { "    at $it" }
            }
            fr.lillite.partage.core.Journal.e("Service", "Démarrage des réseaux bloqué depuis 45 s\n$dump")
            app.crashes.record("demarrage-bloque", dump)
        }
        lifecycleScope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.engines.start() } }
                .onFailure { fr.lillite.partage.core.Journal.e("Service", "Démarrage des réseaux", it) }
            // Every 2 s while something moves or the screen is on; once a minute when idle with
            // the screen off (NF-06: no wake-up more than once a minute). Periodic jobs go by time.
            // PN-10: the time since the phone started, which no change of date moves
            var lastRetry = -60_000L
            var lastRss = -60_000L
            var lastSaved = android.os.SystemClock.elapsedRealtime() - 30_000
            var lastWidget = -60_000L
            var wasOn = false
            var updates = 0
            while (isActive) {
                val t = android.os.SystemClock.elapsedRealtime()
                runCatching { update(app) }.onFailure { if (updates % 30 == 0) fr.lillite.partage.core.Journal.e("Service", "Mise à jour", it) }
                updates++
                runCatching { app.resumeNotice.look() }
                TURNS.incrementAndGet()
                if (t - lastRetry >= 60_000) { lastRetry = t; launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.engines.retryFailed() }; runCatching { app.engines.syncIpv6Firewall() } } }
                if (t - lastRss >= 60_000 && rssRunning.compareAndSet(false, true)) { lastRss = t; launch(kotlinx.coroutines.Dispatchers.IO) { try { runCatching { app.engines.checkRss() } } finally { rssRunning.set(false) } } } // each feed keeps its own interval
                if (t - lastSaved >= 60_000 && savedRunning.compareAndSet(false, true)) { lastSaved = t; launch(kotlinx.coroutines.Dispatchers.IO) { try { runCatching { app.engines.checkSavedSearches() }; runCatching { app.engines.checkWishes() } } finally { savedRunning.set(false) } } } // each saved search keeps its own interval
                // PF-I5: the « affichage » step refreshes the widgets (and the notifications, in update) less often;
                // the loop itself keeps its pace (holds, Wi-Fi only, retries). The limit is read by the engines.
                val slower = app.engines.cpu.state.value.overlay.refreshFactor
                // PF-G1: nothing is drawn for a screen that is off; the screen coming on redraws at once.
                val on = screenOn()
                if (WidgetPace.due(t, lastWidget, 10_000L * slower, on, wasOn)) {
                    lastWidget = t
                    runCatching { SpeedWidget.refresh(this@TransferService) }
                    fr.lillite.partage.core.BackgroundErrors.guarded("Service", "widgets") { Widgets.refreshAll(this@TransferService) }
                }
                wasOn = on
                val pause = WidgetPace.loopPause(lastBusy, on)
                kotlinx.coroutines.withTimeoutOrNull(pause) { poke.receive() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (asleep) return START_NOT_STICKY
        if (intent?.action == ACTION_ALT_RATES) {
            val app = application as PartageApp
            app.prefs.update { it.copy(emule = it.emule.copy(altRates = !it.emule.altRates)) }
            fr.lillite.partage.core.Journal.i("Service", "Débits alternatifs eMule : " + if (app.prefs.settings.value.emule.altRates) "activés" else "désactivés")
            runCatching { update(app) }
        }
        if (intent?.action == TransferNotifications.ACTION_PAUSE) {
            // « Pause » on a download's own notification (CF-32).
            val app = application as PartageApp
            val net = intent.getStringExtra(TransferNotifications.EXTRA_NETWORK)
            val id = intent.getStringExtra(TransferNotifications.EXTRA_ID)
            app.engines.transfers.value.firstOrNull { it.network.name == net && it.id == id }?.let { t ->
                fr.lillite.partage.core.Journal.action("pause depuis la notification")
                app.io.launch { runCatching { app.engines.engineFor(t).pause(t.id) }; kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { update(app) } } }
            }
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
        if (asleep) return super.onDestroy()
        running = false
        fr.lillite.partage.core.Journal.i("Service", "Service arrêté")
        runCatching { TransferNotifications.cancelAll(this) }
        runCatching { unregisterReceiver(screenReceiver) }
        if (wake.isHeld) wake.release()
        if (wifi.isHeld) wifi.release()
        fr.lillite.partage.diag.Locks.cpu.held(false)
        fr.lillite.partage.diag.Locks.wifi.held(false)
        val app = application as PartageApp
        // nothing is held once the service is gone: no stale « Transferts en pause » banner
        app.engines.held.value = null
        app.engines.holdOverridden = false
        app.io.launch { runCatching { app.engines.stop() }.onFailure { fr.lillite.partage.core.Journal.e("Service", "Arrêt des réseaux", it) } }
        super.onDestroy()
    }

    @Volatile private var lastBusy = true
    /** The cause of the current hold: a new one is not covered by a « Démarrer quand même » given for the last. */
    @Volatile private var holdCause: String? = null
    /** The screen came on: refresh now instead of at the end of an idle minute. */
    private val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) { poke.trySend(Unit) }
    }

    private fun screenOn(): Boolean = runCatching { (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive }.getOrDefault(true)

    private val summarizing = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun update(app: PartageApp) {
        val list = app.engines.transfers.value
        val active = list.filter { it.state in ACTIVE }
        val prefs = app.prefs.settings.value
        val battery = battery()
        val blockedBy = when {
            prefs.wifiOnly && app.link.value == Link.MOBILE -> "Wi-Fi uniquement"
            prefs.chargingOnly && !battery.charging -> WAITS_CHARGER
            prefs.lowBatteryPercent > 0 && !battery.charging && battery.percent in 0 until prefs.lowBatteryPercent -> "batterie sous ${prefs.lowBatteryPercent} %"
            else -> null
        }
        // « Démarrer quand même » lifts the hold until its cause goes away or another one comes.
        if (blockedBy != holdCause) { app.engines.holdOverridden = false; holdCause = blockedBy }
        val wifiOnlyBlocked = blockedBy != null && !app.engines.holdOverridden
        app.engines.held.value = if (!wifiOnlyBlocked) null else when {
            blockedBy!!.startsWith("batterie") -> appText(R.string.sv_batterie_seuil, battery.percent, prefs.lowBatteryPercent)
            else -> holdShown(blockedBy, prefs.lowBatteryPercent)
        }
        val logged = blockedBy?.let { if (app.engines.holdOverridden) "$it, levé à la main" else it }
        if (logged != lastBlocked) {
            fr.lillite.partage.core.Journal.i("Service", if (logged == null) "Transferts autorisés" else "Transferts en pause : $logged (batterie ${battery.percent} %, en charge ${battery.charging})")
            lastBlocked = logged
        }
        if (blockedBy == null) pausedThisHold.clear()
        // Every change of state of a transfer (started, paused, finished, error…).
        val now = list.associate { (it.network to it.id) to it }
        now.forEach { (k, t) ->
            val before = lastStates[k]
            if (before != t.state) fr.lillite.partage.core.Journal.i("Transferts", "${t.network.label} ${fr.lillite.partage.core.Journal.hidden(t.name)} : ${before ?: "nouveau"} → ${t.state}" + (t.error?.let { " · $it" } ?: ""))
        }
        (lastStates.keys - now.keys).forEach { k -> fr.lillite.partage.core.Journal.i("Transferts", "${k.first.label} ${k.second} retiré") }
        lastStates.clear(); now.forEach { (k, t) -> lastStates[k] = t.state }
        // Pause and resume take the session lock: off the main thread.
        // Each transfer is paused once per hold: one the user starts again by hand (resume, force
        // start) is left running, instead of being paused again two seconds later.
        val toPause = if (wifiOnlyBlocked) active.filter { pausedThisHold.add(it.network to it.id) } else emptyList()
        if (toPause.isNotEmpty()) {
            autoPaused.hold(toPause.map { it.network to it.id })
            // written before the pause itself: the engines keep a pause for ever, a killed app must know it was not the user's
            app.io.launch { autoPaused.save(); toPause.forEach { t -> runCatching { app.engines.engineFor(t).pause(t.id) } } }
        }
        val states = list.associate { (it.network to it.id) to it.state }
        val clock = android.os.SystemClock.elapsedRealtime()
        listOf(autoPaused, pausedByWidget, pausedByRule).filterNot { it.isEmpty() }.forEach { it.follow(states, clock) }
        if (!wifiOnlyBlocked && !autoPaused.isEmpty()) {
            val back = autoPaused.release(list.associateBy { it.network to it.id }, clock)
            if (back.isNotEmpty()) {
                app.io.launch { back.forEach { t -> runCatching { app.engines.engineFor(t).resume(t.id) } }; autoPaused.save() }
            }
        }
        // eMule's uploads to other clients keep the phone awake too (sharing is what earns credits).
        val busy = !wifiOnlyBlocked && (active.isNotEmpty() || runCatching { app.engines.ed2k.uploadState.value.uploads.isNotEmpty() }.getOrDefault(false))
        lastBusy = busy
        val awake = busy && app.prefs.settings.value.keepAwake
        if (awake && !wake.isHeld) wake.acquire(6 * 3600_000L)
        if (!awake && wake.isHeld) wake.release()
        if (awake && app.link.value == Link.WIFI && !wifi.isHeld) wifi.acquire()
        if ((!awake || app.link.value != Link.WIFI) && wifi.isHeld) wifi.release()
        fr.lillite.partage.diag.Locks.cpu.held(wake.isHeld) // PF-G3: measured only
        fr.lillite.partage.diag.Locks.wifi.held(wifi.isHeld)

        val down = list.sumOf { it.downRate }
        val up = list.sumOf { it.upRate }
        val plain = when {
            wifiOnlyBlocked -> appText(R.string.sv_en_pause_raison, holdShown(blockedBy!!, prefs.lowBatteryPercent))
            app.internet.state.value != null -> appText(R.string.prot_sans_internet)
            active.isEmpty() -> appText(R.string.sv_aucun_telechargement)
            else -> appText(R.string.sv_en_cours, active.size, Format.rate(down), Format.rate(up))
        }
        // PF-I8: the processor limit is shown with its step, so a slower transfer is explained
        val text = cpuNote(app)?.let { "$plain · $it" } ?: plain
        // PF-I5: the « affichage » step rebuilds the notifications 3 times less often (every 6 s at most)
        val slower = app.engines.cpu.state.value.overlay.refreshFactor
        val nowMs = System.currentTimeMillis()
        val notifyNow = slower <= 1 || nowMs - lastNotified >= NOTIFY_EVERY_MS * slower
        if (notifyNow) lastNotified = nowMs
        // One notification per download (CF-32, 69), rebuilt only when it changes; quiet hours' summary (CF-70).
        if (notifyNow) runCatching { TransferNotifications.update(this, list, prefs) }
        // Off the main thread (PF-C15): it reads its preferences file; one at a time, never two summaries.
        if (summarizing.compareAndSet(false, true)) app.io.launch {
            try { runCatching { QuietHours.summaryIfDue(this@TransferService, prefs) } } finally { summarizing.set(false) }
        }
        // Rebuilding the notification every 2 s wakes the system UI for nothing: only on change.
        val key = WidgetPace.notificationKey(text, prefs.ed2k, prefs.emule.altRates, prefs.emule.altPercent)
        if (notifyNow && key != lastText) {
            lastText = key
            getSystemService(NotificationManager::class.java).notify(ID, build(text))
        }
    }

    private fun cpuNote(app: PartageApp): String? {
        val c = app.engines.cpu.state.value
        if (!c.limited) return null
        return getString(if (c.becauseHot) R.string.cpu_limite_chaud else R.string.cpu_limite_taux, c.step.level, fr.lillite.partage.core.cpu.CpuStep.MAX.level)
    }

    /** The cause of a hold in the app's language: the one kept, in French, goes to the journal and is compared. */
    private fun holdShown(cause: String, percent: Int): String = when {
        cause.startsWith("batterie") -> appText(R.string.sv_batterie_sous, percent)
        cause == WAITS_CHARGER -> appText(R.string.sv_attend_chargeur)
        else -> appText(R.string.sv_wifi_seulement)
    }

    private var lastBlocked: String? = null
    private var lastText: String? = null
    private var lastNotified = 0L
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
            .addAction(0, appText(R.string.sv_tout_arreter), stop)
        // eMule's alternative rates, one tap away (Réglages › eMule › Débits)
        if (e.ed2k) b.addAction(0, if (e.emule.altRates) appText(R.string.sv_debits_normaux) else appText(R.string.sv_debits_reduits_pourcent, e.emule.altPercent), alt)
        return b.build()
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Transferts", NotificationManager.IMPORTANCE_LOW))
    }

    /** PF-G1: when the widgets are redrawn. */
    internal object WidgetPace {
        /** Screen on only; at once when it just came on, else every [every] ms. */
        fun due(now: Long, last: Long, every: Long, screenOn: Boolean, wasOn: Boolean): Boolean =
            screenOn && (!wasOn || now - last >= every)

        /**
         * PF-G5: the service loop's pace, unchanged by the battery work: every 2 s while something
         * moves or the screen is on, once a minute when idle with the screen off (NF-06).
         */
        fun loopPause(busy: Boolean, screenOn: Boolean): Long = if (!busy && !screenOn) IDLE_PAUSE_MS else BUSY_PAUSE_MS

        /**
         * PF-G2: what the main notification shows; it is posted again only when this changes. The
         * eMule rates button is part of it: switching the rates relabels the button at once.
         */
        fun notificationKey(text: String, ed2k: Boolean, altRates: Boolean, altPercent: Int): String =
            if (ed2k) "$text|$altRates|$altPercent" else text

        const val BUSY_PAUSE_MS = 2_000L
        const val IDLE_PAUSE_MS = 60_000L
    }

    companion object {
        private const val WAITS_CHARGER = "en attente du chargeur"

        /** PF-I5: the service loop's pace, times the « affichage » step's factor for the notifications. */
        private const val NOTIFY_EVERY_MS = 2_000L

        /** The service is up (so « Tout arrêter » goes through it). */
        @Volatile var running = false
            private set

        /** Turns of the service loop since the app started (PF-G4: the loop goes on in deep sleep). */
        internal val TURNS = java.util.concurrent.atomic.AtomicLong()

        /** Transfers paused by a hold (Wi-Fi only, charger, battery): « arrêter quand tout est fini » counts them as unfinished (CF-88). */
        lateinit var autoPaused: HeldTransfers
            private set

        /** The eMule downloads the widget's button paused. */
        lateinit var pausedByWidget: HeldTransfers
            private set

        /** Transfers paused by a « tout mettre en pause » rule: like the holds, they still count as unfinished. */
        lateinit var pausedByRule: HeldTransfers
            private set

        /** Before the engines: they pause and resume from their first seconds. */
        fun readHeld(dir: java.io.File) {
            autoPaused = HeldTransfers(java.io.File(dir, "transferts-en-attente.tsv"))
            pausedByWidget = HeldTransfers(java.io.File(dir, "pause-widget.tsv"))
            pausedByRule = HeldTransfers(java.io.File(dir, "pauses-par-regle.tsv"))
        }
        private const val ID = 1
        private const val CHANNEL = "transferts"
        private const val ACTION_STOP = "arreter"
        private const val ACTION_ALT_RATES = "debits-alternatifs"
        private val ACTIVE = setOf(TransferState.DOWNLOADING, TransferState.METADATA, TransferState.STALLED, TransferState.CHECKING, TransferState.QUEUED)

        /** False when it did not start: rescue page, or Android refused. */
        fun start(context: Context): Boolean = !Rescue.active(context) &&
            allowed { ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java)) }

        /**
         * Android refuses some starts from the background (after an update, on a phone that restricts the
         * app): said in the log, never a crash. The networks start when the app is opened.
         */
        internal fun allowed(start: () -> Unit): Boolean = try {
            start()
            true
        } catch (e: IllegalStateException) {
            fr.lillite.partage.core.Journal.w("Service", "Demande au service refusée par Android en arrière-plan", e)
            false
        }

        /** Même effet que « Tout arrêter » dans la notification (règles automatiques, arrêt quand tout est fini, LC-10 « quitter l'appli »). */
        fun stopAll(context: Context) {
            if (allowed { ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java).setAction(ACTION_STOP)) }) return
            // refused by Android: the engines stop all the same
            val app = context.applicationContext as PartageApp
            app.io.launch { runCatching { app.engines.stop() } }
        }
    }
}
