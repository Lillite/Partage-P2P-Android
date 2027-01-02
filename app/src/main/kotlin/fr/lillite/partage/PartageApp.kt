package fr.lillite.partage

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.core.content.edit
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.StartMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

enum class Link { NONE, WIFI, MOBILE }

class PartageApp : Application() {
    lateinit var prefs: Prefs
        private set

    /** PN-21: three crashes in a row: the app waits on its rescue page, and nothing of it starts. */
    val rescue: Boolean get() = crashes.startMode == StartMode.RESCUE

    /** Built by [start]; on the rescue page only when something asks for it (a backup), and never twice if that crashed the app. */
    private val builtEngines = lazy {
        val mark = getSharedPreferences("secours", MODE_PRIVATE)
        if (rescue) {
            check(!mark.getBoolean("moteurs", false)) { "moteurs laissés de côté : leur ouverture a fait planter l'appli" }
            mark.edit(commit = true) { putBoolean("moteurs", true) }
            TransferService.readHeld(filesDir)
        }
        Engines(this, prefs, rescue)
    }

    val engines: Engines get() = builtEngines.value

    /** PN-23. */
    val internet by lazy { fr.lillite.partage.networks.InternetWatch(io) { engines.transfers.value.any { it.downRate > 0 || it.upRate > 0 } } }

    /** PN-29. */
    lateinit var resumeNotice: fr.lillite.partage.health.ResumeNotice
        private set

    /** The user's seedboxes, one store for the whole app (sending, and the search of RS-19). */
    val seedboxes: SeedboxStore by lazy { SeedboxStore.shared(this) }

    /** RS-102: the user's own instance whose torrents are imported. */
    val instances: InstanceStore by lazy { InstanceStore(this) }
    lateinit var crashes: CrashReports
    lateinit var updater: fr.lillite.partage.update.Updater
        private set

    /** Background work that must outlive a screen: engine calls that can wait on the session lock. */
    val io: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Appli"))

    /** What the BitTorrent tab keeps while no screen is open (lot 1a). */
    lateinit var btMonitor: BtMonitor
        private set
    lateinit var btOrganizer: BtOrganizer
        private set

    /** Lot 3b: phone state, mobile quota, VPN interfaces and country ranges for BitTorrent. */
    lateinit var btAutomation: BtAutomationWatch
        private set

    private val _link = MutableStateFlow(Link.NONE)
    val link: StateFlow<Link> = _link.asStateFlow()

    // CF-62: the language chosen for the app alone, before anything reads a text.
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(fr.lillite.partage.i18n.AppLanguage.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        fr.lillite.partage.i18n.AppLanguage.applyToEngines(this)
        // CF-62 (lot L3): the screens read their texts in the language of the app, from anywhere.
        fr.lillite.partage.i18n.AppText.install(this)
        // The I2P router's own process (I2pService) needs none of the app: no engines, no journal.
        if (Application.getProcessName().let { it.endsWith(":i2p") || it.endsWith(RestartActivity.PROCESS) }) return
        // PF-E4: Android 9 keeps the last screen in its accessibility pool after a rotation
        fr.lillite.partage.diag.ViewLocationHolderFix.install(this)
        fr.lillite.partage.diag.Sections.trace(fr.lillite.partage.diag.Sections.LANCEMENT) { start() }
    }

    // PF-E2: display caches (posters, thumbnails) shrink or empty; engines and transfers untouched.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        fr.lillite.partage.diag.DisplayCaches.trim(level)
    }

    /** Memory of the phone in bytes (0 when Android does not say). */
    fun totalRam(): Long = runCatching {
        android.app.ActivityManager.MemoryInfo().also { getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.totalMem
    }.getOrDefault(0L)

    /** The BitTorrent watchers: graphs and notifications (lot 1a), folders and « everything done » (lot 3a), automation (lot 3b), updates of the lists (RS-103). */
    private fun startBtWatchers() {
        btMonitor = BtMonitor(this, engines) { link.value }.also { it.start() }
        btOrganizer = BtOrganizer(this, engines).also { it.start() }
        btAutomation = BtAutomationWatch(this, engines).also { it.start() }
        // RS-103: the lists imported once are looked at again at the pace set
        runCatching { ListUpdateJob.schedule(this, prefs.settings.value.listUpdateDays, ListUpdateJob.harvests(this)) }
        // RS-109: the size of the index the user chose, with the room imports leave
        prefs.settings.map { Triple(it.indexMaxTorrents, it.importMinFreeGb, it.importFreePercent) }.distinctUntilChanged().onEach { (max, gb, pct) ->
            val t = engines.torrent
            val wanted = max.coerceIn(0, INDEX_MAX_TORRENTS_MAX)
            // published at once (the index is not opened for it: it reads this at its next look)
            t.indexSize = if (wanted == 0) null else fr.lillite.partage.bittorrent.DhtIndex.SizeChoice(
                wanted, t.defaultImportSpace(gb.coerceIn(1, IMPORT_MIN_FREE_GB_MAX).toLong() shl 30, pct.coerceIn(0, IMPORT_PERCENT_MAX)),
            )
        }.launchIn(io)
        // RS-104: the enrichment's daily cap, read by the engine at each round
        prefs.settings.map { it.enrichPerDay }.distinctUntilChanged().onEach { engines.torrent.enrichPerDay = it.coerceIn(0, ENRICH_PER_DAY_MAX) }.launchIn(io)
    }

    /** PN-10: the time since the phone started, which no change of date moves, and which start it is. */
    private fun countElapsedTime() {
        fr.lillite.partage.core.Elapsed.source = android.os.SystemClock::elapsedRealtime
        // with the installation: a backup put back on another phone never passes for the same start
        runCatching { "${Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT)}-${packageManager.getPackageInfo(packageName, 0).firstInstallTime}" }
            .onSuccess { fr.lillite.partage.core.Elapsed.boot = it }
    }

    /** Everything the app's own process needs, in named steps measured by the CI (cahier PF-H4). */
    private fun start() {
        val sections = fr.lillite.partage.diag.Sections
        countElapsedTime()
        sections.trace(sections.JOURNAL) {
            // UsableSpace: the log only needs the space really free now, not clearable caches.
            @android.annotation.SuppressLint("UsableSpace") val free = { filesDir.usableSpace }
            Journal.open(java.io.File(filesDir, "journal"), freeSpace = free)
            crashes = CrashReports(this).also { it.install() }
            BackgroundErrors.report = { task, e -> crashes.background(task, e) }
        }
        // RS-92: the presets follow this phone's memory and descriptors, known before any setting is read
        fr.lillite.partage.bittorrent.ActiveLimits.phone = fr.lillite.partage.bittorrent.ActiveLimits.Phone(totalRam(), fr.lillite.partage.bittorrent.ActiveLimits.fdLimit())
        prefs = sections.trace(sections.REGLAGES) { Prefs(this) }
        openVault()
        fr.lillite.partage.core.security.PrivateStore.sealWrites = prefs.settings.value.encryptPrivate
        CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("Appli")).let { scope ->
            prefs.settings.map { it.encryptPrivate }.distinctUntilChanged().onEach { fr.lillite.partage.core.security.PrivateStore.sealWrites = it }.launchIn(scope)
        }
        if (rescue) {
            Journal.level = Journal.Level.DEBUG
            Journal.w("Appli", "Page de secours · ${crashes.describeApp()}")
            Rescue.tell(this)
            return
        }
        getSharedPreferences("secours", MODE_PRIVATE).edit { remove("moteurs") }
        // PN-3: a restore asked for before this start, put in place before any store reads its file
        runCatching { fr.lillite.partage.automation.Restores.putFilesBack(this, prefs) }.onFailure { Journal.e("Sauvegarde", "Restauration", it) }
        fr.lillite.partage.core.security.PrivateStore.sealWrites = prefs.settings.value.encryptPrivate
        Journal.level = if (prefs.settings.value.detailedLog) Journal.Level.DEBUG else Journal.Level.INFO
        // PF-D1: before the engines are built, so their own disk reads on the main thread are noted too.
        fr.lillite.partage.diag.AppWatch.strictModeFor(this, prefs.settings.value.detailedLog)
        Journal.i("Appli", "Lancement · ${crashes.describeApp()}")
        followDetailedLog()
        TransferService.readHeld(filesDir)
        io.launch { listOf(TransferService.autoPaused, TransferService.pausedByWidget, TransferService.pausedByRule).forEach { it.warm() } }
        sections.trace(sections.MOTEURS) { engines.hashCode() }
        resumeNotice = fr.lillite.partage.health.ResumeNotice(this)
        engines.onRunning = resumeNotice::running
        runCatching { fr.lillite.partage.automation.Restores.putRestBack(this, engines) }.onFailure { Journal.e("Sauvegarde", "Restauration", it) }
        followCrashes(this)
        engines.onStartFailure = { name, e -> crashes.record("demarrage-$name", e) }
        startBtWatchers()
        crashes.appState = { fr.lillite.partage.diag.ReportContext.build(this) }
        fr.lillite.partage.diag.AppWatch.install(this)
        startAroundEngines()
    }

    /** What lives beside the engines: updates, clean-ups, watchers, the network. */
    private fun startAroundEngines() {
        updater = fr.lillite.partage.update.Updater(this).also { u -> io.launch { runCatching { u.deleteOldPackages() } } }
        // PN-12: what a passage from another phone left when the app was killed
        io.launch {
            fr.lillite.partage.automation.HandoverArrival.cleanLeftovers(this@PartageApp)
            fr.lillite.partage.automation.Handovers.cleanLeftovers(this@PartageApp)
            fr.lillite.partage.automation.Backups.cleanScratch(this@PartageApp)
            fr.lillite.partage.ui.UsbKeys.noteKeys(this@PartageApp)
        }
        // PF-F1: posters and covers kept on disk as long as their site allows (public pictures only).
        fr.lillite.partage.search.PublicImages.install(java.io.File(cacheDir, "images-publiques"))
        // PF-C15: the sites' definitions shipped in the app are read now, off the main thread.
        io.launch { runCatching { engines.sites.warm() } }
        io.launch { runCatching { StorageMeasures.cleanLeft(this@PartageApp) } }
        watchUpdates()
        // Icon shortcuts (CF-74): tabs and the last conversations, kept up to date.
        CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("Appli")).let { scope ->
            kotlinx.coroutines.flow.combine(
                engines.ed2k.community.conversations,
                prefs.settings.map { it.discreetMessages }.distinctUntilChanged(),
                prefs.settings.map { Display.offersRescue(it.display) }.distinctUntilChanged(), // AF-25
            ) { c, d, a -> Triple(c, d, a) }
                .onEach { (c, d, a) -> runCatching { Shortcuts.update(this, c, d, a) } }
                .launchIn(scope)
        }
        // EM-1: the eMule profile follows this phone and the network until the user picks one
        EmuleAutoProfile.install(this)
        // EM-18: start time of eMule for « État d'eMule », and the gentle self-repair
        EmuleHealthWatch.install(this)
        fr.lillite.partage.remote.RemoteFinishWatch.install(this)
        // LE-46..LE-51: notifications by Telegram and e-mail, and the bot (nothing until set up)
        fr.lillite.partage.notify.RemoteNotify.install(this)
        watchNetwork()
        fr.lillite.partage.health.EmergencySave(this).install()
        // Lot A: settings history, network profiles, rules, stop when done, traffic, scheduled backups.
        io.launch { runCatching { engines.automation.start() }.onFailure { Journal.w("Automatisation", "Démarrage impossible", it) } }
    }

    /** Daily check for a new version (when allowed), and its download on Wi-Fi when wanted. */
    private fun watchUpdates() {
        io.launch {
            kotlinx.coroutines.delay(60_000)
            while (true) {
                BackgroundErrors.guarded("Appli", "recherche d'une mise à jour") {
                    if (updater.due()) {
                        val r = updater.check(auto = true)
                        if (r is fr.lillite.partage.update.Updater.State.Available && prefs.settings.value.autoDownloadUpdate && link.value == Link.WIFI) {
                            updater.download(r.release, r.asset)
                        }
                    }
                }
                kotlinx.coroutines.delay(3600_000L)
            }
        }
    }

    /** The detailed log setting: the log's level, and StrictMode in the optimised build (PF-D1). */
    private fun followDetailedLog() {
        CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("Appli")).let { scope ->
            prefs.settings.map { it.detailedLog }.distinctUntilChanged().onEach {
                Journal.level = if (it) Journal.Level.DEBUG else Journal.Level.INFO
            }.launchIn(scope)
        }
        // StrictMode watches the thread that sets it: the main thread follows the setting.
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + BackgroundErrors.handler("Appli")).let { scope ->
            prefs.settings.map { it.detailedLog }.distinctUntilChanged().onEach {
                fr.lillite.partage.diag.AppWatch.strictModeFor(this, it)
            }.launchIn(scope)
        }
    }

    /** Adapts the engines to the active link: full speed on Wi-Fi, lighter on mobile data. */
    @Volatile private var lastVpn: Boolean? = null

    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        // no callback comes while there is no network at all: said at once (the I2P router starts offline)
        if (cm.activeNetwork == null) engines.onNetworkLost()
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                val l = if (unmetered) Link.WIFI else Link.MOBILE
                val roaming = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
                if (engines.roaming != roaming) {
                    Journal.i("Connexion", if (roaming) "Itinérance : limites eMule d'itinérance" else "Fin de l'itinérance")
                    engines.roaming = roaming
                }
                // a network is there (validated or not): the I2P router is told after a loss
                engines.onNetworkUp()
                internet.changed(caps)
                // CX-4: a recovery waiting for the network to settle runs as soon as Android validates it.
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) engines.onNetworkValidated() else engines.onNetworkNotValidated()
                val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                // JR-40: a VPN that drops while something downloads.
                if (lastVpn == true && !vpn && engines.transfers.value.any { it.state == fr.lillite.partage.core.TransferState.DOWNLOADING }) {
                    Journal.anomaly("VPN coupé", "vpn", "Le VPN s'est coupé pendant un téléchargement : le trafic passe maintenant sans lui")
                }
                lastVpn = vpn
                // CF-66: the profile of this network (known Wi-Fi, public Wi-Fi, mobile data).
                val kind = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> fr.lillite.partage.core.automation.NetContext.Kind.WIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> fr.lillite.partage.core.automation.NetContext.Kind.MOBILE
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> fr.lillite.partage.core.automation.NetContext.Kind.ETHERNET
                    vpn -> engines.automation.netContext.kind
                    else -> fr.lillite.partage.core.automation.NetContext.Kind.NONE
                }
                val ssid = if (kind == fr.lillite.partage.core.automation.NetContext.Kind.WIFI) engines.automation.currentSsid(caps) else null
                runCatching { engines.automation.onNetwork(fr.lillite.partage.core.automation.NetContext(kind, ssid, vpn)) }
                if (_link.value != l) {
                    Journal.i("Connexion", "Réseau par défaut : $l (VPN ${caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)})")
                    _link.value = l
                    engines.applyLink(l)
                }
            }

            private var lastAddresses: String? = null
            private var lastNetwork: Network? = null

            /** A new network or new addresses on it (another Wi-Fi, a VPN, a new IPv6 prefix). */
            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                val addresses = "$network " + lp.linkAddresses.map { it.address.hostAddress }.sorted().joinToString(",")
                if (lastNetwork != null && lastNetwork != network) engines.onNetworkReplaced()
                lastNetwork = network
                if (lastAddresses != null && lastAddresses != addresses) {
                    Journal.i("Connexion", "Adresses changées : BitTorrent et eMule reprennent sur le nouveau réseau")
                    engines.onNetworkChanged()
                }
                lastAddresses = addresses
            }

            override fun onLost(network: Network) {
                Journal.w("Connexion", "Plus de réseau")
                _link.value = Link.NONE
                // the same network back is a change too: everything was cut meanwhile (CX-65)
                lastAddresses = ""
                engines.onNetworkLost()
                internet.lost()
                runCatching { engines.automation.onNetwork(fr.lillite.partage.core.automation.NetContext(fr.lillite.partage.core.automation.NetContext.Kind.NONE)) }
            }
        })
    }
}
