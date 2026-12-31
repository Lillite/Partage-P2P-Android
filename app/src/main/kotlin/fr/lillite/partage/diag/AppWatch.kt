package fr.lillite.partage.diag

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.StrictMode
import android.os.SystemClock
import androidx.core.content.ContextCompat
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.FreezeWatch
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The Android side of the log (JR-20, 22, 27, 30, 31, 35 to 42): main thread watchdog,
 * StrictMode in debuggable builds, memory trend, battery and power events, and the anomaly
 * detectors that look at transfers, networks and storage once a minute. Everything is
 * sampled (no wake-up of its own: it runs only while the process already runs) and only writes
 * to the local log.
 */
object AppWatch {
    private const val TAG = "Appli"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("Appli"))
    @Volatile private var installed = false

    fun install(app: PartageApp) {
        if (installed) return
        installed = true
        strictModeFor(app, app.prefs.settings.value.detailedLog)
        Watchdog.start()
        system(app)
        scope.launch { BackgroundErrors.guarded("Appli", "relevé de la mémoire") { memory(app) } }
        scope.launch { delay(60_000); Health(app).run() }
        // PF-B13: whether the startup profile is applied, once ProfileInstaller has had its turn.
        scope.launch {
            delay(15_000)
            runCatching {
                val s = androidx.profileinstaller.ProfileVerifier.getCompilationStatusAsync().get()
                Journal.event(Journal.Level.INFO, "Appli",
                    fr.lillite.partage.core.PhoneEvents.profileState(s.isCompiledWithProfile, s.hasProfileEnqueuedForCompilation(), s.profileInstallResultCode),
                    "profil" to s.profileInstallResultCode)
            }
        }
    }

    /** Time from process start to the first screen drawn (JR-22). */
    @Volatile private var drawn = false

    /** When the main screen was created (DG-16); 0 before. */
    @Volatile private var activityAt = 0L

    /** Called by MainActivity.onCreate: the first screen is also timed from here. */
    fun activityCreated() { if (activityAt == 0L) activityAt = SystemClock.uptimeMillis() }

    /** Whether Android started the process for a screen (Android 15+), null when unknown. */
    private val startedForScreen = kotlinx.coroutines.CompletableDeferred<Boolean?>()

    fun firstFrame() {
        if (drawn) return
        drawn = true
        val now = SystemClock.uptimeMillis()
        val ms = now - Process.getStartUptimeMillis()
        val sinceActivity = activityAt.takeIf { it > 0 }?.let { now - it }
        // Measured on the main thread, written off it once the start reason is known.
        scope.launch {
            val forScreen = kotlinx.coroutines.withTimeoutOrNull(3_000) { startedForScreen.await() }
            val f = fr.lillite.partage.core.PhoneEvents.firstScreen(ms, sinceActivity, forScreen)
            Journal.event(Journal.Level.INFO, "Interface", f.text, "ms" to ms, "ecranMs" to sinceActivity, "pourEcran" to forScreen)
            if (f.slow) Journal.anomaly("démarrage lent", "appli", "L'appli a mis ${f.ms / 1000} s à afficher son premier écran")
        }
    }

    // ---- StrictMode (JR-30, PF-D1): noted in the log, never a crash ----

    /**
     * PF-D1: StrictMode in debuggable builds, and in the optimised build while the detailed log
     * is on, so the published version keeps the same diagnosis. PartageApp calls it before the
     * engines are built (their own disk reads are seen too), then on each change of the setting.
     */
    fun strictModeFor(app: Context, detailedLog: Boolean) {
        val debuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val want = fr.lillite.partage.core.StrictModeText.wanted(debuggable, detailedLog)
        // Android 9: the cleartext rule is kept by the system for the uid, beyond the process; an
        // earlier version may have left it: setting a policy without it clears it (first call only)
        if (!cleartextCleared) {
            cleartextCleared = true
            if (!want && !fr.lillite.partage.core.StrictModeText.cleartextCheck(Build.VERSION.SDK_INT)) StrictMode.setVmPolicy(StrictMode.getVmPolicy())
        }
        if (want == strictModeOn) return
        strictModeOn = want
        if (Build.VERSION.SDK_INT < 28) return
        // Android's own policies (death on network use on the main thread, on file:// exposure)
        // are kept: StrictMode is added on top of them, and they come back when it stops.
        val thread = systemThreadPolicy ?: StrictMode.getThreadPolicy().also { systemThreadPolicy = it }
        val vm = systemVmPolicy ?: StrictMode.getVmPolicy().also { systemVmPolicy = it }
        if (!want) {
            StrictMode.setThreadPolicy(thread)
            StrictMode.setVmPolicy(vm)
            return
        }
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder(thread).detectDiskReads().detectDiskWrites().detectNetwork().detectCustomSlowCalls()
                .penaltyListener(exec) { v -> threadViolation(v) }
                .build(),
        )
        val vmChecks = StrictMode.VmPolicy.Builder(vm).detectLeakedClosableObjects().detectLeakedRegistrationObjects().detectActivityLeaks()
            .detectFileUriExposure()
        // Android 9's system restarts on a cleartext report for a process stopped or starting
        if (fr.lillite.partage.core.StrictModeText.cleartextCheck(Build.VERSION.SDK_INT)) vmChecks.detectCleartextNetwork()
        StrictMode.setVmPolicy(vmChecks.penaltyListener(exec) { v -> vmViolation(v) }.build())
    }

    /** The policies Android had set before StrictMode (PF-D1). */
    private var systemThreadPolicy: StrictMode.ThreadPolicy? = null
    private var systemVmPolicy: StrictMode.VmPolicy? = null

    @Volatile private var strictModeOn = false

    /** Android 9: the cleartext rule left by an earlier version is cleared once per process. */
    private var cleartextCleared = false

    /** One thread for the violations, however often the detailed log is switched on and off. */
    private val exec by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "strictmode").apply { isDaemon = true } } }


    private val cleartextThrottle = fr.lillite.partage.core.StrictModeText.Throttle()
    private val vendorTally = fr.lillite.partage.core.StrictModeText.VendorTally()

    /**
     * A thread-policy report. One that only the phone maker's own code caused (no frame of the app,
     * DG-25) is noted in full once, then counted: one line per component every 10 minutes, so that
     * it no longer pushes the app's real lines out of the bug report.
     */
    private fun threadViolation(v: android.os.strictmode.Violation) {
        val name = v.javaClass.simpleName
        val origin = fr.lillite.partage.core.StrictModeText.vendorOrigin(v.stackTrace.map { it.className + "." + it.methodName })
        if (origin == null) {
            Journal.log(Journal.Level.DEBUG, "StrictMode", "Fil principal : $name", v, emptyMap())
            return
        }
        when (val t = vendorTally.record(origin)) {
            fr.lillite.partage.core.StrictModeText.Tally.First -> Journal.log(Journal.Level.DEBUG, "StrictMode",
                "Fil principal : $name, venue du système ($origin), sans code de l'appli ; les suivantes sont comptées toutes les 10 min", v, emptyMap())

            is fr.lillite.partage.core.StrictModeText.Tally.Summary -> Journal.event(Journal.Level.DEBUG, "StrictMode",
                "Système ($origin) : ${t.count} violation(s) de plus en ${t.minutes} min, sans code de l'appli", "violation" to name)

            fr.lillite.partage.core.StrictModeText.Tally.Silent -> Unit
        }
    }

    /**
     * A VM-policy report (DG-7). Peer-to-peer traffic in clear (DHT, UPnP, Kad, eD2k, BitTorrent)
     * is expected: noted in detail once a minute per protocol and port, without its packet and
     * without an anomaly. Plain web traffic and every other violation stay warnings and anomalies,
     * with the violation's name readable in reports (DG-5) and a label that fits it.
     */
    @androidx.annotation.RequiresApi(28)
    private fun vmViolation(v: android.os.strictmode.Violation) {
        val name = v.javaClass.simpleName
        if (name == "CleartextNetworkViolation") {
            val p = fr.lillite.partage.core.StrictModeText.packet(v.message)
            if (!fr.lillite.partage.core.StrictModeText.isPlainWeb(p)) {
                val key = fr.lillite.partage.core.StrictModeText.throttleKey(p)
                if (cleartextThrottle.allow(key)) Journal.event(Journal.Level.DEBUG, "StrictMode",
                    (if (p?.tracker == true) "Annonce à un tracker HTTP (attendu)" else "Trafic pair-à-pair non chiffré (attendu)") +
                        " : ${p?.protocol ?: "?"} vers le port ${p?.port ?: "?"}", "violation" to name)
                return
            }
            Journal.log(Journal.Level.WARN, "StrictMode", "Trafic web non chiffré : TCP vers le port ${p?.port}", v, mapOf("violation" to name))
            Journal.anomaly("StrictMode", name, "Android signale « $name » (${fr.lillite.partage.core.StrictModeText.meaning(name)})", keyPrivate = false)
            return
        }
        Journal.log(Journal.Level.WARN, "StrictMode", "Fuite ou mauvaise pratique : $name", v, emptyMap())
        Journal.anomaly("StrictMode", name, "Android signale « $name » (${fr.lillite.partage.core.StrictModeText.meaning(name)})", keyPrivate = false)
    }

    // ---- Memory trend (JR-31) ----

    /** What is left in the battery, finely enough to compare two hours at rest (VE-33). */
    private fun power(app: PartageApp) {
        if (!Journal.enabled(Journal.Level.DEBUG, "Batterie")) return
        val b = app.getSystemService(BatteryManager::class.java)
        // unknown to some phones: 0 or the smallest number
        val charge = runCatching { b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) }.getOrDefault(0)
        Journal.event(Journal.Level.DEBUG, "Batterie", "Relevé", "niveau" to battery(app), "chargeMicroAh" to charge.takeIf { it > 0 },
            "branche" to b.isCharging, "ecran" to app.getSystemService(PowerManager::class.java).isInteractive)
    }

    private suspend fun memory(app: PartageApp) {
        val samples = ArrayDeque<Long>()
        while (scope.isActive) {
            val rt = Runtime.getRuntime()
            val heap = rt.totalMemory() - rt.freeMemory()
            val native = Debug.getNativeHeapAllocatedSize()
            Journal.event(Journal.Level.DEBUG, "Appli", "Mémoire", "tas" to heap / 1048576, "natif" to native / 1048576, "max" to rt.maxMemory() / 1048576)
            power(app)
            samples.addLast(heap + native)
            while (samples.size > 12) samples.removeFirst()
            // One hour of growth at every sample and +50 % overall: probably a leak.
            if (samples.size == 12 && samples.zipWithNext().all { (a, b) -> b >= a } && samples.last() > samples.first() * 3 / 2) {
                Journal.anomaly("mémoire qui monte", "appli",
                    "La mémoire utilisée n'a fait que monter pendant une heure : ${samples.first() / 1048576} → ${samples.last() / 1048576} Mio")
            }
            if (heap > rt.maxMemory() * 9 / 10) Journal.anomaly("mémoire presque pleine", "appli", "Le tas Java est à plus de 90 % (${heap / 1048576} / ${rt.maxMemory() / 1048576} Mio)")
            delay(5 * 60_000)
        }
    }

    // ---- System (JR-20) ----

    private fun system(app: PartageApp) {
        val pm = app.getSystemService(PowerManager::class.java)
        val am = app.getSystemService(ActivityManager::class.java)
        runCatching {
            val restricted = if (Build.VERSION.SDK_INT >= 28) am.isBackgroundRestricted else false
            val bucket = if (Build.VERSION.SDK_INT >= 28) app.getSystemService(android.app.usage.UsageStatsManager::class.java).appStandbyBucket else -1
            Journal.event(Journal.Level.INFO, "Batterie", "État au lancement",
                "economie" to pm.isPowerSaveMode, "doze" to pm.isDeviceIdleMode,
                "sansOptimisation" to pm.isIgnoringBatteryOptimizations(app.packageName),
                "arrierePlanRestreint" to restricted, "seau" to bucket)
            if (restricted) Journal.anomaly("arrière-plan restreint", "appli", "Android limite l'appli en arrière-plan : les transferts s'arrêtent écran éteint")
        }
        // DG-16: why Android started the process (Android 15+): a screen opened by the user, or the
        // transfer service restarted after a crash, the phone booting… Read off the main thread.
        if (Build.VERSION.SDK_INT >= 35) scope.launch {
            val reason = runCatching {
                am.getHistoricalProcessStartReasons(1).firstOrNull()?.also { i ->
                    Journal.event(Journal.Level.INFO, "Appli", "Raison du lancement : ${startReason(i.reason)}", "raison" to i.reason, "type" to i.startType)
                }?.reason
            }.getOrNull()
            startedForScreen.complete(reason?.let(::forScreen))
            // PF-B14: the real start times of this phone, once Android has them all (first frame,
            // fully drawn): written to the log, so a slow start seen by the user is measured.
            runCatching {
                am.addApplicationStartInfoCompletionListener({ r -> r.run() }) { i ->
                    val t = i.startupTimestamps
                    fr.lillite.partage.core.PhoneEvents.startTimes(
                        t[android.app.ApplicationStartInfo.START_TIMESTAMP_LAUNCH],
                        t[android.app.ApplicationStartInfo.START_TIMESTAMP_BIND_APPLICATION],
                        t[android.app.ApplicationStartInfo.START_TIMESTAMP_APPLICATION_ONCREATE],
                        t[android.app.ApplicationStartInfo.START_TIMESTAMP_FIRST_FRAME],
                        t[android.app.ApplicationStartInfo.START_TIMESTAMP_FULLY_DRAWN],
                    )?.let { Journal.event(Journal.Level.INFO, "Interface", it, "type" to i.startType, "raison" to i.reason) }
                }
            }
        } else startedForScreen.complete(null)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_LOW); addAction(Intent.ACTION_BATTERY_OKAY)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED); addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(Intent.ACTION_DEVICE_STORAGE_LOW)
        }
        runCatching {
            ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val what = when (i.action) {
                        Intent.ACTION_POWER_CONNECTED -> "Chargeur branché"
                        Intent.ACTION_POWER_DISCONNECTED -> "Chargeur débranché"
                        Intent.ACTION_BATTERY_LOW -> "Batterie faible"
                        Intent.ACTION_BATTERY_OKAY -> "Batterie de nouveau suffisante"
                        PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> "Économie d'énergie " + if (pm.isPowerSaveMode) "activée" else "désactivée"
                        PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> "Veille profonde (Doze) " + if (pm.isDeviceIdleMode) "commencée" else "terminée"
                        else -> null
                    }
                    if (what != null) { Journal.event(Journal.Level.INFO, "Batterie", what, "niveau" to battery(app)); return }
                    // DG-12: the free space really left, and whether Android only repeats a state it kept.
                    // Read off the main thread (disk), the sticky flag before leaving onReceive.
                    val atLaunch = isInitialStickyBroadcast
                    val level = battery(app)
                    Thread({
                        val root = runCatching { app.engines.downloadRoot }.getOrNull()
                        val free = runCatching { root!!.usableSpace / 1048576 }.getOrNull()
                        // What Android could free for us too (clearable caches of other apps).
                        val allocatable = runCatching {
                            val sm = app.getSystemService(android.os.storage.StorageManager::class.java)
                            sm.getAllocatableBytes(sm.getUuidForPath(root!!)) / 1048576
                        }.getOrNull()
                        Journal.event(Journal.Level.INFO, "Batterie", fr.lillite.partage.core.PhoneEvents.storageLow(free, atLaunch, allocatable),
                            "niveau" to level, "libreMio" to free, "allouableMio" to allocatable, "auLancement" to atLaunch)
                    }, "stockage").apply { isDaemon = true; start() }
                }
            }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        if (Build.VERSION.SDK_INT >= 29) runCatching { ThermalWatch.install(app, pm) }
    }

    @androidx.annotation.RequiresApi(35)
    private fun forScreen(r: Int): Boolean = r == android.app.ApplicationStartInfo.START_REASON_LAUNCHER ||
        r == android.app.ApplicationStartInfo.START_REASON_LAUNCHER_RECENTS || r == android.app.ApplicationStartInfo.START_REASON_START_ACTIVITY

    @androidx.annotation.RequiresApi(35)
    private fun startReason(r: Int): String = when (r) {
        android.app.ApplicationStartInfo.START_REASON_LAUNCHER, android.app.ApplicationStartInfo.START_REASON_LAUNCHER_RECENTS -> "ouverture par l'utilisateur"
        android.app.ApplicationStartInfo.START_REASON_START_ACTIVITY -> "écran ouvert"
        android.app.ApplicationStartInfo.START_REASON_SERVICE -> "service (redémarrage du service de transfert)"
        android.app.ApplicationStartInfo.START_REASON_BOOT_COMPLETE -> "démarrage du téléphone"
        android.app.ApplicationStartInfo.START_REASON_BROADCAST -> "message du système"
        android.app.ApplicationStartInfo.START_REASON_JOB -> "tâche planifiée"
        android.app.ApplicationStartInfo.START_REASON_ALARM -> "alarme"
        else -> "autre ($r)"
    }

    fun battery(c: Context): Int = runCatching { c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrDefault(-1)

    // ---- Main thread watchdog (JR-27) ----

    private object Watchdog {
        private val main = Handler(Looper.getMainLooper())

        /** DG-15: checked every 250 ms (FreezeWatch), so freezes from about 2.5 s are seen, not only those past 4 s. */
        fun start() {
            Thread({
                FreezeWatch(
                    post = { r -> main.post(r) },
                    now = SystemClock::uptimeMillis,
                    sleep = { ms -> runCatching { Thread.sleep(ms) } },
                    onFreeze = {
                        // Blocked for 2 s: note where, once per freeze.
                        val trace = Looper.getMainLooper().thread.stackTrace
                        val stack = trace.joinToString("\n") { "    at $it" }
                        Journal.log(Journal.Level.WARN, "Interface", "Fil principal bloqué depuis plus de 2 s\n$stack", null, emptyMap())
                        val top = trace.firstOrNull { it.className.startsWith("fr.lillite") }
                        Journal.anomaly("écran figé", top?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "inconnu",
                            "L'écran n'a pas répondu pendant plus de 2 s" + (top?.let { " (dans ${it.className.substringAfterLast('.')}.${it.methodName})" } ?: ""),
                            keyPrivate = false)
                    },
                    onFreed = { ms -> Journal.event(Journal.Level.WARN, "Interface", "Fil principal libéré après $ms ms", "ms" to ms) },
                ).run()
            }, "veilleur").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        }
    }

    // ---- Anomaly detectors, once a minute (JR-35, 38, 40, 41, 42) ----

    private class Health(private val app: PartageApp) {
        private val zeroSince = HashMap<String, Long>()
        private val stateSince = HashMap<String, Pair<TransferState, Long>>()
        private var kadEmptySince = 0L
        private var idleServiceSince = 0L
        private var lastFree = -1L
        private var lastFreeAt = 0L

        suspend fun run() {
            while (scope.isActive) {
                runCatching { check() }.onFailure { Journal.w(TAG, "Détecteurs d'anomalies", it) }
                delay(60_000)
            }
        }

        private fun check() {
            val now = System.currentTimeMillis()
            val e = app.engines
            val transfers = e.transfers.value
            val ids = transfers.map { it.id }.toSet()
            zeroSince.keys.retainAll(ids); stateSince.keys.retainAll(ids)
            for (t in transfers) {
                val key = t.id.take(8)
                // JR-35: no speed although sources are connected, for 5 minutes.
                if (t.state == TransferState.DOWNLOADING && t.downRate == 0L && (t.peers > 0 || t.seeds > 0) && t.doneBytes < t.totalBytes) {
                    val since = zeroSince.getOrPut(t.id) { now }
                    if (now - since > 5 * 60_000) Journal.anomaly("débit nul", key,
                        "${t.network.label} : aucun débit depuis ${(now - since) / 60_000} min avec ${t.peers} pairs et ${t.seeds} sources connectés")
                } else zeroSince.remove(t.id)
                // JR-38: stuck in a state.
                val limit = when (t.state) { TransferState.CHECKING -> 60 * 60_000L; TransferState.METADATA -> 30 * 60_000L; else -> 0L }
                val prev = stateSince[t.id]
                if (prev == null || prev.first != t.state) stateSince[t.id] = t.state to now
                else if (limit > 0 && now - prev.second > limit) Journal.anomaly("état figé", key,
                    "${t.network.label} : bloqué en « ${t.state.name.lowercase()} » depuis ${(now - prev.second) / 60_000} min")
            }
            // JR-40: Kad without contacts for 10 minutes while eMule runs.
            val kad = runCatching { e.ed2k.state.value.kad }.getOrNull()
            if (e.ed2kStatus.value.running && kad != null && kad.contacts == 0) {
                if (kadEmptySince == 0L) kadEmptySince = now
                else if (now - kadEmptySince > 10 * 60_000) Journal.anomaly("Kad vide", "emule", "Kad n'a aucun contact depuis ${(now - kadEmptySince) / 60_000} min")
            } else kadEmptySince = 0L
            // JR-41: free space falling fast.
            // UsableSpace: the space downloads can really use (the download folder is not app cache).
            @android.annotation.SuppressLint("UsableSpace")
            val free = runCatching { app.engines.downloadRoot.usableSpace }.getOrDefault(-1L)
            if (free >= 0) {
                if (lastFree >= 0 && now > lastFreeAt) {
                    val perMin = (lastFree - free) * 60_000 / (now - lastFreeAt)
                    if (perMin > 0 && free / perMin < 30) Journal.anomaly("espace qui baisse vite", "stockage",
                        "L'espace libre baisse de ${perMin / 1048576} Mio par minute : plein dans moins de 30 min")
                }
                lastFree = free; lastFreeAt = now
            }
            // JR-42: service kept alive without anything to do for an hour.
            val busy = transfers.any { it.state in setOf(TransferState.DOWNLOADING, TransferState.SEEDING, TransferState.CHECKING, TransferState.METADATA, TransferState.QUEUED, TransferState.STALLED) }
            // eMule shares files without any transfer showing: only BitTorrent alone counts here.
            if (e.started && !busy && !e.ed2kStatus.value.running) {
                if (idleServiceSince == 0L) idleServiceSince = now
                else if (now - idleServiceSince > 60 * 60_000) Journal.anomaly("service sans transfert", "service",
                    "Les réseaux tournent depuis plus d'une heure sans aucun transfert : la batterie s'use pour rien")
            } else idleServiceSince = 0L
        }
    }
}
