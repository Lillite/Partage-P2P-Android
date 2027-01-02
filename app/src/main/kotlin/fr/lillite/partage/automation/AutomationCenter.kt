package fr.lillite.partage.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.net.toUri
import fr.lillite.partage.Engines
import fr.lillite.partage.Prefs
import fr.lillite.partage.R
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.automation.AutoEvent
import fr.lillite.partage.core.automation.AutoRule
import fr.lillite.partage.core.automation.AutoRules
import fr.lillite.partage.core.automation.NetContext
import fr.lillite.partage.core.automation.NetworkProfiles
import fr.lillite.partage.core.automation.Profiles
import fr.lillite.partage.core.automation.SettingEvent
import fr.lillite.partage.core.automation.SettingsDiff
import fr.lillite.partage.core.automation.SettingsHistory
import fr.lillite.partage.core.automation.StopWhenDone
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.security.PrivateStore
import fr.lillite.partage.core.stats.TrafficHistory
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.LocalDate

private const val MOVE = "MOVE_AND_SHARE"

/**
 * Lot A in the app: the settings history and « ce que j'ai changé » (CF-67, CF-68), profiles by
 * network (CF-66), « si… alors… » rules (CF-86), stopping when everything is done (CF-88), the
 * traffic statistics of both networks (CF-85) and the scheduled backup (CF-64).
 */
class AutomationCenter(private val context: Context, private val engines: Engines, private val prefs: Prefs) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("Automatisation"))

    // ---- CF-67 / CF-68 ----

    private val historyFile = File(context.filesDir, "historique-reglages.tsv")

    /** Read from its file by [start], off the main thread, before any change is recorded. */
    val history = SettingsHistory()
    private val _historyCount = MutableStateFlow(0)
    val historyCount: StateFlow<Int> = _historyCount

    /** Leaves that are state, not choices: dates, marks, lists the app fills by itself. */
    private val stateNames = Regex("(?i)^(last.*|.*rev|offered.*|.*seen|recent.*|onboardingDone|testVersionsUntilStable|barVersion|levelsVersion|tcpPort|udpPort|.*LastUpdate|.*Updated|.*At)$")
    private fun isState(path: String) = stateNames.matches(path.substringAfterLast('.'))

    /** The defaults, with the BitTorrent settings of the profile in use (they exist only once chosen). */
    fun defaults(current: UserSettings = prefs.settings.value): JsonObject {
        // What a fresh install gets after the same migrations as a saved file (Prefs.load), so the
        // values the app itself moved to new defaults do not show as « changed by me ».
        val base = runCatching { fr.lillite.partage.migrate(fr.lillite.partage.freshSettings()) }.getOrDefault(UserSettings())
        // OA-41: « Afficher tous les réglages » is how the pages look, set by the app itself for the
        // phones that had it before the levels: never listed as a change
        val d = base.copy(allSettings = current.allSettings).let { u -> current.bt?.let { b -> u.copy(bt = fr.lillite.partage.bittorrent.BtSettings.preset(b.profile)) } ?: u }
        return prefs.toJson(d)
    }

    /** CF-67: every setting that differs from its default value. */
    fun changes(cur: UserSettings = prefs.settings.value): List<SettingsDiff.Change> = SettingsDiff.diff(defaults(cur), prefs.toJson(cur)).filterNot { isState(it.path) }

    /** Puts one setting back to its default value. */
    fun revert(path: String) = setPath(path, SettingsDiff.flatten(defaults())[path])

    /** CF-68: puts a setting back to the value it had before [e]. */
    fun undo(e: SettingEvent) {
        if (e.secret) return
        setPath(e.path, e.before?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) }.getOrNull() })
    }

    private fun setPath(path: String, value: kotlinx.serialization.json.JsonElement?) {
        prefs.update { cur -> runCatching { prefs.fromJson(SettingsDiff.set(prefs.toJson(cur), path, value)) }.getOrDefault(cur) }
    }

    fun clearHistory() {
        history.clear(); _historyCount.value++
        scope.launch(Dispatchers.IO) { historyFile.delete() }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val writer = Dispatchers.IO.limitedParallelism(1)

    /** Set by a restore: nothing of this run writes its files any more (the app restarts). */
    @Volatile private var frozen = false

    fun freeze() { frozen = true; prefs.onChange = null }

    private fun onSettingsChanged(before: UserSettings, after: UserSettings) {
        if (frozen) return
        // State leaves (dates, marks) are left out before they take a place among the 1 000 kept.
        val added = history.record(prefs.toJson(before), prefs.toJson(after), System.currentTimeMillis(), skip = ::isState)
        if (added.isEmpty()) return
        _historyCount.value++
        scope.launch(writer) { if (!frozen) runCatching { PrivateStore.writeText(historyFile, history.lines().joinToString("\n")) } }
    }

    // ---- Profiles (CF-66, CF-86) ----

    fun applyProfile(id: String, why: String) {
        val p = prefs.settings.value.profiles.firstOrNull { it.id == id } ?: return
        val overlay = Profiles.parse(p.settings).let { o ->
            var clean = kotlinx.serialization.json.JsonObject(emptyMap())
            SettingsDiff.flatten(o).filterKeys { !isLocal(it) && !SettingsDiff.isSecret(it) }.forEach { (k, v) -> clean = SettingsDiff.set(clean, k, v) }
            clean
        }
        prefs.update { cur -> runCatching { prefs.fromJson(SettingsDiff.overlay(prefs.toJson(cur), overlay)) }.getOrDefault(cur) }
        Journal.i("Automatisation", "Profil ${Journal.hidden(p.name)} appliqué ($why)")
        applyNow()
    }

    private val applying = Dispatchers.IO.limitedParallelism(1)

    /** The engines take the settings just changed now, not at the next start; one change after the other, never on the caller's thread. */
    private fun applyNow() {
        scope.launch(applying) { runCatching { engines.applySettings() }.onFailure { Journal.w("Automatisation", "Réglages non appliqués", it) } }
    }

    /**
     * Tied to this phone (folders, ports, interfaces, dates): never in a profile nor taken from one,
     * so applying a profile never empties the shared folders nor moves the ports (as EmuleProfiles).
     */
    private val localNames = setOf(
        "shareFolders", "shareHeld", "shareWhole", "finishedFolder", "tcpPort", "udpPort", "vpnInterface", "powerShare", "proxyPassword",
        "listenPort", "networkInterface", "btFolder", "emuleFolder", "backupFolder",
    )
    private fun isLocal(path: String) = path.substringAfterLast('.') in localNames || isState(path)

    /** A profile made of the chosen settings as they are now ([paths]: leaves or groups such as « emule. »). */
    fun profileFromCurrent(name: String, paths: List<String>): fr.lillite.partage.core.automation.SettingsProfile {
        val flat = SettingsDiff.flatten(prefs.toJson(prefs.settings.value))
        var doc = JsonObject(emptyMap())
        flat.filter { (p, _) -> paths.any { sel -> p == sel || (sel.endsWith(".") && p.startsWith(sel)) } && !SettingsDiff.isSecret(p) && !isLocal(p) }
            .forEach { (p, v) -> doc = SettingsDiff.set(doc, p, v) }
        return fr.lillite.partage.core.automation.SettingsProfile(java.util.UUID.randomUUID().toString(), name.trim().ifEmpty { "Profil" }, doc.toString())
    }

    // ---- Network (CF-66) ----

    @Volatile var netContext = NetContext(NetContext.Kind.NONE); private set
    private val _network = MutableStateFlow(netContext)

    /** The network now, for the screens. */
    val network: StateFlow<NetContext> = _network

    @Volatile private var lastNetworkProfile: String? = null

    /** Wi-Fi public without the VPN that its rule asks for: the networks wait (see Engines.killSwitchReason). */
    @Volatile var holdForVpn = false; private set

    fun onNetwork(given: NetContext) {
        val before = netContext
        // Android hides the Wi-Fi name in the background: the same Wi-Fi keeps the name read before.
        val ctx = if (given.kind == NetContext.Kind.WIFI && given.ssid == null && before.kind == NetContext.Kind.WIFI) given.copy(ssid = before.ssid) else given
        netContext = ctx
        _network.value = ctx
        val d = NetworkProfiles.choose(prefs.settings.value.networkRules, ctx)
        holdForVpn = d.holdForVpn
        engines.automationHold = d.holdForVpn
        val key = "${ctx.kind}/${ctx.ssid}/${d.profile}"
        val profile = d.profile
        if (profile != null && key != lastNetworkProfile) applyProfile(profile, "réseau : " + label(ctx))
        lastNetworkProfile = key
        if (before.kind != ctx.kind) event(AutoEvent.Network(ctx))
        if (before.vpn && !ctx.vpn) event(AutoEvent.VpnDown)
        runCatching { engines.applyKillSwitch() }
    }

    fun label(ctx: NetContext) = when (ctx.kind) {
        NetContext.Kind.WIFI -> "Wi-Fi" + (ctx.ssid?.trim('"')?.let { " « $it »" } ?: "")
        NetContext.Kind.MOBILE -> "données mobiles"
        NetContext.Kind.ETHERNET -> "câble"
        NetContext.Kind.NONE -> "aucun réseau"
    }

    /** Lot L3: [label] in the app's language, for the screens ([label] stays French for the journal). */
    fun shownLabel(ctx: NetContext): String = when (ctx.kind) {
        NetContext.Kind.WIFI -> ctx.ssid?.trim('"')?.let { appText(R.string.auto_reseau_wifi_nom, it) } ?: "Wi-Fi"
        NetContext.Kind.MOBILE -> appText(R.string.auto_reseau_mobile)
        NetContext.Kind.ETHERNET -> appText(R.string.auto_reseau_cable)
        NetContext.Kind.NONE -> appText(R.string.auto_reseau_aucun)
    }

    /** The name of the Wi-Fi in use (needs the location permission on Android 8.1 and later). */
    fun currentSsid(caps: android.net.NetworkCapabilities? = null): String? {
        fun clean(s: String?) = s?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        val fromCaps = if (caps != null && android.os.Build.VERSION.SDK_INT >= 29) runCatching { clean((caps.transportInfo as? android.net.wifi.WifiInfo)?.ssid) }.getOrNull() else null
        return fromCaps ?: runCatching {
            @Suppress("DEPRECATION")
            clean(context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo?.ssid)
        }.getOrNull()
    }

    // ---- « Si… alors… » (CF-86) ----

    fun event(e: AutoEvent) {
        start(e)
    }

    private fun start(e: AutoEvent): List<Pair<AutoRule, Deferred<Boolean>>> =
        AutoRules.fire(prefs.settings.value.autoRules, e).map { r -> r to scope.async { runRule(r, e) } }

    private suspend fun runRule(r: AutoRule, e: AutoEvent): Boolean = runCatching { act(r, e) }.onFailure {
        Journal.w("Automatisation", "Règle ${Journal.hidden(r.name)} : ${it.message}")
        if (r.action == MOVE) (e as? AutoEvent.DownloadDone)?.let { d -> notify(appText(R.string.panne_copie_ratee), "${d.name} (${it.message})") }
    }.isSuccess

    private suspend fun act(r: AutoRule, e: AutoEvent) {
        Journal.i("Automatisation", AutoRules.describe(r) { id -> prefs.settings.value.profiles.firstOrNull { it.id == id }?.name ?: id })
        when (r.action) {
            "SPEED_MAX", "SPEED_TURTLE" -> {
                val bt = engines.btSettings()
                prefs.update { it.slowed(r.action == "SPEED_TURTLE", bt) }
                applyNow()
            }

            "PAUSE_ALL" -> engines.transfers.value.filter { it.state != TransferState.FINISHED && it.state != TransferState.SEEDING && it.state != TransferState.PAUSED && it.state != TransferState.ERROR }
                .also { l -> pausedByRule.hold(l.map { it.network to it.id }); pausedByRule.save() }
                .forEach { t -> runCatching { engines.engineFor(t).pause(t.id) } }

            // Everything paused, except what a hold of the service keeps paused (it would pause it again at once).
            "RESUME_ALL" -> engines.transfers.value.filter { it.state == TransferState.PAUSED && (it.network to it.id) !in fr.lillite.partage.TransferService.autoPaused }
                .forEach { t -> pausedByRule.drop(t.network to t.id); runCatching { engines.engineFor(t).resume(t.id) } }
                .also { pausedByRule.save() }

            "PROFILE" -> applyProfile(r.target, "règle « ${r.name.ifBlank { AutoRules.TRIGGERS[r.trigger] ?: r.trigger }} »")

            MOVE -> (e as? AutoEvent.DownloadDone)?.let { moveAndShare(File(it.path), r.target) }

            "NOTIFY" -> notify(appText(R.string.sv_regle, r.name.ifBlank { appText(R.string.sv_automatique) }), AutoRules.describe(r))

            "STOP_APP" -> stopApp("règle automatique", appText(R.string.sv_regle_automatique))
        }
    }

    /**
     * Moves a finished file (or a torrent's folder) into the chosen folder and shares that folder
     * on eMule. What belongs to a torrent still in the list is copied, not moved (moving it would break the torrent).
     */
    private suspend fun moveAndShare(f: File, tree: String) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (tree.isBlank()) return@withContext
        check(f.exists()) { "introuvable" }
        val uri = tree.toUri()
        val dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, android.provider.DocumentsContract.getTreeDocumentId(uri))
        val seeding = engines.torrent.torrents.value.any { t ->
            val top = File(t.savePath, t.name).absolutePath
            (f.absolutePath == top || f.absolutePath.startsWith(top + File.separator) || top.startsWith(f.absolutePath + File.separator))
        }
        // CM-3: a folder shared for the first time that already holds personal documents keeps them private
        var personal = false
        if (tree !in prefs.settings.value.emule.shareFolders) {
            runCatching {
                engines.safShares.list(listOf(tree), prefs.settings.value.emule.shareSubfolders, engines.shareExclude()) { _, folder, name ->
                    if (fr.lillite.partage.core.files.PersonalFiles.kindOf(name, folder) != null) personal = true
                    false
                }
            }
        }
        val cr = context.contentResolver
        var proven = true
        fun copy(src: File, parent: android.net.Uri) {
            if (src.isDirectory) {
                val d = android.provider.DocumentsContract.createDocument(cr, parent, android.provider.DocumentsContract.Document.MIME_TYPE_DIR, src.name) ?: error("dossier refusé")
                (src.listFiles() ?: error("dossier illisible")).forEach { copy(it, d) }
            } else {
                var good = false
                fr.lillite.partage.FinishedFiles.copyWhole(
                    src.name,
                    create = { name -> android.provider.DocumentsContract.createDocument(cr, parent, "application/octet-stream", name) ?: error("fichier refusé") },
                    write = { to -> good = fr.lillite.partage.files.ProvenCopy.copy(cr, src, to, always = true) },
                    rename = { from, name -> android.provider.DocumentsContract.renameDocument(cr, from, name) },
                    delete = { android.provider.DocumentsContract.deleteDocument(cr, it) },
                    old = { name ->
                        fr.lillite.partage.FinishedFiles.child(context, uri, android.provider.DocumentsContract.getDocumentId(parent), name, folder = false)
                            ?.let { android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, it) }
                    },
                )
                proven = proven && good
            }
        }
        engines.ed2k.keepAsMoved(f.walkTopDown().filter { it.isFile }.map { it.name }.toList())
        copy(f, dir)
        // Deleted only once the whole copy is read back the same (DG-71), and never what a torrent still shares.
        val moved = !seeding && proven
        if (moved) f.deleteTree()
        prefs.update { s -> if (tree in s.emule.shareFolders) s else s.copy(emule = sharedByRule(s.emule, tree, personal)) }
        if (personal) notify(appText(R.string.prot_dossier_personnel_titre), appText(R.string.prot_dossier_personnel_texte))
        Journal.i("Automatisation", (if (moved) "Déplacé" else if (seeding) "Copié" else "Copié sans contrôle possible, original gardé,") + " et partagé : ${Journal.hidden(f.name)}")
        // its end action may delete the files next: not without a proven copy
        check(proven || !seeding) { appText(R.string.panne_copie_differente) }
    }

    private fun notify(title: String, text: String) = runCatching {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("automatisation", appText(R.string.sv_automatisation), android.app.NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(7960 + (title.hashCode() and 0x1F), androidx.core.app.NotificationCompat.Builder(context, "automatisation")
            .setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle(title).setContentText(text)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).build())
    }

    // ---- CF-88: stop when everything is done ----

    /** [why] goes to the journal, in French; [shown] to the notification, in the app's language. */
    fun stopApp(why: String, shown: String) {
        Journal.i("Automatisation", "Arrêt de l'appli : $why")
        notify(appText(R.string.sv_appli_arretee), appText(R.string.sv_appli_arretee_raison, shown))
        // Through the service when it runs (it stops itself after the engines); otherwise the
        // engines directly: starting the service now would start the engines again first.
        if (fr.lillite.partage.TransferService.running) {
            runCatching { fr.lillite.partage.TransferService.stopAll(context) }
                .onFailure { scope.launch(Dispatchers.IO) { runCatching { engines.stop() } } }
        } else {
            scope.launch(Dispatchers.IO) { runCatching { engines.stop() } }
        }
    }

    private var hadWork = false

    /** Transfers paused by a « tout mettre en pause » rule: like the holds, they still count as unfinished. */
    private val pausedByRule get() = fr.lillite.partage.TransferService.pausedByRule

    /** Paused by the user, not by a hold of the service nor by a rule. */
    private fun pausedByUser(t: fr.lillite.partage.core.TransferInfo) =
        t.state == TransferState.PAUSED && (t.network to t.id) !in fr.lillite.partage.TransferService.autoPaused && (t.network to t.id) !in pausedByRule

    private fun checkStopWhenDone() {
        val s = prefs.settings.value
        if (s.stopWhenDone == 0) { hadWork = false; return }
        val list = engines.ownTransfers()
        // Ratios come from BitTorrent (eMule has none per file: its finished files count as reached).
        val ratios = runCatching { engines.torrent.torrents.value.associate { it.id to it.ratio.toDouble() } }.getOrDefault(emptyMap())
        val items = list.map { t ->
            val ratio = if (t.network == fr.lillite.partage.core.NetworkId.BITTORRENT) ratios[t.id] else Double.MAX_VALUE
            // A transfer in error does not move any more: like one paused by the user, it is left aside.
            StopWhenDone.Item(t.progress >= 1f || t.state == TransferState.FINISHED || t.state == TransferState.SEEDING, pausedByUser(t) || t.state == TransferState.ERROR, ratio)
        }
        // Only after something was downloading in this run: opening the app never stops it at once.
        if (items.any { !it.finished && !it.pausedByUser }) hadWork = true
        if (hadWork && StopWhenDone.shouldStop(s.stopWhenDone, items, s.stopRatio.toDouble())) {
            hadWork = false
            if (s.stopWhenDone == 2) stopApp("tout est téléchargé et le ratio ${s.stopRatio} est atteint", appText(R.string.sv_ratio_atteint, s.stopRatio))
            else stopApp("tous les téléchargements sont finis", appText(R.string.sv_tout_fini))
        }
    }

    // ---- CF-85: traffic of both networks ----

    private val trafficFile = File(context.filesDir, "statistiques-trafic.tsv")

    /** Read from its file by [start], off the main thread. */
    val traffic = TrafficHistory()

    /** VT-T15: what the mobile data beside the Wi-Fi had carried at the last sample. */
    private var besideSeen = TrafficHistory.Total()

    private fun sampleTraffic() {
        val link = when (netContext.kind) {
            NetContext.Kind.WIFI, NetContext.Kind.ETHERNET -> TrafficHistory.Link.WIFI
            NetContext.Kind.MOBILE -> TrafficHistory.Link.MOBILE
            NetContext.Kind.NONE -> TrafficHistory.Link.OTHER
        }
        val today = LocalDate.now()
        val carried = engines.wifiAndMobile.carried
        val beside = TrafficHistory.Total(carried.down - besideSeen.down, carried.up - besideSeen.up)
        runCatching {
            val s = engines.torrent.stats.value
            if (traffic.sample(TrafficHistory.Net.BITTORRENT, s.allTimeDownload, s.allTimeUpload, link, today, beside)) besideSeen = carried
        }
        runCatching { engines.ed2k.stats.snapshot().total.let { traffic.sample(TrafficHistory.Net.ED2K, it.downloaded, it.uploaded, link, today) } }
    }

    // ---- Battery, charger, finished downloads ----

    private var lastBattery = -1
    private var lastCharging: Boolean? = null

    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> if (lastCharging != true) { lastCharging = true; event(AutoEvent.Charger(true)) }

                Intent.ACTION_POWER_DISCONNECTED -> if (lastCharging != false) { lastCharging = false; event(AutoEvent.Charger(false)) }

                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (level < 0 || scale <= 0) return
                    val pct = level * 100 / scale
                    if (lastBattery >= 0 && pct != lastBattery) event(AutoEvent.Battery(pct, lastBattery))
                    lastBattery = pct
                }
            }
        }
    }

    /** A rule copies the finished files elsewhere. */
    fun copiesFiles() = prefs.settings.value.autoRules.any { it.enabled && it.action == MOVE }

    /**
     * A download finished (both networks), for the rules.
     * Comes back once the copies asked by the rules are over: the end action of a torrent may delete its files
     * next. False when one of them failed: these files must then stay (DG-71).
     */
    suspend fun downloadDone(name: String, path: String): Boolean =
        start(AutoEvent.DownloadDone(name, path)).filter { it.first.action == MOVE }.map { it.second.await() }.all { it }

    /** Something was downloading since the last « all done »: the event fires on a real end, never at launch. */
    private var workSinceDone = false

    private fun checkAllDone() {
        val list = engines.ownTransfers()
        val working = list.any { it.state in ACTIVE || (it.state == TransferState.PAUSED && !pausedByUser(it)) }
        if (working) { workSinceDone = true; return }
        if (workSinceDone && list.isNotEmpty()) { workSinceDone = false; event(AutoEvent.AllDone) }
    }

    /** Called once, off the main thread (it reads and decrypts its files). */
    fun start() {
        runCatching { history.load(PrivateStore.readLines(historyFile)) }
        runCatching { traffic.load(PrivateStore.readLines(trafficFile)) }
        _historyCount.value++
        prefs.onChange = ::onSettingsChanged
        // CF-87: the receiver follows the setting (also after a restore or a sync).
        val pm = context.packageManager
        val cn = android.content.ComponentName(context, ExternalCommands::class.java)
        val on = pm.getComponentEnabledSetting(cn) == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        if (on != prefs.settings.value.externalCommands) ExternalCommands.setEnabled(context, prefs.settings.value.externalCommands)
        runCatching {
            val f = IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(Intent.ACTION_BATTERY_CHANGED) }
            androidx.core.content.ContextCompat.registerReceiver(context, power, f, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        scope.launch {
            // The current minute is not « reached » by opening the app: a rule at 02:00 does not fire at a 02:00 launch.
            var minute = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            var tick = 0
            while (true) {
                runCatching { checkStopWhenDone() }
                runCatching { checkAllDone() }
                val now = java.time.LocalTime.now()
                val m = now.hour * 60 + now.minute
                if (m != minute) { minute = m; BackgroundErrors.guarded("Automatisation", "règles à heure fixe") { event(AutoEvent.Minute(m)) } }
                if (tick % 2 == 0) runCatching { sampleTraffic() }
                if (frozen) break
                if (tick % 10 == 0) launch(writer) { if (!frozen) runCatching { PrivateStore.writeText(trafficFile, traffic.lines().joinToString("\n")) } }
                if (tick % 60 == 0) launch(Dispatchers.IO) { runCatching { Backups.runIfDue(context, engines, prefs) } }
                if (tick % 60 == 30) launch(Dispatchers.IO) { runCatching { fr.lillite.partage.health.BaseWatch.runIfDue(context) } }
                if (tick % 60 == 45) launch(Dispatchers.IO) { runCatching { HandoverArrival.cleanExpired(context) } }
                tick++
                delay(30_000)
            }
        }
    }

    companion object {
        private val ACTIVE = setOf(TransferState.DOWNLOADING, TransferState.METADATA, TransferState.STALLED, TransferState.CHECKING, TransferState.QUEUED)
    }
}

/** The settings once a rule shares [tree]; [personal]: it already held personal documents, kept private unless the user said otherwise. */
internal fun sharedByRule(e: fr.lillite.partage.EmuleSettings, tree: String, personal: Boolean) = e.copy(
    shareFolders = e.shareFolders + tree,
    shareHeld = if (personal && tree !in e.shareWhole) (e.shareHeld + tree).distinct() else e.shareHeld,
)

/** Reduced speed on or off on both networks; [bt]: BitTorrent's settings when none are saved yet. */
internal fun UserSettings.slowed(on: Boolean, bt: fr.lillite.partage.bittorrent.BtSettings): UserSettings =
    copy(bt = (this.bt ?: bt).copy(altSpeed = on), emule = emule.copy(altRates = on))
