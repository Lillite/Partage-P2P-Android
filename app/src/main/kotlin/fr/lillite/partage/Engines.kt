package fr.lillite.partage

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import androidx.core.content.edit
import androidx.core.net.toUri
import fr.lillite.partage.bittorrent.ActiveLimits
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.bittorrent.toHit
import fr.lillite.partage.bittorrent.vuze.i2p.VuzeI2pChat
import fr.lillite.partage.bittorrent.vuzeDhtBinds
import fr.lillite.partage.bittorrent.vuzeDhtStopReason
import fr.lillite.partage.bittorrent.withMeasuredActive
import fr.lillite.partage.bittorrent.withMeasuredTribler
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.receivedLastHour
import fr.lillite.partage.ed2k.Ed2kEngine
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.ApiBaySource
import fr.lillite.partage.search.InternetArchiveSource
import fr.lillite.partage.search.KnabenSource
import fr.lillite.partage.search.RssSearchSource
import fr.lillite.partage.search.TorrentsCsvSource
import fr.lillite.partage.search.TorznabSource
import fr.lillite.partage.search.YtsSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Notification « coupure générale » (CF-83). */
private const val KILL_NOTIFY_ID = 7950
/** Notification « connexion à l'interface web » (CF-84). */
private const val WEB_LOGIN_NOTIFY_ID = 7951

/**
 * Owns every network engine. One instance for the whole process.
 *
 * [rescue] (PN-21): opened by the rescue page only to save what they hold: no background work, nothing starts.
 */
class Engines(private val context: Context, val prefs: Prefs, private val rescue: Boolean = false) {
    private val scope = engineScope(rescue)

    /** When this process started (app/processInfo of the qBittorrent API, LE-15). */
    private val appStartedAt = System.currentTimeMillis()

    private fun appVersionName(): String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    /**
     * PF-I1 to PF-I10: the processor limit. Read before the engines are built (their settings take
     * its overlay), sampled by the transfer service. Its steps lie over the settings, never in them.
     */
    val cpu = fr.lillite.partage.diag.CpuWatch(context) { prefs.settings.value.cpuLimit }

    init {
        // PF-I5: eMule's background hashing of shared files waits between two blocks while the step asks it to
        fr.lillite.partage.ed2k.Ed2kHasher.sharingPaused = { cpu.state.value.overlay.hashingPaused }
    }

    /**
     * PF-I5: each network's rates (down, up; bytes/s) measured when the « débit » step began; the
     * temporary caps are a share of them. A network that moved nothing yet is measured again.
     */
    private val cpuBases = java.util.concurrent.ConcurrentHashMap<fr.lillite.partage.core.NetworkId, Pair<Long, Long>>()

    private val cpuOverlay: fr.lillite.partage.core.cpu.CpuOverlay get() = cpu.state.value.overlay

    /** PF-I5: the temporary rate cap of one network (bytes/s, 0 = none). eMule's transfers count Kad's too. */
    private fun cpuCap(net: fr.lillite.partage.core.NetworkId, up: Boolean): Long {
        val share = cpuOverlay.rateShare
        if (share >= 1.0) return 0
        val base = cpuBases[net] ?: return 0
        return fr.lillite.partage.core.cpu.cpuRateCap(if (up) base.second else base.first, share)
    }

    private fun networkOf(t: TransferInfo) =
        if (t.network == fr.lillite.partage.core.NetworkId.KAD) fr.lillite.partage.core.NetworkId.ED2K else t.network

    /** Measures the networks without a base yet; true when one was found (its cap is new). */
    private fun measureCpuBases(): Boolean {
        var found = false
        val list = transfers.value
        for (net in listOf(fr.lillite.partage.core.NetworkId.BITTORRENT, fr.lillite.partage.core.NetworkId.ED2K)) {
            val b = cpuBases[net]
            if (b != null && (b.first > 0 || b.second > 0)) continue
            val mine = list.filter { networkOf(it) == net }
            val now = mine.sumOf { it.downRate } to mine.sumOf { it.upRate }
            cpuBases[net] = now
            if (now.first > 0 || now.second > 0) found = true
        }
        return found
    }

    /**
     * PF-I1 to PF-I5: one reading of the processor limit (every 5 s, on its own thread, whatever
     * the screens and the service do); a new step, or a rate base measured at last, goes to the
     * engines at once.
     */
    fun cpuTick(force: Boolean = false) {
        val changed = cpu.sampleIfDue(force)
        val rates = cpuOverlay.rateShare < 1.0
        if (!rates) cpuBases.clear()
        val measured = rates && measureCpuBases()
        if (changed || measured) applyCpuStep()
    }

    private val cpuLoop = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Started with the engines (every property is built by then), once, for the app's life. */
    private fun startCpuLoop() {
        if (!cpuLoop.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching { cpuTick() }.onFailure { Journal.w("Processeur", "Relevé : ${it.message}") }
                kotlinx.coroutines.delay(fr.lillite.partage.diag.CpuWatch.EVERY_MS)
            }
        }
    }

    /**
     * PF-I5, PF-I6: a new step of the processor limit, applied to the running engines over their
     * settings (which are not touched). Transfers, peers and sources stay as they are (PF-I7).
     */
    fun applyCpuStep() {
        // its own lock, not the engines' one: start() can hold that for long, and no engine thread waits on this one
        synchronized(cpuApply) {
            if (!started) return
            runCatching { applyBitTorrent() }.onFailure { Journal.w("Processeur", "Palier BitTorrent : ${it.message}") }
            runCatching { ed2k.reconfigure(ed2kOptions()) }.onFailure { Journal.w("Processeur", "Palier eMule : ${it.message}") }
        }
    }

    private val cpuApply = Any()
    private val btApply = Any()

    /**
     * The app's own folder on shared storage (Android/data/…): where downloads went before
     * December 2026, and the fallback when the chosen folder cannot be written to.
     */
    val downloadRoot: File =
        (context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "telechargements")).apply { mkdirs() }

    private val folderChoice = fr.lillite.partage.files.FolderNotices.choice(context)

    /** BitTorrent: the folder chosen in the settings, by default the phone's Download folder. */
    fun btFolder(): File = usable(prefs.settings.value.btFolder, Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "BitTorrent")

    /**
     * eMule: the folder chosen in the settings, by default Download/eMule. eMule shares every file
     * of its folder: the whole of Download would share the user's other files too.
     */
    fun emuleFolder(): File = usable(
        prefs.settings.value.emuleFolder,
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "eMule"), "eMule",
    )

    private fun usable(chosen: String, default: File, name: String): File =
        folderChoice.pick(name, chosen.takeIf { it.isNotBlank() }?.let(::File) ?: default, File(downloadRoot, name))

    /** PN-14: the folders that cannot be written to now, by network. */
    val folderProblems get() = folderChoice.problems

    /** After a folder setting changed or a storage permission was granted: new downloads go there. */
    @Synchronized
    fun refreshFolders() {
        val bt = btFolder()
        if (torrent.downloadDir.absolutePath != bt.absolutePath) torrent.downloadDir = bt
        val em = emuleFolder()
        if (ed2k.downloadDir.absolutePath != em.absolutePath) ed2k.downloadDir = em
    }

    /** The eMule server list, kept in server.met; the app's own list fills it on first start. */
    val ed2kServers = fr.lillite.partage.ed2k.ServerList(File(context.filesDir, "ed2k/server.met"), ::bundledServers)
        .also { l -> scope.launch(Dispatchers.IO) { l.ensureLoaded() } }
        // AE-9: no server left to dial, the directories are read again at once (if updates are on)
        .also { l -> l.rereadDirectories = { prefs.settings.value.emule.let { e -> e.updateListOnStart && e.listUrls.isNotEmpty() }.also { if (it) updateServerList(force = true) } } }

    val btDownloadDir: File get() = torrent.downloadDir

    /**
     * Activities on screen (the app is « open »). Declared before [torrent]: its first settings
     * ([torrentSettings], RS-55) already read [appVisible] while the engines are being built.
     */
    private val visibleActivities = java.util.concurrent.atomic.AtomicInteger()
    val appVisible: Boolean get() = visibleActivities.get() > 0

    /** CX-60: the VPN's forwarded port, given to one network (the others keep theirs); before [torrent], whose settings read it. */
    @Volatile private var vpnPorts = fr.lillite.partage.ed2k.VpnPorts()

    /** CX-60: the ports the VPN gave last (TCP, UDP), null when none. */
    @Volatile private var vpnRaw: Pair<Int, Int>? = null

    /** TM-11: one outside test for both networks: the service is asked at most once a minute. */
    private val outsideWays = fr.lillite.partage.core.net.OutsideTest().let { t -> fr.lillite.partage.core.net.OutsideWays(test = t::reached) }

    val torrent = TorrentEngine(
        dataDir = File(context.filesDir, "bittorrent"),
        downloadDir = btFolder(),
        settings = torrentSettings(Link.WIFI),
        outsideWays = outsideWays,
    ).also { t ->
        t.liveAddresses = ::liveAddresses // CX-65
        t.openWithoutBox = { prefs.settings.value.openWithoutBox }
        // the system can also free cached data of other apps for a download
        val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
        t.freeSpaceOf = { path ->
            runCatching { storage.getAllocatableBytes(storage.getUuidForPath(File(path))) }.getOrElse { File(path).usableSpace }
        }
        // RS-9/RS-13: the DHT index runs faster only on Wi-Fi with the charger plugged in.
        t.onCharger = { link == Link.WIFI && charging() }
        // RS-55: the app on screen (index at full power), the phone's thermal state, mobile data.
        t.appForeground = { appVisible }
        t.onMetered = { link == Link.MOBILE }
        t.thermalOk = ::thermalOk
        // CX-61: a port drawn for BitTorrent is never another network's (read at each draw, never while building)
        t.otherNetworksPorts = { otherNetworksPorts() }
        t.chosenProfile = { btSettings().profile }
        // OPT-16: what is known of each box, by network
        t.networkKey = ::networkKey
        // OPT-18: tells the processor limiter's cap from the user's own limit
        t.processorCap = { cpuCap(fr.lillite.partage.core.NetworkId.BITTORRENT, up = false) }
    }

    /** RS-51/RS-55: false once Android says the phone is warming up (moderate and above, API 29+). */
    private fun thermalOk(): Boolean = fr.lillite.partage.diag.thermalStatus(context) < android.os.PowerManager.THERMAL_STATUS_MODERATE

    /** VT-T15: BitTorrent through the Wi-Fi and the mobile data together; started with the networks. */
    val wifiAndMobile = fr.lillite.partage.networks.WifiAndMobile(context, prefs.settings, torrent, ::killSwitchReason, ::thermalOk, { mobileQuotaFull() })

    /** LD-16: said by [BtAutomationWatch], which counts it. */
    @Volatile var mobileQuotaFull: () -> Boolean = { false }

    /** Ports chosen by the VPN assistant (port forwarding), over the user's. */
    @Volatile private var portsOverride: Pair<Int, Int>? = null

    /** Random port mode: the ports drawn for this run of the app. */
    @Volatile private var runPortsDrawn: Pair<Int, Int>? = null
    private val runPorts: Pair<Int, Int>
        get() = runPortsDrawn ?: run {
            val tcp = drawEd2kTcpPort()
            (tcp to (if (tcp + 10 > 65_535) tcp - 10 else tcp + 10)).also { runPortsDrawn = it }
        }

    /**
     * CX-61: eMule's new TCP port (its UDP port is this one + 10, both checked): 10000–60000, out of
     * the phone's dynamic range, of BitTorrent's default ports and of the services' ports, free on the
     * phone and not another network's. A port already kept is never drawn again.
     */
    private fun drawEd2kTcpPort(): Int {
        val taken = buildSet {
            add(torrent.listenPort); (i2pPortKept ?: keptI2pPort())?.let { add(it) }
            add(prefs.settings.value.webUiPort); add(LSD_PORT); add(fr.lillite.partage.ed2k.LanCast.PORT)
            // the first draw runs while eMule's engine is built, before the registry exists (nothing declared yet)
            runCatching { portRegistry.declared() }.getOrDefault(emptyList()).filter { it.owner != "eMule" }.forEach { add(it.port); add(it.port - 10) }
        }
        return fr.lillite.partage.core.net.PortDraw.draw(10_000..60_000, taken, alsoAllowed = {
            (it + 10) !in taken && fr.lillite.partage.core.net.PortDraw.allowed(it + 10) && fr.lillite.partage.core.net.PortDraw.free(it + 10)
        })
    }

    /** CX-61: the I2P router's port kept in its file, read without drawing one (null when none yet). */
    private fun keptI2pPort(): Int? = runCatching {
        java.io.File(context.filesDir, "i2p-port.txt").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
    }.getOrNull()

    /**
     * CX-41: eMule found its ports taken on the phone and moved them: kept, so the next start and
     * the next settings change use them (in random port mode, for this run only).
     */
    private fun ed2kPortsMoved(tcp: Int, udp: Int) {
        if (prefs.settings.value.emule.randomPort) { runPortsDrawn = tcp to udp; return }
        prefs.update { it.copy(emule = it.emule.copy(tcpPort = tcp, udpPort = udp)) }
    }

    /** eMule's TCP and UDP ports: picked at random (10000–60000) on first start, then kept. */
    private fun ed2kPorts(): Pair<Int, Int> {
        if (prefs.settings.value.emule.randomPort) return runPorts
        var e = prefs.settings.value.emule
        if (e.tcpPort !in 1..65_535) {
            val tcp = drawEd2kTcpPort()
            prefs.update { it.copy(emule = it.emule.copy(tcpPort = tcp)) }
            e = prefs.settings.value.emule
        }
        val udp = e.udpPort.takeIf { it in 1..65_535 } ?: (e.tcpPort + 10).let { if (it > 65_535) e.tcpPort - 10 else it }
        return e.tcpPort to udp
    }

    /** Connection settings (Réglages › eMule › Connexion and Avancé) as engine options. */
    private fun ed2kOptions(): fr.lillite.partage.ed2k.Ed2kOptions {
        val s = prefs.settings.value
        val e = s.emule
        val (tcp, udp) = portsOverride ?: ed2kPorts()
        return fr.lillite.partage.ed2k.Ed2kOptions(
            tcpPort = tcp, kadPort = udp,
            connections = e.maxConnections.coerceIn(20, 10_000),
            connectionsPerSecond = fr.lillite.partage.core.cpu.scaled(((e.newConnectionsPer5s + 4) / 5).coerceIn(1, fr.lillite.partage.ed2k.Ed2kOptions.MAX_CONNECTIONS_PER_SECOND), cpuOverlay.connectShare),
            kad = s.kad,
            // On mobile data there is no box: the operator's NAT (CGNAT) opens nothing, and every
            // try only costs seconds and battery.
            portMapping = e.portMapping && link != Link.MOBILE,
            mapMethods = buildSet {
                if (e.mapPcp) add(fr.lillite.partage.core.net.MapMethod.PCP)
                if (e.mapNatPmp) add(fr.lillite.partage.core.net.MapMethod.NAT_PMP)
                if (e.mapUpnp) add(fr.lillite.partage.core.net.MapMethod.UPNP)
            },
            portLeaseSeconds = e.portLeaseMinutes.coerceIn(5, 24 * 60) * 60L,
            portCheck = e.portCheck,
            openWithoutBox = prefs.settings.value.openWithoutBox,
            portConflictMove = e.portConflictMove,
            // ports forwarded by a VPN are never moved: the VPN only forwards those
            portBusyNext = e.portBusyNext && portsOverride == null,
            serverKeepAlive = e.serverKeepAlive,
            socketSendKb = e.socketBufferKb.coerceIn(0, 16 * 1024),
            socketReceiveKb = e.socketBufferKb.coerceIn(0, 16 * 1024),
            noMappingReason = if (link == Link.MOBILE) "En données mobiles, aucune box n'ouvre de port : l'opérateur partage ton adresse entre plusieurs abonnés (CGNAT). " +
                "eMule marche quand même en ID basse ; le rappel par les serveurs, Kad et les liens entre applis Partage P2P compensent en partie" else null,
            halfOpen = e.halfOpen.coerceIn(5, fr.lillite.partage.ed2k.Ed2kOptions.MAX_HALF_OPEN),
            connectTimeout = e.connectTimeout.coerceIn(5, 120),
            idleTimeout = e.idleTimeout.coerceIn(10, 600),
            diskBufferMb = e.diskBufferMb.coerceIn(4, 256),
            nickname = e.nickname.ifBlank { "Partage P2P" }.take(50),
            modName = fr.lillite.partage.ed2k.ModName.shown(e.modShown),
            serverSourcesMinutes = e.serverSourcesMinutes.coerceAtLeast(14),
            sxClientMinutes = e.clientSourcesMinutes.coerceAtLeast(40),
        )
    }

    /** Réglages › eMule › Proxy as engine settings. */
    private fun proxyConfig(): fr.lillite.partage.ed2k.ProxyConfig {
        val e = prefs.settings.value.emule
        val host = e.proxy.substringBeforeLast(':').trim().removePrefix("[").removeSuffix("]")
        val port = e.proxy.substringAfterLast(':', "").trim().toIntOrNull() ?: 1080
        return fr.lillite.partage.ed2k.ProxyConfig(host.isNotEmpty(), host, port, e.proxyUser, e.proxyPassword)
    }

    private val ed2kCatalogFile = File(File(context.filesDir, "ed2k"), "catalogue-emule.db")
    @Volatile private var ed2kCatalogOpen: fr.lillite.partage.core.index.Ed2kCatalog? = null

    /**
     * RS-105: the eMule catalogue (collections and lists of ed2k links imported), opened at the
     * first need; null while nothing was ever imported (no file is made by a search), unless [create].
     */
    fun ed2kCatalog(create: Boolean = false): fr.lillite.partage.core.index.Ed2kCatalog? = synchronized(ed2kCatalogFile) {
        ed2kCatalogOpen ?: if (!create && !ed2kCatalogFile.isFile) null else fr.lillite.partage.core.index.Ed2kCatalog.open(ed2kCatalogFile).also { ed2kCatalogOpen = it }
    }

    /** RS-105: the catalogue searched from the eMule tab, even offline. */
    val ed2kCatalogSearch = fr.lillite.partage.ed2k.Ed2kCatalogSource { ed2kCatalog() }

    private fun markDownloaded(files: List<Pair<String, Long>>) = ed2k.keepAsDownloaded(files)

    private fun movedByRule(name: String): Boolean = ed2k.movedByRule(name)

    val ed2k: Ed2kEngine = Ed2kEngine(
        proxyConfig = ::proxyConfig,
        options = ed2kOptions(),
        outsideWays = outsideWays,
        dataDir = File(context.filesDir, "ed2k"),
        downloadDir = emuleFolder(),
        serverList = ed2kServers,
        serverPolicy = ::serverPolicy,
        bundledNodes = { runCatching { context.assets.open("nodes.dat").use { it.readBytes() } }.getOrNull() },
        gateway = ::gateway,
        localNetworkAllowed = { LocalNetwork.granted(context) },
        extraShares = { prefs.settings.value.emule.let { e -> shareGuard.folders(::movedByRule) { safShares.list(e.shareFolders, e.shareSubfolders, shareExclude(), it) } } },
        ownShares = { files, downloaded ->
            // what BitTorrent downloaded into the same folder is no document put there by hand either; a torrent
            // made on this phone from the user's own files downloaded nothing: its files count as theirs
            val torrents = torrent.torrents.value.filter { it.downloadedTotal > 0 }.map { File(it.savePath, it.name).absolutePath }
            val saved = files.filter { f -> torrents.any { f.path == it || f.path.startsWith(it + File.separator) } }
            markDownloaded(saved.map { it.name to it.size }) // still known once the torrent leaves the list
            shareGuard.downloads(files, downloaded)
        },
        shareExclude = ::shareExclude,
        hashAllowed = { !prefs.settings.value.emule.hashOnlyCharging || charging() },
        shareRecheckDays = { prefs.settings.value.emule.recheckSharedDays.takeIf { it > 0 && charging() } ?: 0 },
        uploadConfig = ::uploadConfig,
        maxOffered = { prefs.settings.value.emule.maxOffered },
        security = ::securityConfig,
        bindAddress = ::vpnAddress,
        kadConfig = ::kadConfig,
        sourceConfig = ::sourceConfig,
        downloadConfig = ::downloadConfig,
        rateConfig = ::rateConfig,
        linksConfig = {
            prefs.settings.value.emule.let { e ->
                fr.lillite.partage.ed2k.LinksConfig(
                    ipv6 = e.linkIpv6, natTraversal = e.linkNatTraversal, natPort = e.linkNatPort,
                    stunServers = e.stunServers.ifEmpty { fr.lillite.partage.ed2k.NatTraversal.DEFAULT_STUN },
                    packetSize = e.udpPacketSize.coerceIn(576, 1_472),
                )
            }
        },
        latencyProbe = ::pingLatency,
        reserve = ::reserveSpace,
        sealer = runCatching { KeystoreSealer() }.getOrNull(),
        networkKey = ::networkKey,
        onPortsMoved = ::ed2kPortsMoved,
        liveAddresses = ::liveAddresses,
        deviceTxBytes = { android.net.TrafficStats.getTotalTxBytes().takeIf { it >= 0 } },
        onFinished = { file, cat ->
            scope.launch(Dispatchers.IO) { FinishedFiles.onFinished(context, file, prefs.settings.value.emule.finishedFolder, cat?.folder) }
        },
        // Names, folders, archives and checks first (lot F), then the copy above.
        onFinishedDownload = { id, file, cat ->
            files.ed2kFinished(id, file, cat?.folder)
            // Kept after a deletion: the search shows « Supprimé depuis » (CF-38).
            runCatching { downloadLog.record(fr.lillite.partage.core.ContentId.Ed2kHash(id.lowercase()), file.name) }
        },
    )

    /** Lot A: settings history, backups, network profiles, rules, stop when done, statistics. */
    val automation by lazy { fr.lillite.partage.automation.AutomationCenter(context, this, prefs) }

    /** Transfers started later, at a time or on Wi-Fi (CF-48). */
    val schedules by lazy { fr.lillite.partage.files.StartSchedules(context, { engines }, { link == Link.WIFI }) }

    /** Keys of the file tools (VirusTotal), sealed by the keystore. */
    val fileKeys by lazy { fr.lillite.partage.files.FileKeys(context) }

    /** LD-39: the qBittorrent search plugins, run by the Python extension (a separate app). */
    val qbt: fr.lillite.partage.qbt.QbtPlugins by lazy { fr.lillite.partage.qbt.QbtPlugins(context, fr.lillite.partage.qbt.PythonExtension(context)) }

    /** What happens to finished files (lot F): names, folders, archives, trash, checks. */
    val files: fr.lillite.partage.files.FilePipeline by lazy {
        fr.lillite.partage.files.FilePipeline(
            context, this,
            fr.lillite.partage.files.Trash(downloadRoot) { prefs.settings.value.files.trashDays },
            fr.lillite.partage.search.VirusTotal({ if (prefs.settings.value.files.virusTotal) fileKeys.virusTotal else null }),
        ).also { p ->
            torrent.onTorrentFinished = { id ->
                // called on its own thread: waiting here keeps the end action (lot 3a) after the processing
                p.torrentFinished(id)?.let { job -> kotlinx.coroutines.runBlocking { job.join() } }
                runCatching {
                    val name = torrent.torrents.value.firstOrNull { it.id == id }?.name ?: id
                    downloadLog.record(fr.lillite.partage.core.ContentId.BtInfoHash(id.lowercase()), name)
                }
                p.copied.remove(id) || !automation.copiesFiles()
            }
        }
    }

    private fun sourceConfig(): fr.lillite.partage.ed2k.SourceConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.SourceConfig(
            maxPerFile = e.maxSourcesPerFile, maxTotal = e.maxSourcesTotal, autoHardLimit = e.autoHardLimit,
            sourceExchange = e.sourceExchange, lanSources = e.lanSources,
            dropNoNeededMinutes = e.dropNoNeededMinutes, dropFullQueue = e.dropFullQueue, dropRankAbove = e.dropRankAbove,
            saveSources = e.saveSources, savedPerFile = e.savedSourcesPerFile,
        )
    }

    /** Roaming abroad (set by the network watcher): the roaming limits apply. */
    @Volatile var roaming = false

    /** A limit in KiB/s for the current network, with the alternative rates applied; 0 = none. */
    private fun limitFor(wifi: Int, mobile: Int, roam: Int, up: Boolean): Long {
        val e = prefs.settings.value.emule
        val raw = when {
            link == Link.MOBILE && roaming -> roam
            link == Link.MOBILE -> mobile
            else -> wifi
        }
        // « 80 % de la capacité mesurée »: no limit until the line is known (USS still guards it).
        val base = if (raw == AUTO_LIMIT) (lineCapacity(up) * 80 / 100 / 1024).let { if (it > 0) it.coerceAtLeast(3) else 0 } else raw.coerceAtLeast(0).toLong()
        if (!e.altRates) return base * 1024L
        // Alternative rates on an unlimited link: a share of the best rate seen this session.
        val pct = e.altPercent.coerceIn(1, 100)
        if (base > 0) return (base * pct / 100).coerceAtLeast(1) * 1024L
        val peak = ed2k.stats.peak(up).takeIf { it > 0 } ?: (1_024 * 1024L)
        return (peak * pct / 100).coerceAtLeast(1024L)
    }

    private fun rateConfig(): fr.lillite.partage.ed2k.RateConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.RateConfig(
            downLimit = limitFor(e.downloadLimitWifi, e.downloadLimitMobile, e.downloadLimitRoaming, up = false),
            crossLimits = e.crossLimits,
            schedule = e.schedule.mapNotNull { fr.lillite.partage.ed2k.Schedule.decode(it) },
            speedSense = fr.lillite.partage.ed2k.SpeedSenseMode.entries.getOrElse(e.speedSense) { fr.lillite.partage.ed2k.SpeedSenseMode.OFF },
            pingTolerance = e.pingTolerance.coerceIn(10, 2_000),
            maxUpload = lineCapacity(up = true).takeIf { it > 0 && link != Link.MOBILE } ?: (2 * 1024 * 1024L),
            enforceRatio = e.enforceRatio.coerceIn(0, 100),
            cpuDownCap = cpuCap(fr.lillite.partage.core.NetworkId.ED2K, up = false),
            cpuUpCap = cpuCap(fr.lillite.partage.core.NetworkId.ED2K, up = true),
        )
    }

    /**
     * « Capacité de la ligne », bytes/s: the user's value, else the speed test's (raised by the
     * best 10-second rate seen since); 0 = unknown (never measured).
     */
    fun lineCapacity(up: Boolean): Long {
        val e = prefs.settings.value.emule
        val user = if (up) e.lineUpKb else e.lineDownKb
        if (user > 0) return user * 1024L
        val (c, at) = ed2k.stats.line()
        return if (at == 0L) 0 else if (up) c.up else c.down
    }

    @Volatile var lineMeasuring = false
        private set
    private var lineTriedAt = 0L
    private var ed2kRunningSince = 0L

    /** Runs the line's speed test (Wi-Fi only), off the caller's thread; [done] gets the outcome. */
    fun measureLine(done: (Result<fr.lillite.partage.ed2k.LineCapacity>) -> Unit = {}) {
        if (lineMeasuring) return
        if (link == Link.MOBILE) { done(Result.failure(IllegalStateException("seulement en Wi-Fi : la mesure fait passer quelques dizaines de Mo"))); return }
        lineMeasuring = true
        lineTriedAt = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            val r = try { ed2k.measureLine() } finally { lineMeasuring = false }
            done(r)
        }
    }

    /** First time on Wi-Fi with eMule running, then once a month: measures the line on its own. */
    private fun measureLineIfDue() {
        val e = prefs.settings.value.emule
        val now = System.currentTimeMillis()
        if (!ed2k.status.value.running) { ed2kRunningSince = 0; return }
        if (ed2kRunningSince == 0L) ed2kRunningSince = now
        if (link != Link.WIFI || (e.lineUpKb > 0 && e.lineDownKb > 0)) return
        if (e.uploadLimitWifi != AUTO_LIMIT && e.speedSense == 0) return
        val (_, at) = ed2k.stats.line()
        if (!Due.passed(at, 30 * 24 * 3_600_000L, now) || !Due.passed(lineTriedAt, 6 * 3_600_000L, now)) return
        // Let eMule settle first: the test pauses its transfers for about 12 s.
        if (now - ed2kRunningSince < 120_000) return
        measureLine()
    }

    /** Round trip to the USS host: ICMP echo when Android allows it, else a TCP connection. */
    private fun pingLatency(): Long? {
        if (killSwitchReason() != null) return null
        val host = prefs.settings.value.emule.pingHost.ifBlank { "1.1.1.1" }
        return runCatching {
            val a = java.net.InetAddress.getByName(host)
            val t0 = System.nanoTime()
            if (a.isReachable(2_000)) (System.nanoTime() - t0) / 1_000_000 else null
        }.getOrNull()
    }

    private fun downloadConfig(): fr.lillite.partage.ed2k.DownloadConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.DownloadConfig(
            maxActive = e.maxActiveDownloads, addPaused = e.addPaused, startNextInCategory = e.startNextInCategory,
            autoPriority = e.autoPriority, firstLastFirst = e.firstLastFirst, ics = e.ics,
            a4af = fr.lillite.partage.ed2k.A4afMode.entries.getOrElse(e.a4afMode) { fr.lillite.partage.ed2k.A4afMode.AUTO },
            reserveSpace = e.reserveSpace,
            minFreeBytes = e.minFreeMb.coerceAtLeast(0) * 1_048_576L,
            resumeEveryMinutes = e.partMetMinutes.coerceIn(1, 60),
        )
    }

    /** Reserves the space for real (a plain setLength would leave a sparse file). */
    private fun reserveSpace(f: File, size: Long): Boolean = runCatching {
        f.parentFile?.mkdirs()
        java.io.RandomAccessFile(f, "rw").use { raf -> android.system.Os.posix_fallocate(raf.fd, 0, size) }
        true
    }.getOrDefault(false)

    private fun kadConfig(): fr.lillite.partage.ed2k.KadConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.KadConfig(
            publish = e.kadPublish, serveBuddy = e.kadServeBuddy, maxResults = e.kadMaxResults,
            parallelSearches = e.kadParallel, perSubnet = e.kadPerSubnet, nodesUrls = e.kadNodesUrls,
            harvest = harvestConfig(e),
        )
    }

    /**
     * RS-74, RS-76: the harvest runs with the app open, or on Wi-Fi with the charger; on mobile data
     * only if the user allows it.
     */
    private fun harvestConfig(e: EmuleSettings): fr.lillite.partage.ed2k.HarvestConfig {
        // read once while the engines are built too ([link], [flux] come later in this class): held then
        if (!harvestReady) return fr.lillite.partage.ed2k.HarvestConfig(held = true)
        // only for the origins turned on in the Flux « En direct » (nothing asked for a feed nobody reads)
        val live = flux.book.settings.liveOrigins
        return fr.lillite.partage.ed2k.HarvestConfig(
            kad = e.kadHarvest && fr.lillite.partage.core.FeedOrigin.KAD.name in live,
            servers = e.serverHarvest && fr.lillite.partage.core.FeedOrigin.ED2K.name in live,
            held = harvestLow(e) != null,
            variedWords = e.harvestVariedWords,
            serverRound = e.harvestServerRound,
            serverMore = e.harvestServerMore,
            languageTour = e.harvestLanguageTour,
            languageBrake = e.harvestLanguageBrake,
            chosenServers = e.harvestServers.toSet(),
        )
    }

    @Volatile private var serverNames: Pair<List<fr.lillite.partage.ed2k.ServerEntry>, Map<String, String>>? = null

    /** RS-147: the name of the eD2k server « host:port » in the server list (made again only when the list changes). */
    fun ed2kServerName(id: String): String? {
        val list = ed2kServers.servers.value
        val names = serverNames?.takeIf { it.first === list } ?: (list to list.associate { it.id to it.name }).also { serverNames = it }
        return names.second[id]
    }

    /**
     * RS-139: the names the harvest takes words from: the newest torrents of the DHT index, the Flux
     * of the last day and the works searched (titles only, never a file search of the user).
     */
    private fun harvestNames(): List<String> {
        val dht = runCatching { torrent.dhtIndex.newest(HARVEST_NAMES).map { it.name } }.getOrDefault(emptyList())
        val since = System.currentTimeMillis() - HARVEST_FLUX_MS
        val flux = runCatching { flux.store.newest(since).take(HARVEST_NAMES).map { it.title }.toList() }.getOrDefault(emptyList())
        return dht + flux + ed2kHarvestNames()
    }

    /**
     * RS-139, RS-143: the names the harvest takes from the user (the works searched; the history kept
     * off by the user is never read): files named with their words never go out in an export.
     */
    fun ed2kHarvestNames(): List<String> =
        if (!searchHistory.enabled) emptyList() else searchHistory.items.value.filter { it.kind == fr.lillite.partage.core.SearchKind.WORKS }.map { it.text }

    /** RS-81: why the harvest is held now (null while it may run). */
    fun harvestLow(e: EmuleSettings = prefs.settings.value.emule): fr.lillite.partage.core.feed.FeedBackground.Low? = when {
        link == Link.MOBILE && !e.harvestMobile -> fr.lillite.partage.core.feed.FeedBackground.Low.MOBILE
        !appVisible && !(link == Link.WIFI && charging()) -> fr.lillite.partage.core.feed.FeedBackground.Low.BACKGROUND
        else -> null
    }

    /** RS-77, RS-81: the « En direct » line of Kad and of the servers (null for the other origins). */
    fun feedNetworkView(origin: fr.lillite.partage.core.FeedOrigin): fr.lillite.partage.core.feed.FeedBackground.NetworkView? {
        val kad = origin == fr.lillite.partage.core.FeedOrigin.KAD
        if (!kad && origin != fr.lillite.partage.core.FeedOrigin.ED2K) return null
        val e = prefs.settings.value.emule
        val state = ed2k.state.value
        val low = fr.lillite.partage.core.feed.FeedBackground.lowReason(
            networkOn = if (kad) prefs.settings.value.kad && state.kad != null else ed2k.status.value.running,
            harvestOn = if (kad) e.kadHarvest else e.serverHarvest,
            held = harvestLow(e),
            kad = kad,
            kadOpen = ed2k.kadOpenForPublishes,
            serverConnected = state.server != null,
            serverRefused = ed2k.harvest.status().serverRefused != null,
        )
        return fr.lillite.partage.core.feed.FeedBackground.NetworkView(
            perHour = feed.receivedLastHour(origin),
            published = if (kad) ed2k.harvest.published.count() else 0L,
            low = low,
        )
    }

    private fun securityConfig(): fr.lillite.partage.ed2k.SecurityConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.SecurityConfig(
            ipFilter = e.ipFilter, ipFilterLevel = e.ipFilterLevel, filterServers = e.filterServers,
            secureIdent = e.secureIdent, obfuscation = e.obfuscation, aich = e.aich, corruptBanHours = e.corruptBanHours,
            antiLeech = fr.lillite.partage.ed2k.AntiLeechConfig(
                enabled = e.antiLeech, banHours = e.antiLeechHours.coerceIn(1, 168), extraNames = e.antiLeechNames + e.antiLeechOnline,
                nickThief = e.antiLeechNickThief, fakeMods = e.antiLeechFakeMods, sxAbuse = e.antiLeechSxAbuse, sdcLists = e.antiLeechSdc,
                creditThieves = e.antiLeechCreditThieves, aggressive = e.antiLeechAggressive,
            ),
            community = fr.lillite.partage.ed2k.CommunityConfig(
                showShared = e.showShared.coerceIn(0, 2), messages = e.messages, spamFilter = e.spamFilter,
                spamWords = e.spamWords, friendsOnly = e.messagesFriendsOnly, captcha = e.chatCaptcha,
                directoryOpen = e.directoryEnabled && e.directoryOpenList, directoryMember = e.directoryEnabled,
                readReceipts = e.readReceipts, learning = e.spamLearning, traps = e.spamTraps, spamDays = e.spamDays.coerceIn(0, 3650),
                sharedSpamList = e.sharedSpamList, away = e.away, awayText = e.awayText, autoAttachments = e.autoAttachments,
                probeFriends = e.probeFriends,
            ),
            whitelist = e.ipWhitelist, staticBlock = e.ipStaticBlock,
            directory = fr.lillite.partage.ed2k.DirectoryConfig(
                enabled = e.directoryEnabled, pseudo = e.directoryPseudo.ifBlank { e.nickname },
                showFileCount = e.directoryShowFiles, showCountry = e.directoryShowCountry, openList = e.directoryOpenList,
                country = java.util.Locale.getDefault().country,
                sharedIndex = if (e.directoryEnabled && e.directoryShareIndex) roughCount(torrent.dhtIndex.size) else 0,
                // RS-143: the last count (made every hour off the engine thread); 0 until the first one
                sharedEd2kIndex = if (e.directoryEnabled && e.directoryShareEd2kIndex && e.localIndex) roughCount(ed2kShared.publicCount) else 0,
                bio = e.directoryBio, interests = e.directoryInterests, rooms = e.directoryRooms,
                reports = if (e.sharedSpamList) e.spamReports else emptyList(),
                // LF-14: the list of torrents is tied to the profile only while the user publishes it
                torrentList = if (e.directoryEnabled && btSettings().torrentDirectory) runCatching { torrent.directoryKeyHex(create = true) }.getOrNull().orEmpty() else "",
            ),
        )
    }

    /** 12 345 -> 10 000: the profile is published again only when the order of magnitude changes. */
    private fun roughCount(n: Int): Int {
        if (n <= 0) return 0
        var p = 1
        while (p <= n / 10) p *= 10
        return n / p * p
    }

    /**
     * RS-143, part 2: the public part of the eMule index between members of the directory, the same
     * files as the export (never what the user's searches or works searched name).
     */
    val ed2kShared by lazy {
        fr.lillite.partage.ed2k.Ed2kIndexShared(ed2k.localIndex, ::ed2kPrivateNames, onForget = ed2k.harvest.words::forget, scope = scope)
    }

    /**
     * RS-143: the works searched, as long as the history holds them, even turned off (it then records
     * nothing more, but keeps them): files named with their words never leave the phone.
     */
    fun ed2kPrivateNames(): List<String> =
        searchHistory.items.value.filter { it.kind == fr.lillite.partage.core.SearchKind.WORKS }.map { it.text }

    /** RS-143: for the export, also the words of works forgotten since the app started (in memory only). */
    fun ed2kExportPrivate(): Set<String> = (ed2kPrivateNames() + ed2kShared.forgottenWords).toSet()

    /** RS-143, part 2: the pull the user starts from a member's card (one at a time; it goes on when the card closes). */
    val ed2kPulls by lazy {
        fr.lillite.partage.ed2k.Ed2kIndexPulls(scope, { m, body ->
            ed2k.indexExchange.ask(m.host, m.port, body, fr.lillite.partage.ed2k.IndexExchange.KIND_ED2K_REQUEST)
        }, { ed2kShared.receive(it) }, ready = { prefs.settings.value.emule.localIndex && ed2k.localIndex.onDisk })
    }

    /** RS-143: answers a member's page of our public eMule index, while the user shares it. */
    private fun serveEd2kIndex(request: ByteArray): ByteArray? {
        val e = prefs.settings.value.emule
        if (!e.directoryEnabled || !e.directoryShareEd2kIndex || !e.localIndex) return null
        return ed2kShared.serve(request)
    }

    /** Answers other users' searches in our DHT index, while the user shares it. */
    private fun serveIndex(request: ByteArray): ByteArray? {
        val e = prefs.settings.value.emule
        if (!e.directoryEnabled || !e.directoryShareIndex || torrent.dhtIndex.size == 0) return null
        return fr.lillite.partage.core.SharedIndex.serve(request) { t, l, o -> torrent.dhtIndex.shared(t, l, o) }
    }

    /**
     * Address of the VPN when eMule must go through it; null when it need not, or when no VPN
     * is up (eMule then stays off: see [ed2kAllowed]).
     */
    fun vpnAddress(): java.net.InetAddress? {
        val e = prefs.settings.value.emule
        if (!e.vpnOnly) return null
        return runCatching {
            if (e.vpnInterface.isNotBlank()) {
                java.net.NetworkInterface.getByName(e.vpnInterface.trim())?.takeIf { it.isUp }
                    ?.inetAddresses?.toList()?.firstOrNull { it is java.net.Inet4Address }
            } else {
                val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                // VP-7: the VPN that carries this app's traffic, as vpnUp() says; one the app is excluded from does not count
                val vpn = cm.activeNetwork.takeIf { vpnUp() }
                cm.getLinkProperties(vpn)?.linkAddresses?.map { it.address }?.firstOrNull { it is java.net.Inet4Address }
            }
        }.getOrNull()
    }

    private var vpnWatched = false

    /** True while any VPN carries the traffic. */
    fun vpnUp(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrDefault(false)

    /** VP-1 to VP-3: addresses of the VPN that carries the traffic (empty: not known yet), null without a VPN. */
    private fun vpnOwnAddresses(): List<java.net.InetAddress>? =
        if (vpnUp() && vpnCarriesInternet()) defaultNetworkAddresses().toList() else null

    /** False for a VPN that only reaches a private network or filters names: the Internet does not go through it. */
    private fun vpnCarriesInternet(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val routes = cm.getLinkProperties(cm.activeNetwork)?.routes.orEmpty()
            .filter { android.os.Build.VERSION.SDK_INT < 33 || it.type == android.net.RouteInfo.RTN_UNICAST }
        // routes not known yet: taken as carrying everything
        routes.isEmpty() || fr.lillite.partage.core.net.VpnRoutes.carriesInternet(defaultNetworkAddresses()) { a -> routes.any { it.matches(a) } }
    }.getOrDefault(true)

    // ---- VPN assistant: port forwarding (step 9) ----
    val vpnForward = fr.lillite.partage.ed2k.VpnForward()
    private var vpnForwardJob: kotlinx.coroutines.Job? = null

    private fun vpnForwardConfig(): fr.lillite.partage.ed2k.VpnForwardConfig = prefs.settings.value.emule.let { e ->
        fr.lillite.partage.ed2k.VpnForwardConfig(
            mode = fr.lillite.partage.ed2k.VpnForwardMode.entries.getOrElse(e.vpnForward) { fr.lillite.partage.ed2k.VpnForwardMode.NONE },
            gateway = e.vpnGateway, fixedTcp = e.vpnFixedTcp, fixedUdp = e.vpnFixedUdp,
        )
    }

    /**
     * Every 45 s (Proton's lease is 60 s): asks the VPN for its forwarded port and moves eMule
     * there; without a VPN (or the assistant off) eMule goes back to its usual ports.
     */
    fun startVpnForward() {
        if (vpnForwardJob?.isActive == true) return
        vpnForwardJob = scope.launch(Dispatchers.IO) {
            while (true) {
                runCatching {
                    val c = vpnForwardConfig()
                    val ports = if (c.mode != fr.lillite.partage.ed2k.VpnForwardMode.NONE && vpnUp()) vpnForward.step(c, gateway()) else null
                    if (ports != null || c.mode == fr.lillite.partage.ed2k.VpnForwardMode.NONE || !vpnUp()) {
                        applyVpnPorts(ports)
                    }
                }.onFailure { Journal.w("Réseaux", "Redirection de port du VPN : ${it.message}") }
                kotlinx.coroutines.delay(fr.lillite.partage.ed2k.VpnForward.RENEW_MS)
            }
        }
    }

    /** CX-60: the VPN's forwarded [ports] (null: none) go to the network the user chose, eMule by default. */
    private fun applyVpnPorts(ports: Pair<Int, Int>?) {
        val target = fr.lillite.partage.ed2k.VpnPortFor.entries.getOrElse(prefs.settings.value.emule.vpnForwardFor) { fr.lillite.partage.ed2k.VpnPortFor.EMULE }
        val now = fr.lillite.partage.ed2k.VpnPorts.of(target, ports)
        val keptByEmule = ports != null && now.emule != null && target != fr.lillite.partage.ed2k.VpnPortFor.EMULE
        if (keptByEmule && ports != vpnRaw) {
            Journal.w("Réseaux", "Le VPN donne deux ports différents (TCP ${ports.first}, UDP ${ports.second}) : ils restent à eMule, qui sait les séparer")
        }
        vpnRaw = ports
        val before = vpnPorts
        vpnPorts = now
        portsOverride = now.emule
        ed2k.reconfigure(ed2kOptions())
        // applied even before the engines started (a fixed port answers at once): BitTorrent keeps the settings, applyI2p checks started
        if (now.bittorrent != before.bittorrent) {
            Journal.i("Réseaux", "BitTorrent " + (now.bittorrent?.let { "écoute sur le port $it donné par le VPN" } ?: "reprend son port habituel"))
            applyBitTorrent()
        }
        if (now.i2p != before.i2p) {
            Journal.i("I2P", "Routeur I2P " + (now.i2p?.let { "sur le port $it donné par le VPN" } ?: "sur son port habituel"))
            applyI2p()
        }
    }

    // ---- CF-83: one kill switch for the whole app ----

    /** Why everything is stopped (VPN down with the kill switch on), or null. */
    fun killSwitchReason(): String? = when {
        rescue -> appText(R.string.prot_secours_titre) // no request leaves either

        prefs.settings.value.vpnKillSwitch && !vpnUp() -> "VPN coupé : BitTorrent, eMule et la recherche sur les sites sont arrêtés jusqu'à son retour"
        // CF-66: a network rule that demands a VPN (public Wi-Fi) holds everything until one is up.
        automationHold && !vpnUp() -> "Wi-Fi public sans VPN : BitTorrent, eMule et la recherche sur les sites attendent un VPN (règle réseau)"
        else -> null
    }

    /** Set by the network rules (CF-66); read here without touching the lazy automation center. */
    @Volatile var automationHold = false

    init {
        ed2k.online = { phoneOnline } // DG-51
        torrent.vpnAddresses = ::vpnOwnAddresses
        ed2k.vpnAddresses = ::vpnOwnAddresses
        // CF-83: the sites' requests wait for the VPN too, even before the networks start, and a
        // missed VPN event is caught within 30 s.
        fr.lillite.partage.search.Http.KillSwitch.blocked = ::killSwitchReason
        // LF-11: the key the mutable torrents are published with, sealed by the app
        torrent.mutableSeed = { create -> fr.lillite.partage.mutable.MutableKey.seed(context, create) }
        // LF-13: reviews also go through the DHT Vuze when it runs; the user's unwanted words filter them
        torrent.vuzeService = { vuze }
        torrent.unwantedWords = { prefs.settings.value.emule.let { e -> if (e.spamFilter) e.spamWords else emptyList() } }
        // LF-16: cross-seed asks the BitTorrent search sources the user configured (Torznab, built-in search)
        torrent.crossSeedFinder = { q, privateOnly ->
            // LF-16, LF-23: never the other users' lists (the name would go to peers) nor I2P sites (their torrents live
            // on I2P); a private torrent: the Torznab indexers only (bitmagnet included: its public candidates are refused)
            val sources = searchSources(emule = false, bittorrent = true, i2p = false)
                .filterNot { it is fr.lillite.partage.core.RemoteIndexSource }
                .filter { !privateOnly || it is fr.lillite.partage.search.TorznabSource }
            fr.lillite.partage.search.crossseed.CrossSeedSources.find(sources, q)
                .map { fr.lillite.partage.bittorrent.TorrentEngine.CrossSeedCandidate(it.title, it.size, it.link, it.origin) }
        }
        // LF-12: a change in a shared folder is seen at once, not only at the next pass
        fr.lillite.partage.mutable.MutableFolderWatch(torrent.folders, scope)
        // LD-41: « .i2p » search sites go through the I2P router's HTTP proxy, never the Internet
        fr.lillite.partage.search.I2pSites.proxy = ::i2pHttpProxy
        scope.launch { while (true) { kotlinx.coroutines.delay(30_000); runCatching { applyKillSwitch() } } }
        // LD-40: the Vuze DHT follows BitTorrent, its settings, the kill switch and the interface every 15 s
        scope.launch(Dispatchers.IO) { while (true) { kotlinx.coroutines.delay(15_000); runCatching { applyVuzeDht() }.onFailure { Journal.w("BitTorrent", "DHT Vuze", it) } } }
        // LF-21: the IRC announce listeners follow their sources, the kill switch and BitTorrent every 15 s
        // (DG-44: never at once, this object is still being built; start() makes the first call)
        scope.launch(Dispatchers.IO) {
            while (true) {
                kotlinx.coroutines.delay(15_000)
                BackgroundErrors.guarded("IRC", "annonces") { applyIrc() }
            }
        }
        // LH-7, LH-10: the Tribler node follows BitTorrent, its settings and the kill switch the same way
        scope.launch(Dispatchers.IO) { while (true) { kotlinx.coroutines.delay(15_000)
            runCatching { tribler.apply() }.onFailure { Journal.w("Tribler", "Nœud Tribler", it) } } }
    }

    @Volatile private var killed = false
    /** BitTorrent was running (or starting) when the kill switch stopped it: started again when the VPN is back, not otherwise. */
    @Volatile private var killStoppedBt = false

    /**
     * VP-4, VP-6: every network quiet at once. Never waits for this object's lock, which a start under
     * way holds for seconds; the orderly stops come after, in [followKillSwitch].
     */
    private fun quietAll() {
        fr.lillite.partage.search.Http.KillSwitch.cut()
        fr.lillite.partage.core.net.NetGuard.cut()
        ed2k.mute()
        runCatching { torrent.silence() }.onFailure { Journal.w("Réseaux", "Coupure générale : BitTorrent", it) }
    }

    /** Stops or restarts everything as the VPN goes and comes back. Called on each VPN change and every 30 s. */
    fun applyKillSwitch() {
        if (killSwitchReason() != null) quietAll()
        followKillSwitch()
    }

    /** What eMule last followed: held or not, a VPN or not, its address. */
    private var ed2kFollowed: Triple<Boolean, Boolean, String?>? = null

    @Synchronized private fun followKillSwitch() {
        val why = killSwitchReason()
        // silenced, then the VPN came back before this pass: stopped in order all the same, and started again below
        if (why == null && torrent.isSilent) stopBtHeld()
        val ed2kStopped = stopEd2kHeld(why)
        if (why != null) stopSideNetworks()
        applyEmuleIrc()
        if (why != null && !killed) {
            killed = true
            Journal.w("Réseaux", why)
            notifyKillSwitch(why)
        } else if (why == null) comeBack()
        // VP-7: a VPN that carries our traffic a moment after its first event; nothing to do when nothing changed
        followEd2kLink(why, ed2kStopped)
        // the built-in I2P router stops and starts with the kill switch too, at every pass: it carries
        // other users' tunnels and would reach them without the VPN
        runCatching { applyI2p() }
        // Last, it can take seconds. At every pass, not only on the change: a BitTorrent started meanwhile is stopped again.
        if (why != null) stopBtHeld()
    }

    /** LD-40, LF-21, LH-10: the Vuze DHT's own socket, the IRC listeners and the Tribler node (its gate already refuses every packet). */
    private fun stopSideNetworks() {
        if (vuze != null) runCatching { applyVuzeDht() }
        applyIrc()
        runCatching { tribler.apply() }
    }

    /** Nothing holds the networks any more: what the kill switch stopped starts again. */
    private fun comeBack() {
        if (killed) {
            killed = false
            Journal.i("Réseaux", "VPN revenu (ou coupure générale désactivée) : les réseaux reprennent")
            runCatching { context.getSystemService(android.app.NotificationManager::class.java).cancel(KILL_NOTIFY_ID) }
            fr.lillite.partage.notify.RemoteNotify.vpnBack()
        }
        if (!killStoppedBt) return
        killStoppedBt = false
        startErrors.update { it - fr.lillite.partage.core.NetworkId.BITTORRENT }
        scope.launch(Dispatchers.IO) {
            // under the lock and asked again: the VPN may fall, or everything be stopped, meanwhile
            synchronized(this@Engines) {
                if (started && prefs.settings.value.bittorrent) startOne(fr.lillite.partage.core.NetworkId.BITTORRENT, "BitTorrent") { torrent.start() }
            }
        }
    }

    /** eMule stopped in order when it must be, or when it was muted before the VPN came back. True when it was. */
    private fun stopEd2kHeld(why: String?): Boolean {
        val must = why != null || ed2k.muted
        if (!must || !started || !ed2k.sessionOpen) return false
        stopEd2kPaused()
        return true
    }

    private fun followEd2kLink(why: String?, again: Boolean) {
        val link = Triple(why != null, vpnUp(), vpnAddress()?.hostAddress)
        if (again || link != ed2kFollowed) applyEd2kLink()
        ed2kFollowed = link
    }

    /** Stopped, not paused: a paused session still talks to the DHT. */
    private fun stopBtHeld() {
        // Asked of the session itself: the status says « running » only a moment after the start.
        if (!torrent.isRunning) return
        killStoppedBt = true
        runCatching { torrent.stop() }.onFailure { Journal.w("Réseaux", "Coupure générale : arrêt de BitTorrent impossible", it) }
    }

    private fun notifyKillSwitch(text: String) = runCatching {
        val publicWifi = text.startsWith("Wi-Fi public")
        val shown = if (publicWifi) appText(R.string.zf_notif_wifi_texte) else appText(R.string.zf_notif_vpn_texte)
        // LE-46: told by Telegram or e-mail once the VPN is back (nothing leaves the phone while it is down)
        fr.lillite.partage.notify.RemoteNotify.vpnCut()
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("securite", appText(R.string.zf_canal_securite), android.app.NotificationManager.IMPORTANCE_HIGH))
        val open = android.content.Intent(context, MainActivity::class.java)
            .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = android.app.PendingIntent.getActivity(context, 4400, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        // An alert of safety: never silenced by the quiet hours.
        nm.notify(KILL_NOTIFY_ID, androidx.core.app.NotificationCompat.Builder(context, "securite")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            // the reason stays French for the journal and the sites' refusals; the notification shows it in the app's language
            .setContentTitle(if (publicWifi) appText(R.string.zf_notif_wifi_titre) else appText(R.string.zf_notif_vpn_titre))
            .setContentText(shown).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(shown))
            .setContentIntent(pi).setOngoing(true).build())
    }

    /** Follows the VPN: eMule tied to it starts, stops or moves to its new address with it. */
    private fun watchVpn() {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val req = android.net.NetworkRequest.Builder()
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = vpnChanged("VPN disponible")
                override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) = vpnChanged("VPN modifié")
                override fun onLost(network: android.net.Network) = vpnChanged("VPN perdu")
            })
        }.onFailure { Journal.w("Réseaux", "Suivi du VPN impossible : ${it.message}") }
    }

    private fun vpnChanged(why: String) {
        wifiAndMobile.step() // VT-T15: off the mobile data before anything else
        runCatching { torrent.forgetExternalIps() }
        applyKillSwitch()
        // VP-1 to VP-3: what is listened on and announced follows the VPN at once
        runCatching { torrent.followVpn() }
        ed2k.followVpn()
        // LH-9: the Tribler socket tied to the VPN's network follows it (off the callback's thread)
        scope.launch(Dispatchers.IO) { runCatching { tribler.networkChanged() } }
        if (!prefs.settings.value.emule.vpnOnly) return
        Journal.i("Réseaux", "$why : eMule suit le VPN")
        applyEd2kLink()
    }

    /**
     * Router of the active network, from Android's routing table (apps cannot read
     * /proc/net/route). Through a VPN this is the VPN's gateway, which is where
     * providers with port forwarding (NAT-PMP) answer.
     */
    /**
     * Tells this network from another one behind a router with the same address (CX-9): interface,
     * DHCP server (Android 11+) and search domains. Never the Wi-Fi name, which needs the location permission.
     */
    private fun networkKey(): String? = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        val dhcp = if (android.os.Build.VERSION.SDK_INT >= 30) lp.dhcpServerAddress?.hostAddress.orEmpty() else ""
        listOf(lp.interfaceName.orEmpty(), dhcp, lp.domains.orEmpty()).joinToString("|")
    }.getOrNull()

    /**
     * Addresses of Android's default network (a VPN's when one is up), not of every interface:
     * mobile data stays up for a while after Wi-Fi comes back, and eMule must leave it (CX-1).
     * Empty when unknown: eMule then cuts nothing.
     */
    private fun defaultNetworkAddresses(): Set<java.net.InetAddress> = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }?.toSet().orEmpty()
    }.getOrDefault(emptySet())

    /**
     * What a connection may leave from now (CX-1, CX-65, CX-66): as above, with the IPv4 address a mobile
     * network without IPv4 translates. Never beside a VPN's addresses: that one is not the VPN's.
     */
    private fun liveAddresses(): Set<java.net.InetAddress> {
        val listed = defaultNetworkAddresses()
        if (vpnUp()) return listed
        return runCatching {
            fr.lillite.partage.core.net.NetworkMove.withTranslated(listed) {
                java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()).flatMap { java.util.Collections.list(it.inetAddresses) }
            }
        }.getOrDefault(listed)
    }

    private fun gateway(): java.net.InetAddress? = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address && !it.gateway!!.isAnyLocalAddress }?.gateway
    }.getOrNull()

    val engines: List<TransferEngine> = listOf(torrent, ed2k)

    val transfers: StateFlow<List<TransferInfo>> =
        combine(torrent.transfers, ed2k.transfers) { a, b -> a + b }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The transfers without the speed trial (OPT-20), which is no download of the user's. */
    fun ownTransfers(): List<TransferInfo> = transfers.value.filterNot { it.network == fr.lillite.partage.core.NetworkId.BITTORRENT && torrent.isTrial(it.id) }

    @Volatile var started = false
        private set

    /** Called with a network's name and the error when it cannot start (written as a crash report). */
    @Volatile var onStartFailure: (String, Throwable) -> Unit = { _, _ -> }

    /** Why a network did not start, by network; shown on the Networks screen instead of "stopped". */
    /**
     * Why every transfer is held right now (Wi-Fi only, charger, low battery), shown on the
     * transfer screens; null = nothing held. Set by TransferService.
     */
    val held = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** « Démarrer quand même »: the current hold is lifted until its cause goes away. */
    @Volatile var holdOverridden = false

    private val startErrors = kotlinx.coroutines.flow.MutableStateFlow<Map<fr.lillite.partage.core.NetworkId, String>>(emptyMap())

    /** The thread running [start] right now, so a start that never ends can be reported with its stack. */
    @Volatile var startingThread: Thread? = null
        private set
    @Volatile var startingSince = 0L
        private set

    /**
     * Starts the networks; heavy (native session, resume data), so never call it on the main
     * thread. Each network starts on its own: one that fails is reported and retried later,
     * and never keeps the other from starting.
     */
    /** The networks wait while their files go to another phone (PN-5): a start asked meanwhile is noted, for its end. */
    @Volatile private var passage: Boolean? = null

    @Synchronized fun holdForPassage() {
        val before = passage ?: started
        stop()
        passage = before
    }

    private fun waitsForPassage(): Boolean {
        if (passage == null) return false
        passage = true
        Journal.i("Réseaux", "Démarrage remis à la fin du passage vers l'autre téléphone")
        return true
    }

    /** The passage ended; true when the networks ran before it, or were asked for since. */
    @Synchronized fun releaseAfterPassage(): Boolean = (passage ?: false).also { passage = null }

    /** PN-29: told each time the networks start or stop as asked. */
    @Volatile var onRunning: (Boolean) -> Unit = {}

    @Synchronized fun start() {
        if (rescue) return
        startCpuLoop()
        if (started || waitsForPassage()) return
        startingThread = Thread.currentThread(); startingSince = System.currentTimeMillis()
        try {
            val s = prefs.settings.value
            Journal.i("Réseaux", "Démarrage · BitTorrent ${s.bittorrent} · eD2k ${s.ed2k} · Kad ${s.kad} · lien $link")
            // Finished-file processing must listen before the first torrent finishes.
            files.hashCode()
            schedules.hashCode()
            // CX-15: BitTorrent and eMule start at the same time (BitTorrent on its own thread,
            // eMule on this one); each still reports its own failure and never stops the other.
            // Nothing on the BitTorrent thread may take this object's lock (held here until both
            // are done): applyI2p() is @Synchronized, so it runs here first, as before torrent.start().
            if (s.bittorrent) applyI2p()
            val steps = ArrayList<fr.lillite.partage.core.ParallelStart.Step>()
            if (s.bittorrent) steps += fr.lillite.partage.core.ParallelStart.Step("BitTorrent") {
                android.os.Trace.beginSection("demarrage-bittorrent")
                try {
                    startBitTorrent()
                } finally { android.os.Trace.endSection() }
            }
            steps += fr.lillite.partage.core.ParallelStart.Step("eMule") {
                android.os.Trace.beginSection("demarrage-emule")
                try {
                    applyServerRules()
                    if (ed2kAllowed()) {
                        startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { startEd2k() }
                        updateServerList()
                        updateIpFilterIfDue()
                        updateGeoIpIfDue()
                    } else if (s.ed2k) {
                        val why = ed2kPauseReason
                        if (why != null) startErrors.update { it + (fr.lillite.partage.core.NetworkId.ED2K to why) }
                        Journal.i("Réseaux", "eMule non démarré : " + (why ?: "désactivé"))
                    }
                } finally { android.os.Trace.endSection() }
            }
            fr.lillite.partage.core.ParallelStart.run(steps, parallel = s.parallelStart).forEachIndexed { i, e ->
                if (e != null) Journal.e("Réseaux", "Démarrage de ${steps[i].name}", e)
            }
            if (!vpnWatched) {
                vpnWatched = true
                watchVpn()
                wifiAndMobile.start(scope)
                watchQuotaAndHeat()
                startVpnForward()
                // The weekly IP filter update, checked every 6 hours while the app runs.
                scope.launch { while (true) { kotlinx.coroutines.delay(6 * 3_600_000L)
                    BackgroundErrors.guarded("eMule", "filtre IP et pays") { if (ed2k.status.value.running) { updateIpFilterIfDue(); updateGeoIpIfDue() } } } }
            }
            started = true
            onRunning(true)
            Journal.i("Réseaux", "Démarrage terminé en ${System.currentTimeMillis() - startingSince} ms")
            runCatching { applyWebUi() }.onFailure { Journal.e("Réseaux", "Interface web", it) }
            // the call made before the engines started found started = false and did nothing:
            // the built-in I2P router starts now, not at the next settings change
            runCatching { applyI2p() }.onFailure { Journal.e("I2P", "Démarrage du routeur", it) }
            runCatching { applyIrc() }
            applyEmuleIrc()
            runCatching { applyLanCast() }
            // CX-59: the ports of the network the phone starts on are tested by themselves too
            scheduleAutoPortTest()
            lsdLockWatch.start()
        } finally {
            startingThread = null
        }
    }

    private fun startBitTorrent() {
        startOne(fr.lillite.partage.core.NetworkId.BITTORRENT, "BitTorrent") { torrent.start() }
        if (!torrent.isRunning) return // held by the kill switch, or failed: no name asked outside the VPN
        // DG-11: names the DHT bootstrap hosts that no longer resolve (libtorrent does not).
        // RS-38: the whole list is checked (skipped nodes too); the next start skips those found dead.
        val bt = torrentSettings(link)
        if (fr.lillite.partage.bittorrent.DhtRoutersCheck.allowed(bt)) {
            scope.launch(Dispatchers.IO) { runCatching { torrent.recordBootstrapCheck(fr.lillite.partage.bittorrent.DhtRoutersCheck.run(bt.dhtBootstrapNodes)) } }
        }
    }

    /** BitTorrent, switched on while the networks run, is starting (DG-42). */
    @Volatile private var btSwitchedOn = false

    /**
     * DG-42: BitTorrent switched on while the networks run starts at once, as eMule does. It waited for
     * the networks' next start: « BitTorrent arrêté » with the switch on, and every torrent added was
     * refused. Switched off, it still stops at their next stop only (its downloads run: RX-10 asks first).
     */
    private fun applyBitTorrentSwitch() {
        fun wanted() = started && prefs.settings.value.bittorrent && !torrent.isRunning
        if (!prefs.settings.value.bittorrent) startErrors.update { it - fr.lillite.partage.core.NetworkId.BITTORRENT }
        if (!wanted() || btSwitchedOn) return
        // Already waiting for the VPN: applyKillSwitch starts it when the VPN is back.
        if (killStoppedBt && killSwitchReason() != null) return
        btSwitchedOn = true
        startPhase.update { it + 1 }
        scope.launch(Dispatchers.IO) {
            try {
                synchronized(this@Engines) {
                    if (wanted()) {
                        Journal.i("Réseaux", "BitTorrent activé : démarrage")
                        startBitTorrent()
                    }
                }
                // the engine says « running » a moment after its start: « arrêté » must not show in between
                if (torrent.isRunning) kotlinx.coroutines.withTimeoutOrNull(5_000) { torrent.status.first { it.running } }
            } finally {
                btSwitchedOn = false
                startPhase.update { it + 1 }
            }
        }
    }

    private fun startOne(id: fr.lillite.partage.core.NetworkId, name: String, block: () -> Unit) {
        startPhase.update { it + 1 } // the screens now show « démarrage en cours… »
        // CF-83: no network starts while the kill switch holds it (VPN down)
        killSwitchReason()?.let { why ->
            if (id == fr.lillite.partage.core.NetworkId.BITTORRENT) { killStoppedBt = true; startErrors.update { it + (id to why) }; return }
        }
        try {
            block()
            startErrors.update { it - id }
        } catch (e: fr.lillite.partage.core.net.NetGuard.Held) {
            // the VPN fell just now: waits for it, as above
            if (id == fr.lillite.partage.core.NetworkId.BITTORRENT) killStoppedBt = true
            startErrors.update { it + (id to if (id == fr.lillite.partage.core.NetworkId.ED2K) "En pause : ${e.message}" else e.message.orEmpty()) }
        } catch (e: Throwable) {
            if (e is VirtualMachineError && e !is OutOfMemoryError) throw e
            startErrors.update { it + (id to (e.message ?: e.javaClass.simpleName)) }
            Journal.e("Réseaux", "$name n'a pas pu démarrer", e)
            runCatching { onStartFailure(name, e) }
        }
    }

    // ---- IPv6 firewall of the box (P-3) ----

    val ipv6Firewall = fr.lillite.partage.core.net.Ipv6Firewall(
        fr.lillite.partage.core.net.PortMapper(gateway = { gateway() }, log = { Journal.i("Réseaux", it) }),
        gateway6 = { gateway6() }, log = { Journal.i("Réseaux", it) }, routed = { ipv6Routed() },
    )

    /**
     * CX-45: the ports of every network, declared in one place. The registry opens on the box (with
     * the verified opening of CX-37) what a network has not opened itself, checks the box every 10
     * minutes and after a restart asks each network to open its ports again (CX-39), and gives the
     * IPv6 firewall its list (CX-53). A future network only adds its declaration below.
     */
    val portRegistry = fr.lillite.partage.core.net.PortRegistry(
        fr.lillite.partage.core.net.PortMapper(
            gateway = { gateway() }, log = { Journal.i("Réseaux", it) }, networkKey = ::networkKey,
            // CX-31: only the methods left on for BitTorrent (the registry opens BitTorrent's ports)
            methods = {
                val bt = btSettings()
                buildSet {
                    if (bt.upnp) add(fr.lillite.partage.core.net.MapMethod.UPNP)
                    if (bt.natpmp) { add(fr.lillite.partage.core.net.MapMethod.NAT_PMP); add(fr.lillite.partage.core.net.MapMethod.PCP) }
                }
            },
        ),
        log = { Journal.i("Réseaux", it) },
    )

    /** The ports each running network listens on now (CX-45). */
    private fun declarePorts(s: UserSettings) {
        // first: a service's number changed in the settings applies to this very declaration
        declareLocalOnly(s)
        val tcp = fr.lillite.partage.core.net.MapProtocol.TCP
        val udp = fr.lillite.partage.core.net.MapProtocol.UDP
        // CX-58: a network turned off withdraws its ports at the next tick (closed in seconds), the others stay
        val bt = torrent.listenPort.takeIf { started && s.bittorrent && it > 0 }
        val btSettings = btSettings()
        // CX-47: libtorrent opens its own ports first; the registry steps in after a minute without
        // an answer. With both openings turned off in the settings, nobody opens them (the choice is kept).
        val btOpener = fr.lillite.partage.core.net.Opener.OWNER_THEN_REGISTRY
        val btIpv4 = btSettings.upnp || btSettings.natpmp
        portRegistry.declare(
            "BitTorrent",
            if (bt == null) emptyList() else listOf(
                fr.lillite.partage.core.net.PortDecl("BitTorrent", tcp, bt, "pairs (TCP)", ipv4 = btIpv4, opener = btOpener),
                fr.lillite.partage.core.net.PortDecl("BitTorrent", udp, bt, "µTP, DHT et trackers UDP", ipv4 = btIpv4, opener = btOpener),
            ),
            // libtorrent's answers on this box (forgotten at each network change and box restart)
            opened = { d ->
                val outside = (torrent.outsideState as? fr.lillite.partage.core.net.OutsideState.Open)?.port
                outside?.takeIf { d.protocol == tcp } ?: torrent.insights.mappings.value.values.firstOrNull { it.ok && it.protocol.equals(d.protocol.name, ignoreCase = true) }?.externalPort
            },
            onBoxRestart = { torrent.remapPorts() },
        )
        declareEmulePorts(s)
        declareI2pPorts(s, btIpv4)
        declareVuzePorts()
        declareTriblerPorts()
    }

    /** LH-11: the Tribler node's UDP port, opened by the registry (UPnP, NAT-PMP, PCP) like the Vuze DHT's. */
    private fun declareTriblerPorts() {
        val port = tribler.view().status?.port?.takeIf { it > 0 }
        portRegistry.declare(
            "Tribler",
            if (port == null) emptyList() else listOf(
                fr.lillite.partage.core.net.PortDecl("Tribler", fr.lillite.partage.core.net.MapProtocol.UDP, port, "réseau Tribler (IPv8)", ipv4 = true, ipv6 = false, opener = fr.lillite.partage.core.net.Opener.REGISTRY),
            ),
        )
    }

    /** LH-7 to LH-11: the Tribler node (net-tribler), run as the Vuze DHT is: with BitTorrent, stopped by the kill switch. */
    val tribler by lazy {
        fr.lillite.partage.tribler.TriblerHost(
            dir = context.filesDir,
            settings = ::btSettings,
            starting = { startingThread != null },
            btRunning = { started && prefs.settings.value.bittorrent && torrent.isRunning },
            killSwitch = ::killSwitchReason,
            takenPorts = ::otherNetworksPorts,
            prepare = ::bindToChosenNetwork,
            // the chosen interface's IPv4 address (none found: wait, as the Vuze DHT does); no interface chosen: any
            bindAddress = {
                val bt = btSettings()
                if (bt.networkInterface.isBlank()) listOf(null) else bt.vuzeDhtBinds()
            },
            chosenInterface = { btSettings().networkInterface.trim() },
            version = "Partage P2P ${appVersionName()}".trim(),
            sealer = runCatching { KeystoreSealer("partage-tribler") }.getOrNull(),
            onWifi = { link == Link.WIFI },
            charging = ::charging,
            // LH-13: the socket bound to the chosen network, duplicated for the tunnel engine (the copy of Java is closed)
            descriptor = { socket -> android.os.ParcelFileDescriptor.fromDatagramSocket(socket).detachFd() },
            onTunnels = { engine ->
                // LH-14, LH-15: the anonymous torrents follow the node's tunnels; hidden seeders are dialled through them
                engine?.onSeeder { infohash, at -> runCatching { torrent.addHiddenSeeder(infohash, at.address.hostAddress ?: return@onSeeder, at.port) } }
                torrent.anonymousTunnels = engine?.let { fr.lillite.partage.tribler.AnonymousTunnelsLink(it) }
            },
        )
    }

    fun triblerView(): fr.lillite.partage.tribler.TriblerView = tribler.view()

    /** eMule's ports: it opens them itself (CX-31 to CX-37); listed for the IPv6 firewall and the screens. */
    private fun declareEmulePorts(s: UserSettings) {
        val tcp = fr.lillite.partage.core.net.MapProtocol.TCP
        val udp = fr.lillite.partage.core.net.MapProtocol.UDP
        val e = ed2k.runningTcpPort.takeIf { started && s.ed2k && it > 0 }
        val o = ed2kOptions()
        portRegistry.declare(
            "eMule",
            if (e == null) emptyList() else buildList {
                // eMule opens its own ports (CX-31 to CX-37) and watches the box itself: listed here
                // for the IPv6 firewall and the screens.
                val owner = fr.lillite.partage.core.net.Opener.OWNER
                add(fr.lillite.partage.core.net.PortDecl("eMule", tcp, e, "connexions eD2k", ipv6 = s.emule.linkIpv6, opener = owner))
                add(fr.lillite.partage.core.net.PortDecl("eMule", udp, o.udpPort, "file d'attente et sources UDP", ipv6 = false, opener = owner))
                if (o.kad && o.kadPort != o.udpPort) add(fr.lillite.partage.core.net.PortDecl("eMule", udp, o.kadPort, "Kad", ipv6 = false, opener = owner))
            },
            opened = { d -> ed2k.state.value.let { st -> if (d.protocol == tcp) st.externalTcpPort else st.externalUdpPorts[d.port] } },
        )
    }

    /**
     * CX-49: the built-in I2P router's NTCP2 (TCP) and SSU2 (UDP), only while it runs; i2pd's own
     * UPnP is off (--upnp.enabled=false), so the registry is the only one to ask the box.
     */
    private fun declareI2pPorts(s: UserSettings, ipv4: Boolean) {
        val tcp = fr.lillite.partage.core.net.MapProtocol.TCP
        val udp = fr.lillite.partage.core.net.MapProtocol.UDP
        val i2p = i2pConfig?.port?.takeIf { started && s.bittorrent && i2pConnection != null && it > 0 }
        portRegistry.declare(
            "I2P",
            if (i2p == null) emptyList() else listOf(
                fr.lillite.partage.core.net.PortDecl("I2P", tcp, i2p, "routeur I2P (NTCP2)", ipv4 = ipv4),
                fr.lillite.partage.core.net.PortDecl("I2P", udp, i2p, "routeur I2P (SSU2)", ipv4 = ipv4),
            ),
        )
    }

    /**
     * CX-51/52: what listens for the phone or the Wi-Fi only is never opened on the box, whatever is
     * declared: the web interface, I2P's SAM bridge and HTTP proxy, local peer discovery (LSD and
     * eMule's LanCast, multicast on the Wi-Fi). The playback server and the peer bridges listen on
     * 127.0.0.1 only, out of reach of the box anyway.
     */
    private fun declareLocalOnly(s: UserSettings) {
        val tcp = fr.lillite.partage.core.net.MapProtocol.TCP
        val udp = fr.lillite.partage.core.net.MapProtocol.UDP
        val i2p = fr.lillite.partage.i2p.I2pConfig()
        portRegistry.localOnly.replaceWith(
            buildMap {
                if (s.webUi) put(tcp to s.webUiPort, "l'interface web")
                put(tcp to i2p.samPort, "le pont SAM d'I2P")
                put(tcp to i2p.httpProxyPort, "le proxy HTTP d'I2P")
                put(udp to LSD_PORT, "la découverte locale BitTorrent (Wi-Fi seulement)")
                put(udp to fr.lillite.partage.ed2k.LanCast.PORT, "la découverte locale eMule (Wi-Fi seulement)")
            },
        )
    }

    /**
     * Declares the ports (CX-45), lets the registry open, renew and check them on the box, and opens,
     * renews or closes the holes in the box's IPv6 firewall for the declared IPv6 ports (BitTorrent
     * TCP and UDP, eMule's IPv6 links in TCP). Called every minute by the service and when the
     * network changes; on mobile data there is no box to ask (the operator's firewall is out of reach).
     */
    fun syncIpv6Firewall(): Unit = synchronized(portSync) {
        val s = prefs.settings.value
        // the box is asked even once the networks are stopped: nothing is declared any more, so a
        // tick still under way closes what it had opened instead of forgetting it
        val onBox = link == Link.WIFI
        runCatching { declarePorts(s) }.onFailure { Journal.w("Réseaux", "Registre des ports", it) }
        runCatching { portRegistry.tick(onBox) }.onFailure { Journal.w("Réseaux", "Ouverture des ports", it) }
        runCatching { recordInbound() }
        val ports = if (s.ipv6Firewall && started && onBox) portRegistry.ipv6Ports() else emptySet()
        runCatching { if (ports.isEmpty()) ipv6Firewall.closeAll() else ipv6Firewall.sync(ports) }
            .onFailure { Journal.w("Réseaux", "Pare-feu IPv6", it) }
        Unit
    }

    /** CX-56: the traffic that came in from the Internet on each port, forgotten at each network change. */
    val inbound = fr.lillite.partage.core.net.InboundLog()

    /** CX-56: one recording or one network change at a time; [inboundGen] tells a reading of the previous network apart. */
    private val inboundLock = Any()
    @Volatile private var inboundGen = 0

    /** CX-56: when the network last changed (elapsed realtime): I2P's peer test is trusted again after [I2P_RETEST_MS]. */
    @Volatile private var networkChangedAt = android.os.SystemClock.elapsedRealtime()

    /** CX-44: one port test at a time (a second press would undo the openings of the first). */
    private val portCheck = kotlinx.coroutines.sync.Mutex()

    /**
     * CX-56: whether peers reached BitTorrent's port by themselves (a peer gone since proved it all
     * the same). libtorrent reads its peers only after a new incoming connection, unless [force].
     */
    private fun recordInbound(force: Boolean = false) {
        val port = torrent.listenPort.takeIf { started && it > 0 } ?: return
        val gen = inboundGen
        val seen = torrent.inbound(defaultNetworkAddresses(), force)
        // read on the previous network: written nowhere, and the peers are read again next time
        synchronized(inboundLock) {
            if (gen == inboundGen) fr.lillite.partage.networks.PortSignals.recordBittorrent(inbound, port, seen) else torrent.forgetInbound()
        }
    }

    /**
     * CX-44: « Tester mes ports maintenant ». Opens every port again (eMule, libtorrent, the registry
     * and the IPv6 firewall), waits for the box's answers (at least [settleMs], at most [settleMs] +
     * 15 s), then checks each declared port: the outside test service for TCP (on the public port,
     * IPv4 only for the box), and for UDP the real incoming traffic and each network's own check
     * (Kad, I2P's peer test), CX-56. Off the main thread; a second call waits for the first.
     */
    suspend fun checkPortsNow(settleMs: Long = 5_000, byUser: Boolean = true): List<fr.lillite.partage.core.net.PortCheck> = portCheck.withLock {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (!started) return@withContext emptyList()
            // a test begun on one network and ended on another speaks of neither: not shown
            val gen = inboundGen
            runCatching { ed2k.retryPortMapping(byUser) }
            runCatching { torrent.remapPorts() }
            syncIpv6Firewall()
            kotlinx.coroutines.delay(settleMs)
            awaitPublicPorts()
            recordInbound(force = true)
            val nat = natKind()
            Journal.i("Réseaux", "Type de NAT : $nat")
            val emule = ed2k.state.value
            var block: fr.lillite.partage.ed2k.PortBlock? = null
            fr.lillite.partage.core.net.PortChecks.check(checkedPorts(), inbound, ::portSignals) { port ->
                val (ip, open, detail) = fr.lillite.partage.ed2k.PortTest.tcp(port)
                // CX-55: the cause of a closed port of eMule (CGNAT, VPN, double NAT…), read once
                if (open == false && block == null && port == (emule.externalTcpPort ?: emule.ports.tcp)) {
                    block = fr.lillite.partage.ed2k.PortTest.block(ip, false, emule, vpnUp(), port)
                }
                fr.lillite.partage.core.net.PortChecks.TcpAnswer(open, detail, ipv6 = ip?.contains(':') == true)
            }.also { r ->
                r.forEach { Journal.i("Réseaux", "Test des ports : " + it.line().text()) }
                if (gen == inboundGen) _portReport.value = PortReport(r, block, System.currentTimeMillis(), gen, nat)
            }
        }
    }

    /** What each network says of one of its ports right now. */
    private fun portSignals(d: fr.lillite.partage.core.net.PortDecl): fr.lillite.partage.core.net.PortChecks.Signals = when (d.owner) {
        "eMule" -> {
            val emule = ed2k.state.value
            val kad = if (emule.kad == null) null else fr.lillite.partage.networks.PortSignals.Kad(ed2k.kadTcpFirewalled, ed2k.kadUdpOpen)
            fr.lillite.partage.networks.PortSignals.emule(d, emule, kad)
        }
        "I2P" -> fr.lillite.partage.networks.PortSignals.i2p(
            d, i2pRouterState()?.status, android.os.SystemClock.elapsedRealtime() - networkChangedAt >= I2P_RETEST_MS,
        )
        else -> fr.lillite.partage.core.net.PortChecks.Signals()
    }

    /**
     * BD-8, VT-R1: each network reachable or not and why, from what is known now and the last port
     * test on this network. Asks nobody: neither the box nor the test service.
     */
    fun reachability(): List<fr.lillite.partage.core.net.NetworkReach> {
        if (!started) return emptyList()
        val report = currentPortReport()
        val live = fr.lillite.partage.core.net.PortChecks.check(checkedPorts(), inbound, ::portSignals) { null }
        val s = prefs.settings.value
        val v6Wanted = s.ipv6Firewall && onBoxNetwork && defaultNetworkAddresses().any { it is java.net.Inet6Address && !it.isLinkLocalAddress && !it.isSiteLocalAddress }
        val context = fr.lillite.partage.core.net.NetworkReaches.Context(
            vpn = vpnUp(), mobile = link == Link.MOBILE, boxAddress = ed2k.state.value.externalAddress,
            ipv6Opened = !v6Wanted || ipv6Firewall.openPorts.isNotEmpty(), tested = report?.block?.let(fr.lillite.partage.networks.PortSignals::cause),
            // eMule asks the box itself: the port list does not know what it answered
            opens = { it != "eMule" || s.emule.portMapping },
            refused = { it == "eMule" && ed2k.state.value.portStatus == fr.lillite.partage.ed2k.PortStatus.CLOSED },
        )
        return fr.lillite.partage.core.net.NetworkReaches.of(live, report?.checks.orEmpty(), context) { owner ->
            if (owner != "eMule") return@of null
            val j = ed2k.joins().values
            val tried = j.sumOf { it.asked + it.received }
            if (tried == 0) null else fr.lillite.partage.core.i18n.Msg("reach.figures.emule", j.sumOf { it.joined }, tried)
        }
    }

    /**
     * CX-62: the kind of NAT in front of the phone (two STUN servers, UDP, a few seconds at most);
     * only when the user lets eMule's NAT-T ask them already, and without a proxy (no direct UDP then).
     */
    private fun natKind(): fr.lillite.partage.ed2k.NatKind {
        val em = prefs.settings.value.emule
        if (!em.linkNatTraversal || em.proxy.isNotBlank()) return fr.lillite.partage.ed2k.NatKind.UNKNOWN
        val stun = em.stunServers.ifEmpty { fr.lillite.partage.ed2k.NatTraversal.DEFAULT_STUN }
        return runCatching { fr.lillite.partage.ed2k.NatKindProbe.probe(stun, defaultNetworkAddresses()) }.getOrDefault(fr.lillite.partage.ed2k.NatKind.UNKNOWN)
    }

    /** CX-44, CX-55: the last « Tester mes ports maintenant », for the screens; null before the first, and forgotten on a new network. */
    data class PortReport(
        val checks: List<fr.lillite.partage.core.net.PortCheck>,
        val block: fr.lillite.partage.ed2k.PortBlock?,
        val atMillis: Long,
        internal val gen: Int,
        /** CX-62: the kind of NAT measured during the test. */
        val nat: fr.lillite.partage.ed2k.NatKind = fr.lillite.partage.ed2k.NatKind.UNKNOWN,
    )

    private val _portReport = kotlinx.coroutines.flow.MutableStateFlow<PortReport?>(null)
    val portReport: kotlinx.coroutines.flow.StateFlow<PortReport?> = _portReport

    /** CX-44, CX-55: the last test when it was made on the current network, else null. */
    fun currentPortReport(): PortReport? = _portReport.value?.takeIf { it.gen == inboundGen }

    /**
     * CX-55: every declared port as the screens show it ([owner] null: all networks), with the last
     * test when it was made on this network. Reads the registry only (no request to the box).
     */
    fun portRows(owner: String? = null): List<fr.lillite.partage.core.net.PortRow> {
        val report = currentPortReport()
        val states = portRegistry.states().filter { owner == null || it.decl.owner == owner }
        return fr.lillite.partage.core.net.PortRows.of(
            states, ipv6Firewall.openPorts, prefs.settings.value.ipv6Firewall, report?.checks.orEmpty(),
            localOnly = { portRegistry.localOnly.why(it.decl.protocol, it.decl.port) },
        )
    }

    /** CX-38: the box can be set by hand only on its own Wi-Fi, and only matters without a VPN (the others come in by the VPN). */
    val onBoxNetwork: Boolean get() = link == Link.WIFI && !vpnUp()

    /** CX-38: the phone's IPv4 address on the box's network (the target of a rule typed by hand). */
    fun phoneLanAddress(): String? = defaultNetworkAddresses().firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress

    /** CX-38: the box's own page (its default gateway), to type the rules in. */
    fun boxAddress(): String? = gateway()?.hostAddress

    /** CX-44: the box's answers after the ports were opened again, read every 500 ms for 15 s at most (a box without opening never answers). */
    private suspend fun awaitPublicPorts() {
        val until = android.os.SystemClock.elapsedRealtime() + 15_000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            if (checkedPorts().filter { it.decl.ipv4 }.all { it.publicPort != null }) return
            kotlinx.coroutines.delay(500)
        }
    }

    /** CX-44: the declared ports to test; a port never opened on the box (CX-51/52) is left out (shown apart). */
    private fun checkedPorts(): List<fr.lillite.partage.core.net.PortState> =
        portRegistry.states().filter { portRegistry.localOnly.why(it.decl.protocol, it.decl.port) == null }

    /** One port sync at a time (minute tick, network change, settings change): each one declares from the settings it read last. */
    private val portSync = Any()

    /** IPv6 router of the active network (a link-local address, from Android's routing table). */
    private fun gateway6(): java.net.InetAddress? = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet6Address && !it.gateway!!.isAnyLocalAddress }?.gateway
    }.getOrNull()

    /** DG-36: whether the home network (Wi-Fi or cable, never the VPN) has a default IPv6 route; true when Android does not say. */
    @Suppress("DEPRECATION") // allNetworks: the active network alone may be the VPN
    private fun ipv6Routed(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val home = cm.allNetworks.filter { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@filter false
            !c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))
        }.mapNotNull(cm::getLinkProperties)
        home.isEmpty() || home.any { lp -> lp.routes.any { it.isDefaultRoute && it.destination.address is java.net.Inet6Address } }
    }.getOrDefault(true)

    /** Retries the networks that failed to start (called every minute by the service). */
    @Synchronized fun retryFailed() {
        if (!started) return
        // PN-14: the card is back, or the permission: the chosen folder is used again without opening the app
        if (folderProblems.value.isNotEmpty()) refreshFolders()
        val failed = startErrors.value.keys
        if (fr.lillite.partage.core.NetworkId.BITTORRENT in failed && prefs.settings.value.bittorrent) startOne(fr.lillite.partage.core.NetworkId.BITTORRENT, "BitTorrent") { torrent.start() }
        if (fr.lillite.partage.core.NetworkId.ED2K in failed && ed2kAllowed()) startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { startEd2k() }
    }

    private fun withStartError(id: fr.lillite.partage.core.NetworkId, name: String, enabled: () -> Boolean, st: fr.lillite.partage.core.EngineStatus, errs: Map<fr.lillite.partage.core.NetworkId, String>) = when {
        id == fr.lillite.partage.core.NetworkId.BITTORRENT && btSwitchedOn && !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name : démarrage en cours…")
        errs[id]?.startsWith("En attente du VPN") == true && !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name : ${errs[id]}",
            listOf("Réglages › eMule › VPN pour le délier"))
        // Paused on purpose (mobile data, quota, heat): not a failure, nothing to report.
        errs[id]?.startsWith("En pause") == true && !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name en pause",
            listOf(errs[id]!!.removePrefix("En pause : ").sentence()))
        errs[id] != null && !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name n'a pas pu démarrer (nouvel essai chaque minute)",
            listOf(errs[id]!!, "Rapport détaillé : Réglages › Centre de santé › Journal, plantages et rapports"))
        !st.running && !enabled() -> fr.lillite.partage.core.EngineStatus(false, "$name est désactivé dans la section Réseaux ci-dessous")
        !st.running && started -> st
        // Nothing has asked for the networks yet in this run (or « Tout arrêter » was touched):
        // saying « démarrage en cours » here left the Home screen waiting forever.
        !st.running && startingThread == null -> fr.lillite.partage.core.EngineStatus(false, "$name arrêté",
            listOf("Les réseaux démarrent à l'ouverture de l'appli, à la première recherche ou au premier téléchargement"))
        !st.running -> fr.lillite.partage.core.EngineStatus(false, "$name : démarrage en cours…")
        else -> st
    }

    /** Engine states for the screens, with the reason when a network could not start. */
    /** Bumped when a network begins to start, so the states above are worked out again. */
    private val startPhase = kotlinx.coroutines.flow.MutableStateFlow(0)

    val torrentStatus: StateFlow<fr.lillite.partage.core.EngineStatus> =
        combine(torrent.status, startErrors, startPhase) { st, e, _ -> withStartError(fr.lillite.partage.core.NetworkId.BITTORRENT, "BitTorrent", { prefs.settings.value.bittorrent }, st, e) }
            .stateIn(scope, SharingStarted.Eagerly, torrent.status.value)
    val ed2kStatus: StateFlow<fr.lillite.partage.core.EngineStatus> =
        combine(ed2k.status, startErrors, startPhase) { st, e, _ -> withStartError(fr.lillite.partage.core.NetworkId.ED2K, "eMule", { prefs.settings.value.ed2k }, st, e) }
            .stateIn(scope, SharingStarted.Eagerly, ed2k.status.value)

    private suspend fun ensureStarted() { if (!started) kotlinx.coroutines.withContext(Dispatchers.IO) { start() } }

    @Synchronized fun stop() {
        // stopped by the user during a passage: they stay so after it
        if (passage != null) passage = false
        if (!started) return
        Journal.i("Réseaux", "Arrêt de tous les réseaux")
        started = false
        onRunning(false)
        autoPortJob?.cancel()
        runCatching { webUi?.close() }; webUi = null
        runCatching { torrent.stop() }
        runCatching { applyVuzeDht() }
        runCatching { ed2k.stop() }
        scope.launch(Dispatchers.IO) { runCatching { ipv6Firewall.closeAll() }; runCatching { portRegistry.closeAll() } }
        applyI2p()
        runCatching { irc.disconnect() }; ircApplied = null
    }

    // ---- Built-in I2P router ----

    @Volatile private var i2pConnection: android.content.ServiceConnection? = null

    /** Why the router process could not be started (bindService refused), for Tous les réseaux; null otherwise. */
    @Volatile private var i2pBindError: String? = null
    @Volatile private var i2pConfig: I2pWanted? = null

    /** What the built-in router was started with (a change restarts it). */
    private data class I2pWanted(val bandwidthKBps: Int, val sharePercent: Int, val transit: Boolean, val port: Int)

    /**
     * Runs the built-in I2P router (I2pService, own process) while BitTorrent runs with it on,
     * restarting it when its own settings change. libtorrent reaches it through SAM on 127.0.0.1.
     */
    @Synchronized fun applyI2p() {
        val bt = btSettings()
        val want = fr.lillite.partage.networks.I2pRules.routerWanted(started, prefs.settings.value.bittorrent, bt.i2pBuiltIn, killSwitchReason(), anyNetwork())
        val config = i2pWanted(bt, want)
        if (i2pConnection != null && (!want || config != i2pConfig)) {
            Journal.i("I2P", "Arrêt du routeur I2P intégré")
            runCatching { context.unbindService(i2pConnection!!) }
            i2pConnection = null
            i2pBinder = null
            i2pStoppedAt = System.currentTimeMillis()
        }
        // i2pd starts once per process: a new router waits for the old process to end (it saves
        // its router list first), or the new binding would land in the dying one.
        if (want && i2pConnection == null && i2pProcessAlive() && System.currentTimeMillis() - i2pStoppedAt < I2P_STOP_WAIT_MS) {
            if (!i2pRestartPending) {
                i2pRestartPending = true
                scope.launch { kotlinx.coroutines.delay(500); i2pRestartPending = false; applyI2p() }
            }
            return
        }
        if (want && i2pConnection == null) {
            Journal.i("I2P", "Démarrage du routeur I2P intégré (${config.bandwidthKBps} Ko/s, ${config.sharePercent} %, relais ${config.transit}, port ${config.port})")
            val intent = android.content.Intent(context, I2pService::class.java)
                .putExtra(I2pService.EXTRA_BANDWIDTH, config.bandwidthKBps)
                .putExtra(I2pService.EXTRA_SHARE, config.sharePercent)
                .putExtra(I2pService.EXTRA_TRANSIT, config.transit)
                .putExtra(I2pService.EXTRA_PORT, config.port)
            val conn = object : android.content.ServiceConnection {
                override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                    i2pBinder = service
                    // a router started while the phone had no network is told so at once
                    if (!phoneOnline) tellI2pNetwork(I2pService.NETWORK_LOST)
                }
                override fun onServiceDisconnected(name: android.content.ComponentName?) { i2pBinder = null; Journal.w("I2P", "Processus du routeur I2P arrêté") }
            }
            i2pConfig = config // before the connection: a declaration that sees it running sees its port
            if (context.bindService(intent, conn, android.content.Context.BIND_AUTO_CREATE or android.content.Context.BIND_IMPORTANT)) {
                i2pConnection = conn
                i2pBindError = null
            } else {
                i2pBindError = "Android refuse de lancer le processus du routeur"
                Journal.w("I2P", "Impossible de lancer le routeur I2P intégré")
            }
        }
    }

    private fun i2pWanted(bt: fr.lillite.partage.bittorrent.BtSettings, want: Boolean) =
        I2pWanted(bt.i2pBandwidthKBps, bt.i2pSharePercent, bt.i2pTransit, if (want) i2pPort() else 0)

    /**
     * CX-49: the I2P router's port, drawn once (free in TCP and UDP, away from the other networks'
     * ports) and kept in a file of the app, so that the rule on the box and the router's address
     * known to the I2P network stay the same from one start to the next.
     */
    private fun i2pPort(): Int {
        // CX-60: the VPN's forwarded port when the router gets it; the drawn port stays kept for later
        vpnPorts.i2p?.let { return it }
        i2pPortKept?.let { return it }
        val file = java.io.File(context.filesDir, "i2p-port.txt")
        val kept = file.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.takeIf { it in fr.lillite.partage.i2p.I2pPorts.RANGE }
        if (kept != null) { i2pPortKept = kept; return kept }
        val port = fr.lillite.partage.i2p.I2pPorts.draw(otherNetworksPorts())
        runCatching { file.writeTextAtomically(port.toString()) }.onFailure { Journal.w("I2P", "Port du routeur I2P non enregistré (gardé jusqu'à la fermeture de l'appli)", it) }
        i2pPortKept = port
        Journal.i("I2P", "Port du routeur I2P tiré une fois pour toutes : $port")
        return port
    }

    @Volatile private var i2pPortKept: Int? = null

    // ---- LD-40: the Vuze/BiglyBT DHT, next to libtorrent's ----

    @Volatile private var vuze: fr.lillite.partage.bittorrent.vuze.VuzeService? = null
    @Volatile private var vuzeOn: List<java.net.InetAddress> = emptyList()
    @Volatile private var vuzeBlock: VuzeDhtBlock? = null
    private val vuzeNotice = fr.lillite.partage.core.StopNotice()

    /** What the Vuze DHT does now, for the screens and the diagnostics; null while stopped, with [vuzeDhtWhy]. */
    fun vuzeDhtStatus(): fr.lillite.partage.bittorrent.vuze.VuzeStatus? = vuze?.status()

    /** A torrent's swarm as last read on the Vuze DHT (seeds, downloaders), or null. */
    fun vuzeSwarm(torrentId: String): fr.lillite.partage.bittorrent.vuze.VuzeSwarm? = vuze?.swarm(torrentId)

    /** Why the Vuze DHT does not run (turned off, a proxy, BitTorrent stopped…), or null while it runs. */
    fun vuzeDhtWhy(): String? = vuzeBlock?.text

    /** LD-43: the Vuze DHT for the « Connexion avancée » page: running ([VuzeDhtView.status]) or why not. */
    fun vuzeDhtView(): VuzeDhtView = VuzeDhtView(vuze?.status()?.takeIf { it.running }, vuzeBlock)

    /**
     * Starts the Vuze DHT while BitTorrent runs and its settings allow it, stops it otherwise (kill
     * switch, proxy, anonymous mode, interface gone) and restarts it when the interface's addresses
     * change. Called every 15 s and when everything stops.
     */
    @Synchronized fun applyVuzeDht() {
        val binds = btSettings().vuzeDhtBinds()
        val why = vuzeDhtBlocked(binds)
        val running = vuze
        if (running != null && (why != null || binds != vuzeOn)) {
            // LF-18: the chat runs on the DHT's socket: it stops first
            closeChat()
            runCatching { running.close() }
            vuze = null
            vuzeOn = emptyList()
        }
        if (startingThread == null && vuzeNotice.say(why?.text, why?.kind == VuzeDhtStopKind.BT_STOPPED)) Journal.i("BitTorrent", "DHT Vuze à l'arrêt : ${why?.text}")
        vuzeBlock = why
        if (why == null && vuze == null) startVuzeDht(binds)
        applyChat()
    }

    // ---- LF-21 and LF-22: IRC announces ----

    // LF-21 and LF-22: the IRC announce sources, sealed with their secrets, and their listeners
    val ircStore by lazy { fr.lillite.partage.irc.IrcAnnounceStore(File(context.filesDir, "irc-annonces.bin"), KeystoreSealer("partage-irc-annonces")) }
    val ircAnnounces by lazy {
        fr.lillite.partage.irc.IrcAnnounces(ircStore, ::ircBlocked, ::addIrcAnnounce, journal = { Journal.i("IRC", it) }, say = ::ircText)
    }

    /** The lines of a source's log, in the app's language. */
    private fun ircText(kind: fr.lillite.partage.irc.IrcAnnounces.Kind, detail: String): String = context.getString(
        when (kind) {
            fr.lillite.partage.irc.IrcAnnounces.Kind.STARTING -> R.string.irc_journal_demarrage
            fr.lillite.partage.irc.IrcAnnounces.Kind.STOPPED -> R.string.irc_journal_arret
            fr.lillite.partage.irc.IrcAnnounces.Kind.STOPPED_BECAUSE -> R.string.irc_journal_arret_car
            fr.lillite.partage.irc.IrcAnnounces.Kind.UNREADABLE -> R.string.irc_journal_illisible
            fr.lillite.partage.irc.IrcAnnounces.Kind.FILTERED -> R.string.irc_journal_ecartee
            fr.lillite.partage.irc.IrcAnnounces.Kind.NOT_AUTO -> R.string.irc_journal_annonce
            fr.lillite.partage.irc.IrcAnnounces.Kind.ADDED -> R.string.irc_journal_ajoutee
            fr.lillite.partage.irc.IrcAnnounces.Kind.FAILED -> R.string.irc_journal_echec
        },
        detail,
    )

    /** Why the announce listeners do not run: the kill switch, or BitTorrent turned off. */
    fun ircBlocked(): String? = killSwitchReason() ?: if (!prefs.settings.value.bittorrent) context.getString(R.string.irc_annonces_bt_coupe) else null

    /** Called on the listener's own thread: the .torrent is fetched with the definition's headers (cookie), then added. */
    private fun addIrcAnnounce(feed: fr.lillite.partage.irc.IrcFeed, a: fr.lillite.partage.search.irc.AutodlAnnounces.Announce) {
        val url = a.torrentUrl
        require(url.startsWith("https://") || url.startsWith("http://")) { "lien de l'annonce non pris en charge" }
        val opts = fr.lillite.partage.bittorrent.AddOptions(
            category = feed.category, startPaused = feed.startPaused, tags = setOf("irc"),
            origin = fr.lillite.partage.bittorrent.TorrentOrigin.IRC, originDetail = feed.title(),
        )
        ircBlocked()?.let { error(it) }
        // own thread (the listener's): BitTorrent started if it is not yet, as the RSS rules do
        kotlinx.coroutines.runBlocking {
            ensureStarted()
            torrent.addTorrentBytesEx(torrent.fetchTorrent(url, a.headers), opts)
        }
    }

    /** Applied on each change of the sources and every 15 s (kill switch, BitTorrent switched). */
    fun applyIrc() {
        runCatching { ircAnnounces.apply() }.onFailure { Journal.w("IRC", "Annonces IRC", it) }
    }

    // ---- LF-18 and LF-20: BiglyBT's chat rooms, on the Vuze DHT's IPv4 node ----

    /** Identities, nicknames, rooms joined and blocked authors, sealed by the keystore. */
    val chatStore by lazy { fr.lillite.partage.chat.BtChatStore(File(context.filesDir, "chat-biglybt.bin"), KeystoreSealer("partage-chat-biglybt")) }

    @Volatile private var chat: fr.lillite.partage.bittorrent.vuze.chat.VuzeChat? = null
    private val _chatChanges = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Changes at each message received, so that an open room follows. */
    val chatChanges: StateFlow<Int> = _chatChanges

    /** The chat while it runs (the Vuze DHT runs and the setting allows it), or null. */
    fun chat(): fr.lillite.partage.bittorrent.vuze.chat.VuzeChat? = chat

    /** Why the chat does not run now (its setting, or the Vuze DHT's reason), or null while it runs. */
    fun chatWhy(): String? = when {
        !btSettings().vuzeChat -> context.getString(R.string.chat_bt_off)
        // 1.24: the rooms ride on the Vuze DHT; switched off there, say so rather than its engine words
        !btSettings().vuzeDht -> context.getString(R.string.chat_bt_vuze_off)
        chat == null -> vuzeBlock?.text ?: context.getString(R.string.chat_bt_starting)
        else -> null
    }

    /** The room of torrent [id], or null: a private or I2P torrent never has one (LF-23). */
    fun chatRoomOf(id: String): String? = runCatching { torrent.chatRoom(id) }.getOrNull()

    /**
     * Opens [room]; a general room is kept among the rooms joined (opened again at the next start), a
     * torrent's room only while the app runs: it is not announced again for a torrent deleted since.
     * LF-19: a key made by [VuzeI2pChat.anonymousRoom] opens the room on BiglyBT's anonymous network.
     */
    fun joinChat(room: String): Boolean {
        val c = chatOf(room) ?: return false
        val name = VuzeI2pChat.nameOf(room)
        if (!c.open(name)) return false
        if (!name.startsWith(fr.lillite.partage.bittorrent.vuze.chat.VuzeChat.DOWNLOAD_PREFIX)) keepRooms { join(room) }
        return true
    }

    fun leaveChat(room: String) {
        keepRooms { leave(room) }
        chatOf(room)?.close(VuzeI2pChat.nameOf(room))
    }

    /** The room opens or closes even when the list of rooms cannot be written (phone full, key store unavailable). */
    private fun keepRooms(change: fr.lillite.partage.chat.BtChatStore.() -> Unit) {
        runCatching { chatStore.change() }.onFailure { Journal.w("BitTorrent", "Chat BiglyBT : liste des salons non enregistrée", it) }
    }

    // ---- LF-19: the same rooms on BiglyBT's anonymous network, over I2P ----

    @Volatile private var chatI2p: VuzeI2pChat? = null

    @Volatile private var chatI2pOn: Triple<String, Int, String>? = null

    /** The chat that holds [room] (a key of the rooms joined): the anonymous one for an I2P room. */
    fun chatOf(room: String): fr.lillite.partage.bittorrent.vuze.chat.VuzeChat? = if (VuzeI2pChat.isAnonymous(room)) chatI2p?.chat() else chat

    /** Why [room] cannot be used now, or null: [chatWhy] for a public room, I2P's state for an anonymous one. */
    fun chatWhy(room: String): String? {
        if (!VuzeI2pChat.isAnonymous(room)) return chatWhy()
        val st = chatI2p?.status()
        return when {
            !btSettings().vuzeChat -> context.getString(R.string.chat_bt_off)
            !started || !prefs.settings.value.bittorrent || !torrent.isRunning -> context.getString(R.string.chat_i2p_bt_arrete)
            killSwitchReason() != null -> killSwitchReason()
            torrent.samBridge()?.let { !onThisPhone(it.first) } == true -> context.getString(R.string.chat_i2p_loin)
            st == null -> context.getString(R.string.chat_i2p_off)
            st.state == VuzeI2pChat.State.FAILED -> context.getString(R.string.chat_i2p_echec, st.error.orEmpty())
            st.state != VuzeI2pChat.State.RUNNING -> context.getString(R.string.chat_i2p_demarre)
            else -> null
        }
    }

    /** Whether a room can be opened on the anonymous network now (I2P runs on this phone and the chat is allowed). */
    fun chatAnonymousAvailable(): Boolean = chatI2p != null

    private val minChatHops = 3

    private fun onThisPhone(host: String) = host == "127.0.0.1" || host == "::1" || host.equals("localhost", ignoreCase = true)

    /**
     * Runs the anonymous rooms while BitTorrent runs with I2P (the built-in router or an I2P app as proxy,
     * on this phone: SAM forwards datagrams to 127.0.0.1) and the chat is allowed, on a destination of their
     * own; follows a change of SAM bridge. Independent of the Vuze DHT: anonymous mode, which stops that
     * DHT, keeps these rooms.
     */
    @Synchronized private fun applyAnonymousChat() {
        val bt = btSettings()
        // like the Vuze DHT, IRC and Tribler: nothing while BitTorrent is stopped or the VPN kill switch holds
        val allowed = started && prefs.settings.value.bittorrent && bt.vuzeChat && torrent.isRunning && killSwitchReason() == null
        val bridge = torrent.samBridge()?.takeIf { allowed && onThisPhone(it.first) }
        // at least BiglyBT's three hops for the chat, whatever BitTorrent's I2P tunnels: at 0 the phone's own
        // router would be the room's gateway, its IP in its published RouterInfo
        val tunnels = "inbound.quantity=${bt.i2pInboundQuantity.coerceIn(1, 16)} outbound.quantity=${bt.i2pOutboundQuantity.coerceIn(1, 16)} " +
            "inbound.length=${bt.i2pInboundLength.coerceIn(minChatHops, 7)} outbound.length=${bt.i2pOutboundLength.coerceIn(minChatHops, 7)}"
        val sam = bridge?.let { Triple(it.first, it.second, tunnels) }
        if (sam != chatI2pOn) closeAnonymousChat()
        if (sam == null || chatI2p != null) return
        val host = if (sam.first == "::1") java.net.InetAddress.getByName("::1") else fr.lillite.partage.core.net.Loopback.IPV4
        chatI2p = VuzeI2pChat(chatStore, log = { Journal.i("BitTorrent", it) }, opener = VuzeI2pChat.opener(host, sam.second, tunnels)).also { c ->
            c.onMessage = { _ -> _chatChanges.value++ }
            c.onReady = { ready -> chatStore.rooms().filter(VuzeI2pChat::isAnonymous).forEach { ready.open(VuzeI2pChat.nameOf(it)) } }
            c.start()
        }
        chatI2pOn = sam
        Journal.i("BitTorrent", "Chat BiglyBT anonyme démarré (I2P)")
    }

    @Synchronized private fun closeAnonymousChat() {
        val c = chatI2p ?: return
        chatI2p = null
        chatI2pOn = null
        // closing saves the destination and the table: off the main thread already (applyVuzeDht's tick)
        runCatching { c.close() }
        Journal.i("BitTorrent", "Chat BiglyBT anonyme arrêté")
    }

    @Synchronized private fun applyChat() {
        applyAnonymousChat()
        val service = vuze
        if (service == null || !btSettings().vuzeChat) {
            closeChat()
            return
        }
        if (chat != null) return
        val dht = service.mainDht ?: return
        chat = fr.lillite.partage.bittorrent.vuze.chat.VuzeChat(dht, chatStore, log = { Journal.i("BitTorrent", it) }).also { c ->
            c.onMessage = { _ -> _chatChanges.value++ }
            chatStore.rooms().filterNot(VuzeI2pChat::isAnonymous).forEach { c.open(it) }
        }
        Journal.i("BitTorrent", "Chat BiglyBT démarré")
    }

    @Synchronized private fun closeChat() {
        val c = chat ?: return
        chat = null
        runCatching { c.close() }
        Journal.i("BitTorrent", "Chat BiglyBT arrêté")
    }

    /** Why the Vuze DHT must not run now, or null. */
    private fun vuzeDhtBlocked(binds: List<java.net.InetAddress>): VuzeDhtBlock? {
        val kill = killSwitchReason()
        val reason = btSettings().vuzeDhtStopReason()
        return when {
            !started || !prefs.settings.value.bittorrent || !torrent.isRunning -> VuzeDhtBlock(VuzeDhtStopKind.BT_STOPPED, "BitTorrent arrêté")
            kill != null -> VuzeDhtBlock(VuzeDhtStopKind.KILL_SWITCH, kill)
            reason != null -> VuzeDhtBlock(VuzeDhtStopKind.SETTINGS, reason.text, reason)
            binds.isEmpty() -> VuzeDhtBlock(VuzeDhtStopKind.NO_INTERFACE, "interface choisie pour BitTorrent absente : en attente")
            else -> null
        }
    }

    private fun startVuzeDht(binds: List<java.net.InetAddress>) {
        val port = vuzePort()
        val service = fr.lillite.partage.bittorrent.vuze.VuzeService(
            port, binds,
            torrents = { torrent.vuzeTorrents() },
            ourValue = {
                val tcp = torrent.listenPort()
                val cryptoOnly = btSettings().encryption == fr.lillite.partage.bittorrent.Encryption.REQUIRED
                if (tcp > 0) fr.lillite.partage.bittorrent.vuze.VuzePeers.encode(tcp, tcp, port, cryptoOnly) else null
            },
            onPeers = { id, peers -> peers.forEach { p -> runCatching { torrent.connectPeer(id, p.address.address.hostAddress.substringBefore('%'), p.address.port, fr.lillite.partage.bittorrent.PeerOrigin.VUZE) } } },
            prepare = ::bindToChosenNetwork,
            log = { Journal.i("BitTorrent", it) },
        )
        runCatching { service.start() }
            .onSuccess { vuze = service; vuzeOn = binds; vuzeBindFailures = 0 }
            .onFailure { e ->
                vuzeBlock = VuzeDhtBlock(VuzeDhtStopKind.PORT_BUSY, "port UDP $port indisponible", port = port)
                // a kept port another app took: after 3 tries in a row, a new one is drawn
                if (++vuzeBindFailures >= vuzeRedrawAfter) { vuzeBindFailures = 0; vuzePortKept = null; java.io.File(context.filesDir, vuzePortFile).delete() }
                Journal.w("BitTorrent", "DHT Vuze non démarrée sur le port $port", e)
            }
    }

    @Volatile private var vuzeBindFailures = 0

    /**
     * With an interface chosen for BitTorrent (a VPN's tun0), the socket is tied to that Android
     * network, as libtorrent's outgoing_interfaces ties its own: an address alone does not stop
     * Android from routing it elsewhere. The interface's network not found: the socket is refused.
     */
    private fun bindToChosenNetwork(socket: java.net.DatagramSocket) {
        val chosen = btSettings().networkInterface.trim()
        if (chosen.isEmpty()) return
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val network = cm.allNetworks.firstOrNull { n ->
            val lp = cm.getLinkProperties(n) ?: return@firstOrNull false
            lp.interfaceName == chosen || lp.linkAddresses.any { it.address.hostAddress?.substringBefore('%') == chosen.removePrefix("[").removeSuffix("]") }
        } ?: throw java.io.IOException("réseau de l'interface $chosen introuvable")
        network.bindSocket(socket)
    }

    /**
     * LD-40: the Vuze DHT's UDP port, drawn once (free, away from the other networks' ports) and kept
     * in a file, so that the rule on the box and our node id stay the same from one start to the next.
     */
    private fun vuzePort(): Int {
        vuzePortKept?.let { return it }
        val file = java.io.File(context.filesDir, vuzePortFile)
        // the I2P router's port, kept in its file even while it is off: never the same number
        val i2p = setOfNotNull(i2pPortKept, java.io.File(context.filesDir, "i2p-port.txt").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull())
        val kept = file.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
            ?.takeIf { it in fr.lillite.partage.i2p.I2pPorts.RANGE && it !in i2p && it + 1 !in i2p }
        if (kept != null) { vuzePortKept = kept; return kept }
        // IPv4 on the port, IPv6 on the next one: both free
        val taken = otherNetworksPorts() + i2p
        val port = fr.lillite.partage.i2p.I2pPorts.draw(taken + taken.map { it - 1 }) { p ->
            p + 1 in fr.lillite.partage.i2p.I2pPorts.RANGE && fr.lillite.partage.i2p.I2pPorts.free(p) && fr.lillite.partage.i2p.I2pPorts.free(p + 1)
        }
        runCatching { file.writeTextAtomically(port.toString()) }.onFailure { Journal.w("BitTorrent", "Port de la DHT Vuze non enregistré (gardé jusqu'à la fermeture de l'appli)", it) }
        vuzePortKept = port
        Journal.i("BitTorrent", "Port de la DHT Vuze tiré une fois pour toutes : $port")
        return port
    }

    @Volatile private var vuzePortKept: Int? = null
    private val vuzeOwner = "DHT Vuze"
    private val vuzePortFile = "vuze-dht-port.txt"
    private val vuzeRedrawAfter = 3

    /**
     * LD-40 (agreed with CX): the Vuze DHT's UDP port, only while it runs, opened by the registry. Its
     * own owner: a declaration replaces all of its owner's ports, so « BitTorrent » would drop libtorrent's.
     */
    private fun declareVuzePorts() {
        val service = vuze
        val udp = fr.lillite.partage.core.net.MapProtocol.UDP
        val reg = fr.lillite.partage.core.net.Opener.REGISTRY
        portRegistry.declare(
            vuzeOwner,
            if (service == null) emptyList() else buildList {
                add(fr.lillite.partage.core.net.PortDecl(vuzeOwner, udp, service.portOf(false), "DHT Vuze (IPv4)", ipv4 = true, ipv6 = false, opener = reg))
                if (service.ipv6) add(fr.lillite.partage.core.net.PortDecl(vuzeOwner, udp, service.portOf(true), "DHT Vuze (IPv6)", ipv4 = false, ipv6 = true, opener = reg))
            },
        )
    }

    /** CX-57: every number another network or a local service may take, running or not (from the settings). */
    private fun otherNetworksPorts(): Set<Int> {
        val s = prefs.settings.value
        val o = ed2kOptions()
        val i2p = fr.lillite.partage.i2p.I2pConfig()
        return buildSet {
            add(btSettings().listenPort); add(torrent.listenPort)
            add(o.tcpPort); add(o.udpPort); add(o.kadPort); add(ed2k.runningTcpPort)
            add(s.webUiPort); add(i2p.samPort); add(i2p.httpProxyPort); add(LSD_PORT); add(fr.lillite.partage.ed2k.LanCast.PORT)
            addAll(portRegistry.declared().map { it.port })
        }
    }

    @Volatile private var i2pStoppedAt = 0L
    @Volatile private var i2pRestartPending = false
    /** Longest wait for the old router process to end before a new one starts anyway. */
    private val I2P_STOP_WAIT_MS = 20_000L

    /** How long a count of the search's I2P sites is kept when nothing it depends on changed. */
    private val i2pCountMs = 60_000L

    private fun i2pProcessAlive(): Boolean = runCatching {
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        am.runningAppProcesses.orEmpty().any { it.processName == context.packageName + ":i2p" }
    }.getOrDefault(false)

    /** The built-in router's process, while bound (RX: its state for Réglages › Tous les réseaux). */
    @Volatile private var i2pBinder: android.os.IBinder? = null

    /**
     * State of the built-in I2P router, asked to its own process through the binder; null when
     * it is not wanted. A blocking binder call: never on the main thread.
     */
    fun i2pRouterState(): fr.lillite.partage.networks.I2pRouterState? {
        // a refused start counts only while the router is still wanted
        val wanted = started && prefs.settings.value.bittorrent && prefs.settings.value.bt?.i2pBuiltIn == true
        val b = i2pBinder
        // held by the VPN kill switch: said as such, not « starting »
        val held = if (wanted && i2pConnection == null) killSwitchReason()?.takeIf { anyNetwork() } else null
        return when {
            held != null -> fr.lillite.partage.networks.I2pRouterState(bound = false, held = held)
            wanted && i2pConnection == null && i2pBindError != null -> fr.lillite.partage.networks.I2pRouterState(bound = false, error = i2pBindError)
            i2pConnection == null -> null
            b == null -> fr.lillite.partage.networks.I2pRouterState(bound = false)
            else -> askI2pRouter(b)
        }
    }

    private fun askI2pRouter(b: android.os.IBinder): fr.lillite.partage.networks.I2pRouterState {
        val data = android.os.Parcel.obtain()
        val reply = android.os.Parcel.obtain()
        return try {
            if (b.transact(I2pService.CODE_STATUS, data, reply, 0)) {
                val error = reply.readString()
                val status = fr.lillite.partage.networks.I2pStatusCodec.decode(reply.createLongArray())
                fr.lillite.partage.networks.I2pRouterState(bound = true, error = error, status = status)
            } else {
                fr.lillite.partage.networks.I2pRouterState(bound = false)
            }
        } catch (e: android.os.RemoteException) {
            Journal.w("I2P", "État du routeur illisible : ${e.message}")
            fr.lillite.partage.networks.I2pRouterState(bound = false)
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    /**
     * True when the SAM bridge BitTorrent really uses answers: another I2P app given as proxy
     * (its own address and port), else the built-in router on 127.0.0.1.
     */
    fun i2pReady(): Boolean {
        val (host, port) = torrent.samBridge() ?: return false
        return fr.lillite.partage.i2p.I2pRouter.samAnswers(host, port, 1000)
    }

    @Volatile private var link = Link.WIFI

    fun applyLink(l: Link) {
        if (l != link) Journal.i("Réseaux", "Connexion : $link → $l")
        link = l
<<<<<<< HEAD
        scope.launch(Dispatchers.IO) { wifiAndMobile.step() } // VT-T15: the Wi-Fi left or came back
        torrent.apply(torrentSettings(l))
||||||| 3b14eba5
        torrent.apply(torrentSettings(l))
        applyBitTorrent()
||||||| fef0b510
        torrent.apply(torrentSettings(l))
        // port mapping follows the link at once (no box on mobile data), without a restart
        ed2k.reconfigure(ed2kOptions())
        applyEd2kLink()
        applyLanCast()
        runCatching { applyLsdLock() }
        applyIrc()
        applyEmuleIrc()
        scope.launch(Dispatchers.IO) { syncIpv6Firewall() }
    }

    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    /**
     * The home network was just opened to the app (Android 17): each network tries again what it
     * could not do. At first launch the networks start before the user answers (AL-1, AL-2).
     */
    fun onLocalNetworkGranted() {
        if (!started) return
        runCatching { torrent.reopenNetwork() }.onFailure { Journal.w("Réseau local", "BitTorrent : ${it.message}") }
        runCatching { ed2k.retryPortMapping() }.onFailure { Journal.w("Réseau local", "eMule : ${it.message}") }
        applyLanCast()
    }

    /** LanCast only on Wi-Fi, with the setting on and the local network allowed; holds a multicast lock meanwhile. */
    @Synchronized
    private fun applyLanCast() {
        val on = prefs.settings.value.emule.lanCast && link == Link.WIFI && LocalNetwork.granted(context)
        runCatching {
            if (on && multicastLock == null) {
                val wm = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                multicastLock = wm.createMulticastLock("partage-lancast").apply { setReferenceCounted(false); acquire() }
            } else if (!on) {
                multicastLock?.release(); multicastLock = null
            }
        }.onFailure { Journal.w("Réseaux", "Verrou multicast : ${it.message}") }
        ed2k.setLanCast(on)
    }

    private var lsdLock: android.net.wifi.WifiManager.MulticastLock? = null

    /**
     * RS-90: Android drops the multicast packets it receives on Wi-Fi unless an app holds a
     * multicast lock, so BitTorrent's local peer discovery (LSD) heard nothing but under LanCast.
     * The lock is held while [lsdLockWanted] says so, and given back as soon as it does not.
     */
    @Synchronized
    private fun applyLsdLock() {
        val on = lsdLockWanted(
            lsd = torrent.settings.lsd,
            wifi = link == Link.WIFI,
            localNetwork = LocalNetwork.granted(context),
            running = torrent.status.value.running,
            publicActive = torrent.torrents.value.any(::lsdAnnouncing),
        )
        runCatching {
            if (on && lsdLock == null) {
                val wm = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                lsdLock = wm.createMulticastLock("partage-lsd").apply { setReferenceCounted(false); acquire() }
            } else if (!on) {
                lsdLock?.release(); lsdLock = null
            }
        }.onFailure { Journal.w("Réseaux", "Verrou multicast du LSD : ${it.message}") }
    }

    /** RS-90: follows the torrents, the engine and the link (each change is checked, at most once a second). */
    private val lsdLockWatch by lazy {
        scope.launch {
            kotlinx.coroutines.flow.combine(torrent.status, torrent.torrents) { st, list ->
                st.running to list.any(::lsdAnnouncing)
            }.distinctUntilChanged().collect {
                runCatching { applyLsdLock() }
                kotlinx.coroutines.delay(1_000)
            }
        }.also {
            // the local network permission can be granted at any time: looked at again every minute
            scope.launch { while (true) { kotlinx.coroutines.delay(60_000); runCatching { applyLsdLock() } } }
        }
    }

    /**
     * One recovery per network change (CX-4, CX-6): 2 s after the change at the latest, at once when
     * Android validates the new network; a burst of callbacks gives a single recovery.
     */
    private val networkDebouncer = fr.lillite.partage.core.net.NetworkChangeDebouncer(CoroutineScope(scope.coroutineContext + Dispatchers.IO)) {
        // a new network is a network, networks running or not (a router started later must not start
        // offline); unless it was lost again during the 2 s of the burst
        if (anyNetwork()) phoneOnline = true
        rss.networkBack()
        if (!started) return@NetworkChangeDebouncer
        // VP-4: a network that must not be used: quiet, not told to come back on it
        val held = killSwitchReason() != null
        if (held) applyKillSwitch()
        if (!held && torrent.status.value.running) runCatching { torrent.networkChanged() }
        // eMule follows the change too (CX-1 to CX-3), not only a VPN's.
        if (!held && ed2k.status.value.running) runCatching { ed2k.networkChanged() }.onFailure { Journal.w("Réseaux", "eMule : reprise après changement de réseau", it) }
        // CX-45: the registry's rules stay on the old box (out of reach); the next tick asks the new
        // box afresh (returns at once, never waits for a tick in progress)
        portRegistry.networkChanged()
        // CX-56: a port reached on the old network says nothing of the new one
        synchronized(inboundLock) {
            inboundGen++
            _portReport.value = null
            inbound.networkChanged()
            torrent.forgetInbound()
        }
        networkChangedAt = android.os.SystemClock.elapsedRealtime()
        // the I2P router tests its addresses and reachability on the new network at once, once the
        // kill switch has stopped it if that network is not the VPN
        runCatching { applyI2p() }
        tellI2pNetwork(I2pService.NETWORK_CHANGED)
        scheduleAutoPortTest()
    }

    /** True when the phone has a network at all (a kill switch with no network at all leaks nothing). */
    private fun anyNetwork(): Boolean = runCatching { context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null }.getOrDefault(true)

    /** What the default network callback said last: false between a loss and the next network. */
    @Volatile private var phoneOnline = true

    @Volatile private var networkValidated = false

    private val i2pNetworkWriter = Dispatchers.IO.limitedParallelism(1)

    /**
     * Says the phone's network to the built-in I2P router (its process has no callback of its own),
     * as i2pd's Android app does: without it, i2pd forgets most of the routers it knows during a
     * network loss, and keeps the addresses of the old network after a switch.
     */
    private fun tellI2pNetwork(what: Int) {
        if (i2pBinder == null) return
        // one at a time, in order, and the state as it is when sent: a loss sent after the network
        // came back would leave the router offline until the next change
        scope.launch(i2pNetworkWriter) {
            val b = i2pBinder ?: return@launch
            // never online outside the VPN while the kill switch holds the networks
            val now = when {
                !phoneOnline || killSwitchReason() != null -> I2pService.NETWORK_LOST
                what == I2pService.NETWORK_CHANGED -> I2pService.NETWORK_CHANGED
                else -> I2pService.NETWORK_UP
            }
            val data = android.os.Parcel.obtain()
            try {
                data.writeInt(now)
                b.transact(I2pService.CODE_NETWORK, data, null, android.os.IBinder.FLAG_ONEWAY)
            } catch (e: android.os.RemoteException) {
                Journal.w("I2P", "Réseau non transmis au routeur : ${e.message}")
            } finally {
                data.recycle()
            }
        }
    }

    /** The phone has no network any more: the I2P router stops sending and judging routers until the next one. */
    fun onNetworkLost() {
        phoneOnline = false
        networkValidated = false
        tellI2pNetwork(I2pService.NETWORK_LOST)
    }

    /** CX-59: when the port test runs by itself (once per network, after 2 min, at most once an hour on it). */
    private val autoPortTest = fr.lillite.partage.core.net.AutoPortTest({ android.os.SystemClock.elapsedRealtime() })
    @Volatile private var autoPortJob: kotlinx.coroutines.Job? = null

    /**
     * CX-59: « Tester mes ports » by itself, [fr.lillite.partage.core.net.AutoPortTest.afterMs] after
     * the phone arrived on a network (the box has answered the openings by then), when the phone is
     * still on that network, no test was made on it yet and the setting is on. Shown like a test
     * asked by hand: the state of each port and, when the box failed, the manual guide.
     */
    private fun scheduleAutoPortTest() {
        autoPortJob?.cancel()
        val gen = inboundGen
        autoPortJob = scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(autoPortTest.afterMs)
            // a test asked by hand still running (or done) on this network is enough
            val alreadyTested = currentPortReport() != null || portCheck.isLocked
            if (!started || gen != inboundGen || alreadyTested) return@launch
            if (portRegistry.declared().isEmpty()) return@launch
            if (!autoPortTest.take(networkKey(), prefs.settings.value.autoPortTest)) return@launch
            Journal.i("Réseaux", "Test des ports lancé seul sur ce réseau (CX-59)")
            runCatching { checkPortsNow(byUser = false) }.onFailure { Journal.w("Réseaux", "Test des ports automatique", it) }
        }
    }

    /**
     * The default network or its addresses changed. Several callbacks come in a burst during a
     * switch: BitTorrent reopens its sockets and announces again, eMule logs in again on the new
     * network and reopens its ports, once, when it settles.
     */
    fun onNetworkChanged() = networkDebouncer.onAddressesChanged()

    /** Android validated the default network: a pending recovery runs now (CX-4). */
    fun onNetworkValidated() {
        // a captive portal just opened: what failed behind it is read again
        if (!networkValidated) rss.networkBack()
        networkValidated = true
        networkDebouncer.onValidated()
        onNetworkUp()
    }

    /**
     * The default network has capabilities: a network is there, validated or not (a captive portal,
     * a ROM that never validates). Back after a loss, the I2P router is told, after the kill switch
     * had its say (the router stops if this network is not the VPN).
     */
    fun onNetworkUp() {
        if (phoneOnline) return
        phoneOnline = true
        runCatching { applyI2p() }
        tellI2pNetwork(I2pService.NETWORK_UP)
    }

    /**
     * Starts eMule with options that match the current link: built while the link was still
     * unknown (Wi-Fi by default), they would open ports on mobile data and be changed 2 s later.
     */
    private fun startEd2k() {
        ed2k.reconfigure(ed2kOptions())
        ed2k.start()
    }

    /** Starts or stops eMule when the phone moves between Wi-Fi and mobile data. */
    private fun applyEd2kLink() {
        if (!started) return
        val run = ed2kAllowed()
        val running = ed2k.sessionOpen // not the status, which follows a moment later (DG-55)
        // Tied to the VPN and its address changed: start again on the new one.
        val moved = running && run && ed2k.boundTo != vpnAddress()?.hostAddress
        if (moved) {
            scope.launch(Dispatchers.IO) {
                synchronized(this@Engines) {
                    // looked at again under the lock: a start under way may have taken the new address
                    if (!started || ed2k.boundTo == vpnAddress()?.hostAddress) return@synchronized
                    Journal.i("Réseaux", "eMule redémarré sur la nouvelle adresse du VPN")
                    runCatching { ed2k.stop() }
                    startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { startEd2k() }
                    Unit
                }
            }
            return
        }
        if (run == running) return
        scope.launch(Dispatchers.IO) {
            synchronized(this@Engines) {
                if (!started) return@synchronized
                // The start of all the networks, which held the lock, may have started it meanwhile (DG-48).
                if (run && ed2k.sessionOpen) return@synchronized
                if (run) {
                    Journal.i("Réseaux", "eMule redémarré (connexion autorisée)")
                    startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { startEd2k() }
                } else stopEd2kPaused()
                Unit
            }
        }
    }

    /** Stops eMule and shows why ([ed2kAllowed] says it). */
    private fun stopEd2kPaused() {
        ed2kAllowed()
        val why = ed2kPauseReason
        Journal.i("Réseaux", "eMule arrêté : " + (why ?: if (ed2k.muted) "coupure générale" else "désactivé"))
        if (why != null) startErrors.update { it + (fr.lillite.partage.core.NetworkId.ED2K to why) }
        runCatching { ed2k.stop() }
    }

    /** Applies settings changed by the user. */
    fun applySettings() {
        // CX-60: another network chosen for the VPN's port takes it now (the calls below apply it)
        val target = fr.lillite.partage.ed2k.VpnPortFor.entries.getOrElse(prefs.settings.value.emule.vpnForwardFor) { fr.lillite.partage.ed2k.VpnPortFor.EMULE }
        vpnPorts = fr.lillite.partage.ed2k.VpnPorts.of(target, vpnRaw)
        portsOverride = vpnPorts.emule
        applyI2p()
        torrent.apply(torrentSettings(link))
        ed2k.reconfigure(ed2kOptions())
        applyLanCast()
        runCatching { applyLsdLock() }
        applyServerRules()
        applyBitTorrentSwitch()
        applyEd2kLink()
        applyWebUi()
        applyIrc()
        applyEmuleIrc()
        // CX-58: a network or a port setting turned off closes its ports now, not at the next minute
        scope.launch(Dispatchers.IO) { syncIpv6Firewall() }
    }

    /** eMule's IRC chat (off by default). Connects once; after a drop it waits for the user's button. */
    val irc = fr.lillite.partage.ed2k.IrcClient()
    @Volatile private var ircApplied: fr.lillite.partage.ed2k.IrcConfig? = null

    fun ircConfig(): fr.lillite.partage.ed2k.IrcConfig {
        val e = prefs.settings.value.emule
        return fr.lillite.partage.ed2k.IrcConfig(e.ircServer.trim(), e.ircPort.coerceIn(1, 65_535), e.ircTls, e.ircNick.ifBlank { e.nickname }, e.ircChannels, e.ircShowJoins)
    }

    /**
     * eMule's IRC chat follows its settings, the networks, the link and the kill switch. Its own name
     * (DG-49): it was a second applyIrc, and Kotlin always chose the other one, so the chat connected
     * by its button only and stayed connected once switched off. Never waits for the lock of a start.
     */
    fun applyEmuleIrc(force: Boolean = false) {
        scope.launch(Dispatchers.IO) { emuleIrcNow(force) }
    }

    @Synchronized private fun emuleIrcNow(force: Boolean) {
        val reachable = started && link != Link.NONE && killSwitchReason() == null
        if (force || !prefs.settings.value.emule.ircEnabled) ircLeft = false
        if (!prefs.settings.value.emule.ircEnabled || !reachable) {
            if (ircApplied != null) { irc.disconnect(); ircApplied = null }
            return
        }
        val c = ircConfig()
        if (ircLeft || (!force && c == ircApplied)) return
        ircApplied = c
        irc.connect(c) // under the lock: a switch off right after must find it (it only starts a thread)
    }

    /** « Quitter » of the chat: it stays away, link or VPN lost and back included, until asked for again. */
    @Volatile private var ircLeft = false

    fun leaveEmuleIrc() {
        ircLeft = true
        irc.disconnect()
    }

    @Volatile private var webUi: fr.lillite.partage.bittorrent.WebUiServer? = null
    @Volatile var webUiError: String? = null

    /** LE-13: the same as [webUiError], as a kind the page words in the phone's language. */
    @Volatile var webUiProblem: fr.lillite.partage.webui.WebUiProblem? = null
        private set

    /** LE-35: temporary links to finished files, sealed on the disk; each download is logged. */
    val webShares by lazy {
        fr.lillite.partage.bittorrent.web.WebShares(File(context.filesDir, "webui-shares.bin")) { sh, d -> Journal.i("Interface web", "Lien temporaire ${Journal.hidden(sh.name)} téléchargé depuis ${d.address}") }
    }

    /** The web interface's server listens now (RX: read from the server itself, not from the settings). */
    val webUiRunning: Boolean get() = webUi != null

    /** How the web interface's last connections ended (refused, TLS error, served…), for a diagnostic. */
    val webUiConnections: List<String> get() = webUi?.recentConnections.orEmpty()

    /** LE-3: SHA-256 of the certificate served, empty in HTTP or when stopped. */
    val webUiFingerprint: String get() = webUi?.fingerprint.orEmpty()

    /** What the running web interface was started with (any change restarts it). */
    private var webUiKeys = ""

    /** LE-5, LE-8: the web interface's passwords and API keys, sealed by the Keystore. */
    val webUiSecrets by lazy {
        val sealer = KeystoreSealer("partage-webui-secrets")
        fr.lillite.partage.webui.WebUiSecrets(context.filesDir, sealer::seal, sealer::open)
    }

    /** LE-3: the HTTPS certificate (key in the Keystore, or a PKCS#12 file imported). */
    val webUiCert by lazy {
        val sealer = KeystoreSealer("partage-webui-cert")
        fr.lillite.partage.webui.WebUiCert(context.filesDir, sealer::seal, sealer::open)
    }

    /** LE-12: the announce on the local network. */
    val webUiMdns by lazy { fr.lillite.partage.webui.WebUiMdns(context, appVersionName()) }

    private val qbtHooks by lazy {
        fr.lillite.partage.qbt.QbtAppHooks(context, this, webUiSecrets, File(context.filesDir, "qbt-api"), scope, appStartedAt)
    }

    /** The web interface has a password (sealed, LE-8): it can be turned on. */
    val webUiPasswordSet: Boolean get() = webUiSecrets.state.value.let { it.passwordSet || it.password.length >= fr.lillite.partage.bittorrent.web.WebAccess.MIN_PASSWORD }

    /** LE-8: saves the passwords' hashes sealed (an empty field keeps its password), then restarts the interface with them. */
    fun setWebUiPasswords(password: String, guest: String, removeGuest: Boolean = false) {
        webUiSecrets.setPasswords(password, guest, removeGuest)
        applyWebUi()
    }

    /** LE-8: an older settings file still holding the passwords in clear: sealed once, then its fields emptied. */
    private fun migrateWebUiPasswords(s: UserSettings) {
        if (s.webUiPassword.isEmpty() && s.webUiGuestPassword.isEmpty()) return
        if (webUiSecrets.migrate(s.webUiPassword, s.webUiGuestPassword)) {
            prefs.update { it.copy(webUiPassword = "", webUiGuestPassword = "") }
            Journal.i("Interface web", "Mots de passe de l'interface web scellés par le Keystore")
        } else {
            Journal.w("Interface web", "Mots de passe gardés tels quels : le Keystore n'a pas relu ce qu'il a scellé")
        }
    }

    /** Starts, restarts or stops the web interface to match the settings. */
    @Synchronized fun applyWebUi() {
        val s = prefs.settings.value
        migrateWebUiPasswords(s)
        watchWebUiKeys.start()
        val p = webUiPasswordsNow(s)
        val secrets = webUiSecrets.state.value
        val want = s.webUi && started && p.ready
        val cur = webUi
        val totp = if (s.webUiTotp) webUiTotpSecret() else null
        // Code asked but its key unreadable: the interface stays closed rather than open with the password only.
        val totpMissing = s.webUiTotp && totp == null
        val keys = listOf(
            p.password, p.guest, secrets.hash, secrets.guestHash, totp.orEmpty(), s.webUiPort, s.webUiHttps, s.webUiHttpsRedirect, s.webUiAllowed, s.webUiTrusted, s.webUiHosts, s.webUiQbtApi,
            webUiCert.imported, webUiCertVersion,
        ).joinToString("\u0000")
        if (cur != null && (!want || cur.port != s.webUiPort || webUiKeys != keys)) {
            cur.close()
            webUi = null
        }
        webUiKeys = keys
        if (!want) webUiMdns.stop()
        if (want && totpMissing) {
            webUi?.close()
            webUi = null
            webUiProblem = fr.lillite.partage.webui.WebUiProblem.TOTP_KEY
            webUiError = "clé du code à usage unique introuvable : crée une nouvelle clé (Réglages › Outils › Protection)"
            Journal.w("Interface web", "Code à usage unique activé sans clé lisible : interface web fermée")
            return
        }
        if (want && webUi == null) startWebUi(s, p, totp)
    }

    /**
     * PN-7: false when the sealed passwords do not open (Keystore busy, or its key lost): what they ask
     * is not known, so the interface stays closed; said on the page, and tried again later.
     */
    private fun webUiSecretsOpen(s: UserSettings): Boolean {
        if (webUiSecrets.reopen()) {
            if (webUiProblem == fr.lillite.partage.webui.WebUiProblem.SECRETS) webUiProblem = null
            return true
        }
        if (!s.webUi || !started) return false
        if (webUiProblem != fr.lillite.partage.webui.WebUiProblem.SECRETS) Journal.w("Interface web", "Mots de passe scellés illisibles pour l'instant : interface web fermée")
        webUiProblem = fr.lillite.partage.webui.WebUiProblem.SECRETS
        webUiSecretsRetry?.cancel()
        webUiSecretsRetry = scope.launch(Dispatchers.IO) {
            var wait = 60_000L
            while (!webUiSecrets.reopen()) {
                kotlinx.coroutines.delay(wait)
                wait = (wait * 2).coerceAtMost(15 * 60_000L)
            }
            webUiProblem = null
            BackgroundErrors.guarded("Interface web", "réouverture") { applyWebUi() }
        }
        return false
    }

    /** The passwords the interface asks; none (it stays closed) while the sealed file does not open. */
    private fun webUiPasswordsNow(s: UserSettings): WebUiPasswords =
        if (webUiSecretsOpen(s)) WebUiPasswords.of(webUiSecrets.state.value, s) else WebUiPasswords("", "", null, null)

    private var webUiSecretsRetry: kotlinx.coroutines.Job? = null

    /**
     * LE-5: a key made, removed or rotated (app/rotateAPIKey, app/deleteAPIKey) counts at once on the
     * running server, without a restart that would cut every open session.
     */
    private val watchWebUiKeys by lazy {
        scope.launch {
            webUiSecrets.state.map { it.keys }.distinctUntilChanged().collect { BackgroundErrors.guarded("Réseaux", "clés de l'interface web") { refreshWebUiKeys() } }
        }
    }

    // same lock as applyWebUi: a server being started takes the keys of that moment, then every change
    @Synchronized private fun refreshWebUiKeys() {
        webUi?.auth?.let { a -> a.access = a.access.copy(apiKeys = webUiSecrets.apiKeys()) }
    }

    /** Changes when the certificate is renewed or imported: the server restarts on it. */
    @Volatile private var webUiCertVersion = 0

    /** LE-3: a new certificate (the browsers will ask again to trust it). */
    fun renewWebUiCert() {
        webUiCert.renew()
        webUiCertVersion++
        applyWebUi()
    }

    /** LE-3: a PKCS#12 file picked by the user; throws with a clear message when it cannot serve. */
    fun importWebUiCert(p12: ByteArray, password: String) {
        webUiCert.import(p12, password)
        webUiCertVersion++
        applyWebUi()
    }

    fun forgetWebUiCertImport() {
        webUiCert.forgetImport()
        webUiCertVersion++
        applyWebUi()
    }

    /** The passwords the server checks: hashes, or clear values while they could not be migrated. */
    private class WebUiPasswords(
        val password: String,
        val guest: String,
        val hash: fr.lillite.partage.bittorrent.web.PasswordHash?,
        val guestHash: fr.lillite.partage.bittorrent.web.PasswordHash?,
    ) {
        val ready: Boolean get() = hash != null || password.length >= fr.lillite.partage.bittorrent.web.WebAccess.MIN_PASSWORD

        companion object {
            /** Only hashes once migrated; clear values only while a migration could not be written. */
            fun of(secrets: fr.lillite.partage.webui.WebUiSecrets.State, s: UserSettings): WebUiPasswords {
                val hash = secrets.passwordHash()
                return if (hash != null) {
                    WebUiPasswords("", "", hash, secrets.guestPasswordHash())
                } else {
                    WebUiPasswords(secrets.password.ifEmpty { s.webUiPassword }, secrets.guest.ifEmpty { s.webUiGuestPassword }, null, null)
                }
            }
        }
    }

    private fun startWebUi(s: UserSettings, p: WebUiPasswords, totp: String?) {
        webUiError = null
        webUiProblem = null
        // HTTPS asked but its certificate unusable: closed rather than open in plain HTTP
        val tls = if (!s.webUiHttps) {
            null
        } else {
            runCatching { webUiCert.tls(s.webUiHttpsRedirect, ::webUiInetAddresses) }.getOrElse {
                webUiProblem = fr.lillite.partage.webui.WebUiProblem.CERT
                webUiError = "certificat HTTPS illisible : ${it.message ?: it.javaClass.simpleName} (Réglages › Interface web › Renouveler)"
                Journal.e("Interface web", "Certificat HTTPS illisible", it)
                return
            }
        }
        val allowed = fr.lillite.partage.bittorrent.web.Cidr.parseList(s.webUiAllowed).ifEmpty { fr.lillite.partage.bittorrent.web.Cidr.LOCAL }
        webUi = runCatching {
            fr.lillite.partage.bittorrent.WebUiServer(
                torrent, s.webUiPort, p.password, others = listOf(ed2k),
                guestPassword = p.guest.takeIf { it.length >= 8 && it != p.password },
                passwordHash = p.hash,
                guestHash = p.guestHash,
                totpSecret = totp, onLogin = ::onWebLogin,
                tls = tls, apiKeys = webUiSecrets.apiKeys(), allowed = allowed,
                trusted = fr.lillite.partage.bittorrent.web.Cidr.parseList(s.webUiTrusted),
                hosts = s.webUiHosts.lines().map { it.trim() }.filter { it.isNotEmpty() },
                qbt = if (s.webUiQbtApi) fr.lillite.partage.bittorrent.QbtSetup(qbtHooks, File(context.filesDir, "qbt-api")) else null,
                shares = webShares,
                // a browser that refuses the certificate ends its handshake: a warning, not an error
                onError = { what, e -> if (e is java.io.IOException) Journal.w("Interface web", what, e) else Journal.e("Interface web", what, e) },
            )
        }.onFailure {
            webUiProblem = if (it is java.net.BindException) fr.lillite.partage.webui.WebUiProblem.PORT_TAKEN else fr.lillite.partage.webui.WebUiProblem.OTHER
            webUiError = if (it is java.net.BindException) "le port ${s.webUiPort} est déjà pris par une autre appli : choisis-en un autre" else it.message
            Journal.e("Interface web", "Démarrage impossible sur le port ${s.webUiPort}", it)
        }.getOrNull()
        webUi?.let { if (s.webUiMdns) webUiMdns.announce(it.port, it.secure) else webUiMdns.stop() }
    }

    /** The phone's addresses, for the certificate's names (LE-3). */
    private fun webUiInetAddresses(): List<java.net.InetAddress> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
            .flatMap { it.inetAddresses.toList() }.filter { !it.isMulticastAddress }
    }.getOrDefault(emptyList())

    // --- CF-84 : code à usage unique et journal des connexions de l'interface web ---

    private val totpFile get() = File(context.filesDir, "webui-totp.bin")
    private val totpSealer by lazy { KeystoreSealer("partage-webui-totp") }

    /** The authenticator secret, sealed by the Keystore (never in the settings file). */
    fun webUiTotpSecret(): String? = runCatching {
        if (totpFile.exists()) String(totpSealer.open(totpFile.readBytes()), Charsets.US_ASCII) else null
    }.onFailure { Journal.w("Interface web", "Secret du code à usage unique illisible", it) }.getOrNull()

    /** A new secret (the old one stops working): returned to be shown once, as text and QR code. */
    fun newWebUiTotpSecret(): String {
        val secret = fr.lillite.partage.core.security.Totp.newSecret()
        val sealed = totpSealer.seal(secret.toByteArray(Charsets.US_ASCII))
        totpFile.writeAtomically(verify = { new -> check(String(totpSealer.open(new.readBytes()), Charsets.US_ASCII) == secret) { totpFile.name } }) { it.write(sealed) }
        // the new key is written: it is shown whatever the server does next
        runCatching { applyWebUi() }.onFailure { Journal.w("Interface web", "Nouvelle clé non prise en compte tout de suite", it) }
        return secret
    }

    private val loginFile get() = File(context.filesDir, "connexions-web.txt")
    val webLogins = fr.lillite.partage.core.security.LoginLog().also { log ->
        runCatching { fr.lillite.partage.core.security.PrivateStore.readLines(loginFile).let(log::load) }
    }
    private val _webLoginCount = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Changes at each attempt, so the log on screen follows. */
    val webLoginCount: StateFlow<Int> = _webLoginCount
    private val webFailures = java.util.concurrent.atomic.AtomicInteger()
    /** One writer for the login log: writes and « Vider » never cross. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val loginWriter = Dispatchers.IO.limitedParallelism(1)

    private fun onWebLogin(e: fr.lillite.partage.core.security.LoginEvent) {
        webLogins.add(e)
        _webLoginCount.value++
        scope.launch(loginWriter) {
            runCatching { fr.lillite.partage.core.security.PrivateStore.writeText(loginFile, webLogins.lines().joinToString("\n")) }
        }
        val failuresInARow = if (e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.OK) { webFailures.set(0); 0 } else webFailures.incrementAndGet()
        // LE-46: told by Telegram or e-mail too, when chosen (a success, a lockout, the 3rd failure in a row)
        if (e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.OK || e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.LOCKED || failuresInARow == 3) {
            fr.lillite.partage.notify.RemoteNotify.post(
                fr.lillite.partage.search.notify.NotifyEvent(
                    fr.lillite.partage.search.notify.NotifyKind.WEB_LOGIN,
                    detail = (if (e.guest) fr.lillite.partage.core.i18n.Texts.get("search.notify.guest") + ", " else "") + e.outcome.label + ", " + e.address,
                ),
            )
        }
        if (!prefs.settings.value.webUiLoginAlert) return
        // Alert on each success, and on failures from the 3rd in a row (someone is guessing).
        val alert = e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.OK || failuresInARow == 3 ||
            e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.LOCKED
        if (!alert) return
        runCatching {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            nm.createNotificationChannel(android.app.NotificationChannel("securite", appText(R.string.zf_canal_securite), android.app.NotificationManager.IMPORTANCE_HIGH))
            val text = appText(if (e.guest) R.string.zf_connexion_invite else R.string.zf_connexion, e.outcome.label, e.address)
            nm.notify(WEB_LOGIN_NOTIFY_ID, androidx.core.app.NotificationCompat.Builder(context, "securite")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle(appText(R.string.zf_interface_web))
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(android.app.PendingIntent.getActivity(context, 0,
                    android.content.Intent(context, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE))
                .build())
        }
    }

    fun clearWebLogins() {
        webLogins.clear(); _webLoginCount.value++
        scope.launch(loginWriter) { loginFile.delete() }
    }

    /** Addresses where the web interface answers, for the settings screen. */
    fun webUiAddresses(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
            .map { (if (prefs.settings.value.webUiHttps) "https://" else "http://") + it.hostAddress + ":" + prefs.settings.value.webUiPort }
    }.getOrDefault(emptyList())

    /** The user's BitTorrent settings; on first launch, the profile that suits this phone. */
    fun btSettings(): BtSettings {
        // RS-92: the presets follow this phone's measured safe number of active torrents (set at the app's
        // start, before the settings are read; here again for a caller that came first)
        if (ActiveLimits.phone == null) ActiveLimits.phone = ActiveLimits.Phone(totalRam(), ActiveLimits.fdLimit())
        // RS-41: « Chercher partout » is on from the start, whatever profile suits the phone
        val saved = prefs.settings.value.bt ?: run {
            val preset = BtSettings.preset(BtProfile.recommended(totalRam())).copy(activeRev = ActiveLimits.ACTIVE_REV, connectRev = BtSettings.CONNECT_REV)
            // a real new install only: settings imported or reset without BitTorrent keep their own sources
            prefs.update { s ->
                when {
                    s.bt != null -> s
                    s.everywherePending -> fr.lillite.partage.networks.SearchEverywhere.firstLaunch(s, preset).copy(everywherePending = false)
                    else -> s.copy(bt = preset)
                }
            }
            return prefs.settings.value.bt ?: preset
        }
        return saved.withMeasuredActive().withFasterConnects().also { moved ->
            if (moved != saved) prefs.update { it.copy(bt = it.bt?.withMeasuredActive()?.withFasterConnects()) }
        }
    }

    /** Memory of the phone in bytes (0 when Android does not say), for the presets and the RS-92 warning. */
    fun totalRam(): Long = runCatching {
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
    }.getOrDefault(0L)

    /**
     * New files seen on every network the phone is on (the live feed): torrents our DHT crawler
     * adds, files other eMule clients publish at our Kad node, and the sites' latest uploads.
     */
    val feed = fr.lillite.partage.core.LiveFeed(paces = File(context.filesDir, "direct-comptes.json"))

    init {
        scope.launch { feed.pump() }
        // RS-80: a torrent first seen on a public site, feed or shared index says so.
        torrent.onDhtFound = { e ->
            val from = if (torrent.foundElsewhere(e.hash)) "DHT (vu sur un site, un flux ou un index partagé)" else "DHT"
            e.toHit(from)?.let { feed.offer(fr.lillite.partage.core.FeedOrigin.DHT, it) }
        }
        // RS-79: never a private or banned torrent's name in the feeds, even shown before its metadata.
        torrent.onDhtRemoved = { h ->
            val key = "btih:$h"
            feed.remove(key)
            scope.launch(Dispatchers.IO) { runCatching { flux.store.remove(fr.lillite.partage.core.feed.FeedItem.keyOf("", 0, infoHash = h)) } }
        }
        ed2k.onKadPublished = { feed.offer(fr.lillite.partage.core.FeedOrigin.KAD, it) }
        // RS-73, RS-75: what Kad and the servers answer (searches, harvest, names found by notes)
        ed2k.onKadSeen = { feed.offer(fr.lillite.partage.core.FeedOrigin.KAD, it) }
        ed2k.onServerSeen = { feed.offer(fr.lillite.partage.core.FeedOrigin.ED2K, it) }
    }

    /** What the feed asks for its latest files while on screen: the sources enabled for searching. */
    fun feedSources(): List<fr.lillite.partage.core.RecentSource> {
        val s = prefs.settings.value
        val list = mutableListOf<fr.lillite.partage.core.RecentSource>()
        if (s.internetArchive) list += InternetArchiveSource()
        if (s.bittorrent) list += sites.sources().filter { it.name !in s.disabledSources }.filterIsInstance<fr.lillite.partage.core.RecentSource>()
        val tubes = s.indexers.filter { it.enabled && it.kind == "peertube" }
        tubes.forEach { list += fr.lillite.partage.search.PeerTubeSource(it.name, it.url.trimEnd('/')) }
        // DG-32: Sepia Search has no list of latest videos; without a server added, the PeerTube
        // feed reads Framatube's (its own videos and the servers it follows) instead of nothing.
        if (tubes.isEmpty() && s.peertube) list += fr.lillite.partage.search.PeerTubeSource(fr.lillite.partage.search.FluxRecommandes.PEERTUBE_NAME, fr.lillite.partage.search.FluxRecommandes.PEERTUBE_URL)
        // RS-42: each Torznab indexer of the user (Jackett, Prowlarr, bitmagnet) gives its latest
        // uploads too; never one reached through I2P, which the feed would ask in the clear
        if (s.bittorrent) {
            // nor Jackett's « all » indexer, which asks every tracker behind it at once
            s.indexers.filter { it.enabled && it.kind !in NOT_TORZNAB && !fr.lillite.partage.search.I2pSites.isI2pUrl(it.url) && !jackettAll(it.url) }
                .forEach { list += torznabOf(it) }
        }
        return list
    }

    /**
     * A Torznab indexer of the user. bitmagnet answers under /torznab (pages through offset); it
     * is the user's own DHT crawler, public: its latest uploads are the sites' (RS-42). Any other
     * may front private trackers: the sites with an account.
     */
    private fun torznabOf(it: Indexer): TorznabSource = if (it.kind == "bitmagnet") {
        TorznabSource(
            it.name, it.url.trimEnd('/').removeSuffix("/torznab/api").removeSuffix("/torznab") + "/torznab/api", it.apiKey,
            feedOrigin = fr.lillite.partage.core.FeedOrigin.SITES,
        )
    } else {
        TorznabSource(it.name, it.url, it.apiKey)
    }

    /**
     * Sources for one search. [emule] and [bittorrent] are the network selector; [mode] picks the
     * eMule search ("all", "server", "global", "kad"). A hash or ed2k link asks Kad for that file
     * only; a related search (related::md4) goes to the servers only.
     */
    fun searchSources(
        query: fr.lillite.partage.core.SearchQuery? = null,
        emule: Boolean = prefs.settings.value.searchEmule,
        bittorrent: Boolean = prefs.settings.value.searchBittorrent,
        mode: String = prefs.settings.value.emuleSearchMode,
        i2p: Boolean = bittorrent && prefs.settings.value.searchI2p,
        /** RS-26: filled with the names of the sources reached over I2P (their hashes are never counted). */
        i2pNames: MutableSet<String>? = null,
    ): List<SearchSource> {
        val s = prefs.settings.value
        val text = query?.text.orEmpty()
        if (query != null && Ed2kEngine.hashTarget(text) != null) return if (s.ed2k && s.kad) listOf(ed2k.hashSearch) else emptyList()
        if (query != null && Ed2kEngine.isRelated(text)) {
            return if (!s.ed2k) emptyList() else listOfNotNull(ed2k.serverSearch, ed2k.globalSearch.takeIf { s.emule.globalSearch || mode == "global" })
        }
        val list = mutableListOf<SearchSource>()
        if (emule && s.ed2k) {
            if (mode == "all" || mode == "server") list += ed2k.serverSearch
            if ((mode == "all" && s.emule.globalSearch) || mode == "global") list += ed2k.globalSearch
            if ((mode == "all" || mode == "kad") && s.kad) list += ed2k.kadSearch
            ed2k.localIndex.enabled = s.emule.localIndex
            if ((mode == "all" || mode == "kad") && s.emule.localIndex) list += ed2k.localIndexSearch
        }
        if (bittorrent || i2p) {
            val web = mutableListOf<Pair<SearchSource, Boolean>>()
            searchWebSources(s, bittorrent, web)
            // LD-41: the sites on I2P follow the I2P chip (searches run by the app itself: with
            // BitTorrent, as before), the others the BitTorrent one
            list += web.filter { (_, onI2p) -> if (onI2p) i2p else bittorrent }.map { it.first }
            i2pNames?.addAll(web.filter { it.second }.map { it.first.name })
        }
        return list
    }

    /** LD-41: whether a « .i2p » site can be reached now, and how many enabled search sites are on I2P. */
    fun i2pSearchState(): I2pSearchState {
        val s = prefs.settings.value
        // counted again only when what decides it changes (or once a minute, for a definition file
        // replaced in place or the Python extension installed): the screen asks every 5 s, and building every source each time cost
        // the work of a search setup for one number
        val key = listOf(s, sites.state.value, qbt.plugins.value)
        val now = android.os.SystemClock.elapsedRealtime()
        val cached = i2pCount
        val count = if (cached != null && cached.first == key && now - cached.second < i2pCountMs) cached.third else {
            val web = mutableListOf<Pair<SearchSource, Boolean>>()
            runCatching { searchWebSources(s, false, web) }
            web.count { it.second }.also { i2pCount = Triple(key, now, it) }
        }
        // the built-in router's progress only: another I2P app given as proxy says nothing of its own
        val progress = if (count == 0 || s.i2pHttpProxy.isNotBlank()) null else fr.lillite.partage.networks.I2pProgress.text(i2pRouterState())
        return I2pSearchState(i2pHttpProxy() != null, count, progress)
    }

    /** The search's I2P sites ([count]), whether a router's proxy is there, and the built-in router's [progress] while it is not ready. */
    data class I2pSearchState(val reachable: Boolean, val count: Int, val progress: String?)

    @Volatile private var i2pCount: Triple<List<Any?>, Long, Int>? = null

    /**
     * LD-41: the HTTP proxy of the I2P router for « .i2p » sites: the user's own (another I2P app,
     * a router on the network), else the built-in router while it runs, else port 4444 (the
     * standard one of I2P and i2pd) of the I2P app given as BitTorrent's I2P proxy; null: none.
     */
    fun i2pHttpProxy(): java.net.InetSocketAddress? {
        val manual = prefs.settings.value.i2pHttpProxy.trim()
        if (manual.isNotEmpty()) return fr.lillite.partage.search.I2pSites.parseProxy(manual)
        val bt = btSettings()
        return when {
            i2pConnection != null && i2pBinder != null -> fr.lillite.partage.search.I2pSites.parseProxy("127.0.0.1:" + fr.lillite.partage.i2p.I2pConfig().httpProxyPort)
            prefs.settings.value.bittorrent && bt.proxyType == fr.lillite.partage.bittorrent.ProxyType.I2P && bt.proxyHost.isNotBlank() ->
                fr.lillite.partage.search.I2pSites.parseProxy(bt.proxyHost.trim() + ":" + fr.lillite.partage.search.I2pSites.HTTP_PROXY_PORT)
            else -> null
        }
    }

    /**
     * LE-23: the app's search as the qBittorrent API runs it: the sources of the Recherche tab, or
     * only those [names] (a source switched off in the app included, when a client names it).
     */
    fun qbtSearch(q: fr.lillite.partage.core.SearchQuery, names: Set<String>?): kotlinx.coroutines.flow.Flow<fr.lillite.partage.core.SearchSnapshot> {
        val s = prefs.settings.value
        val on = searchSources(q, emule = s.searchEmule, bittorrent = true)
        // a named source is searched only when it is on in the app, with the same I2P and VPN routing (PP-08)
        val list = if (names == null) on else searchSources(q, emule = true, bittorrent = true).filter { it.name in names }
        // no counting for a remote control's search: its client reads the result list once
        return UnifiedSearch(list, inspector = searchInspector, blockedWords = s.blockedWords, hideFakes = s.hideFakes, carefulTitles = s.carefulTitles).run(q)
    }

    /** LE-23: every search source a client may name, with whether it is on in the app. */
    fun qbtSearchSources(): List<Pair<SearchSource, Boolean>> {
        val s = prefs.settings.value
        val on = searchSources(null, emule = true, bittorrent = true, mode = "all", i2p = true)
        return on.map { it to true } + namedSearchSources().filter { n -> on.none { it.name == n.name } }.map { it to (it.name !in s.disabledSources) }
    }

    private fun namedSearchSources(): List<SearchSource> = sites.sources() + publicSources() + qbt.sources() + seedboxSearchSources()

    /**
     * RS-19: each qBittorrent seedbox of the user searches with its own plugins (switched off
     * one by one like any source, by its name « qBittorrent (seedbox) »).
     */
    private fun seedboxSearchSources(): List<SearchSource> =
        (context.applicationContext as? PartageApp)?.seedboxes?.list?.value.orEmpty()
            .mapNotNull { c -> runCatching { fr.lillite.partage.search.seedbox.SeedboxSearchSource.of(c) }.getOrNull() }

    /**
     * The search sites (not the eMule ones) of one search, each with whether it is on I2P (LD-41,
     * decided from its own address as it is built): [bittorrent] adds the network's own sources.
     */
    private fun searchWebSources(s: UserSettings, bittorrent: Boolean, list: MutableList<Pair<SearchSource, Boolean>>) {
        if (bittorrent) mutableListOf<SearchSource>().also { bittorrentOwnSources(s, it) }.forEach { list += it to false }
        if (s.bittorrent) sites.sources().filter { it.name !in s.disabledSources }.forEach { list += it to fr.lillite.partage.search.I2pSites.onI2p(it) { null } }
        qbtSources(s, list)
        s.indexers.filter { it.enabled }.forEach {
            list += when (it.kind) {
                // RS-26: a feed or a page the user added may be a private site's: never counted publicly
                "rss" -> RssSearchSource(it.name, it.url, countable = false)
                "peertube" -> fr.lillite.partage.search.PeerTubeSource(it.name, it.url.trimEnd('/'))
                "page" -> fr.lillite.partage.search.MagnetPageSource(it.name, it.url, pages = if (it.url.contains("{p}")) 2 else 1, countable = false)
                else -> torznabOf(it)
            } to fr.lillite.partage.search.I2pSites.isI2pUrl(it.url)
        }
    }

    /** LD-39: each enabled qBittorrent plugin is one more site; one of a « .i2p » site follows the I2P chip. */
    private fun qbtSources(s: UserSettings, list: MutableList<Pair<SearchSource, Boolean>>) {
        if (!s.bittorrent) return
        qbt.sources().filter { it.name !in s.disabledSources }.forEach { list += it to fr.lillite.partage.search.I2pSites.isI2pUrl(it.plugin.site) }
        // RS-19: the plugins installed on the user's qBittorrent seedbox, searched there
        seedboxSearchSources().filter { it.name !in s.disabledSources }.forEach { list += it to false }
    }

    /** The BitTorrent search's own sources: archives, PeerTube, public sites, our DHT index, other users' indexes. */
    private fun bittorrentOwnSources(s: UserSettings, list: MutableList<SearchSource>) {
        if (s.internetArchive) list += InternetArchiveSource()
        if (s.peertube) list += fr.lillite.partage.search.PeerTubeSource()
        if (!s.bittorrent) return
        list += publicSources().filter { it.name !in s.disabledSources }
        // LH-7: Tribler's decentralised search, while its node runs
        if (btSettings().tribler && "Tribler" !in s.disabledSources) list += fr.lillite.partage.tribler.TriblerSearchSource { tribler.current() }
        if (torrent.dhtIndex.size > 0) list += fr.lillite.partage.bittorrent.DhtIndexSource(torrent.dhtIndex) { torrent.scrapeSoon(it) }
        if (s.ed2k && ed2k.indexPeers().isNotEmpty()) {
            // RS-31: what other users share joins our index too, once its metadata is read from the swarm (hashes only).
            list += fr.lillite.partage.core.RemoteIndexSource(peers = { ed2k.indexPeers() }, onSeen = { es ->
                scope.launch(Dispatchers.IO) { runCatching { torrent.noteSeen(es.map { Triple(it.hash, null, 0L) }) } }
            })
        }
    }

    /** Files finished here, kept after they are deleted (CF-38); never in a diagnostic. */
    val downloadLog by lazy { fr.lillite.partage.core.search.DownloadLog(File(context.filesDir, "telechargements-termines.tsv")) }

    /** [presentInspector], plus « Supprimé depuis » for a file finished here before and gone (CF-38). */
    val searchInspector: fr.lillite.partage.core.HitInspector get() = downloadLog.inspector(presentInspector).let { base ->
        fr.lillite.partage.core.HitInspector { links ->
            noteSeenHits(links)
            base.inspect(links)
        }
    }

    /**
     * RS-56: the torrents a search finds on public sites join the DHT index (their metadata is
     * read from the swarm; the name and size are kept in case it cannot be). Never a private
     * site's, never a magnet with a private tracker.
     */
    private fun noteSeenHits(links: List<fr.lillite.partage.core.SearchHit>) {
        val public = publicOrigins()
        links.filter { it.network == fr.lillite.partage.core.NetworkId.BITTORRENT && it.origin in public && !hasPrivateTracker(it.link) }
            .forEach { h -> (h.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.let { seenBatch.add(Triple(it.hex, h.title, h.size)) } }
        // One pass every 2 s for all the hits of a search, off the search's thread.
        if (seenBatch.isNotEmpty() && seenFlushing.compareAndSet(false, true)) {
            scope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(2_000)
                seenFlushing.set(false)
                val batch = generateSequence { seenBatch.poll() }.take(SEEN_BATCH_MAX).toList().distinctBy { it.first }
                seenBatch.clear()
                runCatching { torrent.noteSeen(batch) }
            }
        }
    }

    private val seenBatch = java.util.concurrent.ConcurrentLinkedQueue<Triple<String, String?, Long>>()
    private val seenFlushing = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile private var publicOriginsCache: Pair<Long, Set<String>> = 0L to emptySet()

    /** RS-56: names of the search sources that are public sites (no account, no private tracker), read once a minute. */
    private fun publicOrigins(): Set<String> {
        val (at, names) = publicOriginsCache
        if (System.currentTimeMillis() - at < 60_000) return names
        val fresh = runCatching {
            publicSources().map { it.name }.toSet() +
                sites.sources().filterIsInstance<fr.lillite.partage.search.cardigann.CardigannSource>().filter { !it.careful }.map { it.name }
        }.getOrDefault(names)
        publicOriginsCache = System.currentTimeMillis() to fresh
        return fresh
    }

    /**
     * RS-88: a copy of a result known to be public (a public site, the DHT index, the directory,
     * no private tracker in its magnet): only such copies are put together (CopyLinks).
     */
    fun isPublicCopy(h: fr.lillite.partage.core.SearchHit): Boolean {
        val known = h.origin in publicOrigins() || h.origin == fr.lillite.partage.bittorrent.DhtIndexSource.NAME || "Partage P2P" in h.origin
        return known && !hasPrivateTracker(h.link)
    }

    private fun hasPrivateTracker(link: String): Boolean {
        if (!link.startsWith("magnet:", ignoreCase = true)) return false
        val trs = link.substringAfter('?').split('&').filter { it.startsWith("tr=", ignoreCase = true) }
            .mapNotNull { runCatching { java.net.URLDecoder.decode(it.substring(3), "UTF-8") }.getOrNull() }
        return fr.lillite.partage.core.PrivateTrackers.isPrivate(false, trs)
    }

    /** Shared, downloading, downloaded or fake (eMule), and torrents we already have. */
    private val presentInspector = fr.lillite.partage.core.HitInspector { links ->
        // public trackers of the magnets found (tested before any use)
        runCatching { torrent.harvestLinks(links.map { it.link }) }
        val e = runCatching { ed2k.searchInspector.inspect(links) }.getOrDefault(fr.lillite.partage.core.HitCheck())
        val ids = links.mapNotNull { (it.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.hex }.toSet()
        if (ids.isEmpty()) return@HitInspector e
        val have = torrent.torrents.value.filter { it.id.lowercase() in ids }
        val marks = have.map {
            when (it.state) {
                fr.lillite.partage.core.TransferState.SEEDING, fr.lillite.partage.core.TransferState.FINISHED -> fr.lillite.partage.core.HitMark.DOWNLOADED
                else -> fr.lillite.partage.core.HitMark.DOWNLOADING
            }
        }.toSet()
        e + fr.lillite.partage.core.HitCheck(marks)
    }

    fun search(
        query: fr.lillite.partage.core.SearchQuery? = null,
        emule: Boolean = prefs.settings.value.searchEmule,
        bittorrent: Boolean = prefs.settings.value.searchBittorrent,
        mode: String = prefs.settings.value.emuleSearchMode,
        i2p: Boolean = bittorrent && prefs.settings.value.searchI2p,
        /** RS-26, RS-27: the sources of the results without any are counted (the search screen only). */
        count: Boolean = false,
    ): UnifiedSearch {
        val s = prefs.settings.value
        val onI2p = HashSet<String>()
        val sources = searchSources(query, emule, bittorrent, mode, i2p, onI2p)
        return UnifiedSearch(
            sources, inspector = searchInspector, blockedWords = s.blockedWords, hideFakes = s.hideFakes,
            carefulTitles = s.carefulTitles, parallel = cpuParallel(sources.size),
            counter = sourceCounter(bittorrent).takeIf { count }, notCountable = onI2p,
        )
    }

    /** RS-26, RS-27: the counter of the sources of the results without any, when the setting is on and BitTorrent searched. */
    private fun sourceCounter(bittorrent: Boolean): fr.lillite.partage.core.SourceCounter? =
        torrent.searchSourceCounter.takeIf { bittorrent && prefs.settings.value.countSearchSources }
            // read at each round: a change of the setting reaches the searches already open
            ?.also { c -> c.dhtOn = { prefs.settings.value.countSearchSourcesDht } }

    /**
     * A message (ED-67, CF-5): one notification per conversation, shown as a conversation by
     * Android, with "Répondre" (answer without opening the app) and "Marquer comme lu"; a tap
     * opens that conversation. The app icon's badge counts the unread messages (CF-6).
     */
    fun notifyMessage(c: fr.lillite.partage.ed2k.Conversation, text: String) = runCatching {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("messages", appText(R.string.zf_canal_messages), android.app.NotificationManager.IMPORTANCE_HIGH))
        val id = MessageActions.notificationId(c.key)
        val me = androidx.core.app.Person.Builder().setName(appText(R.string.zf_moi)).build()
        val them = androidx.core.app.Person.Builder().setName(c.name).setKey(c.key).build()
        val style = androidx.core.app.NotificationCompat.MessagingStyle(me).setConversationTitle(if (c.room) c.name else null).setGroupConversation(c.room)
        c.messages.takeLast(8).forEach { m ->
            val who = if (!m.incoming) null else if (c.room) androidx.core.app.Person.Builder().setName(m.from.ifBlank { "?" }).build() else them
            val body = m.text.ifEmpty { m.attachments.joinToString { appText(R.string.zf_piece_jointe, it.name) } }
            style.addMessage(if (prefs.settings.value.discreetMessages) appText(R.string.zf_nouveau_message) else body, m.time, who)
        }
        val shownText = if (prefs.settings.value.discreetMessages) appText(R.string.zf_nouveau_message) else text
        if (c.messages.isEmpty()) style.addMessage(shownText, System.currentTimeMillis(), them)
        val open = android.content.Intent(context, MainActivity::class.java)
            .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MessageActions.EXTRA_CHAT, c.key)
        val pi = android.app.PendingIntent.getActivity(context, id, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val reply = androidx.core.app.RemoteInput.Builder(MessageActions.KEY_REPLY).setLabel(appText(R.string.zf_repondre)).build()
        val replyPi = android.app.PendingIntent.getBroadcast(
            context, id, MessageActions.intent(context, MessageActions.ACTION_REPLY, c.key),
            android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val readPi = android.app.PendingIntent.getBroadcast(
            context, id + 1, MessageActions.intent(context, MessageActions.ACTION_READ, c.key),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val shortcut = MessageActions.pushShortcut(context, c)
        val unread = ed2k.community.conversations.value.sumOf { it.unread }
        val b = androidx.core.app.NotificationCompat.Builder(context, "messages")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(c.name)
            .setContentText(shownText)
            .setStyle(style)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_MESSAGE)
            .setNumber(unread)
            .setVisibility(if (prefs.settings.value.discreetMessages) androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE else androidx.core.app.NotificationCompat.VISIBILITY_PUBLIC)
        // CF-78: with the app lock on, answering happens in the app, after the unlock.
        if (prefs.settings.value.appLock == "OFF") b.addAction(androidx.core.app.NotificationCompat.Action.Builder(0, appText(R.string.zf_repondre), replyPi).addRemoteInput(reply).setAllowGeneratedReplies(true)
                .setSemanticAction(androidx.core.app.NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build())
        b.addAction(androidx.core.app.NotificationCompat.Action.Builder(0, appText(R.string.zf_marquer_lu), readPi)
                .setSemanticAction(androidx.core.app.NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build())
            .setContentIntent(pi).setAutoCancel(true)
        if (shortcut != null) b.setShortcutId(shortcut)
        QuietHours.apply(context, prefs.settings.value, b, "message(s)")
        nm.notify(id, b.build())
    }

    /** A friend came online (CF-21) or shares new files (CF-22). */
    private fun notifyFriend(title: String, text: String, key: String) = runCatching {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("amis", appText(R.string.zf_canal_amis), android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.content.Intent(context, MainActivity::class.java)
            .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = android.app.PendingIntent.getActivity(context, 4300, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(7000 + (key.hashCode() and 0x3FF), QuietHours.apply(context, prefs.settings.value, androidx.core.app.NotificationCompat.Builder(context, "amis")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title).setContentText(text)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true), "ami(s) connecté(s)").build())
    }

    /** Once a day, when asked: how many messages the filters held (CF-17). */
    private fun spamDigest() {
        val s = prefs.settings.value.emule
        if (!s.spamDigest) return
        val sp = context.getSharedPreferences("messagerie", android.content.Context.MODE_PRIVATE)
        val last = sp.getLong("resume-spam", 0)
        val now = System.currentTimeMillis()
        if (!Due.passed(last, 24 * 3600_000L, now)) return
        val n = ed2k.community.spam.value.count { it.time > last && it.reason != fr.lillite.partage.ed2k.Community.REASON_CAPTCHA_WAIT }
        sp.edit { putLong("resume-spam", now) }
        if (last == 0L || n == 0) return
        notifyFriend(appText(R.string.zf_dossier_spam), appPlural(R.plurals.zf_spam_retenus, n), "spam")
    }

    init {
        ed2k.community.onMessage = { c, t -> notifyMessage(c, t) }
        ed2k.community.onFriendOnline = { f -> notifyFriend(appText(R.string.zf_ami_en_ligne, f.shown), appText(R.string.zf_ami_connecte), f.key) }
        ed2k.community.onFriendFiles = { f, l ->
            notifyFriend(appPlural(R.plurals.zf_ami_fichiers, l.size, f.shown, l.size), l.take(8).joinToString("\n") { it.name }, "fichiers" + f.key)
        }
        scope.launch { while (true) { runCatching { spamDigest() }; kotlinx.coroutines.delay(3600_000L) } }
        scope.launch { ed2k.events.collect { BackgroundErrors.guarded("eMule", "notification") { notifyEvent(it) } } }
    }

    /** eMule events worth a notification (ED-72), each behind its own switch: its title and its text. */
    private fun eventText(e: fr.lillite.partage.ed2k.Ed2kEvent): Pair<String, String>? {
        val s = prefs.settings.value.emule
        return when (e) {
            is fr.lillite.partage.ed2k.Ed2kEvent.Finished -> (appText(if (e.warnings.isEmpty()) R.string.zf_dl_termine else R.string.zf_dl_termine_verifier) to (e.name + e.warnings.joinToString("") { "\n⚠ $it" }))
                .takeIf { s.notifyFinished }

            fr.lillite.partage.ed2k.Ed2kEvent.HighIdLost -> (appText(R.string.zf_id_basse) to appText(R.string.zf_id_basse_texte)).takeIf { s.notifyHighIdLost }

            is fr.lillite.partage.ed2k.Ed2kEvent.ServerLost -> (appText(R.string.zf_serveur_perdu) to appText(R.string.zf_serveur_perdu_texte, e.name)).takeIf { s.notifyServerLost }

            is fr.lillite.partage.ed2k.Ed2kEvent.DiskLow -> (appText(R.string.zf_espace_plein) to appText(R.string.zf_espace_plein_texte, fr.lillite.partage.core.Format.size(e.freeBytes)))
                .takeIf { s.notifyDiskLow }

            is fr.lillite.partage.ed2k.Ed2kEvent.NoRoom -> (
                appText(R.string.panne_pas_de_place) to
                    appText(R.string.panne_pas_de_place_texte, e.name, fr.lillite.partage.core.Format.size(e.size), fr.lillite.partage.core.Format.size(e.freeBytes))
                ).takeIf { s.notifyDiskLow }
        }
    }

    private fun notifyEvent(e: fr.lillite.partage.ed2k.Ed2kEvent) {
        val (title, text) = eventText(e) ?: return
        runCatching {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            nm.createNotificationChannel(android.app.NotificationChannel("emule", appText(R.string.zf_canal_emule), android.app.NotificationManager.IMPORTANCE_DEFAULT))
            val open = android.content.Intent(context, MainActivity::class.java).setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = android.app.PendingIntent.getActivity(context, 4200, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val id = when (e) { is fr.lillite.partage.ed2k.Ed2kEvent.Finished -> 6000 + (e.name.hashCode() and 0x3FF); else -> 5900 + e.javaClass.simpleName.length }
            val b = androidx.core.app.NotificationCompat.Builder(context, "emule")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title).setContentText(text)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true)
            // CF-71: in discreet mode the lock screen does not show the file name.
            if (prefs.settings.value.privateLockScreen) b.setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(androidx.core.app.NotificationCompat.Builder(context, "emule").setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(title).build())
            QuietHours.apply(context, prefs.settings.value, b, "événement(s) eMule")
            nm.notify(id, b.build())
        }
    }

    /** The searches typed (files and works), on the phone only; off when the user asks. */
    val searchHistory = fr.lillite.partage.core.SearchHistory(File(context.filesDir, "historique-recherches.tsv"))

    /** RS-37: what each source of the search did (« Où je cherche »), names only. */
    val searchReach = fr.lillite.partage.core.SearchReach(File(context.filesDir, "ou-je-cherche.json"))

    /** OA-33/OA-34: the recent searches of « Rechercher partout », in their own private file (never in the settings). */
    val findRecent = fr.lillite.partage.core.find.FindRecentList(File(context.filesDir, "recherches-partout.txt"))

    /** OA-70, OA-71: the pinned pages and settings, and those opened last (private files, in the full backup). */
    val pins = fr.lillite.partage.core.find.FindEntryList(File(context.filesDir, "epingles.txt"), fr.lillite.partage.core.find.FindPins.PIN_MAX)
    val recentPages = fr.lillite.partage.core.find.FindEntryList(File(context.filesDir, "pages-recentes.txt"), fr.lillite.partage.core.find.FindPins.RECENT_MAX)

    init {
        // Right away (a search at start-up), then at each change.
        searchHistory.enabled = !prefs.settings.value.searchHistoryOff
        scope.launch { prefs.settings.collect { searchHistory.enabled = !it.searchHistoryOff } }
    }

    /** Saved searches (ED-24), checked in the background; an alert lists the new results. */
    val savedSearches = SavedSearches(context, File(context.filesDir, "recherches.json"))

    /** The wishlist and the followed series (CF-43, CF-44). */
    val wishes by lazy { fr.lillite.partage.wishes.Wishes(context, context.filesDir) }

    /**
     * Which sources may start a download by themselves (CF-43): never a site where the user has an
     * account (private and semi-private trackers, native trackers, any definition with a login),
     * nor an indexer the user added (it may be private), PeerTube servers included. Public sites,
     * DHT, eMule, Internet Archive: yes. An allow-list: the wish searches ask only these sources.
     */
    private fun autoSource(src: SearchSource, denied: Set<String>): Boolean = when {
        src.name.lowercase() in denied -> false
        src is fr.lillite.partage.search.cardigann.CardigannSource -> src.definition.type == "public" && src.definition.login == null
        else -> true
    }

    /** Names never allowed to download by themselves: every site with an account, every indexer the user added. */
    private fun autoDenied(): Set<String> =
        (sites.sites().filter { it.needsAccount }.map { it.name } + fr.lillite.partage.search.trackers.NativeTrackers.ALL.map { it.name } +
            prefs.settings.value.indexers.map { it.name }).map { it.lowercase() }.toSet()

    /** A wish search: only the sources allowed to download by themselves are asked (no automated traffic on accounts). */
    private fun wishSearch(q: fr.lillite.partage.core.SearchQuery, emule: Boolean, bt: Boolean, denied: Set<String>): UnifiedSearch {
        val s = prefs.settings.value
        val sources = searchSources(q, emule, bt, "all").filter { autoSource(it, denied) }
        return UnifiedSearch(
            sources, inspector = searchInspector, blockedWords = s.blockedWords, hideFakes = s.hideFakes, carefulTitles = s.carefulTitles,
            parallel = cpuParallel(sources.size),
        )
    }

    /** PF-I5: sources asked at once by a search while the processor is limited (0 = all). */
    private fun cpuParallel(sources: Int): Int = cpuOverlay.searchShare.let { if (it >= 1.0) 0 else fr.lillite.partage.core.cpu.scaled(sources, it) }

    /** A result's link as the engines take it: details pages and links needing the site's cookies read first. */
    suspend fun downloadResult(link: String): String {
        if (!fr.lillite.partage.search.SearchDownloads.handles(link)) return download(link)
        return when (val r = fr.lillite.partage.search.SearchDownloads.resolve(link)) {
            is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> download(r.uri)
            is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> addTorrentFile(r.bytes)
        }
    }

    /** Searches the wishes and the aired episodes that are due; returns the titles downloaded. */
    suspend fun checkWishes(force: Boolean = false): List<String>? {
        if (!wishes.hasWork()) return emptyList()
        val denied = autoDenied()
        val tvmaze = fr.lillite.partage.search.media.TvMazeDb()
        return wishes.check(
            force = force,
            hours = prefs.settings.value.wishHours,
            search = { q, emule, bt -> wishSearch(q, emule, bt, denied) },
            // second lock on the result itself: a link whose origin is a denied name is never taken
            autoAllowed = { origin -> origin.lowercase() !in denied },
            download = { link -> downloadResult(link) },
            episodes = { id -> tvmaze.episodes(id) },
        )
    }

    /** Runs the saved searches that are due; returns how many new results were found. */
    suspend fun checkSavedSearches(force: Boolean = false): Int =
        savedSearches.check(force, prefs.settings.value.savedSearchHours) { q, emule, bt -> search(q, emule, bt, "all") }

    /**
     * Sites searched through Cardigann definitions (Prowlarr, Jackett, ours), and the accesses the
     * user opened in the app's page (cookies sealed with a Keystore key; kept in memory only when
     * the Keystore is unavailable).
     */
    val sites = fr.lillite.partage.search.cardigann.CardigannCatalog(File(context.filesDir, "cardigann"))

    init {
        scope.launch(Dispatchers.IO) {
            // The Keystore and the file: not on the main thread, which builds this object.
            runCatching { KeystoreSealer("partage-acces-sites") }.getOrNull()?.let { k ->
                fr.lillite.partage.search.SiteAccess.init(File(context.filesDir, "acces-sites.bin"), k::seal, k::open)
            }
            runCatching { KeystoreSealer("partage-cles-sites") }.getOrNull()?.let { k -> sites.initSecrets(k::seal, k::open) }
            if (sites.isStale()) runCatching { sites.refresh() }.onFailure { Journal.w("Cardigann", "Mise à jour des sites : ${it.message}") }
        }
    }

    // ---- Media databases (works search: TMDB, TVmaze, AniList, AniDB…) ----

    private val mediaDir = File(context.filesDir, "medias")
    /** Keys of the media databases, sealed by the Keystore. */
    val mediaKeys = fr.lillite.partage.search.media.MediaKeys(File(mediaDir, "cles-medias.bin"))
    private val wikidata = fr.lillite.partage.search.media.WikidataDb()
    val mediaSearch = fr.lillite.partage.search.media.MediaSearch(wikidata)
    /** IMDb's files on the phone (option, Wi-Fi only). */
    val imdbFiles = fr.lillite.partage.search.media.ImdbDataset(File(mediaDir, "imdb"))
    /** IMDb's titles in every language (OE-25, option, Wi-Fi only, needs [imdbFiles]). */
    val imdbAkas = fr.lillite.partage.search.media.ImdbAkas(File(mediaDir, "imdb"), imdbFiles)
    /** The anime offline database (OE-36, option, Wi-Fi only). */
    val animeOffline = fr.lillite.partage.search.media.AnimeOfflineDb(File(mediaDir, "animes"))
    /** Every title of a work, gathered from the databases that know it (OE-16). */
    val workTitles = fr.lillite.partage.search.media.WorkTitles()

    init {
        scope.launch(Dispatchers.IO) {
            runCatching { KeystoreSealer("partage-cles-medias") }.getOrNull()?.let { k -> mediaKeys.init(k::seal, k::open) }
        }
    }

    /** The databases the user has on, with their keys; Wikidata is the bridge, added by the search itself. */
    fun mediaDbs(): Pair<List<fr.lillite.partage.core.MediaDb>, Boolean> {
        val keys = mediaKeys.current()
        val st = prefs.settings.value
        val on = fr.lillite.partage.search.media.MediaCatalog.DEFAULT_ON - st.mediaDbsOff + (if (st.imdbFiles) setOf("imdbfiles") else emptySet()) +
            (if (st.animeOffline) setOf("animeoffline") else emptySet())
        val built = fr.lillite.partage.search.media.MediaCatalog.build(on, keys, mediaDir, fr.lillite.partage.search.Http.client)
        // Same database, same keys: the same object, so what it keeps (AniDB's titles read once, IGDB's and
        // TheTVDB's tokens) is not thrown away at each search.
        val dbs = synchronized(mediaDbCache) {
            if (mediaDbCache.size > 64) mediaDbCache.clear()
            built.map { db ->
                // the name too: iTunes is one class for several kinds of media (OE-29)
                val sig = db.javaClass.name + "|" + db.name + "|" + keys.hashCode()
                mediaDbCache.getOrPut(sig) { db }
            }
        }
        return dbs to ("wikidata" in on)
    }

    /** Fetches IMDb's files when the option is on, the phone is on Wi-Fi and the copy is a week old. */
    suspend fun refreshImdbFiles(onWifi: Boolean, force: Boolean = false): Boolean {
        if (!prefs.settings.value.imdbFiles || !onWifi) return false
        if (!force && !imdbFiles.needsRefresh()) return false
        return runCatching { imdbFiles.refresh(force) }.onFailure { Journal.w("Médias", "Fichiers IMDb : ${it.message}") }.getOrDefault(false)
    }

    private val mediaDbCache = HashMap<String, fr.lillite.partage.core.MediaDb>()

    /**
     * The databases that give every title of a work (OE-16): the active ones that can, Wikidata
     * (when on) and IMDb's titles (when the option is on and its files are here).
     */
    fun titleSources(): List<fr.lillite.partage.core.TitleSource> {
        val (dbs, bridge) = mediaDbs()
        val st = prefs.settings.value
        val extra = listOfNotNull(wikidata.takeIf { bridge }, imdbAkas.takeIf { st.imdbAkas && st.imdbFiles && it.ready })
        return fr.lillite.partage.search.media.MediaCatalog.titleSources(dbs, extra)
    }

    /**
     * The other files of the works search, when their option is on, the phone is on Wi-Fi and the copy
     * is old enough (OE-25: IMDb's titles, a month; OE-36: the anime database, a week).
     */
    suspend fun refreshMediaFiles(onWifi: Boolean, force: Boolean = false): Boolean {
        if (!onWifi) return false
        val st = prefs.settings.value
        var any = false
        if (st.animeOffline && (force || animeOffline.needsRefresh()))
            any = runCatching { animeOffline.refresh(force) }.onFailure { Journal.w("Médias", "Base des animés : ${it.message}") }.getOrDefault(false) || any
        val akasWanted = st.imdbAkas && st.imdbFiles && imdbFiles.ready
        if (akasWanted && (force || imdbAkas.needsRefresh()))
            any = runCatching { imdbAkas.refresh(force) }.onFailure { Journal.w("Médias", "Titres IMDb : ${it.message}") }.getOrDefault(false) || any
        return any
    }

    @Volatile private var aniDb: Pair<String, fr.lillite.partage.search.media.AniDbUdp>? = null

    /** AniDB's file identification, with the user's account; null until they entered it. */
    fun aniDbUdp(): fr.lillite.partage.search.media.AniDbUdp? {
        val k = mediaKeys
        val user = k["anidbudp.user"] ?: return null
        val pass = k["anidbudp.password"] ?: return null
        val apiKey = k["anidbudp.apikey"]
        val client = k["anidbudp.client"] ?: "partagep2p"
        val version = k["anidbudp.clientver"]?.toIntOrNull() ?: 1
        val sig = listOf(user, pass, apiKey, client, version).joinToString("\u0000").hashCode().toString()
        aniDb?.let { (s, a) -> if (s == sig) return a }
        val a = fr.lillite.partage.search.media.AniDbUdp(user, pass, apiKey, client, version, File(mediaDir, "anidb/fichiers.tsv"))
        aniDb?.second?.let { old -> scope.launch { runCatching { old.logout() } } }
        aniDb = sig to a
        // AniDB asks for a logout after 30 idle minutes
        scope.launch { while (aniDb?.second === a) { kotlinx.coroutines.delay(5 * 60_000L); runCatching { a.logoutIfIdle() } } }
        return a
    }

    /** RSS feeds and automatic download rules. */
    val rss = fr.lillite.partage.search.RssAutomation(File(context.filesDir, "rss.json")).also { it.online = { phoneOnline } }

    /**
     * The Flux (cahier FX): every item the feeds of every network brought, kept forever by
     * default, searchable, with its alerts. Each network plugs in by a connector. Read from
     * disk at first use, off the main thread (the screen and the RSS loop ask from IO).
     */
    val flux: fr.lillite.partage.core.feed.FeedHub by lazy {
        fr.lillite.partage.core.feed.FeedHub(
            fr.lillite.partage.core.feed.FeedStore(File(context.filesDir, "flux.jsonl")),
            fr.lillite.partage.core.feed.FeedBook(File(context.filesDir, "flux.json")),
        ) {
            listOf(
                fr.lillite.partage.search.RssFeedConnector(rss),
                // FX-26: the live feed, for the origins the user turned on (none by default)
                fr.lillite.partage.core.feed.LiveFeedConnector(feed, { flux.book.settings.liveOrigins }, { flux.book.settings.liveSince }, ::fluxNotCountable),
                // RS-24: the BEP 46 links, followed in BitTorrent or read in the Flux only
                fr.lillite.partage.bittorrent.mutable.MutableFeedConnector(torrent.mutables, { flux.book.settings.mutableLinks }, { torrent.settings.mutableCheckMinutes }, ::fluxBtOn),
            )
        }
    }

    /** RS-24: reads the Flux's own BEP 46 links (never one followed in BitTorrent: its loop reads it). */
    private val fluxMutableReader by lazy { fr.lillite.partage.bittorrent.mutable.MutableFeedReader(torrent.mutables, ::fluxBtOn) }

    /** RS-24: whether BitTorrent runs, so that the Flux's BEP 46 links can be read. */
    private fun fluxBtOn(): Boolean = started && prefs.settings.value.bittorrent && torrent.isRunning

    /** RS-24: what adding a BEP 46 link to the Flux did. */
    enum class FluxMutableAdd { ADDED, ADDED_BT_OFF, ALREADY_IN_FLUX, ALREADY_FOLLOWED, NOT_A_LINK }

    /**
     * RS-24: adds a BEP 46 link to the Flux, read only (nothing downloaded). Read at the next round of
     * [fluxMutableRound], within a minute while BitTorrent runs. A link followed in BitTorrent already
     * shows in the Flux: never kept twice.
     */
    fun addFluxMutable(magnet: String): FluxMutableAdd {
        val l = fr.lillite.partage.bittorrent.mutable.MutableFeedReader.linkOf(magnet, System.currentTimeMillis()) ?: return FluxMutableAdd.NOT_A_LINK
        if (torrent.mutables.subscriptions.value.any { it.key == l.key }) return FluxMutableAdd.ALREADY_FOLLOWED
        var added = false
        flux.book.update { s ->
            val known = s.mutableLinks.any { it.key == l.key } || torrent.mutables.subscriptions.value.any { it.key == l.key }
            if (known) s else s.copy(mutableLinks = s.mutableLinks + l).also { added = true }
        }
        return when {
            !added -> FluxMutableAdd.ALREADY_IN_FLUX
            fluxBtOn() -> FluxMutableAdd.ADDED
            else -> FluxMutableAdd.ADDED_BT_OFF
        }
    }

    /** RS-24: the Flux stops reading [key]; its items stay in the history. */
    fun removeFluxMutable(key: String) = flux.book.update { s -> s.copy(mutableLinks = s.mutableLinks.filterNot { it.key == key }) }

    /** RS-24: one round over the Flux's BEP 46 links whose turn came; the Flux takes in what changed. */
    private fun fluxMutableRound() {
        val links = flux.book.settings.mutableLinks
        if (links.isEmpty() || !fluxBtOn()) return
        val fresh = fluxMutableReader.readDue(links, torrent.settings.mutableCheckMinutes) { next ->
            // the user may have removed it during the reading: never put back
            flux.book.update { s -> s.copy(mutableLinks = fr.lillite.partage.core.feed.FeedMutable.withRead(s.mutableLinks, next)) }
        }
        if (fresh > 0) collectFeed()
    }

    init {
        // RS-24: the Flux's BEP 46 links read at the pace of the followed ones, checked every minute
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(60_000)
            while (true) {
                runCatching { fluxMutableRound() }.onFailure { Journal.w("Flux", "Torrents mutables du Flux : ${it.message}") }
                kotlinx.coroutines.delay(60_000)
            }
        }
        // RS-24: a version read for a link followed in BitTorrent enters the Flux at once
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(30_000)
            torrent.mutables.subscriptions
                .map { list -> list.map { Triple(it.key, it.infoHash, it.pending) } }
                .distinctUntilChanged()
                .collect { runCatching { collectFeed() } }
        }
    }

    init {
        // FX-26: what the live feed brings enters the Flux once a minute, only when an origin is on.
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(60_000)
            while (true) {
                if (runCatching { flux.book.settings.liveOrigins.isNotEmpty() }.getOrDefault(false)) collectFeed()
                kotlinx.coroutines.delay(60_000)
            }
        }
    }

    /** DG-31: set by the live screen while it is open (it reads the sites then, the background waits). */
    @Volatile var liveScreenOpen = false

    init {
        // DG-31: the « En direct » sites turned on in the Flux are read in the background too (mode
        // « continu », the default), at a polite rhythm with a shared pace and backoff, so that they
        // fill the Flux without the live screen open. Rhythm and mode are settings.
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(30_000)
            val active = kotlinx.coroutines.flow.MutableStateFlow(0)
            var job: kotlinx.coroutines.Job? = null
            var running: List<Any?>? = null
            while (true) {
                runCatching {
                    val s = prefs.settings.value
                    val want = fr.lillite.partage.core.feed.FeedBackground.wanted(s.fluxLiveMode, flux.book.settings.liveOrigins)
                    active.value = fr.lillite.partage.core.feed.FeedBackground.factor(
                        s.fluxLiveMode, online = link != Link.NONE, mobile = link == Link.MOBILE,
                        held = held.value != null && !holdOverridden, screenOpen = liveScreenOpen, poorLink = s.poorLink,
                    )
                    // Rebuilt when the choice, the rhythm or a site's settings (keys, mirror, session) change.
                    val key = listOf(want, s.fluxLiveMinutes, s.internetArchive, s.peertube, s.bittorrent, s.disabledSources,
                        s.indexers.filter { it.kind !in setOf("rss", "page") }, sites.state.value, sites.secrets.value.hashCode())
                    if (key != running) {
                        job?.cancel(); running = key
                        val sources = if (want.isEmpty()) emptyList() else feedSources().filter { it.feedOrigin in want }
                        job = if (sources.isEmpty()) null else launch {
                            val minutes = s.fluxLiveMinutes
                            Journal.i("Flux", "En direct en arrière-plan : ${sources.size} source(s), toutes les $minutes min au moins")
                            feed.poll(sources, active, everyMillis = { fr.lillite.partage.core.feed.FeedBackground.everyMillis(minutes, it) }, staggerMillis = fr.lillite.partage.core.feed.FeedBackground.STAGGER_MS)
                        }
                    }
                }.onFailure { Journal.w("Flux", "En direct en arrière-plan : ${it.message}") }
                kotlinx.coroutines.delay(60_000)
            }
        }
    }

    /** RS-43: keys of the Flux list on screen, first shown first (set by the Flux screen's model). */
    @Volatile var fluxVisible: List<String> = emptyList()

    /**
     * RS-43: Flux tabs composed now (set by the Flux screen as it enters and leaves the composition):
     * with the app in front ([appVisible]), the enrichment runs then whatever the reading mode.
     */
    val fluxScreens = java.util.concurrent.atomic.AtomicInteger()

    /** RS-43: the Flux tab is on screen, the app in front. */
    val fluxScreenOpen: Boolean get() = fluxScreens.get() > 0 && appVisible

    @Volatile private var fluxNotCountableCache: Pair<Long, Set<String>> = 0L to emptySet()

    /**
     * RS-43: names of the live feed's sources whose hashes are never counted (flagged not countable,
     * as the Torznab ones), read again every minute at most (a source just added or flagged is
     * taken into account within a minute).
     */
    private fun fluxNotCountable(): Set<String> {
        val (at, names) = fluxNotCountableCache
        val now = System.currentTimeMillis()
        if (now - at < 60_000L) return names
        val fresh = runCatching { feedSources().filter { (it as? SearchSource)?.countable == false }.map { it.name }.toSet() }.getOrDefault(names)
        fluxNotCountableCache = now to fresh
        return fresh
    }

    /**
     * RS-43: the Flux's public torrents enriched: sources by the search's own counter (public
     * trackers, then the DHT when countSearchSourcesDht is on), metadata by BEP 9 for the magnets
     * only (never on mobile data), the local DHT index asked first. Never a private torrent.
     */
    val fluxEnricher: fr.lillite.partage.core.feed.FeedEnricher by lazy {
        fr.lillite.partage.core.feed.FeedEnricher(
            flux.store,
            // no counter when the counting may not leave now (proxy, anonymous mode, VPN down, nothing
            // to ask): the entries then stay « never counted » and are asked at a later pass
            counter = {
                val s = prefs.settings.value
                torrent.searchSourceCounter.takeIf { s.fluxEnrich && s.bittorrent && torrent.searchCountAllowedNow(s.countSearchSourcesDht) }
                    ?.also { c -> c.dhtOn = { prefs.settings.value.countSearchSourcesDht } }
            },
            metadata = {
                if (prefs.settings.value.fluxEnrich && link == Link.WIFI) torrent::feedMetadata else null
            },
            privateSources = { flux.sources().filter { it.account }.map { it.id }.toSet() },
            privateHash = { torrent.isPrivateTorrent(it) },
            known = { torrent.indexedMeta(it) },
        )
    }

    init {
        // RS-43: one pass every 15 min on Wi-Fi (the RSS readers' rhythm), slower on mobile data or a
        // poor link, none offline or while the transfers are held; with the sites' background reading
        // off, only while the Flux screen is open.
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(120_000)
            runCatching { markOldPrivateFluxEntries() }.onFailure { Journal.w("Flux", "Entrées privées d'avant : ${it.message}") }
            while (true) {
                var wait = 60_000L
                try {
                    val s = prefs.settings.value
                    val f = fr.lillite.partage.core.feed.FeedEnrich.factor(
                        s.fluxLiveMode, online = link != Link.NONE, mobile = link == Link.MOBILE,
                        held = held.value != null && !holdOverridden, screenOpen = fluxScreenOpen, poorLink = s.poorLink,
                    )
                    if (s.fluxEnrich && s.bittorrent && f > 0) {
                        fluxEnricher.pass(fluxVisible)
                        wait = fr.lillite.partage.core.feed.FeedEnrich.PASS_MS * f
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Journal.w("Flux", "Entrées enrichies : ${e.message}")
                }
                kotlinx.coroutines.delay(wait)
            }
        }
    }

    /**
     * RS-43: the entries kept from before the enrichment whose feed address looks private (a key in
     * it, a sealed feed) are marked never to count, even when that feed is gone. Idempotent: run once
     * per start, before the first pass.
     */
    private fun markOldPrivateFluxEntries() {
        val sealed = fr.lillite.partage.search.RssAutomation.SEALED
        // PF-E7: the Flux read by pages, only the keys found kept
        val keys = flux.store.everything().filter { i ->
            !i.noCount && i.seen.any { s -> s.sourceId.startsWith(sealed) || fr.lillite.partage.search.RssAutomation.looksPrivate(s.sourceId) }
        }.map { it.key }.toList()
        if (keys.isNotEmpty()) flux.store.change(keys) { it.copy(noCount = true) }
    }

    /** Takes what the feeds hold into the Flux and notifies the alerts hit (FX-3). */
    fun collectFeed() {
        runCatching {
            val c = flux.collectFull()
            FeedAlerts.notify(context, c.alerts)
            runFluxRules(c.fresh)
        }.onFailure { Journal.w("Flux", "Relevé du Flux : ${it.message}") }
        runCatching { FluxWidget.refresh(context) }
    }

    /** The rules of the Flux (lot 3, FX-18 to FX-23): rules, profiles, quotas and the decision log. */
    val fluxRules: fr.lillite.partage.core.feed.FeedRuleBook by lazy {
        fr.lillite.partage.core.feed.FeedRuleBook(File(context.filesDir, "flux-regles.json"))
    }

    /** The works already downloaded or downloading, on every network (anti-duplicate, FX-20). */
    fun fluxHave(): (String) -> Boolean {
        val works = transfers.value.map { fr.lillite.partage.core.feed.FeedRuleBook.workKey(it.name) }.toHashSet()
        return { it in works }
    }

    /**
     * Whether an item may download by itself: every feed that brought it allows it (a private
     * tracker's feed never does unless the user turned it on for that feed), and no site with
     * an account in the live feed.
     */
    fun fluxMayDownload(item: fr.lillite.partage.core.feed.FeedItem): Boolean = item.sourceIds.all { id ->
        when {
            id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.ACCOUNTS) -> false
            // what our DHT and Kad nodes come across is anyone's upload: never downloaded by itself
            id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.DHT) ||
                id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.KAD) ||
                id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.ED2K) -> false

            id.startsWith("direct:") -> true
            // RS-24: a BEP 46 link of the Flux is read only; one followed in BitTorrent downloads there, by its own choice
            fr.lillite.partage.core.feed.FeedMutable.isSource(id) -> false
            else -> rss.feeds.firstOrNull { it.url == id }?.let { rss.autoDownloads(it) } ?: false
        }
    }

    private fun runFluxRules(fresh: List<fr.lillite.partage.core.feed.FeedItem>) {
        if (fluxRules.settings.rules.none { it.enabled }) return
        val takes = fluxRules.run(
            fresh,
            // PF-E7: the list sorted by date as before, its items read by pages
            { flux.store.rows(fr.lillite.partage.core.feed.FeedFilter(), fr.lillite.partage.core.feed.FeedSort.DATE).items().asIterable() },
            fluxHave(),
            ::fluxMayDownload,
        )
        if (takes.isNotEmpty()) scope.launch(Dispatchers.IO) { takes.forEach { executeFluxTake(it) } }
    }

    /** FX-22: does what a rule decided. A failed download is said in a notification, never retried in a loop. */
    private suspend fun executeFluxTake(t: fr.lillite.partage.core.feed.RuleTake) {
        val item = t.item
        when (t.action) {
            fr.lillite.partage.core.feed.RuleAction.FAVORITE -> runCatching { flux.store.change(listOf(item.key)) { it.copy(favorite = true) } }
            fr.lillite.partage.core.feed.RuleAction.NOTIFY -> FeedAlerts.notifyRule(context, t, null)
            fr.lillite.partage.core.feed.RuleAction.DOWNLOAD, fr.lillite.partage.core.feed.RuleAction.DOWNLOAD_PAUSED -> {
                val link = item.magnet ?: item.torrentUrl ?: item.infoHash?.let { "magnet:?xt=urn:btih:$it" }
                if (link == null || !prefs.settings.value.bittorrent) {
                    fluxRules.untake(item.key, t.rule.id) // not taken: a later copy stays welcome
                    FeedAlerts.notifyRule(context, t, if (link == null) "pas de lien torrent : à ouvrir dans le Flux" else "BitTorrent est coupé")
                    return
                }
                // added meanwhile (an RSS rule, the user): never twice
                if (!t.upgrade && item.infoHash != null && transfers.value.any { it.id.equals(item.infoHash, ignoreCase = true) }) return
                val opts = fr.lillite.partage.bittorrent.AddOptions(
                    savePath = t.rule.folder.ifBlank { null }, category = t.rule.category,
                    startPaused = t.action == fr.lillite.partage.core.feed.RuleAction.DOWNLOAD_PAUSED, tags = setOf("flux"),
                    origin = fr.lillite.partage.bittorrent.TorrentOrigin.RSS, originDetail = t.rule.name,
                )
                runCatching {
                    ensureStarted()
                    if (link.startsWith("magnet:")) torrent.addMagnet(link, opts)
                    else if (fr.lillite.partage.search.SearchDownloads.handles(link)) {
                        when (val r = fr.lillite.partage.search.SearchDownloads.resolve(link)) {
                            is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> torrent.addMagnet(r.uri, opts)
                            is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> torrent.addTorrentBytesEx(r.bytes, opts)
                        }
                    } else torrent.addTorrentBytesEx(torrent.fetchTorrent(link), opts)
                }.onSuccess { FeedAlerts.notifyRule(context, t, null) }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    Journal.w("Flux", "Règle ${Journal.hidden(t.rule.name)} : ${Journal.hidden(item.title)} pas ajouté : ${Journal.redact(it.message.orEmpty())}")
                    fluxRules.untake(item.key, t.rule.id)
                    FeedAlerts.notifyRule(context, t, "ajout impossible, à relancer depuis le Flux")
                }
            }
        }
    }

    init {
        // Private trackers' personal feeds hold the passkey in their address: sealed by the Keystore.
        scope.launch(Dispatchers.IO) {
            // Pauses asked by the sites (429, 503) survive a restart of the app: read before anything is asked.
            fr.lillite.partage.search.SitePolicy.persistTo(File(context.filesDir, "pauses-sites.tsv"))
            runCatching { KeystoreSealer("partage-flux-prives") }.getOrNull()?.let { k -> rss.initSecrets(k::seal, k::open) }
            // A tracker's own feed shares its turn and its pauses with the search of that tracker.
            rss.siteIdForHost = { host ->
                val h = host.removePrefix("www.")
                sites.sites().firstOrNull { s -> s.links.any { it.substringAfter("://").substringBefore('/').removePrefix("www.") == h } }?.id
            }
        }
    }

    init {
        (context.applicationContext as? android.app.Application)?.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                if (visibleActivities.incrementAndGet() == 1) onVisibilityChanged()
            }
            override fun onActivityStopped(a: android.app.Activity) {
                val before = visibleActivities.getAndUpdate { maxOf(0, it - 1) }
                if (before == 1) onVisibilityChanged()
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) = Unit
            override fun onActivityResumed(a: android.app.Activity) = Unit
            override fun onActivityPaused(a: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: android.app.Activity) = Unit
        })
    }

    /** RS-55: the app opened or left: the index's mobile-data rule depends on it. */
    private fun onVisibilityChanged() {
        scope.launch(Dispatchers.IO) { runCatching { torrent.apply(torrentSettings(link)) } }
    }

    /** The latest uploads of a site the app searches (« site:<id> » feeds), as RSS items; null when it is off or unknown. */
    suspend fun siteRecent(id: String): List<fr.lillite.partage.search.RssItem>? {
        // DG-18: Internet Archive's latest additions are a ready-made feed too
        val archive = id == fr.lillite.partage.search.FluxRecommandes.ARCHIVE
        if (archive && !prefs.settings.value.internetArchive) return null
        val source = (if (archive) InternetArchiveSource() else sites.sourceFor(id)) as? fr.lillite.partage.core.RecentSource ?: return null
        // DG-29: a public site is read page after page until an item already seen (3 pages at most)
        val hits = if (source is fr.lillite.partage.core.PagedSearchSource && source.feedOrigin == fr.lillite.partage.core.FeedOrigin.SITES) {
            val known = rss.items[fr.lillite.partage.search.RssAutomation.SITE + id].orEmpty().mapTo(HashSet()) { it.guid }
            fr.lillite.partage.search.SiteCatchUp.read(source.pager(fr.lillite.partage.core.SearchQuery.RECENT), known)
        } else source.recent()
        return hits.map { h ->
            val magnet = h.link.takeIf { it.startsWith("magnet:") }
            fr.lillite.partage.search.RssItem(
                title = h.title, guid = h.id?.key ?: h.link, magnet = magnet,
                torrentUrl = h.link.takeIf { magnet == null && (it.startsWith("https://") || it.startsWith("http://")) },
                infoHash = (h.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.hex, size = h.size,
                seeders = h.sources, leechers = 0, page = h.pageUrl, published = null,
            )
        }
    }

    /** RS-56: the entries of the public feeds join the DHT index (never a private feed's). */
    private fun noteSeenFeeds() {
        val seen = rss.feeds.filter { it.enabled && !rss.isPrivate(it) }.flatMap { rss.items[it.url].orEmpty() }.filter { feedSeen.add(it.guid) }.mapNotNull { item ->
            val hex = item.infoHash?.let { fr.lillite.partage.core.Links.btih(it)?.hex }
                ?: (item.magnet?.let { fr.lillite.partage.core.Links.parse(it) } as? fr.lillite.partage.core.ParsedLink.Magnet)?.infoHash?.hex
            hex?.takeIf { !hasPrivateTracker(item.magnet.orEmpty()) }?.let { Triple(it, item.title, item.size) }
        }
        if (seen.isNotEmpty()) torrent.noteSeen(seen)
    }

    /** RS-56: feed entries already passed to the index (each once; the oldest forgotten past 20 000). */
    private val feedSeen: MutableSet<String> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(object : java.util.LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 20_000
        }),
    )

    /** Fetches the feeds that are due (none by itself offline, DG-52) and adds what the rules select. Returns the titles added. */
    suspend fun checkRss(force: Boolean = false): List<String> = if (!force && !phoneOnline) emptyList() else rssLock.withLock { checkRssNow(force) }

    /** One RSS pass at a time (« Actualiser » and the background pass): no feed read twice, no item added twice. */
    private val rssLock = kotlinx.coroutines.sync.Mutex()

    /** DG-19: the ready-made feeds are offered once per launch at most (the book remembers it for good). */
    @Volatile private var fluxDefaultsChecked = false

    private suspend fun checkRssNow(force: Boolean): List<String> {
        if (!prefs.settings.value.bittorrent) return emptyList()
        // DG-19: the first time, the free-content feeds when there is none, read in this very pass (the Flux is never empty)
        if (!fluxDefaultsChecked) {
            fluxDefaultsChecked = true
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { FluxDefaults.firstRun(this@Engines) }.onFailure { Journal.w("Flux", "Flux prêts à l'emploi : ${it.message}") }
            }
        }
        val added = mutableListOf<String>()
        // Parsing and saving the feeds is real work: off the caller's thread (the UI calls this too).
        val matches = kotlinx.coroutines.withContext(Dispatchers.IO) {
            rss.refresh(force = force, foreground = appVisible, siteRecent = ::siteRecent)
                .also { _ -> runCatching { torrent.harvestLinks(rss.items.values.flatten().mapNotNull { it.magnet }) } }
                .also { _ -> runCatching { noteSeenFeeds() } }
        }
        for (m in matches) {
            val link = m.link ?: continue
            val opts = fr.lillite.partage.bittorrent.AddOptions(
                savePath = m.rule.savePath.ifBlank { null }, category = m.rule.category,
                startPaused = m.rule.startPaused, tags = setOf("rss"),
                origin = fr.lillite.partage.bittorrent.TorrentOrigin.RSS, originDetail = m.rule.name,
            )
            runCatching {
                ensureStarted()
                if (link.startsWith("magnet:")) torrent.addMagnet(link, opts)
                else if (fr.lillite.partage.search.SearchDownloads.handles(link)) {
                    // A site's result (details page, cookies or key needed): through the site's own download rules.
                    when (val r = fr.lillite.partage.search.SearchDownloads.resolve(link)) {
                        is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> torrent.addMagnet(r.uri, opts)
                        is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> torrent.addTorrentBytesEx(r.bytes, opts)
                    }
                }
                // LD-33: the feed's cookies go with its .torrent (same host only)
                else torrent.addTorrentBytesEx(kotlinx.coroutines.withContext(Dispatchers.IO) { torrent.fetchTorrent(link, rss.headersOf(m.feed)) }, opts)
            }.onSuccess {
                kotlinx.coroutines.withContext(Dispatchers.IO) { rss.markDone(m) }
                added += m.item.title
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                fr.lillite.partage.core.Journal.w("RSS", "${fr.lillite.partage.core.Journal.hidden(m.item.title)} pas ajouté, nouvel essai au prochain passage : ${it.message}")
            }
        }
        // The Flux after the RSS rules' adds: its own rules see them as already downloading (no double fetch)
        kotlinx.coroutines.withContext(Dispatchers.IO) { collectFeed() }
        return added
    }

    /**
     * Every public source, all queried at once: JSON APIs first, then official RSS search
     * feeds, then DHT search engines and trackers read from their result pages.
     */
    fun publicSources(): List<SearchSource> = publicList

    private val publicList: List<SearchSource> by lazy {
        listOf(KnabenSource(), ApiBaySource(), TorrentsCsvSource(), YtsSource()) +
            fr.lillite.partage.search.RssSources.all() + fr.lillite.partage.search.MagnetPageSource.all()
    }

    /** LF-10: a BEP 46 link followed; what to tell (its torrent added, or the DHT still silent). */
    private suspend fun followMutable(raw: String): String {
        val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { torrent.addMagnet(raw.trim()) } }
        val failed = r.exceptionOrNull()
        return when {
            failed == null -> context.getString(R.string.lf_mutable_suivi_ok)
            failed is fr.lillite.partage.bittorrent.TorrentEngine.MutableWaiting -> context.getString(R.string.lf_mutable_attente)
            else -> throw failed
        }
    }

    /** Sends a link to the engine that understands it. */
    suspend fun download(raw: String): String {
        // LF-10: a BEP 46 link is followed; its torrent comes once the DHT answers
        if (fr.lillite.partage.bittorrent.mutable.MutableLink.isMutable(raw)) return followMutable(raw)
        val link = Links.parse(raw) ?: error("Lien non reconnu")
        Journal.i("Réseaux", "Téléchargement demandé : ${link.javaClass.simpleName}")
        // Server links feed the eMule server list (eMule does the same), whether eMule runs or not.
        when (link) {
            is fr.lillite.partage.core.ParsedLink.Ed2kServer -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val e = fr.lillite.partage.ed2k.ServerEntry(link.host, link.host, link.port, ipv6 = link.ipv6.orEmpty())
                val added = ed2kServers.merge(listOf(e), fr.lillite.partage.ed2k.ServerOrigin.LINK) > 0
                ed2kServers.save()
                if (added || ed2kServers.get(e.id) != null) "serveur ${e.id}" else error("Serveur refusé (adresse locale, bloquée ou invalide)")
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kServerList -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val n = ed2kServers.updateFrom(link.url)
                ed2kServers.save()
                "liste de serveurs ($n nouveau(x))"
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kFriend -> {
                ed2k.community.addFriend(link.name, link.host, link.port)
                return "ami ${link.name}"
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kSearch -> error("Lien de recherche : à ouvrir dans l'onglet Recherche")
            is fr.lillite.partage.core.ParsedLink.Ed2kNodesList -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                // Kept for the next start too, so it works while eMule is stopped.
                val n = ed2k.kadImportNodesFrom(link.url)
                "contacts Kad ($n)"
            }
            else -> Unit
        }
        val engine = engines.firstOrNull { it.accepts(link) } ?: error("Aucun réseau actif pour ce lien")
        ensureStarted()
        return engine.add(link)
    }

    fun engineFor(info: TransferInfo): TransferEngine = engines.first { it.network == info.network }

    suspend fun addTorrentFile(bytes: ByteArray): String {
        ensureStarted()
        return torrent.addTorrentBytes(bytes, fr.lillite.partage.bittorrent.AddOptions(origin = fr.lillite.partage.bittorrent.TorrentOrigin.FILE))
    }

    /**
     * On mobile data, or when the user says the link is poor, the connection and queue
     * values come from a lighter profile; every other choice of the user is kept.
     */
    private fun torrentSettings(l: Link): BtSettings {
        val bt = btSettings()
        val chosen = when {
            prefs.settings.value.poorLink -> bt.withProfile(BtProfile.POOR_LINK)
            l == Link.MOBILE && bt.profile in setOf(BtProfile.MAX_SPEED, BtProfile.BALANCED) -> bt.withProfile(BtProfile.MOBILE_DATA)
            else -> bt
        }
        val indexerAllowed = indexerAllowed(l, bt)
        val readOnlyDht = bt.dhtReadOnly || (l == Link.MOBILE && bt.dhtReadOnlyOnMobile)
        // RS-12: the higher DHT ceiling is for a good Wi-Fi link; mobile data and a poor link keep libtorrent's 8 Kio/s.
        // RS-22: and libtorrent's DHT storage limits (the larger store is for Wi-Fi).
        val capped = if (l == Link.MOBILE || prefs.settings.value.poorLink) chosen.withMobileDhtCap().withMobileDhtStorage() else chosen
        val out = capped.copy(dhtIndexer = chosen.dhtIndexer && indexerAllowed, dhtReadOnly = readOnlyDht)
        // CX-60: on the port the VPN forwards when BitTorrent gets it (the user's port is kept in the settings)
        val ported = vpnPorts.bittorrent?.let { out.copy(listenPort = it, randomPortOnStart = false) } ?: out
        return withCpuOverlay(ported)
    }

    /** PF-I5, PF-I6: the processor limit's step laid over BitTorrent's settings (the saved ones are not touched). */
    private fun withCpuOverlay(bt: BtSettings): BtSettings = bt.underCpuLimit(
        cpuOverlay,
        cpuCap(fr.lillite.partage.core.NetworkId.BITTORRENT, up = false),
        cpuCap(fr.lillite.partage.core.NetworkId.BITTORRENT, up = true),
    )

    /**
     * The DHT indexer fetches metadata of unknown torrents all day: on Wi-Fi only, unless
     * the user allows mobile data too; never on a poor link nor without any network.
     * RS-55: with the app on screen, the index also runs on mobile data (unless the user excludes it).
     */
    private fun indexerAllowed(l: Link, bt: BtSettings): Boolean {
        if (prefs.settings.value.poorLink) return false
        val foregroundMobile = appVisible && bt.dhtFullPowerForeground && bt.dhtFullPowerMobile
        return l == Link.WIFI || (l == Link.MOBILE && (bt.dhtIndexerOnMobile || foregroundMobile))
    }

    private fun bundledServers(): List<fr.lillite.partage.ed2k.ServerEntry> = runCatching {
        fr.lillite.partage.ed2k.ServerMet.read(context.assets.open("server.met").use { it.readBytes() }, fr.lillite.partage.ed2k.ServerOrigin.BUNDLED)
    }.getOrDefault(emptyList())

    /** Server use for the current network, from the eMule settings. */
    val safShares = SafShares(context)

    /** CM-3: holds the personal documents of the shared folders back, and says what is shared or held. */
    val shareGuard = fr.lillite.partage.files.ShareGuard { place ->
        val e = prefs.settings.value.emule
        fr.lillite.partage.files.ShareGuard.choiceOf(place, e.shareHeld, e.shareWhole)
    }

    internal fun shareExclude(): List<String> =
        fr.lillite.partage.ed2k.ShareScan.DEFAULT_EXCLUDE + prefs.settings.value.emule.shareExclude

    /** Upload settings for the current link: limits and upload itself differ on mobile data. */
    private fun uploadConfig(): fr.lillite.partage.ed2k.UploadConfig {
        val e = prefs.settings.value.emule
        val mobile = link == Link.MOBILE
        return fr.lillite.partage.ed2k.UploadConfig(
            enabled = e.uploadEnabled && (!mobile || e.uploadOnMobile),
            maxRate = limitFor(e.uploadLimitWifi, e.uploadLimitMobile, e.uploadLimitRoaming, up = true),
            slots = e.uploadSlots.coerceAtLeast(0),
            maxQueue = e.maxQueue.coerceAtLeast(0),
            compression = e.uploadCompression,
            compressionLevel = e.compressionLevel.coerceIn(1, 9),
            credits = e.credits,
            shareIncomplete = e.shareIncomplete,
            powerShare = e.powerShare,
            powerShareSlots = e.powerShareSlots.coerceAtLeast(0),
            sotn = e.sotn,
            hideOvershares = e.hideOvershares.coerceAtLeast(0),
            pushSmallFiles = e.pushSmallFiles,
            pushRareFiles = e.pushRareFiles,
            releaseFiles = e.releaseFiles,
            powerShareMaxCopies = e.powerShareMaxCopies.coerceAtLeast(0),
            spreadCredits = e.spreadCredits,
            payBackFirst = e.payBackFirst,
            fairPlay = e.fairPlay,
            recycleSlowSlots = e.recycleSlowSlots,
        )
    }

    @Volatile private var chargingAt = 0L
    @Volatile private var chargingValue = false

    /** Plugged in (cached 30 s: the hash worker asks often). */
    private fun charging(): Boolean {
        val now = System.currentTimeMillis()
        if (now - chargingAt > 30_000) {
            val i = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            chargingValue = (i?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            chargingAt = now
        }
        return chargingValue
    }

    private fun serverPolicy(): fr.lillite.partage.ed2k.ServerPolicy {
        val e = prefs.settings.value.emule
        val mobile = link == Link.MOBILE
        return fr.lillite.partage.ed2k.ServerPolicy(
            connect = e.servers,
            autoConnect = e.autoConnect,
            favoritesOnly = e.favoritesOnly,
            secondary = if (mobile || prefs.settings.value.poorLink) e.secondaryMobile else e.secondaryWifi,
            globalSearch = e.globalSearch,
            udpSources = e.udpSources,
            preferred = if (mobile) e.mobileFavorites else e.wifiFavorites,
        )
    }

    /** List rules and the user's block list, applied to the server list. */
    private fun applyServerRules() {
        val e = prefs.settings.value.emule
        ed2kServers.rules = fr.lillite.partage.ed2k.ServerListRules(
            maxFails = e.maxServerFails, addFromServers = e.addAnnouncedServers,
            protectSharesOnRisky = e.protectSharesOnRisky, statusOfRisky = e.statusOfRiskyServers,
        )
        val patterns = e.blockedServers.map { it.trim() }.filter { it.isNotEmpty() }.map { p ->
            Regex("^" + p.split('*').joinToString(".*") { Regex.escape(it) } + "$", RegexOption.IGNORE_CASE)
        }
        ed2kServers.blocked = { s -> patterns.any { it.matches(s.name) || it.matches(s.host) || it.matches(s.id) } }
    }

    init {
        ed2k.offReason = { ed2kPauseReason?.removePrefix("En pause : ")?.sentence() }
        ed2k.indexExchange.serve = ::serveIndex
    }

    /** RS-74, RS-76: false while the engines are being built ([harvestConfig] reads fields declared late). */
    @Volatile private var harvestReady = false

    init {
        harvestReady = true
    }

    init { ed2k.mediaExtractor = ::mediaInfoOf }

    @Volatile private var lastFolders = prefs.settings.value.btFolder to prefs.settings.value.emuleFolder

    init {
        // downloads in progress from before the move to Download keep being resumed and shared
        File(downloadRoot, "eMule").takeIf { it.isDirectory }?.let { ed2k.rememberFolder(it) }
        scope.launch {
            prefs.settings.collect { s -> if (s.btFolder != lastFolders.first || s.emuleFolder != lastFolders.second) {
                lastFolders = s.btFolder to s.emuleFolder
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { refreshFolders() } }
            } }
        }
    }

    /** Length, bitrate and tags of a shared media file, published on Kad with its keywords (as eMule does). */
    private fun mediaInfoOf(f: fr.lillite.partage.ed2k.KnownFile): fr.lillite.partage.ed2k.MediaInfo? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            if (f.path.startsWith("content://")) r.setDataSource(context, f.path.toUri()) else r.setDataSource(f.path)
            fun key(k: Int) = runCatching { r.extractMetadata(k) }.getOrNull()?.trim().orEmpty()
            val mime = key(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            fr.lillite.partage.ed2k.MediaInfo(
                lengthSec = ((key(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0) / 1000).toInt(),
                bitrateKbps = ((key(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE).toLongOrNull() ?: 0) / 1000).toInt(),
                codec = when {
                    mime.contains("mpeg") && mime.startsWith("audio") -> "mp3"
                    mime.contains("flac") -> "flac"
                    else -> ""
                },
                artist = key(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = key(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM),
                title = key(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE),
            )
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** Why eMule is paused, for the eMule tab; null when it may run. */
    @Volatile var ed2kPauseReason: String? = null
        private set

    /** eMule stays off on mobile data unless the user allows it, past the data quota, and while the phone is hot. */
    private fun ed2kAllowed(): Boolean {
        val s = prefs.settings.value
        val e = s.emule
        val network = when (link) {
            Link.MOBILE -> e.runsOnMobile()
            Link.WIFI -> e.networkMode != 2
            Link.NONE -> true
        }
        val quota = link != Link.MOBILE || e.mobileQuotaMb <= 0 || mobileUsage.usedBytes() < e.mobileQuotaMb * 1_048_576L
        val cool = !e.heatPause || !hot
        val guardOk = e.vpnGuardCountries.isEmpty() || guardCountry == null || guardCountry !in e.vpnGuardCountries
        val kill = killSwitchReason()
        ed2kPauseReason = when {
            !s.ed2k -> null
            kill != null -> "En pause : $kill"
            !network -> if (link == Link.MOBILE) "En pause : eMule est coupé en données mobiles" else "En pause : eMule ne tourne qu'en données mobiles"
            !quota -> "En pause : quota de données mobiles atteint (${e.mobileQuotaMb / 1024} Go ce mois-ci)"
            !cool -> "En pause : le téléphone chauffe"
            e.vpnOnly && vpnAddress() == null -> "En attente du VPN (eMule est lié au VPN)"
            !guardOk -> "En pause : VPN Guard, ton adresse publique est en $guardCountry"
            else -> null
        }
        return s.ed2k && network && quota && cool && guardOk && kill == null && (!e.vpnOnly || vpnAddress() != null)
    }

    /** VPN Guard: the country of our public address, as Cloudflare sees it (null: unknown). */
    @Volatile private var guardCountry: String? = null
    @Volatile private var guardChecked = 0L
    @Volatile private var guardNetwork: Link? = null

    /** Every 2 min while VPN Guard has countries (and at once after a network change). */
    private fun checkVpnGuard() {
        val countries = prefs.settings.value.emule.vpnGuardCountries
        if (countries.isEmpty()) { guardCountry = null; return }
        if (killSwitchReason() != null) return // everything is held already: nothing to ask
        val now = System.currentTimeMillis()
        if (!Due.passed(guardChecked, 120_000, now) && guardNetwork == link) return
        guardChecked = now
        guardNetwork = link
        val before = guardCountry
        guardCountry = runCatching {
            String(fr.lillite.partage.ed2k.ServerList.download("https://www.cloudflare.com/cdn-cgi/trace", 4096))
                .lineSequence().firstOrNull { it.startsWith("loc=") }?.substringAfter('=')?.trim()?.uppercase()
        }.getOrNull() ?: before
        if (guardCountry != before) Journal.i("Réseaux", "VPN Guard : adresse publique en ${guardCountry ?: "?"}")
    }

    /** Online anti-leecher list: fetched once a week when the user gave an address. */
    private fun updateAntiLeechList(force: Boolean = false) {
        val e = prefs.settings.value.emule
        if (e.antiLeechListUrl.isBlank()) return
        if (!force && !Due.passed(e.antiLeechListUpdated, 7 * 86_400_000L)) return
        runCatching {
            val names = String(fr.lillite.partage.ed2k.ServerList.download(e.antiLeechListUrl.trim(), 1_048_576))
                .lineSequence().map { it.substringBefore('#').trim() }.filter { it.length >= 2 }.distinct().take(5_000).toList()
            prefs.update { it.copy(emule = it.emule.copy(antiLeechOnline = names, antiLeechListUpdated = System.currentTimeMillis())) }
            Journal.i("eMule sécurité", "Liste anti-leecher en ligne : ${names.size} nom(s)")
        }.onFailure {
            Journal.w("eMule sécurité", "Liste anti-leecher en ligne injoignable : ${it.message}")
            if (force) throw it
        }
    }

    /** « Mettre à jour » in the settings: the list now; returns how many names. */
    fun updateAntiLeechListNow(): Int { updateAntiLeechList(force = true); return prefs.settings.value.emule.antiLeechOnline.size }

    /** eMule's traffic on mobile data this month (the quota). */
    val mobileUsage = MobileUsage(context)
    @Volatile private var hot = false
    @Volatile private var lastEd2kBytes = -1L

    /** Every 30 s: counts eMule's mobile data and follows the thermal state. */
    private fun watchQuotaAndHeat() {
        scope.launch(Dispatchers.Default) {
            var failed = false
            while (true) {
                runCatching { checkQuotaAndHeat() }.onFailure {
                    if (!failed) Journal.w("Réseaux", "Contrôles réguliers interrompus", it)
                    failed = true
                }
                // Idle eMule: once a minute is enough (NF-06), it is then only waiting to be allowed again.
                kotlinx.coroutines.delay(if (ed2k.status.value.running) 30_000 else 60_000)
            }
        }
    }

    /** One pass of [watchQuotaAndHeat], up to its end on every Android (PN-33). */
    internal suspend fun checkQuotaAndHeat() {
        val bytes = ed2k.stats.sessionBytes()
        val delta = if (lastEd2kBytes in 0..bytes) bytes - lastEd2kBytes else 0L
        lastEd2kBytes = bytes
        if (link == Link.MOBILE && delta > 0) mobileUsage.add(delta)
        val wasHot = hot
        hot = fr.lillite.partage.diag.thermalStatus(context) >= android.os.PowerManager.THERMAL_STATUS_SEVERE
        if (hot != wasHot) Journal.i("Réseaux", if (hot) "Le téléphone chauffe : eMule en pause" else "Température revenue à la normale")
        kotlinx.coroutines.withContext(Dispatchers.IO) { checkVpnGuard(); updateAntiLeechList() }
        applyEd2kLink()
        ed2k.stats.measureLine = link == Link.WIFI
        measureLineIfDue()
    }

    /** Downloads the IP filter again when the weekly update is due, off the caller's thread. */
    fun updateIpFilterIfDue(force: Boolean = false) {
        val e = prefs.settings.value.emule
        if (!force && (!e.ipFilter || !e.ipFilterAutoUpdate)) return
        val due = force || Due.passed(e.ipFilterLastUpdate, 7 * 24 * 3_600_000L) || ed2k.ipFilter.size == 0
        if (!due) return
        scope.launch(Dispatchers.IO) {
            runCatching { ed2k.updateIpFilter(e.ipFilterUrl) }
                .onSuccess { n ->
                    Journal.i("eMule", "Filtre IP mis à jour : $n plages")
                    prefs.update { it.copy(emule = it.emule.copy(ipFilterLastUpdate = System.currentTimeMillis())) }
                }
                .onFailure { Journal.w("eMule", "Mise à jour du filtre IP impossible : ${it.message}") }
        }
    }

    /**
     * The country base (a few MB) is refreshed once a month, on Wi-Fi only; it is
     * downloaded the first time the user turns flags on (or taps "Mettre à jour").
     */
    fun updateGeoIpIfDue(force: Boolean = false, done: (Result<Int>) -> Unit = {}) {
        val e = prefs.settings.value.emule
        if (!force && (!e.flags || link != Link.WIFI)) return
        if (!force && geoIpFresh()) return
        // A second tap while it downloads: one download is enough.
        if (!geoUpdating.compareAndSet(false, true)) { done(Result.failure(IllegalStateException("téléchargement déjà en cours"))); return }
        scope.launch(Dispatchers.IO) {
          try {
            if (ed2k.geoIp.size == 0) runCatching { ed2k.geoIp.load() }
            if (!force && geoIpFresh()) return@launch
            val r = runCatching { ed2k.geoIp.update() }
            r.onSuccess { Journal.i("eMule", "Base des pays à jour : $it plages") }
                .onFailure { Journal.w("eMule", "Base des pays : ${it.message}") }
            done(r)
          } finally { geoUpdating.set(false) }
        }
    }

    private fun geoIpFresh() = ed2k.geoIp.size > 0 && ed2k.geoIp.hasV6 && !Due.passed(ed2k.geoIp.updated, 35 * 24 * 3_600_000L)

    private val geoUpdating = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Updates the server list from the directories (at most every 6 h), off the caller's thread. */
    fun updateServerList(force: Boolean = false, done: (String) -> Unit = {}) {
        val e = prefs.settings.value.emule
        if (!force && (!e.updateListOnStart || !Due.passed(e.lastListUpdate, 6 * 3600_000L))) return
        scope.launch(Dispatchers.IO) {
            var added = 0
            val failures = mutableListOf<String>()
            for (url in e.listUrls) {
                runCatching { added += ed2kServers.updateFrom(url) }
                    .onFailure { failures += url.substringAfter("://").substringBefore('/'); Journal.w("eMule", "Liste de serveurs non lue depuis $url : ${it.message}") }
            }
            ed2kServers.save()
            if (failures.size < e.listUrls.size) prefs.update { it.copy(emule = it.emule.copy(lastListUpdate = System.currentTimeMillis())) }
            done(
                if (failures.size == e.listUrls.size) "Liste non mise à jour : aucun annuaire n'a répondu"
                else "$added nouveau(x) serveur(s)" + if (failures.isEmpty()) "" else " · sans réponse : ${failures.joinToString()}",
            )
        }
    }
}

/** First letter up, except brand names written lower-case on purpose (eMule). */
private fun String.sentence(): String = if (startsWith("eMule")) this else replaceFirstChar { it.uppercase() }

/** RS-56: search hits passed to the index at once at most. */
private const val SEEN_BATCH_MAX = 2_000

/**
 * RS-90: the multicast lock BitTorrent's local peer discovery needs on Android: LSD on, on Wi-Fi,
 * the local network allowed, the engine running and at least one public torrent not paused (a
 * private torrent never uses LSD).
 */
internal fun lsdLockWanted(lsd: Boolean, wifi: Boolean, localNetwork: Boolean, running: Boolean, publicActive: Boolean): Boolean =
    lsd && wifi && localNetwork && running && publicActive

/** RS-90: a torrent that announces itself on the local network now: public and running (queued, finished or in error ones do not). */
internal fun lsdAnnouncing(t: fr.lillite.partage.bittorrent.BtTorrent): Boolean = !t.isPrivate && t.state in LSD_STATES

private val LSD_STATES = setOf(
    fr.lillite.partage.core.TransferState.METADATA,
    fr.lillite.partage.core.TransferState.CHECKING,
    fr.lillite.partage.core.TransferState.DOWNLOADING,
    fr.lillite.partage.core.TransferState.STALLED,
    fr.lillite.partage.core.TransferState.SEEDING,
)

/** libtorrent's local service discovery (BEP 14), multicast on the Wi-Fi only (CX-51). */
private const val LSD_PORT = 6771

/** CX-56: how long after a network change I2P's peer test still speaks of the previous network. */
private const val I2P_RETEST_MS = 10 * 60_000L

/** RS-42: Jackett's aggregate indexer (/api/v2.0/indexers/all/…), which fans out to every tracker it fronts. */
private fun jackettAll(url: String): Boolean = url.contains("/indexers/all/", ignoreCase = true)

/** RS-42: the kinds of indexer that are not Torznab (every other kind is read as Torznab, as in the search). */
private val NOT_TORZNAB = setOf("rss", "peertube", "page")

/** Where the engines' background work runs; ended from the start in [rescue] (PN-21): whatever is launched there does nothing. */
internal fun engineScope(rescue: Boolean): CoroutineScope =
    CoroutineScope(SupervisorJob().also { if (rescue) it.cancel() } + Dispatchers.Default + BackgroundErrors.handler("Réseaux"))
=======
        applyBitTorrent()
        // port mapping follows the link at once (no box on mobile data), without a restart
        ed2k.reconfigure(ed2kOptions())
        applyEd2kLink()
        applyLanCast()
        runCatching { applyLsdLock() }
        applyIrc()
        applyEmuleIrc()
        scope.launch(Dispatchers.IO) { syncIpv6Firewall() }
    }

    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    /**
     * The home network was just opened to the app (Android 17): each network tries again what it
     * could not do. At first launch the networks start before the user answers (AL-1, AL-2).
     */
    fun onLocalNetworkGranted() {
        if (!started) return
        runCatching { torrent.reopenNetwork() }.onFailure { Journal.w("Réseau local", "BitTorrent : ${it.message}") }
        runCatching { ed2k.retryPortMapping() }.onFailure { Journal.w("Réseau local", "eMule : ${it.message}") }
        applyLanCast()
    }

    /** LanCast only on Wi-Fi, with the setting on and the local network allowed; holds a multicast lock meanwhile. */
    @Synchronized
    private fun applyLanCast() {
        val on = prefs.settings.value.emule.lanCast && link == Link.WIFI && LocalNetwork.granted(context)
        runCatching {
            if (on && multicastLock == null) {
                val wm = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                multicastLock = wm.createMulticastLock("partage-lancast").apply { setReferenceCounted(false); acquire() }
            } else if (!on) {
                multicastLock?.release(); multicastLock = null
            }
        }.onFailure { Journal.w("Réseaux", "Verrou multicast : ${it.message}") }
        ed2k.setLanCast(on)
    }

    private var lsdLock: android.net.wifi.WifiManager.MulticastLock? = null

    /**
     * RS-90: Android drops the multicast packets it receives on Wi-Fi unless an app holds a
     * multicast lock, so BitTorrent's local peer discovery (LSD) heard nothing but under LanCast.
     * The lock is held while [lsdLockWanted] says so, and given back as soon as it does not.
     */
    @Synchronized
    private fun applyLsdLock() {
        val on = lsdLockWanted(
            lsd = torrent.settings.lsd,
            wifi = link == Link.WIFI,
            localNetwork = LocalNetwork.granted(context),
            running = torrent.status.value.running,
            publicActive = torrent.torrents.value.any(::lsdAnnouncing),
        )
        runCatching {
            if (on && lsdLock == null) {
                val wm = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                lsdLock = wm.createMulticastLock("partage-lsd").apply { setReferenceCounted(false); acquire() }
            } else if (!on) {
                lsdLock?.release(); lsdLock = null
            }
        }.onFailure { Journal.w("Réseaux", "Verrou multicast du LSD : ${it.message}") }
    }

    /** RS-90: follows the torrents, the engine and the link (each change is checked, at most once a second). */
    private val lsdLockWatch by lazy {
        scope.launch {
            kotlinx.coroutines.flow.combine(torrent.status, torrent.torrents) { st, list ->
                st.running to list.any(::lsdAnnouncing)
            }.distinctUntilChanged().collect {
                runCatching { applyLsdLock() }
                kotlinx.coroutines.delay(1_000)
            }
        }.also {
            // the local network permission can be granted at any time: looked at again every minute
            scope.launch { while (true) { kotlinx.coroutines.delay(60_000); runCatching { applyLsdLock() } } }
        }
    }

    /**
     * One recovery per network change (CX-4, CX-6): 2 s after the change at the latest, at once when
     * Android validates the new network; a burst of callbacks gives a single recovery.
     */
    private val networkDebouncer = fr.lillite.partage.core.net.NetworkChangeDebouncer(CoroutineScope(scope.coroutineContext + Dispatchers.IO)) {
        // a new network is a network, networks running or not (a router started later must not start
        // offline); unless it was lost again during the 2 s of the burst
        if (anyNetwork()) phoneOnline = true
        rss.networkBack()
        if (!started) return@NetworkChangeDebouncer
        // VP-4: a network that must not be used: quiet, not told to come back on it
        val held = killSwitchReason() != null
        if (held) applyKillSwitch()
        if (!held && torrent.status.value.running) runCatching { torrent.networkChanged() }
        // eMule follows the change too (CX-1 to CX-3), not only a VPN's.
        if (!held && ed2k.status.value.running) runCatching { ed2k.networkChanged() }.onFailure { Journal.w("Réseaux", "eMule : reprise après changement de réseau", it) }
        // CX-45: the registry's rules stay on the old box (out of reach); the next tick asks the new
        // box afresh (returns at once, never waits for a tick in progress)
        portRegistry.networkChanged()
        // CX-56: a port reached on the old network says nothing of the new one
        synchronized(inboundLock) {
            inboundGen++
            _portReport.value = null
            inbound.networkChanged()
            torrent.forgetInbound()
        }
        networkChangedAt = android.os.SystemClock.elapsedRealtime()
        // the I2P router tests its addresses and reachability on the new network at once, once the
        // kill switch has stopped it if that network is not the VPN
        runCatching { applyI2p() }
        tellI2pNetwork(I2pService.NETWORK_CHANGED)
        scheduleAutoPortTest()
    }

    /** True when the phone has a network at all (a kill switch with no network at all leaks nothing). */
    private fun anyNetwork(): Boolean = runCatching { context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null }.getOrDefault(true)

    /** What the default network callback said last: false between a loss and the next network. */
    @Volatile private var phoneOnline = true

    @Volatile private var networkValidated = false

    private val i2pNetworkWriter = Dispatchers.IO.limitedParallelism(1)

    /**
     * Says the phone's network to the built-in I2P router (its process has no callback of its own),
     * as i2pd's Android app does: without it, i2pd forgets most of the routers it knows during a
     * network loss, and keeps the addresses of the old network after a switch.
     */
    private fun tellI2pNetwork(what: Int) {
        if (i2pBinder == null) return
        // one at a time, in order, and the state as it is when sent: a loss sent after the network
        // came back would leave the router offline until the next change
        scope.launch(i2pNetworkWriter) {
            val b = i2pBinder ?: return@launch
            // never online outside the VPN while the kill switch holds the networks
            val now = when {
                !phoneOnline || killSwitchReason() != null -> I2pService.NETWORK_LOST
                what == I2pService.NETWORK_CHANGED -> I2pService.NETWORK_CHANGED
                else -> I2pService.NETWORK_UP
            }
            val data = android.os.Parcel.obtain()
            try {
                data.writeInt(now)
                b.transact(I2pService.CODE_NETWORK, data, null, android.os.IBinder.FLAG_ONEWAY)
            } catch (e: android.os.RemoteException) {
                Journal.w("I2P", "Réseau non transmis au routeur : ${e.message}")
            } finally {
                data.recycle()
            }
        }
    }

    /** The phone has no network any more: the I2P router stops sending and judging routers until the next one. */
    fun onNetworkLost() {
        phoneOnline = false
        networkValidated = false
        tellI2pNetwork(I2pService.NETWORK_LOST)
    }

    /** CX-59: when the port test runs by itself (once per network, after 2 min, at most once an hour on it). */
    private val autoPortTest = fr.lillite.partage.core.net.AutoPortTest({ android.os.SystemClock.elapsedRealtime() })
    @Volatile private var autoPortJob: kotlinx.coroutines.Job? = null

    /**
     * CX-59: « Tester mes ports » by itself, [fr.lillite.partage.core.net.AutoPortTest.afterMs] after
     * the phone arrived on a network (the box has answered the openings by then), when the phone is
     * still on that network, no test was made on it yet and the setting is on. Shown like a test
     * asked by hand: the state of each port and, when the box failed, the manual guide.
     */
    private fun scheduleAutoPortTest() {
        autoPortJob?.cancel()
        val gen = inboundGen
        autoPortJob = scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(autoPortTest.afterMs)
            // a test asked by hand still running (or done) on this network is enough
            val alreadyTested = currentPortReport() != null || portCheck.isLocked
            if (!started || gen != inboundGen || alreadyTested) return@launch
            if (portRegistry.declared().isEmpty()) return@launch
            if (!autoPortTest.take(networkKey(), prefs.settings.value.autoPortTest)) return@launch
            Journal.i("Réseaux", "Test des ports lancé seul sur ce réseau (CX-59)")
            runCatching { checkPortsNow(byUser = false) }.onFailure { Journal.w("Réseaux", "Test des ports automatique", it) }
        }
    }

    /**
     * The default network or its addresses changed. Several callbacks come in a burst during a
     * switch: BitTorrent reopens its sockets and announces again, eMule logs in again on the new
     * network and reopens its ports, once, when it settles.
     */
    fun onNetworkChanged() = networkDebouncer.onAddressesChanged()

    /** Android validated the default network: a pending recovery runs now (CX-4). */
    fun onNetworkValidated() {
        // a captive portal just opened: what failed behind it is read again
        if (!networkValidated) rss.networkBack()
        networkValidated = true
        networkDebouncer.onValidated()
        onNetworkUp()
    }

    /**
     * The default network has capabilities: a network is there, validated or not (a captive portal,
     * a ROM that never validates). Back after a loss, the I2P router is told, after the kill switch
     * had its say (the router stops if this network is not the VPN).
     */
    fun onNetworkUp() {
        if (phoneOnline) return
        phoneOnline = true
        runCatching { applyI2p() }
        tellI2pNetwork(I2pService.NETWORK_UP)
    }

    /**
     * Starts eMule with options that match the current link: built while the link was still
     * unknown (Wi-Fi by default), they would open ports on mobile data and be changed 2 s later.
     */
    private fun startEd2k() {
        ed2k.reconfigure(ed2kOptions())
        ed2k.start()
    }

    /** Starts or stops eMule when the phone moves between Wi-Fi and mobile data. */
    private fun applyEd2kLink() {
        if (!started) return
        val run = ed2kAllowed()
        val running = ed2k.sessionOpen // not the status, which follows a moment later (DG-55)
        // Tied to the VPN and its address changed: start again on the new one.
        val moved = running && run && ed2k.boundTo != vpnAddress()?.hostAddress
        if (moved) {
            scope.launch(Dispatchers.IO) {
                synchronized(this@Engines) {
                    // looked at again under the lock: a start under way may have taken the new address
                    if (!started || ed2k.boundTo == vpnAddress()?.hostAddress) return@synchronized
                    Journal.i("Réseaux", "eMule redémarré sur la nouvelle adresse du VPN")
                    runCatching { ed2k.stop() }
                    startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { startEd2k() }
                    Unit
                }
            }
            return
        }
        if (run == running) return
        scope.launch(Dispatchers.IO) {
            synchronized(this@Engines) {
                if (!started) return@synchronized
                // The start of all the networks, which held the lock, may have started it meanwhile (DG-48).
                if (run && ed2k.sessionOpen) return@synchronized
                if (run) {
                    Journal.i("Réseaux", "eMule redémarré (connexion autorisée)")
                    startOne(fr.lillite.partage.core.NetworkId.ED2K, "eMule") { startEd2k() }
                } else stopEd2kPaused()
                Unit
            }
        }
    }

    /** Stops eMule and shows why ([ed2kAllowed] says it). */
    private fun stopEd2kPaused() {
        ed2kAllowed()
        val why = ed2kPauseReason
        Journal.i("Réseaux", "eMule arrêté : " + (why ?: if (ed2k.muted) "coupure générale" else "désactivé"))
        if (why != null) startErrors.update { it + (fr.lillite.partage.core.NetworkId.ED2K to why) }
        runCatching { ed2k.stop() }
    }

    /** Applies settings changed by the user. */
    fun applySettings() {
        // CX-60: another network chosen for the VPN's port takes it now (the calls below apply it)
        val target = fr.lillite.partage.ed2k.VpnPortFor.entries.getOrElse(prefs.settings.value.emule.vpnForwardFor) { fr.lillite.partage.ed2k.VpnPortFor.EMULE }
        vpnPorts = fr.lillite.partage.ed2k.VpnPorts.of(target, vpnRaw)
        portsOverride = vpnPorts.emule
        applyI2p()
        applyBitTorrent()
        ed2k.reconfigure(ed2kOptions())
        applyLanCast()
        runCatching { applyLsdLock() }
        applyServerRules()
        applyBitTorrentSwitch()
        applyEd2kLink()
        applyWebUi()
        applyIrc()
        applyEmuleIrc()
        // CX-58: a network or a port setting turned off closes its ports now, not at the next minute
        scope.launch(Dispatchers.IO) { syncIpv6Firewall() }
    }

    /** eMule's IRC chat (off by default). Connects once; after a drop it waits for the user's button. */
    val irc = fr.lillite.partage.ed2k.IrcClient()
    @Volatile private var ircApplied: fr.lillite.partage.ed2k.IrcConfig? = null

    fun ircConfig(): fr.lillite.partage.ed2k.IrcConfig {
        val e = prefs.settings.value.emule
        return fr.lillite.partage.ed2k.IrcConfig(e.ircServer.trim(), e.ircPort.coerceIn(1, 65_535), e.ircTls, e.ircNick.ifBlank { e.nickname }, e.ircChannels, e.ircShowJoins)
    }

    /**
     * eMule's IRC chat follows its settings, the networks, the link and the kill switch. Its own name
     * (DG-49): it was a second applyIrc, and Kotlin always chose the other one, so the chat connected
     * by its button only and stayed connected once switched off. Never waits for the lock of a start.
     */
    fun applyEmuleIrc(force: Boolean = false) {
        scope.launch(Dispatchers.IO) { emuleIrcNow(force) }
    }

    @Synchronized private fun emuleIrcNow(force: Boolean) {
        val reachable = started && link != Link.NONE && killSwitchReason() == null
        if (force || !prefs.settings.value.emule.ircEnabled) ircLeft = false
        if (!prefs.settings.value.emule.ircEnabled || !reachable) {
            if (ircApplied != null) { irc.disconnect(); ircApplied = null }
            return
        }
        val c = ircConfig()
        if (ircLeft || (!force && c == ircApplied)) return
        ircApplied = c
        irc.connect(c) // under the lock: a switch off right after must find it (it only starts a thread)
    }

    /** « Quitter » of the chat: it stays away, link or VPN lost and back included, until asked for again. */
    @Volatile private var ircLeft = false

    fun leaveEmuleIrc() {
        ircLeft = true
        irc.disconnect()
    }

    @Volatile private var webUi: fr.lillite.partage.bittorrent.WebUiServer? = null
    @Volatile var webUiError: String? = null

    /** LE-13: the same as [webUiError], as a kind the page words in the phone's language. */
    @Volatile var webUiProblem: fr.lillite.partage.webui.WebUiProblem? = null
        private set

    /** LE-35: temporary links to finished files, sealed on the disk; each download is logged. */
    val webShares by lazy {
        fr.lillite.partage.bittorrent.web.WebShares(File(context.filesDir, "webui-shares.bin")) { sh, d -> Journal.i("Interface web", "Lien temporaire ${Journal.hidden(sh.name)} téléchargé depuis ${d.address}") }
    }

    /** The web interface's server listens now (RX: read from the server itself, not from the settings). */
    val webUiRunning: Boolean get() = webUi != null

    /** How the web interface's last connections ended (refused, TLS error, served…), for a diagnostic. */
    val webUiConnections: List<String> get() = webUi?.recentConnections.orEmpty()

    /** LE-3: SHA-256 of the certificate served, empty in HTTP or when stopped. */
    val webUiFingerprint: String get() = webUi?.fingerprint.orEmpty()

    /** What the running web interface was started with (any change restarts it). */
    private var webUiKeys = ""

    /** LE-5, LE-8: the web interface's passwords and API keys, sealed by the Keystore. */
    val webUiSecrets by lazy {
        val sealer = KeystoreSealer("partage-webui-secrets")
        fr.lillite.partage.webui.WebUiSecrets(context.filesDir, sealer::seal, sealer::open)
    }

    /** LE-3: the HTTPS certificate (key in the Keystore, or a PKCS#12 file imported). */
    val webUiCert by lazy {
        val sealer = KeystoreSealer("partage-webui-cert")
        fr.lillite.partage.webui.WebUiCert(context.filesDir, sealer::seal, sealer::open)
    }

    /** LE-12: the announce on the local network. */
    val webUiMdns by lazy { fr.lillite.partage.webui.WebUiMdns(context, appVersionName()) }

    private val qbtHooks by lazy {
        fr.lillite.partage.qbt.QbtAppHooks(context, this, webUiSecrets, File(context.filesDir, "qbt-api"), scope, appStartedAt)
    }

    /** The web interface has a password (sealed, LE-8): it can be turned on. */
    val webUiPasswordSet: Boolean get() = webUiSecrets.state.value.let { it.passwordSet || it.password.length >= fr.lillite.partage.bittorrent.web.WebAccess.MIN_PASSWORD }

    /** LE-8: saves the passwords' hashes sealed (an empty field keeps its password), then restarts the interface with them. */
    fun setWebUiPasswords(password: String, guest: String, removeGuest: Boolean = false) {
        webUiSecrets.setPasswords(password, guest, removeGuest)
        applyWebUi()
    }

    /** LE-8: an older settings file still holding the passwords in clear: sealed once, then its fields emptied. */
    private fun migrateWebUiPasswords(s: UserSettings) {
        if (s.webUiPassword.isEmpty() && s.webUiGuestPassword.isEmpty()) return
        if (webUiSecrets.migrate(s.webUiPassword, s.webUiGuestPassword)) {
            prefs.update { it.copy(webUiPassword = "", webUiGuestPassword = "") }
            Journal.i("Interface web", "Mots de passe de l'interface web scellés par le Keystore")
        } else {
            Journal.w("Interface web", "Mots de passe gardés tels quels : le Keystore n'a pas relu ce qu'il a scellé")
        }
    }

    /** Starts, restarts or stops the web interface to match the settings. */
    @Synchronized fun applyWebUi() {
        val s = prefs.settings.value
        migrateWebUiPasswords(s)
        watchWebUiKeys.start()
        val p = webUiPasswordsNow(s)
        val secrets = webUiSecrets.state.value
        val want = s.webUi && started && p.ready
        val cur = webUi
        val totp = if (s.webUiTotp) webUiTotpSecret() else null
        // Code asked but its key unreadable: the interface stays closed rather than open with the password only.
        val totpMissing = s.webUiTotp && totp == null
        val keys = listOf(
            p.password, p.guest, secrets.hash, secrets.guestHash, totp.orEmpty(), s.webUiPort, s.webUiHttps, s.webUiHttpsRedirect, s.webUiAllowed, s.webUiTrusted, s.webUiHosts, s.webUiQbtApi,
            webUiCert.imported, webUiCertVersion,
        ).joinToString("\u0000")
        if (cur != null && (!want || cur.port != s.webUiPort || webUiKeys != keys)) {
            cur.close()
            webUi = null
        }
        webUiKeys = keys
        if (!want) webUiMdns.stop()
        if (want && totpMissing) {
            webUi?.close()
            webUi = null
            webUiProblem = fr.lillite.partage.webui.WebUiProblem.TOTP_KEY
            webUiError = "clé du code à usage unique introuvable : crée une nouvelle clé (Réglages › Outils › Protection)"
            Journal.w("Interface web", "Code à usage unique activé sans clé lisible : interface web fermée")
            return
        }
        if (want && webUi == null) startWebUi(s, p, totp)
    }

    /**
     * PN-7: false when the sealed passwords do not open (Keystore busy, or its key lost): what they ask
     * is not known, so the interface stays closed; said on the page, and tried again later.
     */
    private fun webUiSecretsOpen(s: UserSettings): Boolean {
        if (webUiSecrets.reopen()) {
            if (webUiProblem == fr.lillite.partage.webui.WebUiProblem.SECRETS) webUiProblem = null
            return true
        }
        if (!s.webUi || !started) return false
        if (webUiProblem != fr.lillite.partage.webui.WebUiProblem.SECRETS) Journal.w("Interface web", "Mots de passe scellés illisibles pour l'instant : interface web fermée")
        webUiProblem = fr.lillite.partage.webui.WebUiProblem.SECRETS
        webUiSecretsRetry?.cancel()
        webUiSecretsRetry = scope.launch(Dispatchers.IO) {
            var wait = 60_000L
            while (!webUiSecrets.reopen()) {
                kotlinx.coroutines.delay(wait)
                wait = (wait * 2).coerceAtMost(15 * 60_000L)
            }
            webUiProblem = null
            BackgroundErrors.guarded("Interface web", "réouverture") { applyWebUi() }
        }
        return false
    }

    /** The passwords the interface asks; none (it stays closed) while the sealed file does not open. */
    private fun webUiPasswordsNow(s: UserSettings): WebUiPasswords =
        if (webUiSecretsOpen(s)) WebUiPasswords.of(webUiSecrets.state.value, s) else WebUiPasswords("", "", null, null)

    private var webUiSecretsRetry: kotlinx.coroutines.Job? = null

    /**
     * LE-5: a key made, removed or rotated (app/rotateAPIKey, app/deleteAPIKey) counts at once on the
     * running server, without a restart that would cut every open session.
     */
    private val watchWebUiKeys by lazy {
        scope.launch {
            webUiSecrets.state.map { it.keys }.distinctUntilChanged().collect { BackgroundErrors.guarded("Réseaux", "clés de l'interface web") { refreshWebUiKeys() } }
        }
    }

    // same lock as applyWebUi: a server being started takes the keys of that moment, then every change
    @Synchronized private fun refreshWebUiKeys() {
        webUi?.auth?.let { a -> a.access = a.access.copy(apiKeys = webUiSecrets.apiKeys()) }
    }

    /** Changes when the certificate is renewed or imported: the server restarts on it. */
    @Volatile private var webUiCertVersion = 0

    /** LE-3: a new certificate (the browsers will ask again to trust it). */
    fun renewWebUiCert() {
        webUiCert.renew()
        webUiCertVersion++
        applyWebUi()
    }

    /** LE-3: a PKCS#12 file picked by the user; throws with a clear message when it cannot serve. */
    fun importWebUiCert(p12: ByteArray, password: String) {
        webUiCert.import(p12, password)
        webUiCertVersion++
        applyWebUi()
    }

    fun forgetWebUiCertImport() {
        webUiCert.forgetImport()
        webUiCertVersion++
        applyWebUi()
    }

    /** The passwords the server checks: hashes, or clear values while they could not be migrated. */
    private class WebUiPasswords(
        val password: String,
        val guest: String,
        val hash: fr.lillite.partage.bittorrent.web.PasswordHash?,
        val guestHash: fr.lillite.partage.bittorrent.web.PasswordHash?,
    ) {
        val ready: Boolean get() = hash != null || password.length >= fr.lillite.partage.bittorrent.web.WebAccess.MIN_PASSWORD

        companion object {
            /** Only hashes once migrated; clear values only while a migration could not be written. */
            fun of(secrets: fr.lillite.partage.webui.WebUiSecrets.State, s: UserSettings): WebUiPasswords {
                val hash = secrets.passwordHash()
                return if (hash != null) {
                    WebUiPasswords("", "", hash, secrets.guestPasswordHash())
                } else {
                    WebUiPasswords(secrets.password.ifEmpty { s.webUiPassword }, secrets.guest.ifEmpty { s.webUiGuestPassword }, null, null)
                }
            }
        }
    }

    private fun startWebUi(s: UserSettings, p: WebUiPasswords, totp: String?) {
        webUiError = null
        webUiProblem = null
        // HTTPS asked but its certificate unusable: closed rather than open in plain HTTP
        val tls = if (!s.webUiHttps) {
            null
        } else {
            runCatching { webUiCert.tls(s.webUiHttpsRedirect, ::webUiInetAddresses) }.getOrElse {
                webUiProblem = fr.lillite.partage.webui.WebUiProblem.CERT
                webUiError = "certificat HTTPS illisible : ${it.message ?: it.javaClass.simpleName} (Réglages › Interface web › Renouveler)"
                Journal.e("Interface web", "Certificat HTTPS illisible", it)
                return
            }
        }
        val allowed = fr.lillite.partage.bittorrent.web.Cidr.parseList(s.webUiAllowed).ifEmpty { fr.lillite.partage.bittorrent.web.Cidr.LOCAL }
        webUi = runCatching {
            fr.lillite.partage.bittorrent.WebUiServer(
                torrent, s.webUiPort, p.password, others = listOf(ed2k),
                guestPassword = p.guest.takeIf { it.length >= 8 && it != p.password },
                passwordHash = p.hash,
                guestHash = p.guestHash,
                totpSecret = totp, onLogin = ::onWebLogin,
                tls = tls, apiKeys = webUiSecrets.apiKeys(), allowed = allowed,
                trusted = fr.lillite.partage.bittorrent.web.Cidr.parseList(s.webUiTrusted),
                hosts = s.webUiHosts.lines().map { it.trim() }.filter { it.isNotEmpty() },
                qbt = if (s.webUiQbtApi) fr.lillite.partage.bittorrent.QbtSetup(qbtHooks, File(context.filesDir, "qbt-api")) else null,
                shares = webShares,
                // a browser that refuses the certificate ends its handshake: a warning, not an error
                onError = { what, e -> if (e is java.io.IOException) Journal.w("Interface web", what, e) else Journal.e("Interface web", what, e) },
            )
        }.onFailure {
            webUiProblem = if (it is java.net.BindException) fr.lillite.partage.webui.WebUiProblem.PORT_TAKEN else fr.lillite.partage.webui.WebUiProblem.OTHER
            webUiError = if (it is java.net.BindException) "le port ${s.webUiPort} est déjà pris par une autre appli : choisis-en un autre" else it.message
            Journal.e("Interface web", "Démarrage impossible sur le port ${s.webUiPort}", it)
        }.getOrNull()
        webUi?.let { if (s.webUiMdns) webUiMdns.announce(it.port, it.secure) else webUiMdns.stop() }
    }

    /** The phone's addresses, for the certificate's names (LE-3). */
    private fun webUiInetAddresses(): List<java.net.InetAddress> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
            .flatMap { it.inetAddresses.toList() }.filter { !it.isMulticastAddress }
    }.getOrDefault(emptyList())

    // --- CF-84 : code à usage unique et journal des connexions de l'interface web ---

    private val totpFile get() = File(context.filesDir, "webui-totp.bin")
    private val totpSealer by lazy { KeystoreSealer("partage-webui-totp") }

    /** The authenticator secret, sealed by the Keystore (never in the settings file). */
    fun webUiTotpSecret(): String? = runCatching {
        if (totpFile.exists()) String(totpSealer.open(totpFile.readBytes()), Charsets.US_ASCII) else null
    }.onFailure { Journal.w("Interface web", "Secret du code à usage unique illisible", it) }.getOrNull()

    /** A new secret (the old one stops working): returned to be shown once, as text and QR code. */
    fun newWebUiTotpSecret(): String {
        val secret = fr.lillite.partage.core.security.Totp.newSecret()
        val sealed = totpSealer.seal(secret.toByteArray(Charsets.US_ASCII))
        totpFile.writeAtomically(verify = { new -> check(String(totpSealer.open(new.readBytes()), Charsets.US_ASCII) == secret) { totpFile.name } }) { it.write(sealed) }
        // the new key is written: it is shown whatever the server does next
        runCatching { applyWebUi() }.onFailure { Journal.w("Interface web", "Nouvelle clé non prise en compte tout de suite", it) }
        return secret
    }

    private val loginFile get() = File(context.filesDir, "connexions-web.txt")
    val webLogins = fr.lillite.partage.core.security.LoginLog().also { log ->
        runCatching { fr.lillite.partage.core.security.PrivateStore.readLines(loginFile).let(log::load) }
    }
    private val _webLoginCount = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Changes at each attempt, so the log on screen follows. */
    val webLoginCount: StateFlow<Int> = _webLoginCount
    private val webFailures = java.util.concurrent.atomic.AtomicInteger()
    /** One writer for the login log: writes and « Vider » never cross. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val loginWriter = Dispatchers.IO.limitedParallelism(1)

    private fun onWebLogin(e: fr.lillite.partage.core.security.LoginEvent) {
        webLogins.add(e)
        _webLoginCount.value++
        scope.launch(loginWriter) {
            runCatching { fr.lillite.partage.core.security.PrivateStore.writeText(loginFile, webLogins.lines().joinToString("\n")) }
        }
        val failuresInARow = if (e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.OK) { webFailures.set(0); 0 } else webFailures.incrementAndGet()
        // LE-46: told by Telegram or e-mail too, when chosen (a success, a lockout, the 3rd failure in a row)
        if (e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.OK || e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.LOCKED || failuresInARow == 3) {
            fr.lillite.partage.notify.RemoteNotify.post(
                fr.lillite.partage.search.notify.NotifyEvent(
                    fr.lillite.partage.search.notify.NotifyKind.WEB_LOGIN,
                    detail = (if (e.guest) fr.lillite.partage.core.i18n.Texts.get("search.notify.guest") + ", " else "") + e.outcome.label + ", " + e.address,
                ),
            )
        }
        if (!prefs.settings.value.webUiLoginAlert) return
        // Alert on each success, and on failures from the 3rd in a row (someone is guessing).
        val alert = e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.OK || failuresInARow == 3 ||
            e.outcome == fr.lillite.partage.core.security.LoginEvent.Outcome.LOCKED
        if (!alert) return
        runCatching {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            nm.createNotificationChannel(android.app.NotificationChannel("securite", appText(R.string.zf_canal_securite), android.app.NotificationManager.IMPORTANCE_HIGH))
            val text = appText(if (e.guest) R.string.zf_connexion_invite else R.string.zf_connexion, e.outcome.label, e.address)
            nm.notify(WEB_LOGIN_NOTIFY_ID, androidx.core.app.NotificationCompat.Builder(context, "securite")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle(appText(R.string.zf_interface_web))
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(android.app.PendingIntent.getActivity(context, 0,
                    android.content.Intent(context, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE))
                .build())
        }
    }

    fun clearWebLogins() {
        webLogins.clear(); _webLoginCount.value++
        scope.launch(loginWriter) { loginFile.delete() }
    }

    /** Addresses where the web interface answers, for the settings screen. */
    fun webUiAddresses(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
            .map { (if (prefs.settings.value.webUiHttps) "https://" else "http://") + it.hostAddress + ":" + prefs.settings.value.webUiPort }
    }.getOrDefault(emptyList())

    /** The user's BitTorrent settings; on first launch, the profile that suits this phone. */
    fun btSettings(): BtSettings {
        // RS-92: the presets follow this phone's measured safe number of active torrents (set at the app's
        // start, before the settings are read; here again for a caller that came first)
        if (ActiveLimits.phone == null) ActiveLimits.phone = ActiveLimits.Phone(totalRam(), ActiveLimits.fdLimit())
        // RS-41: « Chercher partout » is on from the start, whatever profile suits the phone
        val saved = prefs.settings.value.bt ?: run {
            val preset = BtSettings.preset(BtProfile.recommended(totalRam())).copy(activeRev = ActiveLimits.ACTIVE_REV, connectRev = BtSettings.CONNECT_REV)
            // a real new install only: settings imported or reset without BitTorrent keep their own sources
            prefs.update { s ->
                when {
                    s.bt != null -> s
                    s.everywherePending -> fr.lillite.partage.networks.SearchEverywhere.firstLaunch(s, preset).copy(everywherePending = false)
                    else -> s.copy(bt = preset)
                }
            }
            return prefs.settings.value.bt ?: preset
        }
        return saved.withMeasuredActive().withFasterConnects().also { moved ->
            if (moved != saved) prefs.update { it.copy(bt = it.bt?.withMeasuredActive()?.withFasterConnects()) }
        }
    }

    /** Memory of the phone in bytes (0 when Android does not say), for the presets and the RS-92 warning. */
    fun totalRam(): Long = runCatching {
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
    }.getOrDefault(0L)

    /**
     * New files seen on every network the phone is on (the live feed): torrents our DHT crawler
     * adds, files other eMule clients publish at our Kad node, and the sites' latest uploads.
     */
    val feed = fr.lillite.partage.core.LiveFeed(paces = File(context.filesDir, "direct-comptes.json"))

    init {
        scope.launch { feed.pump() }
        // RS-80: a torrent first seen on a public site, feed or shared index says so.
        torrent.onDhtFound = { e ->
            val from = if (torrent.foundElsewhere(e.hash)) "DHT (vu sur un site, un flux ou un index partagé)" else "DHT"
            e.toHit(from)?.let { feed.offer(fr.lillite.partage.core.FeedOrigin.DHT, it) }
        }
        // RS-79: never a private or banned torrent's name in the feeds, even shown before its metadata.
        torrent.onDhtRemoved = { h ->
            val key = "btih:$h"
            feed.remove(key)
            scope.launch(Dispatchers.IO) { runCatching { flux.store.remove(fr.lillite.partage.core.feed.FeedItem.keyOf("", 0, infoHash = h)) } }
        }
        ed2k.onKadPublished = { feed.offer(fr.lillite.partage.core.FeedOrigin.KAD, it) }
        // RS-73, RS-75: what Kad and the servers answer (searches, harvest, names found by notes)
        ed2k.onKadSeen = { feed.offer(fr.lillite.partage.core.FeedOrigin.KAD, it) }
        ed2k.onServerSeen = { feed.offer(fr.lillite.partage.core.FeedOrigin.ED2K, it) }
    }

    /** What the feed asks for its latest files while on screen: the sources enabled for searching. */
    fun feedSources(): List<fr.lillite.partage.core.RecentSource> {
        val s = prefs.settings.value
        val list = mutableListOf<fr.lillite.partage.core.RecentSource>()
        if (s.internetArchive) list += InternetArchiveSource()
        if (s.bittorrent) list += sites.sources().filter { it.name !in s.disabledSources }.filterIsInstance<fr.lillite.partage.core.RecentSource>()
        val tubes = s.indexers.filter { it.enabled && it.kind == "peertube" }
        tubes.forEach { list += fr.lillite.partage.search.PeerTubeSource(it.name, it.url.trimEnd('/')) }
        // DG-32: Sepia Search has no list of latest videos; without a server added, the PeerTube
        // feed reads Framatube's (its own videos and the servers it follows) instead of nothing.
        if (tubes.isEmpty() && s.peertube) list += fr.lillite.partage.search.PeerTubeSource(fr.lillite.partage.search.FluxRecommandes.PEERTUBE_NAME, fr.lillite.partage.search.FluxRecommandes.PEERTUBE_URL)
        // RS-42: each Torznab indexer of the user (Jackett, Prowlarr, bitmagnet) gives its latest
        // uploads too; never one reached through I2P, which the feed would ask in the clear
        if (s.bittorrent) {
            // nor Jackett's « all » indexer, which asks every tracker behind it at once
            s.indexers.filter { it.enabled && it.kind !in NOT_TORZNAB && !fr.lillite.partage.search.I2pSites.isI2pUrl(it.url) && !jackettAll(it.url) }
                .forEach { list += torznabOf(it) }
        }
        return list
    }

    /**
     * A Torznab indexer of the user. bitmagnet answers under /torznab (pages through offset); it
     * is the user's own DHT crawler, public: its latest uploads are the sites' (RS-42). Any other
     * may front private trackers: the sites with an account.
     */
    private fun torznabOf(it: Indexer): TorznabSource = if (it.kind == "bitmagnet") {
        TorznabSource(
            it.name, it.url.trimEnd('/').removeSuffix("/torznab/api").removeSuffix("/torznab") + "/torznab/api", it.apiKey,
            feedOrigin = fr.lillite.partage.core.FeedOrigin.SITES,
        )
    } else {
        TorznabSource(it.name, it.url, it.apiKey)
    }

    /**
     * Sources for one search. [emule] and [bittorrent] are the network selector; [mode] picks the
     * eMule search ("all", "server", "global", "kad"). A hash or ed2k link asks Kad for that file
     * only; a related search (related::md4) goes to the servers only.
     */
    fun searchSources(
        query: fr.lillite.partage.core.SearchQuery? = null,
        emule: Boolean = prefs.settings.value.searchEmule,
        bittorrent: Boolean = prefs.settings.value.searchBittorrent,
        mode: String = prefs.settings.value.emuleSearchMode,
        i2p: Boolean = bittorrent && prefs.settings.value.searchI2p,
        /** RS-26: filled with the names of the sources reached over I2P (their hashes are never counted). */
        i2pNames: MutableSet<String>? = null,
    ): List<SearchSource> {
        val s = prefs.settings.value
        val text = query?.text.orEmpty()
        if (query != null && Ed2kEngine.hashTarget(text) != null) return if (s.ed2k && s.kad) listOf(ed2k.hashSearch) else emptyList()
        if (query != null && Ed2kEngine.isRelated(text)) {
            return if (!s.ed2k) emptyList() else listOfNotNull(ed2k.serverSearch, ed2k.globalSearch.takeIf { s.emule.globalSearch || mode == "global" })
        }
        val list = mutableListOf<SearchSource>()
        if (emule && s.ed2k) {
            if (mode == "all" || mode == "server") list += ed2k.serverSearch
            if ((mode == "all" && s.emule.globalSearch) || mode == "global") list += ed2k.globalSearch
            if ((mode == "all" || mode == "kad") && s.kad) list += ed2k.kadSearch
            ed2k.localIndex.enabled = s.emule.localIndex
            if ((mode == "all" || mode == "kad") && s.emule.localIndex) list += ed2k.localIndexSearch
        }
        if (bittorrent || i2p) {
            val web = mutableListOf<Pair<SearchSource, Boolean>>()
            searchWebSources(s, bittorrent, web)
            // LD-41: the sites on I2P follow the I2P chip (searches run by the app itself: with
            // BitTorrent, as before), the others the BitTorrent one
            list += web.filter { (_, onI2p) -> if (onI2p) i2p else bittorrent }.map { it.first }
            i2pNames?.addAll(web.filter { it.second }.map { it.first.name })
        }
        return list
    }

    /** LD-41: whether a « .i2p » site can be reached now, and how many enabled search sites are on I2P. */
    fun i2pSearchState(): I2pSearchState {
        val s = prefs.settings.value
        // counted again only when what decides it changes (or once a minute, for a definition file
        // replaced in place or the Python extension installed): the screen asks every 5 s, and building every source each time cost
        // the work of a search setup for one number
        val key = listOf(s, sites.state.value, qbt.plugins.value)
        val now = android.os.SystemClock.elapsedRealtime()
        val cached = i2pCount
        val count = if (cached != null && cached.first == key && now - cached.second < i2pCountMs) cached.third else {
            val web = mutableListOf<Pair<SearchSource, Boolean>>()
            runCatching { searchWebSources(s, false, web) }
            web.count { it.second }.also { i2pCount = Triple(key, now, it) }
        }
        // the built-in router's progress only: another I2P app given as proxy says nothing of its own
        val progress = if (count == 0 || s.i2pHttpProxy.isNotBlank()) null else fr.lillite.partage.networks.I2pProgress.text(i2pRouterState())
        return I2pSearchState(i2pHttpProxy() != null, count, progress)
    }

    /** The search's I2P sites ([count]), whether a router's proxy is there, and the built-in router's [progress] while it is not ready. */
    data class I2pSearchState(val reachable: Boolean, val count: Int, val progress: String?)

    @Volatile private var i2pCount: Triple<List<Any?>, Long, Int>? = null

    /**
     * LD-41: the HTTP proxy of the I2P router for « .i2p » sites: the user's own (another I2P app,
     * a router on the network), else the built-in router while it runs, else port 4444 (the
     * standard one of I2P and i2pd) of the I2P app given as BitTorrent's I2P proxy; null: none.
     */
    fun i2pHttpProxy(): java.net.InetSocketAddress? {
        val manual = prefs.settings.value.i2pHttpProxy.trim()
        if (manual.isNotEmpty()) return fr.lillite.partage.search.I2pSites.parseProxy(manual)
        val bt = btSettings()
        return when {
            i2pConnection != null && i2pBinder != null -> fr.lillite.partage.search.I2pSites.parseProxy("127.0.0.1:" + fr.lillite.partage.i2p.I2pConfig().httpProxyPort)
            prefs.settings.value.bittorrent && bt.proxyType == fr.lillite.partage.bittorrent.ProxyType.I2P && bt.proxyHost.isNotBlank() ->
                fr.lillite.partage.search.I2pSites.parseProxy(bt.proxyHost.trim() + ":" + fr.lillite.partage.search.I2pSites.HTTP_PROXY_PORT)
            else -> null
        }
    }

    /**
     * LE-23: the app's search as the qBittorrent API runs it: the sources of the Recherche tab, or
     * only those [names] (a source switched off in the app included, when a client names it).
     */
    fun qbtSearch(q: fr.lillite.partage.core.SearchQuery, names: Set<String>?): kotlinx.coroutines.flow.Flow<fr.lillite.partage.core.SearchSnapshot> {
        val s = prefs.settings.value
        val on = searchSources(q, emule = s.searchEmule, bittorrent = true)
        // a named source is searched only when it is on in the app, with the same I2P and VPN routing (PP-08)
        val list = if (names == null) on else searchSources(q, emule = true, bittorrent = true).filter { it.name in names }
        // no counting for a remote control's search: its client reads the result list once
        return UnifiedSearch(list, inspector = searchInspector, blockedWords = s.blockedWords, hideFakes = s.hideFakes, carefulTitles = s.carefulTitles).run(q)
    }

    /** LE-23: every search source a client may name, with whether it is on in the app. */
    fun qbtSearchSources(): List<Pair<SearchSource, Boolean>> {
        val s = prefs.settings.value
        val on = searchSources(null, emule = true, bittorrent = true, mode = "all", i2p = true)
        return on.map { it to true } + namedSearchSources().filter { n -> on.none { it.name == n.name } }.map { it to (it.name !in s.disabledSources) }
    }

    private fun namedSearchSources(): List<SearchSource> = sites.sources() + publicSources() + qbt.sources() + seedboxSearchSources()

    /**
     * RS-19: each qBittorrent seedbox of the user searches with its own plugins (switched off
     * one by one like any source, by its name « qBittorrent (seedbox) »).
     */
    private fun seedboxSearchSources(): List<SearchSource> =
        (context.applicationContext as? PartageApp)?.seedboxes?.list?.value.orEmpty()
            .mapNotNull { c -> runCatching { fr.lillite.partage.search.seedbox.SeedboxSearchSource.of(c) }.getOrNull() }

    /**
     * The search sites (not the eMule ones) of one search, each with whether it is on I2P (LD-41,
     * decided from its own address as it is built): [bittorrent] adds the network's own sources.
     */
    private fun searchWebSources(s: UserSettings, bittorrent: Boolean, list: MutableList<Pair<SearchSource, Boolean>>) {
        if (bittorrent) mutableListOf<SearchSource>().also { bittorrentOwnSources(s, it) }.forEach { list += it to false }
        if (s.bittorrent) sites.sources().filter { it.name !in s.disabledSources }.forEach { list += it to fr.lillite.partage.search.I2pSites.onI2p(it) { null } }
        qbtSources(s, list)
        s.indexers.filter { it.enabled }.forEach {
            list += when (it.kind) {
                // RS-26: a feed or a page the user added may be a private site's: never counted publicly
                "rss" -> RssSearchSource(it.name, it.url, countable = false)
                "peertube" -> fr.lillite.partage.search.PeerTubeSource(it.name, it.url.trimEnd('/'))
                "page" -> fr.lillite.partage.search.MagnetPageSource(it.name, it.url, pages = if (it.url.contains("{p}")) 2 else 1, countable = false)
                else -> torznabOf(it)
            } to fr.lillite.partage.search.I2pSites.isI2pUrl(it.url)
        }
    }

    /** LD-39: each enabled qBittorrent plugin is one more site; one of a « .i2p » site follows the I2P chip. */
    private fun qbtSources(s: UserSettings, list: MutableList<Pair<SearchSource, Boolean>>) {
        if (!s.bittorrent) return
        qbt.sources().filter { it.name !in s.disabledSources }.forEach { list += it to fr.lillite.partage.search.I2pSites.isI2pUrl(it.plugin.site) }
        // RS-19: the plugins installed on the user's qBittorrent seedbox, searched there
        seedboxSearchSources().filter { it.name !in s.disabledSources }.forEach { list += it to false }
    }

    /** The BitTorrent search's own sources: archives, PeerTube, public sites, our DHT index, other users' indexes. */
    private fun bittorrentOwnSources(s: UserSettings, list: MutableList<SearchSource>) {
        if (s.internetArchive) list += InternetArchiveSource()
        if (s.peertube) list += fr.lillite.partage.search.PeerTubeSource()
        if (!s.bittorrent) return
        list += publicSources().filter { it.name !in s.disabledSources }
        // LH-7: Tribler's decentralised search, while its node runs
        if (btSettings().tribler && "Tribler" !in s.disabledSources) list += fr.lillite.partage.tribler.TriblerSearchSource { tribler.current() }
        if (torrent.dhtIndex.size > 0) list += fr.lillite.partage.bittorrent.DhtIndexSource(torrent.dhtIndex) { torrent.scrapeSoon(it) }
        if (s.ed2k && ed2k.indexPeers().isNotEmpty()) {
            // RS-31: what other users share joins our index too, once its metadata is read from the swarm (hashes only).
            list += fr.lillite.partage.core.RemoteIndexSource(peers = { ed2k.indexPeers() }, onSeen = { es ->
                scope.launch(Dispatchers.IO) { runCatching { torrent.noteSeen(es.map { Triple(it.hash, null, 0L) }) } }
            })
        }
    }

    /** Files finished here, kept after they are deleted (CF-38); never in a diagnostic. */
    val downloadLog by lazy { fr.lillite.partage.core.search.DownloadLog(File(context.filesDir, "telechargements-termines.tsv")) }

    /** [presentInspector], plus « Supprimé depuis » for a file finished here before and gone (CF-38). */
    val searchInspector: fr.lillite.partage.core.HitInspector get() = downloadLog.inspector(presentInspector).let { base ->
        fr.lillite.partage.core.HitInspector { links ->
            noteSeenHits(links)
            base.inspect(links)
        }
    }

    /**
     * RS-56: the torrents a search finds on public sites join the DHT index (their metadata is
     * read from the swarm; the name and size are kept in case it cannot be). Never a private
     * site's, never a magnet with a private tracker.
     */
    private fun noteSeenHits(links: List<fr.lillite.partage.core.SearchHit>) {
        val public = publicOrigins()
        links.filter { it.network == fr.lillite.partage.core.NetworkId.BITTORRENT && it.origin in public && !hasPrivateTracker(it.link) }
            .forEach { h -> (h.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.let { seenBatch.add(Triple(it.hex, h.title, h.size)) } }
        // One pass every 2 s for all the hits of a search, off the search's thread.
        if (seenBatch.isNotEmpty() && seenFlushing.compareAndSet(false, true)) {
            scope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(2_000)
                seenFlushing.set(false)
                val batch = generateSequence { seenBatch.poll() }.take(SEEN_BATCH_MAX).toList().distinctBy { it.first }
                seenBatch.clear()
                runCatching { torrent.noteSeen(batch) }
            }
        }
    }

    private val seenBatch = java.util.concurrent.ConcurrentLinkedQueue<Triple<String, String?, Long>>()
    private val seenFlushing = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile private var publicOriginsCache: Pair<Long, Set<String>> = 0L to emptySet()

    /** RS-56: names of the search sources that are public sites (no account, no private tracker), read once a minute. */
    private fun publicOrigins(): Set<String> {
        val (at, names) = publicOriginsCache
        if (System.currentTimeMillis() - at < 60_000) return names
        val fresh = runCatching {
            publicSources().map { it.name }.toSet() +
                sites.sources().filterIsInstance<fr.lillite.partage.search.cardigann.CardigannSource>().filter { !it.careful }.map { it.name }
        }.getOrDefault(names)
        publicOriginsCache = System.currentTimeMillis() to fresh
        return fresh
    }

    /**
     * RS-88: a copy of a result known to be public (a public site, the DHT index, the directory,
     * no private tracker in its magnet): only such copies are put together (CopyLinks).
     */
    fun isPublicCopy(h: fr.lillite.partage.core.SearchHit): Boolean {
        val known = h.origin in publicOrigins() || h.origin == fr.lillite.partage.bittorrent.DhtIndexSource.NAME || "Partage P2P" in h.origin
        return known && !hasPrivateTracker(h.link)
    }

    private fun hasPrivateTracker(link: String): Boolean {
        if (!link.startsWith("magnet:", ignoreCase = true)) return false
        val trs = link.substringAfter('?').split('&').filter { it.startsWith("tr=", ignoreCase = true) }
            .mapNotNull { runCatching { java.net.URLDecoder.decode(it.substring(3), "UTF-8") }.getOrNull() }
        return fr.lillite.partage.core.PrivateTrackers.isPrivate(false, trs)
    }

    /** Shared, downloading, downloaded or fake (eMule), and torrents we already have. */
    private val presentInspector = fr.lillite.partage.core.HitInspector { links ->
        // public trackers of the magnets found (tested before any use)
        runCatching { torrent.harvestLinks(links.map { it.link }) }
        val e = runCatching { ed2k.searchInspector.inspect(links) }.getOrDefault(fr.lillite.partage.core.HitCheck())
        val ids = links.mapNotNull { (it.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.hex }.toSet()
        if (ids.isEmpty()) return@HitInspector e
        val have = torrent.torrents.value.filter { it.id.lowercase() in ids }
        val marks = have.map {
            when (it.state) {
                fr.lillite.partage.core.TransferState.SEEDING, fr.lillite.partage.core.TransferState.FINISHED -> fr.lillite.partage.core.HitMark.DOWNLOADED
                else -> fr.lillite.partage.core.HitMark.DOWNLOADING
            }
        }.toSet()
        e + fr.lillite.partage.core.HitCheck(marks)
    }

    fun search(
        query: fr.lillite.partage.core.SearchQuery? = null,
        emule: Boolean = prefs.settings.value.searchEmule,
        bittorrent: Boolean = prefs.settings.value.searchBittorrent,
        mode: String = prefs.settings.value.emuleSearchMode,
        i2p: Boolean = bittorrent && prefs.settings.value.searchI2p,
        /** RS-26, RS-27: the sources of the results without any are counted (the search screen only). */
        count: Boolean = false,
    ): UnifiedSearch {
        val s = prefs.settings.value
        val onI2p = HashSet<String>()
        val sources = searchSources(query, emule, bittorrent, mode, i2p, onI2p)
        return UnifiedSearch(
            sources, inspector = searchInspector, blockedWords = s.blockedWords, hideFakes = s.hideFakes,
            carefulTitles = s.carefulTitles, parallel = cpuParallel(sources.size),
            counter = sourceCounter(bittorrent).takeIf { count }, notCountable = onI2p,
        )
    }

    /** RS-26, RS-27: the counter of the sources of the results without any, when the setting is on and BitTorrent searched. */
    private fun sourceCounter(bittorrent: Boolean): fr.lillite.partage.core.SourceCounter? =
        torrent.searchSourceCounter.takeIf { bittorrent && prefs.settings.value.countSearchSources }
            // read at each round: a change of the setting reaches the searches already open
            ?.also { c -> c.dhtOn = { prefs.settings.value.countSearchSourcesDht } }

    /**
     * A message (ED-67, CF-5): one notification per conversation, shown as a conversation by
     * Android, with "Répondre" (answer without opening the app) and "Marquer comme lu"; a tap
     * opens that conversation. The app icon's badge counts the unread messages (CF-6).
     */
    fun notifyMessage(c: fr.lillite.partage.ed2k.Conversation, text: String) = runCatching {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("messages", appText(R.string.zf_canal_messages), android.app.NotificationManager.IMPORTANCE_HIGH))
        val id = MessageActions.notificationId(c.key)
        val me = androidx.core.app.Person.Builder().setName(appText(R.string.zf_moi)).build()
        val them = androidx.core.app.Person.Builder().setName(c.name).setKey(c.key).build()
        val style = androidx.core.app.NotificationCompat.MessagingStyle(me).setConversationTitle(if (c.room) c.name else null).setGroupConversation(c.room)
        c.messages.takeLast(8).forEach { m ->
            val who = if (!m.incoming) null else if (c.room) androidx.core.app.Person.Builder().setName(m.from.ifBlank { "?" }).build() else them
            val body = m.text.ifEmpty { m.attachments.joinToString { appText(R.string.zf_piece_jointe, it.name) } }
            style.addMessage(if (prefs.settings.value.discreetMessages) appText(R.string.zf_nouveau_message) else body, m.time, who)
        }
        val shownText = if (prefs.settings.value.discreetMessages) appText(R.string.zf_nouveau_message) else text
        if (c.messages.isEmpty()) style.addMessage(shownText, System.currentTimeMillis(), them)
        val open = android.content.Intent(context, MainActivity::class.java)
            .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MessageActions.EXTRA_CHAT, c.key)
        val pi = android.app.PendingIntent.getActivity(context, id, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val reply = androidx.core.app.RemoteInput.Builder(MessageActions.KEY_REPLY).setLabel(appText(R.string.zf_repondre)).build()
        val replyPi = android.app.PendingIntent.getBroadcast(
            context, id, MessageActions.intent(context, MessageActions.ACTION_REPLY, c.key),
            android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val readPi = android.app.PendingIntent.getBroadcast(
            context, id + 1, MessageActions.intent(context, MessageActions.ACTION_READ, c.key),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val shortcut = MessageActions.pushShortcut(context, c)
        val unread = ed2k.community.conversations.value.sumOf { it.unread }
        val b = androidx.core.app.NotificationCompat.Builder(context, "messages")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(c.name)
            .setContentText(shownText)
            .setStyle(style)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_MESSAGE)
            .setNumber(unread)
            .setVisibility(if (prefs.settings.value.discreetMessages) androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE else androidx.core.app.NotificationCompat.VISIBILITY_PUBLIC)
        // CF-78: with the app lock on, answering happens in the app, after the unlock.
        if (prefs.settings.value.appLock == "OFF") b.addAction(androidx.core.app.NotificationCompat.Action.Builder(0, appText(R.string.zf_repondre), replyPi).addRemoteInput(reply).setAllowGeneratedReplies(true)
                .setSemanticAction(androidx.core.app.NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build())
        b.addAction(androidx.core.app.NotificationCompat.Action.Builder(0, appText(R.string.zf_marquer_lu), readPi)
                .setSemanticAction(androidx.core.app.NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build())
            .setContentIntent(pi).setAutoCancel(true)
        if (shortcut != null) b.setShortcutId(shortcut)
        QuietHours.apply(context, prefs.settings.value, b, "message(s)")
        nm.notify(id, b.build())
    }

    /** A friend came online (CF-21) or shares new files (CF-22). */
    private fun notifyFriend(title: String, text: String, key: String) = runCatching {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("amis", appText(R.string.zf_canal_amis), android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.content.Intent(context, MainActivity::class.java)
            .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = android.app.PendingIntent.getActivity(context, 4300, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(7000 + (key.hashCode() and 0x3FF), QuietHours.apply(context, prefs.settings.value, androidx.core.app.NotificationCompat.Builder(context, "amis")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title).setContentText(text)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true), "ami(s) connecté(s)").build())
    }

    /** Once a day, when asked: how many messages the filters held (CF-17). */
    private fun spamDigest() {
        val s = prefs.settings.value.emule
        if (!s.spamDigest) return
        val sp = context.getSharedPreferences("messagerie", android.content.Context.MODE_PRIVATE)
        val last = sp.getLong("resume-spam", 0)
        val now = System.currentTimeMillis()
        if (!Due.passed(last, 24 * 3600_000L, now)) return
        val n = ed2k.community.spam.value.count { it.time > last && it.reason != fr.lillite.partage.ed2k.Community.REASON_CAPTCHA_WAIT }
        sp.edit { putLong("resume-spam", now) }
        if (last == 0L || n == 0) return
        notifyFriend(appText(R.string.zf_dossier_spam), appPlural(R.plurals.zf_spam_retenus, n), "spam")
    }

    init {
        ed2k.community.onMessage = { c, t -> notifyMessage(c, t) }
        ed2k.community.onFriendOnline = { f -> notifyFriend(appText(R.string.zf_ami_en_ligne, f.shown), appText(R.string.zf_ami_connecte), f.key) }
        ed2k.community.onFriendFiles = { f, l ->
            notifyFriend(appPlural(R.plurals.zf_ami_fichiers, l.size, f.shown, l.size), l.take(8).joinToString("\n") { it.name }, "fichiers" + f.key)
        }
        scope.launch { while (true) { runCatching { spamDigest() }; kotlinx.coroutines.delay(3600_000L) } }
        scope.launch { ed2k.events.collect { BackgroundErrors.guarded("eMule", "notification") { notifyEvent(it) } } }
    }

    /** eMule events worth a notification (ED-72), each behind its own switch: its title and its text. */
    private fun eventText(e: fr.lillite.partage.ed2k.Ed2kEvent): Pair<String, String>? {
        val s = prefs.settings.value.emule
        return when (e) {
            is fr.lillite.partage.ed2k.Ed2kEvent.Finished -> (appText(if (e.warnings.isEmpty()) R.string.zf_dl_termine else R.string.zf_dl_termine_verifier) to (e.name + e.warnings.joinToString("") { "\n⚠ $it" }))
                .takeIf { s.notifyFinished }

            fr.lillite.partage.ed2k.Ed2kEvent.HighIdLost -> (appText(R.string.zf_id_basse) to appText(R.string.zf_id_basse_texte)).takeIf { s.notifyHighIdLost }

            is fr.lillite.partage.ed2k.Ed2kEvent.ServerLost -> (appText(R.string.zf_serveur_perdu) to appText(R.string.zf_serveur_perdu_texte, e.name)).takeIf { s.notifyServerLost }

            is fr.lillite.partage.ed2k.Ed2kEvent.DiskLow -> (appText(R.string.zf_espace_plein) to appText(R.string.zf_espace_plein_texte, fr.lillite.partage.core.Format.size(e.freeBytes)))
                .takeIf { s.notifyDiskLow }

            is fr.lillite.partage.ed2k.Ed2kEvent.NoRoom -> (
                appText(R.string.panne_pas_de_place) to
                    appText(R.string.panne_pas_de_place_texte, e.name, fr.lillite.partage.core.Format.size(e.size), fr.lillite.partage.core.Format.size(e.freeBytes))
                ).takeIf { s.notifyDiskLow }
        }
    }

    private fun notifyEvent(e: fr.lillite.partage.ed2k.Ed2kEvent) {
        val (title, text) = eventText(e) ?: return
        runCatching {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            nm.createNotificationChannel(android.app.NotificationChannel("emule", appText(R.string.zf_canal_emule), android.app.NotificationManager.IMPORTANCE_DEFAULT))
            val open = android.content.Intent(context, MainActivity::class.java).setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = android.app.PendingIntent.getActivity(context, 4200, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val id = when (e) { is fr.lillite.partage.ed2k.Ed2kEvent.Finished -> 6000 + (e.name.hashCode() and 0x3FF); else -> 5900 + e.javaClass.simpleName.length }
            val b = androidx.core.app.NotificationCompat.Builder(context, "emule")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title).setContentText(text)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true)
            // CF-71: in discreet mode the lock screen does not show the file name.
            if (prefs.settings.value.privateLockScreen) b.setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(androidx.core.app.NotificationCompat.Builder(context, "emule").setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(title).build())
            QuietHours.apply(context, prefs.settings.value, b, "événement(s) eMule")
            nm.notify(id, b.build())
        }
    }

    /** The searches typed (files and works), on the phone only; off when the user asks. */
    val searchHistory = fr.lillite.partage.core.SearchHistory(File(context.filesDir, "historique-recherches.tsv"))

    /** RS-37: what each source of the search did (« Où je cherche »), names only. */
    val searchReach = fr.lillite.partage.core.SearchReach(File(context.filesDir, "ou-je-cherche.json"))

    /** OA-33/OA-34: the recent searches of « Rechercher partout », in their own private file (never in the settings). */
    val findRecent = fr.lillite.partage.core.find.FindRecentList(File(context.filesDir, "recherches-partout.txt"))

    /** OA-70, OA-71: the pinned pages and settings, and those opened last (private files, in the full backup). */
    val pins = fr.lillite.partage.core.find.FindEntryList(File(context.filesDir, "epingles.txt"), fr.lillite.partage.core.find.FindPins.PIN_MAX)
    val recentPages = fr.lillite.partage.core.find.FindEntryList(File(context.filesDir, "pages-recentes.txt"), fr.lillite.partage.core.find.FindPins.RECENT_MAX)

    init {
        // Right away (a search at start-up), then at each change.
        searchHistory.enabled = !prefs.settings.value.searchHistoryOff
        scope.launch { prefs.settings.collect { searchHistory.enabled = !it.searchHistoryOff } }
    }

    /** Saved searches (ED-24), checked in the background; an alert lists the new results. */
    val savedSearches = SavedSearches(context, File(context.filesDir, "recherches.json"))

    /** The wishlist and the followed series (CF-43, CF-44). */
    val wishes by lazy { fr.lillite.partage.wishes.Wishes(context, context.filesDir) }

    /**
     * Which sources may start a download by themselves (CF-43): never a site where the user has an
     * account (private and semi-private trackers, native trackers, any definition with a login),
     * nor an indexer the user added (it may be private), PeerTube servers included. Public sites,
     * DHT, eMule, Internet Archive: yes. An allow-list: the wish searches ask only these sources.
     */
    private fun autoSource(src: SearchSource, denied: Set<String>): Boolean = when {
        src.name.lowercase() in denied -> false
        src is fr.lillite.partage.search.cardigann.CardigannSource -> src.definition.type == "public" && src.definition.login == null
        else -> true
    }

    /** Names never allowed to download by themselves: every site with an account, every indexer the user added. */
    private fun autoDenied(): Set<String> =
        (sites.sites().filter { it.needsAccount }.map { it.name } + fr.lillite.partage.search.trackers.NativeTrackers.ALL.map { it.name } +
            prefs.settings.value.indexers.map { it.name }).map { it.lowercase() }.toSet()

    /** A wish search: only the sources allowed to download by themselves are asked (no automated traffic on accounts). */
    private fun wishSearch(q: fr.lillite.partage.core.SearchQuery, emule: Boolean, bt: Boolean, denied: Set<String>): UnifiedSearch {
        val s = prefs.settings.value
        val sources = searchSources(q, emule, bt, "all").filter { autoSource(it, denied) }
        return UnifiedSearch(
            sources, inspector = searchInspector, blockedWords = s.blockedWords, hideFakes = s.hideFakes, carefulTitles = s.carefulTitles,
            parallel = cpuParallel(sources.size),
        )
    }

    /** PF-I5: sources asked at once by a search while the processor is limited (0 = all). */
    private fun cpuParallel(sources: Int): Int = cpuOverlay.searchShare.let { if (it >= 1.0) 0 else fr.lillite.partage.core.cpu.scaled(sources, it) }

    /** A result's link as the engines take it: details pages and links needing the site's cookies read first. */
    suspend fun downloadResult(link: String): String {
        if (!fr.lillite.partage.search.SearchDownloads.handles(link)) return download(link)
        return when (val r = fr.lillite.partage.search.SearchDownloads.resolve(link)) {
            is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> download(r.uri)
            is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> addTorrentFile(r.bytes)
        }
    }

    /** Searches the wishes and the aired episodes that are due; returns the titles downloaded. */
    suspend fun checkWishes(force: Boolean = false): List<String>? {
        if (!wishes.hasWork()) return emptyList()
        val denied = autoDenied()
        val tvmaze = fr.lillite.partage.search.media.TvMazeDb()
        return wishes.check(
            force = force,
            hours = prefs.settings.value.wishHours,
            search = { q, emule, bt -> wishSearch(q, emule, bt, denied) },
            // second lock on the result itself: a link whose origin is a denied name is never taken
            autoAllowed = { origin -> origin.lowercase() !in denied },
            download = { link -> downloadResult(link) },
            episodes = { id -> tvmaze.episodes(id) },
        )
    }

    /** Runs the saved searches that are due; returns how many new results were found. */
    suspend fun checkSavedSearches(force: Boolean = false): Int =
        savedSearches.check(force, prefs.settings.value.savedSearchHours) { q, emule, bt -> search(q, emule, bt, "all") }

    /**
     * Sites searched through Cardigann definitions (Prowlarr, Jackett, ours), and the accesses the
     * user opened in the app's page (cookies sealed with a Keystore key; kept in memory only when
     * the Keystore is unavailable).
     */
    val sites = fr.lillite.partage.search.cardigann.CardigannCatalog(File(context.filesDir, "cardigann"))

    init {
        scope.launch(Dispatchers.IO) {
            // The Keystore and the file: not on the main thread, which builds this object.
            runCatching { KeystoreSealer("partage-acces-sites") }.getOrNull()?.let { k ->
                fr.lillite.partage.search.SiteAccess.init(File(context.filesDir, "acces-sites.bin"), k::seal, k::open)
            }
            runCatching { KeystoreSealer("partage-cles-sites") }.getOrNull()?.let { k -> sites.initSecrets(k::seal, k::open) }
            if (sites.isStale()) runCatching { sites.refresh() }.onFailure { Journal.w("Cardigann", "Mise à jour des sites : ${it.message}") }
        }
    }

    // ---- Media databases (works search: TMDB, TVmaze, AniList, AniDB…) ----

    private val mediaDir = File(context.filesDir, "medias")
    /** Keys of the media databases, sealed by the Keystore. */
    val mediaKeys = fr.lillite.partage.search.media.MediaKeys(File(mediaDir, "cles-medias.bin"))
    private val wikidata = fr.lillite.partage.search.media.WikidataDb()
    val mediaSearch = fr.lillite.partage.search.media.MediaSearch(wikidata)
    /** IMDb's files on the phone (option, Wi-Fi only). */
    val imdbFiles = fr.lillite.partage.search.media.ImdbDataset(File(mediaDir, "imdb"))
    /** IMDb's titles in every language (OE-25, option, Wi-Fi only, needs [imdbFiles]). */
    val imdbAkas = fr.lillite.partage.search.media.ImdbAkas(File(mediaDir, "imdb"), imdbFiles)
    /** The anime offline database (OE-36, option, Wi-Fi only). */
    val animeOffline = fr.lillite.partage.search.media.AnimeOfflineDb(File(mediaDir, "animes"))
    /** Every title of a work, gathered from the databases that know it (OE-16). */
    val workTitles = fr.lillite.partage.search.media.WorkTitles()

    init {
        scope.launch(Dispatchers.IO) {
            runCatching { KeystoreSealer("partage-cles-medias") }.getOrNull()?.let { k -> mediaKeys.init(k::seal, k::open) }
        }
    }

    /** The databases the user has on, with their keys; Wikidata is the bridge, added by the search itself. */
    fun mediaDbs(): Pair<List<fr.lillite.partage.core.MediaDb>, Boolean> {
        val keys = mediaKeys.current()
        val st = prefs.settings.value
        val on = fr.lillite.partage.search.media.MediaCatalog.DEFAULT_ON - st.mediaDbsOff + (if (st.imdbFiles) setOf("imdbfiles") else emptySet()) +
            (if (st.animeOffline) setOf("animeoffline") else emptySet())
        val built = fr.lillite.partage.search.media.MediaCatalog.build(on, keys, mediaDir, fr.lillite.partage.search.Http.client)
        // Same database, same keys: the same object, so what it keeps (AniDB's titles read once, IGDB's and
        // TheTVDB's tokens) is not thrown away at each search.
        val dbs = synchronized(mediaDbCache) {
            if (mediaDbCache.size > 64) mediaDbCache.clear()
            built.map { db ->
                // the name too: iTunes is one class for several kinds of media (OE-29)
                val sig = db.javaClass.name + "|" + db.name + "|" + keys.hashCode()
                mediaDbCache.getOrPut(sig) { db }
            }
        }
        return dbs to ("wikidata" in on)
    }

    /** Fetches IMDb's files when the option is on, the phone is on Wi-Fi and the copy is a week old. */
    suspend fun refreshImdbFiles(onWifi: Boolean, force: Boolean = false): Boolean {
        if (!prefs.settings.value.imdbFiles || !onWifi) return false
        if (!force && !imdbFiles.needsRefresh()) return false
        return runCatching { imdbFiles.refresh(force) }.onFailure { Journal.w("Médias", "Fichiers IMDb : ${it.message}") }.getOrDefault(false)
    }

    private val mediaDbCache = HashMap<String, fr.lillite.partage.core.MediaDb>()

    /**
     * The databases that give every title of a work (OE-16): the active ones that can, Wikidata
     * (when on) and IMDb's titles (when the option is on and its files are here).
     */
    fun titleSources(): List<fr.lillite.partage.core.TitleSource> {
        val (dbs, bridge) = mediaDbs()
        val st = prefs.settings.value
        val extra = listOfNotNull(wikidata.takeIf { bridge }, imdbAkas.takeIf { st.imdbAkas && st.imdbFiles && it.ready })
        return fr.lillite.partage.search.media.MediaCatalog.titleSources(dbs, extra)
    }

    /**
     * The other files of the works search, when their option is on, the phone is on Wi-Fi and the copy
     * is old enough (OE-25: IMDb's titles, a month; OE-36: the anime database, a week).
     */
    suspend fun refreshMediaFiles(onWifi: Boolean, force: Boolean = false): Boolean {
        if (!onWifi) return false
        val st = prefs.settings.value
        var any = false
        if (st.animeOffline && (force || animeOffline.needsRefresh()))
            any = runCatching { animeOffline.refresh(force) }.onFailure { Journal.w("Médias", "Base des animés : ${it.message}") }.getOrDefault(false) || any
        val akasWanted = st.imdbAkas && st.imdbFiles && imdbFiles.ready
        if (akasWanted && (force || imdbAkas.needsRefresh()))
            any = runCatching { imdbAkas.refresh(force) }.onFailure { Journal.w("Médias", "Titres IMDb : ${it.message}") }.getOrDefault(false) || any
        return any
    }

    @Volatile private var aniDb: Pair<String, fr.lillite.partage.search.media.AniDbUdp>? = null

    /** AniDB's file identification, with the user's account; null until they entered it. */
    fun aniDbUdp(): fr.lillite.partage.search.media.AniDbUdp? {
        val k = mediaKeys
        val user = k["anidbudp.user"] ?: return null
        val pass = k["anidbudp.password"] ?: return null
        val apiKey = k["anidbudp.apikey"]
        val client = k["anidbudp.client"] ?: "partagep2p"
        val version = k["anidbudp.clientver"]?.toIntOrNull() ?: 1
        val sig = listOf(user, pass, apiKey, client, version).joinToString("\u0000").hashCode().toString()
        aniDb?.let { (s, a) -> if (s == sig) return a }
        val a = fr.lillite.partage.search.media.AniDbUdp(user, pass, apiKey, client, version, File(mediaDir, "anidb/fichiers.tsv"))
        aniDb?.second?.let { old -> scope.launch { runCatching { old.logout() } } }
        aniDb = sig to a
        // AniDB asks for a logout after 30 idle minutes
        scope.launch { while (aniDb?.second === a) { kotlinx.coroutines.delay(5 * 60_000L); runCatching { a.logoutIfIdle() } } }
        return a
    }

    /** RSS feeds and automatic download rules. */
    val rss = fr.lillite.partage.search.RssAutomation(File(context.filesDir, "rss.json")).also { it.online = { phoneOnline } }

    /**
     * The Flux (cahier FX): every item the feeds of every network brought, kept forever by
     * default, searchable, with its alerts. Each network plugs in by a connector. Read from
     * disk at first use, off the main thread (the screen and the RSS loop ask from IO).
     */
    val flux: fr.lillite.partage.core.feed.FeedHub by lazy {
        fr.lillite.partage.core.feed.FeedHub(
            fr.lillite.partage.core.feed.FeedStore(File(context.filesDir, "flux.jsonl")),
            fr.lillite.partage.core.feed.FeedBook(File(context.filesDir, "flux.json")),
        ) {
            listOf(
                fr.lillite.partage.search.RssFeedConnector(rss),
                // FX-26: the live feed, for the origins the user turned on (none by default)
                fr.lillite.partage.core.feed.LiveFeedConnector(feed, { flux.book.settings.liveOrigins }, { flux.book.settings.liveSince }, ::fluxNotCountable),
                // RS-24: the BEP 46 links, followed in BitTorrent or read in the Flux only
                fr.lillite.partage.bittorrent.mutable.MutableFeedConnector(torrent.mutables, { flux.book.settings.mutableLinks }, { torrent.settings.mutableCheckMinutes }, ::fluxBtOn),
            )
        }
    }

    /** RS-24: reads the Flux's own BEP 46 links (never one followed in BitTorrent: its loop reads it). */
    private val fluxMutableReader by lazy { fr.lillite.partage.bittorrent.mutable.MutableFeedReader(torrent.mutables, ::fluxBtOn) }

    /** RS-24: whether BitTorrent runs, so that the Flux's BEP 46 links can be read. */
    private fun fluxBtOn(): Boolean = started && prefs.settings.value.bittorrent && torrent.isRunning

    /** RS-24: what adding a BEP 46 link to the Flux did. */
    enum class FluxMutableAdd { ADDED, ADDED_BT_OFF, ALREADY_IN_FLUX, ALREADY_FOLLOWED, NOT_A_LINK }

    /**
     * RS-24: adds a BEP 46 link to the Flux, read only (nothing downloaded). Read at the next round of
     * [fluxMutableRound], within a minute while BitTorrent runs. A link followed in BitTorrent already
     * shows in the Flux: never kept twice.
     */
    fun addFluxMutable(magnet: String): FluxMutableAdd {
        val l = fr.lillite.partage.bittorrent.mutable.MutableFeedReader.linkOf(magnet, System.currentTimeMillis()) ?: return FluxMutableAdd.NOT_A_LINK
        if (torrent.mutables.subscriptions.value.any { it.key == l.key }) return FluxMutableAdd.ALREADY_FOLLOWED
        var added = false
        flux.book.update { s ->
            val known = s.mutableLinks.any { it.key == l.key } || torrent.mutables.subscriptions.value.any { it.key == l.key }
            if (known) s else s.copy(mutableLinks = s.mutableLinks + l).also { added = true }
        }
        return when {
            !added -> FluxMutableAdd.ALREADY_IN_FLUX
            fluxBtOn() -> FluxMutableAdd.ADDED
            else -> FluxMutableAdd.ADDED_BT_OFF
        }
    }

    /** RS-24: the Flux stops reading [key]; its items stay in the history. */
    fun removeFluxMutable(key: String) = flux.book.update { s -> s.copy(mutableLinks = s.mutableLinks.filterNot { it.key == key }) }

    /** RS-24: one round over the Flux's BEP 46 links whose turn came; the Flux takes in what changed. */
    private fun fluxMutableRound() {
        val links = flux.book.settings.mutableLinks
        if (links.isEmpty() || !fluxBtOn()) return
        val fresh = fluxMutableReader.readDue(links, torrent.settings.mutableCheckMinutes) { next ->
            // the user may have removed it during the reading: never put back
            flux.book.update { s -> s.copy(mutableLinks = fr.lillite.partage.core.feed.FeedMutable.withRead(s.mutableLinks, next)) }
        }
        if (fresh > 0) collectFeed()
    }

    init {
        // RS-24: the Flux's BEP 46 links read at the pace of the followed ones, checked every minute
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(60_000)
            while (true) {
                runCatching { fluxMutableRound() }.onFailure { Journal.w("Flux", "Torrents mutables du Flux : ${it.message}") }
                kotlinx.coroutines.delay(60_000)
            }
        }
        // RS-24: a version read for a link followed in BitTorrent enters the Flux at once
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(30_000)
            torrent.mutables.subscriptions
                .map { list -> list.map { Triple(it.key, it.infoHash, it.pending) } }
                .distinctUntilChanged()
                .collect { runCatching { collectFeed() } }
        }
    }

    init {
        // FX-26: what the live feed brings enters the Flux once a minute, only when an origin is on.
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(60_000)
            while (true) {
                if (runCatching { flux.book.settings.liveOrigins.isNotEmpty() }.getOrDefault(false)) collectFeed()
                kotlinx.coroutines.delay(60_000)
            }
        }
    }

    /** DG-31: set by the live screen while it is open (it reads the sites then, the background waits). */
    @Volatile var liveScreenOpen = false

    init {
        // DG-31: the « En direct » sites turned on in the Flux are read in the background too (mode
        // « continu », the default), at a polite rhythm with a shared pace and backoff, so that they
        // fill the Flux without the live screen open. Rhythm and mode are settings.
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(30_000)
            val active = kotlinx.coroutines.flow.MutableStateFlow(0)
            var job: kotlinx.coroutines.Job? = null
            var running: List<Any?>? = null
            while (true) {
                runCatching {
                    val s = prefs.settings.value
                    val want = fr.lillite.partage.core.feed.FeedBackground.wanted(s.fluxLiveMode, flux.book.settings.liveOrigins)
                    active.value = fr.lillite.partage.core.feed.FeedBackground.factor(
                        s.fluxLiveMode, online = link != Link.NONE, mobile = link == Link.MOBILE,
                        held = held.value != null && !holdOverridden, screenOpen = liveScreenOpen, poorLink = s.poorLink,
                    )
                    // Rebuilt when the choice, the rhythm or a site's settings (keys, mirror, session) change.
                    val key = listOf(want, s.fluxLiveMinutes, s.internetArchive, s.peertube, s.bittorrent, s.disabledSources,
                        s.indexers.filter { it.kind !in setOf("rss", "page") }, sites.state.value, sites.secrets.value.hashCode())
                    if (key != running) {
                        job?.cancel(); running = key
                        val sources = if (want.isEmpty()) emptyList() else feedSources().filter { it.feedOrigin in want }
                        job = if (sources.isEmpty()) null else launch {
                            val minutes = s.fluxLiveMinutes
                            Journal.i("Flux", "En direct en arrière-plan : ${sources.size} source(s), toutes les $minutes min au moins")
                            feed.poll(sources, active, everyMillis = { fr.lillite.partage.core.feed.FeedBackground.everyMillis(minutes, it) }, staggerMillis = fr.lillite.partage.core.feed.FeedBackground.STAGGER_MS)
                        }
                    }
                }.onFailure { Journal.w("Flux", "En direct en arrière-plan : ${it.message}") }
                kotlinx.coroutines.delay(60_000)
            }
        }
    }

    /** RS-43: keys of the Flux list on screen, first shown first (set by the Flux screen's model). */
    @Volatile var fluxVisible: List<String> = emptyList()

    /**
     * RS-43: Flux tabs composed now (set by the Flux screen as it enters and leaves the composition):
     * with the app in front ([appVisible]), the enrichment runs then whatever the reading mode.
     */
    val fluxScreens = java.util.concurrent.atomic.AtomicInteger()

    /** RS-43: the Flux tab is on screen, the app in front. */
    val fluxScreenOpen: Boolean get() = fluxScreens.get() > 0 && appVisible

    @Volatile private var fluxNotCountableCache: Pair<Long, Set<String>> = 0L to emptySet()

    /**
     * RS-43: names of the live feed's sources whose hashes are never counted (flagged not countable,
     * as the Torznab ones), read again every minute at most (a source just added or flagged is
     * taken into account within a minute).
     */
    private fun fluxNotCountable(): Set<String> {
        val (at, names) = fluxNotCountableCache
        val now = System.currentTimeMillis()
        if (now - at < 60_000L) return names
        val fresh = runCatching { feedSources().filter { (it as? SearchSource)?.countable == false }.map { it.name }.toSet() }.getOrDefault(names)
        fluxNotCountableCache = now to fresh
        return fresh
    }

    /**
     * RS-43: the Flux's public torrents enriched: sources by the search's own counter (public
     * trackers, then the DHT when countSearchSourcesDht is on), metadata by BEP 9 for the magnets
     * only (never on mobile data), the local DHT index asked first. Never a private torrent.
     */
    val fluxEnricher: fr.lillite.partage.core.feed.FeedEnricher by lazy {
        fr.lillite.partage.core.feed.FeedEnricher(
            flux.store,
            // no counter when the counting may not leave now (proxy, anonymous mode, VPN down, nothing
            // to ask): the entries then stay « never counted » and are asked at a later pass
            counter = {
                val s = prefs.settings.value
                torrent.searchSourceCounter.takeIf { s.fluxEnrich && s.bittorrent && torrent.searchCountAllowedNow(s.countSearchSourcesDht) }
                    ?.also { c -> c.dhtOn = { prefs.settings.value.countSearchSourcesDht } }
            },
            metadata = {
                if (prefs.settings.value.fluxEnrich && link == Link.WIFI) torrent::feedMetadata else null
            },
            privateSources = { flux.sources().filter { it.account }.map { it.id }.toSet() },
            privateHash = { torrent.isPrivateTorrent(it) },
            known = { torrent.indexedMeta(it) },
        )
    }

    init {
        // RS-43: one pass every 15 min on Wi-Fi (the RSS readers' rhythm), slower on mobile data or a
        // poor link, none offline or while the transfers are held; with the sites' background reading
        // off, only while the Flux screen is open.
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(120_000)
            runCatching { markOldPrivateFluxEntries() }.onFailure { Journal.w("Flux", "Entrées privées d'avant : ${it.message}") }
            while (true) {
                var wait = 60_000L
                try {
                    val s = prefs.settings.value
                    val f = fr.lillite.partage.core.feed.FeedEnrich.factor(
                        s.fluxLiveMode, online = link != Link.NONE, mobile = link == Link.MOBILE,
                        held = held.value != null && !holdOverridden, screenOpen = fluxScreenOpen, poorLink = s.poorLink,
                    )
                    if (s.fluxEnrich && s.bittorrent && f > 0) {
                        fluxEnricher.pass(fluxVisible)
                        wait = fr.lillite.partage.core.feed.FeedEnrich.PASS_MS * f
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Journal.w("Flux", "Entrées enrichies : ${e.message}")
                }
                kotlinx.coroutines.delay(wait)
            }
        }
    }

    /**
     * RS-43: the entries kept from before the enrichment whose feed address looks private (a key in
     * it, a sealed feed) are marked never to count, even when that feed is gone. Idempotent: run once
     * per start, before the first pass.
     */
    private fun markOldPrivateFluxEntries() {
        val sealed = fr.lillite.partage.search.RssAutomation.SEALED
        // PF-E7: the Flux read by pages, only the keys found kept
        val keys = flux.store.everything().filter { i ->
            !i.noCount && i.seen.any { s -> s.sourceId.startsWith(sealed) || fr.lillite.partage.search.RssAutomation.looksPrivate(s.sourceId) }
        }.map { it.key }.toList()
        if (keys.isNotEmpty()) flux.store.change(keys) { it.copy(noCount = true) }
    }

    /** Takes what the feeds hold into the Flux and notifies the alerts hit (FX-3). */
    fun collectFeed() {
        runCatching {
            val c = flux.collectFull()
            FeedAlerts.notify(context, c.alerts)
            runFluxRules(c.fresh)
        }.onFailure { Journal.w("Flux", "Relevé du Flux : ${it.message}") }
        runCatching { FluxWidget.refresh(context) }
    }

    /** The rules of the Flux (lot 3, FX-18 to FX-23): rules, profiles, quotas and the decision log. */
    val fluxRules: fr.lillite.partage.core.feed.FeedRuleBook by lazy {
        fr.lillite.partage.core.feed.FeedRuleBook(File(context.filesDir, "flux-regles.json"))
    }

    /** The works already downloaded or downloading, on every network (anti-duplicate, FX-20). */
    fun fluxHave(): (String) -> Boolean {
        val works = transfers.value.map { fr.lillite.partage.core.feed.FeedRuleBook.workKey(it.name) }.toHashSet()
        return { it in works }
    }

    /**
     * Whether an item may download by itself: every feed that brought it allows it (a private
     * tracker's feed never does unless the user turned it on for that feed), and no site with
     * an account in the live feed.
     */
    fun fluxMayDownload(item: fr.lillite.partage.core.feed.FeedItem): Boolean = item.sourceIds.all { id ->
        when {
            id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.ACCOUNTS) -> false
            // what our DHT and Kad nodes come across is anyone's upload: never downloaded by itself
            id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.DHT) ||
                id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.KAD) ||
                id == fr.lillite.partage.core.feed.LiveFeedConnector.sourceId(fr.lillite.partage.core.FeedOrigin.ED2K) -> false

            id.startsWith("direct:") -> true
            // RS-24: a BEP 46 link of the Flux is read only; one followed in BitTorrent downloads there, by its own choice
            fr.lillite.partage.core.feed.FeedMutable.isSource(id) -> false
            else -> rss.feeds.firstOrNull { it.url == id }?.let { rss.autoDownloads(it) } ?: false
        }
    }

    private fun runFluxRules(fresh: List<fr.lillite.partage.core.feed.FeedItem>) {
        if (fluxRules.settings.rules.none { it.enabled }) return
        val takes = fluxRules.run(
            fresh,
            // PF-E7: the list sorted by date as before, its items read by pages
            { flux.store.rows(fr.lillite.partage.core.feed.FeedFilter(), fr.lillite.partage.core.feed.FeedSort.DATE).items().asIterable() },
            fluxHave(),
            ::fluxMayDownload,
        )
        if (takes.isNotEmpty()) scope.launch(Dispatchers.IO) { takes.forEach { executeFluxTake(it) } }
    }

    /** FX-22: does what a rule decided. A failed download is said in a notification, never retried in a loop. */
    private suspend fun executeFluxTake(t: fr.lillite.partage.core.feed.RuleTake) {
        val item = t.item
        when (t.action) {
            fr.lillite.partage.core.feed.RuleAction.FAVORITE -> runCatching { flux.store.change(listOf(item.key)) { it.copy(favorite = true) } }
            fr.lillite.partage.core.feed.RuleAction.NOTIFY -> FeedAlerts.notifyRule(context, t, null)
            fr.lillite.partage.core.feed.RuleAction.DOWNLOAD, fr.lillite.partage.core.feed.RuleAction.DOWNLOAD_PAUSED -> {
                val link = item.magnet ?: item.torrentUrl ?: item.infoHash?.let { "magnet:?xt=urn:btih:$it" }
                if (link == null || !prefs.settings.value.bittorrent) {
                    fluxRules.untake(item.key, t.rule.id) // not taken: a later copy stays welcome
                    FeedAlerts.notifyRule(context, t, if (link == null) "pas de lien torrent : à ouvrir dans le Flux" else "BitTorrent est coupé")
                    return
                }
                // added meanwhile (an RSS rule, the user): never twice
                if (!t.upgrade && item.infoHash != null && transfers.value.any { it.id.equals(item.infoHash, ignoreCase = true) }) return
                val opts = fr.lillite.partage.bittorrent.AddOptions(
                    savePath = t.rule.folder.ifBlank { null }, category = t.rule.category,
                    startPaused = t.action == fr.lillite.partage.core.feed.RuleAction.DOWNLOAD_PAUSED, tags = setOf("flux"),
                    origin = fr.lillite.partage.bittorrent.TorrentOrigin.RSS, originDetail = t.rule.name,
                )
                runCatching {
                    ensureStarted()
                    if (link.startsWith("magnet:")) torrent.addMagnet(link, opts)
                    else if (fr.lillite.partage.search.SearchDownloads.handles(link)) {
                        when (val r = fr.lillite.partage.search.SearchDownloads.resolve(link)) {
                            is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> torrent.addMagnet(r.uri, opts)
                            is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> torrent.addTorrentBytesEx(r.bytes, opts)
                        }
                    } else torrent.addTorrentBytesEx(torrent.fetchTorrent(link), opts)
                }.onSuccess { FeedAlerts.notifyRule(context, t, null) }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    Journal.w("Flux", "Règle ${Journal.hidden(t.rule.name)} : ${Journal.hidden(item.title)} pas ajouté : ${Journal.redact(it.message.orEmpty())}")
                    fluxRules.untake(item.key, t.rule.id)
                    FeedAlerts.notifyRule(context, t, "ajout impossible, à relancer depuis le Flux")
                }
            }
        }
    }

    init {
        // Private trackers' personal feeds hold the passkey in their address: sealed by the Keystore.
        scope.launch(Dispatchers.IO) {
            // Pauses asked by the sites (429, 503) survive a restart of the app: read before anything is asked.
            fr.lillite.partage.search.SitePolicy.persistTo(File(context.filesDir, "pauses-sites.tsv"))
            runCatching { KeystoreSealer("partage-flux-prives") }.getOrNull()?.let { k -> rss.initSecrets(k::seal, k::open) }
            // A tracker's own feed shares its turn and its pauses with the search of that tracker.
            rss.siteIdForHost = { host ->
                val h = host.removePrefix("www.")
                sites.sites().firstOrNull { s -> s.links.any { it.substringAfter("://").substringBefore('/').removePrefix("www.") == h } }?.id
            }
        }
    }

    init {
        (context.applicationContext as? android.app.Application)?.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                if (visibleActivities.incrementAndGet() == 1) onVisibilityChanged()
            }
            override fun onActivityStopped(a: android.app.Activity) {
                val before = visibleActivities.getAndUpdate { maxOf(0, it - 1) }
                if (before == 1) onVisibilityChanged()
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) = Unit
            override fun onActivityResumed(a: android.app.Activity) = Unit
            override fun onActivityPaused(a: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: android.app.Activity) = Unit
        })
    }

    /** RS-55: the app opened or left: the index's mobile-data rule depends on it. */
    private fun onVisibilityChanged() {
        scope.launch(Dispatchers.IO) { runCatching { applyBitTorrent() } }
    }

    /** The latest uploads of a site the app searches (« site:<id> » feeds), as RSS items; null when it is off or unknown. */
    suspend fun siteRecent(id: String): List<fr.lillite.partage.search.RssItem>? {
        // DG-18: Internet Archive's latest additions are a ready-made feed too
        val archive = id == fr.lillite.partage.search.FluxRecommandes.ARCHIVE
        if (archive && !prefs.settings.value.internetArchive) return null
        val source = (if (archive) InternetArchiveSource() else sites.sourceFor(id)) as? fr.lillite.partage.core.RecentSource ?: return null
        // DG-29: a public site is read page after page until an item already seen (3 pages at most)
        val hits = if (source is fr.lillite.partage.core.PagedSearchSource && source.feedOrigin == fr.lillite.partage.core.FeedOrigin.SITES) {
            val known = rss.items[fr.lillite.partage.search.RssAutomation.SITE + id].orEmpty().mapTo(HashSet()) { it.guid }
            fr.lillite.partage.search.SiteCatchUp.read(source.pager(fr.lillite.partage.core.SearchQuery.RECENT), known)
        } else source.recent()
        return hits.map { h ->
            val magnet = h.link.takeIf { it.startsWith("magnet:") }
            fr.lillite.partage.search.RssItem(
                title = h.title, guid = h.id?.key ?: h.link, magnet = magnet,
                torrentUrl = h.link.takeIf { magnet == null && (it.startsWith("https://") || it.startsWith("http://")) },
                infoHash = (h.id as? fr.lillite.partage.core.ContentId.BtInfoHash)?.hex, size = h.size,
                seeders = h.sources, leechers = 0, page = h.pageUrl, published = null,
            )
        }
    }

    /** RS-56: the entries of the public feeds join the DHT index (never a private feed's). */
    private fun noteSeenFeeds() {
        val seen = rss.feeds.filter { it.enabled && !rss.isPrivate(it) }.flatMap { rss.items[it.url].orEmpty() }.filter { feedSeen.add(it.guid) }.mapNotNull { item ->
            val hex = item.infoHash?.let { fr.lillite.partage.core.Links.btih(it)?.hex }
                ?: (item.magnet?.let { fr.lillite.partage.core.Links.parse(it) } as? fr.lillite.partage.core.ParsedLink.Magnet)?.infoHash?.hex
            hex?.takeIf { !hasPrivateTracker(item.magnet.orEmpty()) }?.let { Triple(it, item.title, item.size) }
        }
        if (seen.isNotEmpty()) torrent.noteSeen(seen)
    }

    /** RS-56: feed entries already passed to the index (each once; the oldest forgotten past 20 000). */
    private val feedSeen: MutableSet<String> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(object : java.util.LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 20_000
        }),
    )

    /** Fetches the feeds that are due (none by itself offline, DG-52) and adds what the rules select. Returns the titles added. */
    suspend fun checkRss(force: Boolean = false): List<String> = if (!force && !phoneOnline) emptyList() else rssLock.withLock { checkRssNow(force) }

    /** One RSS pass at a time (« Actualiser » and the background pass): no feed read twice, no item added twice. */
    private val rssLock = kotlinx.coroutines.sync.Mutex()

    /** DG-19: the ready-made feeds are offered once per launch at most (the book remembers it for good). */
    @Volatile private var fluxDefaultsChecked = false

    private suspend fun checkRssNow(force: Boolean): List<String> {
        if (!prefs.settings.value.bittorrent) return emptyList()
        // DG-19: the first time, the free-content feeds when there is none, read in this very pass (the Flux is never empty)
        if (!fluxDefaultsChecked) {
            fluxDefaultsChecked = true
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { FluxDefaults.firstRun(this@Engines) }.onFailure { Journal.w("Flux", "Flux prêts à l'emploi : ${it.message}") }
            }
        }
        val added = mutableListOf<String>()
        // Parsing and saving the feeds is real work: off the caller's thread (the UI calls this too).
        val matches = kotlinx.coroutines.withContext(Dispatchers.IO) {
            rss.refresh(force = force, foreground = appVisible, siteRecent = ::siteRecent)
                .also { _ -> runCatching { torrent.harvestLinks(rss.items.values.flatten().mapNotNull { it.magnet }) } }
                .also { _ -> runCatching { noteSeenFeeds() } }
        }
        for (m in matches) {
            val link = m.link ?: continue
            val opts = fr.lillite.partage.bittorrent.AddOptions(
                savePath = m.rule.savePath.ifBlank { null }, category = m.rule.category,
                startPaused = m.rule.startPaused, tags = setOf("rss"),
                origin = fr.lillite.partage.bittorrent.TorrentOrigin.RSS, originDetail = m.rule.name,
            )
            runCatching {
                ensureStarted()
                if (link.startsWith("magnet:")) torrent.addMagnet(link, opts)
                else if (fr.lillite.partage.search.SearchDownloads.handles(link)) {
                    // A site's result (details page, cookies or key needed): through the site's own download rules.
                    when (val r = fr.lillite.partage.search.SearchDownloads.resolve(link)) {
                        is fr.lillite.partage.search.SearchDownloads.Result.Magnet -> torrent.addMagnet(r.uri, opts)
                        is fr.lillite.partage.search.SearchDownloads.Result.Torrent -> torrent.addTorrentBytesEx(r.bytes, opts)
                    }
                }
                // LD-33: the feed's cookies go with its .torrent (same host only)
                else torrent.addTorrentBytesEx(kotlinx.coroutines.withContext(Dispatchers.IO) { torrent.fetchTorrent(link, rss.headersOf(m.feed)) }, opts)
            }.onSuccess {
                kotlinx.coroutines.withContext(Dispatchers.IO) { rss.markDone(m) }
                added += m.item.title
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                fr.lillite.partage.core.Journal.w("RSS", "${fr.lillite.partage.core.Journal.hidden(m.item.title)} pas ajouté, nouvel essai au prochain passage : ${it.message}")
            }
        }
        // The Flux after the RSS rules' adds: its own rules see them as already downloading (no double fetch)
        kotlinx.coroutines.withContext(Dispatchers.IO) { collectFeed() }
        return added
    }

    /**
     * Every public source, all queried at once: JSON APIs first, then official RSS search
     * feeds, then DHT search engines and trackers read from their result pages.
     */
    fun publicSources(): List<SearchSource> = publicList

    private val publicList: List<SearchSource> by lazy {
        listOf(KnabenSource(), ApiBaySource(), TorrentsCsvSource(), YtsSource()) +
            fr.lillite.partage.search.RssSources.all() + fr.lillite.partage.search.MagnetPageSource.all()
    }

    /** LF-10: a BEP 46 link followed; what to tell (its torrent added, or the DHT still silent). */
    private suspend fun followMutable(raw: String): String {
        val r = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { torrent.addMagnet(raw.trim()) } }
        val failed = r.exceptionOrNull()
        return when {
            failed == null -> context.getString(R.string.lf_mutable_suivi_ok)
            failed is fr.lillite.partage.bittorrent.TorrentEngine.MutableWaiting -> context.getString(R.string.lf_mutable_attente)
            else -> throw failed
        }
    }

    /** Sends a link to the engine that understands it. */
    suspend fun download(raw: String): String {
        // LF-10: a BEP 46 link is followed; its torrent comes once the DHT answers
        if (fr.lillite.partage.bittorrent.mutable.MutableLink.isMutable(raw)) return followMutable(raw)
        val link = Links.parse(raw) ?: error("Lien non reconnu")
        Journal.i("Réseaux", "Téléchargement demandé : ${link.javaClass.simpleName}")
        // Server links feed the eMule server list (eMule does the same), whether eMule runs or not.
        when (link) {
            is fr.lillite.partage.core.ParsedLink.Ed2kServer -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val e = fr.lillite.partage.ed2k.ServerEntry(link.host, link.host, link.port, ipv6 = link.ipv6.orEmpty())
                val added = ed2kServers.merge(listOf(e), fr.lillite.partage.ed2k.ServerOrigin.LINK) > 0
                ed2kServers.save()
                if (added || ed2kServers.get(e.id) != null) "serveur ${e.id}" else error("Serveur refusé (adresse locale, bloquée ou invalide)")
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kServerList -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val n = ed2kServers.updateFrom(link.url)
                ed2kServers.save()
                "liste de serveurs ($n nouveau(x))"
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kFriend -> {
                ed2k.community.addFriend(link.name, link.host, link.port)
                return "ami ${link.name}"
            }
            is fr.lillite.partage.core.ParsedLink.Ed2kSearch -> error("Lien de recherche : à ouvrir dans l'onglet Recherche")
            is fr.lillite.partage.core.ParsedLink.Ed2kNodesList -> return kotlinx.coroutines.withContext(Dispatchers.IO) {
                // Kept for the next start too, so it works while eMule is stopped.
                val n = ed2k.kadImportNodesFrom(link.url)
                "contacts Kad ($n)"
            }
            else -> Unit
        }
        val engine = engines.firstOrNull { it.accepts(link) } ?: error("Aucun réseau actif pour ce lien")
        ensureStarted()
        return engine.add(link)
    }

    fun engineFor(info: TransferInfo): TransferEngine = engines.first { it.network == info.network }

    suspend fun addTorrentFile(bytes: ByteArray): String {
        ensureStarted()
        return torrent.addTorrentBytes(bytes, fr.lillite.partage.bittorrent.AddOptions(origin = fr.lillite.partage.bittorrent.TorrentOrigin.FILE))
    }

    /** BitTorrent takes its settings of the moment: read and applied under one lock, so that an older copy never lands last. */
    fun applyBitTorrent() = synchronized(btApply) { torrent.apply(torrentSettings(link)) }

    /**
     * On mobile data, or when the user says the link is poor, the connection and queue
     * values come from a lighter profile; every other choice of the user is kept.
     */
    private fun torrentSettings(l: Link): BtSettings {
        val bt = btSettings()
        val chosen = when {
            prefs.settings.value.poorLink -> bt.withProfile(BtProfile.POOR_LINK)
            l == Link.MOBILE && bt.profile in setOf(BtProfile.MAX_SPEED, BtProfile.BALANCED) -> bt.withProfile(BtProfile.MOBILE_DATA)
            else -> bt
        }
        val indexerAllowed = indexerAllowed(l, bt)
        val readOnlyDht = bt.dhtReadOnly || (l == Link.MOBILE && bt.dhtReadOnlyOnMobile)
        // RS-12: the higher DHT ceiling is for a good Wi-Fi link; mobile data and a poor link keep libtorrent's 8 Kio/s.
        // RS-22: and libtorrent's DHT storage limits (the larger store is for Wi-Fi).
        val capped = if (l == Link.MOBILE || prefs.settings.value.poorLink) chosen.withMobileDhtCap().withMobileDhtStorage() else chosen
        val out = capped.copy(dhtIndexer = chosen.dhtIndexer && indexerAllowed, dhtReadOnly = readOnlyDht)
        // CX-60: on the port the VPN forwards when BitTorrent gets it (the user's port is kept in the settings)
        val ported = vpnPorts.bittorrent?.let { out.copy(listenPort = it, randomPortOnStart = false) } ?: out
        return withCpuOverlay(ported)
    }

    /** PF-I5, PF-I6: the processor limit's step laid over BitTorrent's settings (the saved ones are not touched). */
    private fun withCpuOverlay(bt: BtSettings): BtSettings = bt.underCpuLimit(
        cpuOverlay,
        cpuCap(fr.lillite.partage.core.NetworkId.BITTORRENT, up = false),
        cpuCap(fr.lillite.partage.core.NetworkId.BITTORRENT, up = true),
    )

    /**
     * The DHT indexer fetches metadata of unknown torrents all day: on Wi-Fi only, unless
     * the user allows mobile data too; never on a poor link nor without any network.
     * RS-55: with the app on screen, the index also runs on mobile data (unless the user excludes it).
     */
    private fun indexerAllowed(l: Link, bt: BtSettings): Boolean {
        if (prefs.settings.value.poorLink) return false
        val foregroundMobile = appVisible && bt.dhtFullPowerForeground && bt.dhtFullPowerMobile
        return l == Link.WIFI || (l == Link.MOBILE && (bt.dhtIndexerOnMobile || foregroundMobile))
    }

    private fun bundledServers(): List<fr.lillite.partage.ed2k.ServerEntry> = runCatching {
        fr.lillite.partage.ed2k.ServerMet.read(context.assets.open("server.met").use { it.readBytes() }, fr.lillite.partage.ed2k.ServerOrigin.BUNDLED)
    }.getOrDefault(emptyList())

    /** Server use for the current network, from the eMule settings. */
    val safShares = SafShares(context)

    /** CM-3: holds the personal documents of the shared folders back, and says what is shared or held. */
    val shareGuard = fr.lillite.partage.files.ShareGuard { place ->
        val e = prefs.settings.value.emule
        fr.lillite.partage.files.ShareGuard.choiceOf(place, e.shareHeld, e.shareWhole)
    }

    internal fun shareExclude(): List<String> =
        fr.lillite.partage.ed2k.ShareScan.DEFAULT_EXCLUDE + prefs.settings.value.emule.shareExclude

    /** Upload settings for the current link: limits and upload itself differ on mobile data. */
    private fun uploadConfig(): fr.lillite.partage.ed2k.UploadConfig {
        val e = prefs.settings.value.emule
        val mobile = link == Link.MOBILE
        return fr.lillite.partage.ed2k.UploadConfig(
            enabled = e.uploadEnabled && (!mobile || e.uploadOnMobile),
            maxRate = limitFor(e.uploadLimitWifi, e.uploadLimitMobile, e.uploadLimitRoaming, up = true),
            slots = e.uploadSlots.coerceAtLeast(0),
            maxQueue = e.maxQueue.coerceAtLeast(0),
            compression = e.uploadCompression,
            compressionLevel = e.compressionLevel.coerceIn(1, 9),
            credits = e.credits,
            shareIncomplete = e.shareIncomplete,
            powerShare = e.powerShare,
            powerShareSlots = e.powerShareSlots.coerceAtLeast(0),
            sotn = e.sotn,
            hideOvershares = e.hideOvershares.coerceAtLeast(0),
            pushSmallFiles = e.pushSmallFiles,
            pushRareFiles = e.pushRareFiles,
            releaseFiles = e.releaseFiles,
            powerShareMaxCopies = e.powerShareMaxCopies.coerceAtLeast(0),
            spreadCredits = e.spreadCredits,
            payBackFirst = e.payBackFirst,
            fairPlay = e.fairPlay,
            recycleSlowSlots = e.recycleSlowSlots,
        )
    }

    @Volatile private var chargingAt = 0L
    @Volatile private var chargingValue = false

    /** Plugged in (cached 30 s: the hash worker asks often). */
    private fun charging(): Boolean {
        val now = System.currentTimeMillis()
        if (now - chargingAt > 30_000) {
            val i = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            chargingValue = (i?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            chargingAt = now
        }
        return chargingValue
    }

    private fun serverPolicy(): fr.lillite.partage.ed2k.ServerPolicy {
        val e = prefs.settings.value.emule
        val mobile = link == Link.MOBILE
        return fr.lillite.partage.ed2k.ServerPolicy(
            connect = e.servers,
            autoConnect = e.autoConnect,
            favoritesOnly = e.favoritesOnly,
            secondary = if (mobile || prefs.settings.value.poorLink) e.secondaryMobile else e.secondaryWifi,
            globalSearch = e.globalSearch,
            udpSources = e.udpSources,
            preferred = if (mobile) e.mobileFavorites else e.wifiFavorites,
        )
    }

    /** List rules and the user's block list, applied to the server list. */
    private fun applyServerRules() {
        val e = prefs.settings.value.emule
        ed2kServers.rules = fr.lillite.partage.ed2k.ServerListRules(
            maxFails = e.maxServerFails, addFromServers = e.addAnnouncedServers,
            protectSharesOnRisky = e.protectSharesOnRisky, statusOfRisky = e.statusOfRiskyServers,
        )
        val patterns = e.blockedServers.map { it.trim() }.filter { it.isNotEmpty() }.map { p ->
            Regex("^" + p.split('*').joinToString(".*") { Regex.escape(it) } + "$", RegexOption.IGNORE_CASE)
        }
        ed2kServers.blocked = { s -> patterns.any { it.matches(s.name) || it.matches(s.host) || it.matches(s.id) } }
    }

    init {
        ed2k.offReason = { ed2kPauseReason?.removePrefix("En pause : ")?.sentence() }
        ed2k.indexExchange.serve = ::serveIndex
    }

    /** RS-74, RS-76: false while the engines are being built ([harvestConfig] reads fields declared late). */
    @Volatile private var harvestReady = false

    init {
        harvestReady = true
    }

    init { ed2k.mediaExtractor = ::mediaInfoOf }

    @Volatile private var lastFolders = prefs.settings.value.btFolder to prefs.settings.value.emuleFolder

    init {
        // downloads in progress from before the move to Download keep being resumed and shared
        File(downloadRoot, "eMule").takeIf { it.isDirectory }?.let { ed2k.rememberFolder(it) }
        scope.launch {
            prefs.settings.collect { s -> if (s.btFolder != lastFolders.first || s.emuleFolder != lastFolders.second) {
                lastFolders = s.btFolder to s.emuleFolder
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { refreshFolders() } }
            } }
        }
    }

    /** Length, bitrate and tags of a shared media file, published on Kad with its keywords (as eMule does). */
    private fun mediaInfoOf(f: fr.lillite.partage.ed2k.KnownFile): fr.lillite.partage.ed2k.MediaInfo? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            if (f.path.startsWith("content://")) r.setDataSource(context, f.path.toUri()) else r.setDataSource(f.path)
            fun key(k: Int) = runCatching { r.extractMetadata(k) }.getOrNull()?.trim().orEmpty()
            val mime = key(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            fr.lillite.partage.ed2k.MediaInfo(
                lengthSec = ((key(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0) / 1000).toInt(),
                bitrateKbps = ((key(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE).toLongOrNull() ?: 0) / 1000).toInt(),
                codec = when {
                    mime.contains("mpeg") && mime.startsWith("audio") -> "mp3"
                    mime.contains("flac") -> "flac"
                    else -> ""
                },
                artist = key(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = key(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM),
                title = key(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE),
            )
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** Why eMule is paused, for the eMule tab; null when it may run. */
    @Volatile var ed2kPauseReason: String? = null
        private set

    /** eMule stays off on mobile data unless the user allows it, past the data quota, and while the phone is hot. */
    private fun ed2kAllowed(): Boolean {
        val s = prefs.settings.value
        val e = s.emule
        val network = when (link) {
            Link.MOBILE -> e.runsOnMobile()
            Link.WIFI -> e.networkMode != 2
            Link.NONE -> true
        }
        val quota = link != Link.MOBILE || e.mobileQuotaMb <= 0 || mobileUsage.usedBytes() < e.mobileQuotaMb * 1_048_576L
        val cool = !e.heatPause || !hot
        val guardOk = e.vpnGuardCountries.isEmpty() || guardCountry == null || guardCountry !in e.vpnGuardCountries
        val kill = killSwitchReason()
        ed2kPauseReason = when {
            !s.ed2k -> null
            kill != null -> "En pause : $kill"
            !network -> if (link == Link.MOBILE) "En pause : eMule est coupé en données mobiles" else "En pause : eMule ne tourne qu'en données mobiles"
            !quota -> "En pause : quota de données mobiles atteint (${e.mobileQuotaMb / 1024} Go ce mois-ci)"
            !cool -> "En pause : le téléphone chauffe"
            e.vpnOnly && vpnAddress() == null -> "En attente du VPN (eMule est lié au VPN)"
            !guardOk -> "En pause : VPN Guard, ton adresse publique est en $guardCountry"
            else -> null
        }
        return s.ed2k && network && quota && cool && guardOk && kill == null && (!e.vpnOnly || vpnAddress() != null)
    }

    /** VPN Guard: the country of our public address, as Cloudflare sees it (null: unknown). */
    @Volatile private var guardCountry: String? = null
    @Volatile private var guardChecked = 0L
    @Volatile private var guardNetwork: Link? = null

    /** Every 2 min while VPN Guard has countries (and at once after a network change). */
    private fun checkVpnGuard() {
        val countries = prefs.settings.value.emule.vpnGuardCountries
        if (countries.isEmpty()) { guardCountry = null; return }
        if (killSwitchReason() != null) return // everything is held already: nothing to ask
        val now = System.currentTimeMillis()
        if (!Due.passed(guardChecked, 120_000, now) && guardNetwork == link) return
        guardChecked = now
        guardNetwork = link
        val before = guardCountry
        guardCountry = runCatching {
            String(fr.lillite.partage.ed2k.ServerList.download("https://www.cloudflare.com/cdn-cgi/trace", 4096))
                .lineSequence().firstOrNull { it.startsWith("loc=") }?.substringAfter('=')?.trim()?.uppercase()
        }.getOrNull() ?: before
        if (guardCountry != before) Journal.i("Réseaux", "VPN Guard : adresse publique en ${guardCountry ?: "?"}")
    }

    /** Online anti-leecher list: fetched once a week when the user gave an address. */
    private fun updateAntiLeechList(force: Boolean = false) {
        val e = prefs.settings.value.emule
        if (e.antiLeechListUrl.isBlank()) return
        if (!force && !Due.passed(e.antiLeechListUpdated, 7 * 86_400_000L)) return
        runCatching {
            val names = String(fr.lillite.partage.ed2k.ServerList.download(e.antiLeechListUrl.trim(), 1_048_576))
                .lineSequence().map { it.substringBefore('#').trim() }.filter { it.length >= 2 }.distinct().take(5_000).toList()
            prefs.update { it.copy(emule = it.emule.copy(antiLeechOnline = names, antiLeechListUpdated = System.currentTimeMillis())) }
            Journal.i("eMule sécurité", "Liste anti-leecher en ligne : ${names.size} nom(s)")
        }.onFailure {
            Journal.w("eMule sécurité", "Liste anti-leecher en ligne injoignable : ${it.message}")
            if (force) throw it
        }
    }

    /** « Mettre à jour » in the settings: the list now; returns how many names. */
    fun updateAntiLeechListNow(): Int { updateAntiLeechList(force = true); return prefs.settings.value.emule.antiLeechOnline.size }

    /** eMule's traffic on mobile data this month (the quota). */
    val mobileUsage = MobileUsage(context)
    @Volatile private var hot = false
    @Volatile private var lastEd2kBytes = -1L

    /** Every 30 s: counts eMule's mobile data and follows the thermal state. */
    private fun watchQuotaAndHeat() {
        scope.launch(Dispatchers.Default) {
            var failed = false
            while (true) {
                runCatching { checkQuotaAndHeat() }.onFailure {
                    if (!failed) Journal.w("Réseaux", "Contrôles réguliers interrompus", it)
                    failed = true
                }
                // Idle eMule: once a minute is enough (NF-06), it is then only waiting to be allowed again.
                kotlinx.coroutines.delay(if (ed2k.status.value.running) 30_000 else 60_000)
            }
        }
    }

    /** One pass of [watchQuotaAndHeat], up to its end on every Android (PN-33). */
    internal suspend fun checkQuotaAndHeat() {
        val bytes = ed2k.stats.sessionBytes()
        val delta = if (lastEd2kBytes in 0..bytes) bytes - lastEd2kBytes else 0L
        lastEd2kBytes = bytes
        if (link == Link.MOBILE && delta > 0) mobileUsage.add(delta)
        val wasHot = hot
        hot = fr.lillite.partage.diag.thermalStatus(context) >= android.os.PowerManager.THERMAL_STATUS_SEVERE
        if (hot != wasHot) Journal.i("Réseaux", if (hot) "Le téléphone chauffe : eMule en pause" else "Température revenue à la normale")
        kotlinx.coroutines.withContext(Dispatchers.IO) { checkVpnGuard(); updateAntiLeechList() }
        applyEd2kLink()
        ed2k.stats.measureLine = link == Link.WIFI
        measureLineIfDue()
    }

    /** Downloads the IP filter again when the weekly update is due, off the caller's thread. */
    fun updateIpFilterIfDue(force: Boolean = false) {
        val e = prefs.settings.value.emule
        if (!force && (!e.ipFilter || !e.ipFilterAutoUpdate)) return
        val due = force || Due.passed(e.ipFilterLastUpdate, 7 * 24 * 3_600_000L) || ed2k.ipFilter.size == 0
        if (!due) return
        scope.launch(Dispatchers.IO) {
            runCatching { ed2k.updateIpFilter(e.ipFilterUrl) }
                .onSuccess { n ->
                    Journal.i("eMule", "Filtre IP mis à jour : $n plages")
                    prefs.update { it.copy(emule = it.emule.copy(ipFilterLastUpdate = System.currentTimeMillis())) }
                }
                .onFailure { Journal.w("eMule", "Mise à jour du filtre IP impossible : ${it.message}") }
        }
    }

    /**
     * The country base (a few MB) is refreshed once a month, on Wi-Fi only; it is
     * downloaded the first time the user turns flags on (or taps "Mettre à jour").
     */
    fun updateGeoIpIfDue(force: Boolean = false, done: (Result<Int>) -> Unit = {}) {
        val e = prefs.settings.value.emule
        if (!force && (!e.flags || link != Link.WIFI)) return
        if (!force && geoIpFresh()) return
        // A second tap while it downloads: one download is enough.
        if (!geoUpdating.compareAndSet(false, true)) { done(Result.failure(IllegalStateException("téléchargement déjà en cours"))); return }
        scope.launch(Dispatchers.IO) {
          try {
            if (ed2k.geoIp.size == 0) runCatching { ed2k.geoIp.load() }
            if (!force && geoIpFresh()) return@launch
            val r = runCatching { ed2k.geoIp.update() }
            r.onSuccess { Journal.i("eMule", "Base des pays à jour : $it plages") }
                .onFailure { Journal.w("eMule", "Base des pays : ${it.message}") }
            done(r)
          } finally { geoUpdating.set(false) }
        }
    }

    private fun geoIpFresh() = ed2k.geoIp.size > 0 && ed2k.geoIp.hasV6 && !Due.passed(ed2k.geoIp.updated, 35 * 24 * 3_600_000L)

    private val geoUpdating = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Updates the server list from the directories (at most every 6 h), off the caller's thread. */
    fun updateServerList(force: Boolean = false, done: (String) -> Unit = {}) {
        val e = prefs.settings.value.emule
        if (!force && (!e.updateListOnStart || !Due.passed(e.lastListUpdate, 6 * 3600_000L))) return
        scope.launch(Dispatchers.IO) {
            var added = 0
            val failures = mutableListOf<String>()
            for (url in e.listUrls) {
                runCatching { added += ed2kServers.updateFrom(url) }
                    .onFailure { failures += url.substringAfter("://").substringBefore('/'); Journal.w("eMule", "Liste de serveurs non lue depuis $url : ${it.message}") }
            }
            ed2kServers.save()
            if (failures.size < e.listUrls.size) prefs.update { it.copy(emule = it.emule.copy(lastListUpdate = System.currentTimeMillis())) }
            done(
                if (failures.size == e.listUrls.size) "Liste non mise à jour : aucun annuaire n'a répondu"
                else "$added nouveau(x) serveur(s)" + if (failures.isEmpty()) "" else " · sans réponse : ${failures.joinToString()}",
            )
        }
    }
}

/** First letter up, except brand names written lower-case on purpose (eMule). */
private fun String.sentence(): String = if (startsWith("eMule")) this else replaceFirstChar { it.uppercase() }

/** RS-56: search hits passed to the index at once at most. */
private const val SEEN_BATCH_MAX = 2_000

/**
 * RS-90: the multicast lock BitTorrent's local peer discovery needs on Android: LSD on, on Wi-Fi,
 * the local network allowed, the engine running and at least one public torrent not paused (a
 * private torrent never uses LSD).
 */
internal fun lsdLockWanted(lsd: Boolean, wifi: Boolean, localNetwork: Boolean, running: Boolean, publicActive: Boolean): Boolean =
    lsd && wifi && localNetwork && running && publicActive

/** RS-90: a torrent that announces itself on the local network now: public and running (queued, finished or in error ones do not). */
internal fun lsdAnnouncing(t: fr.lillite.partage.bittorrent.BtTorrent): Boolean = !t.isPrivate && t.state in LSD_STATES

private val LSD_STATES = setOf(
    fr.lillite.partage.core.TransferState.METADATA,
    fr.lillite.partage.core.TransferState.CHECKING,
    fr.lillite.partage.core.TransferState.DOWNLOADING,
    fr.lillite.partage.core.TransferState.STALLED,
    fr.lillite.partage.core.TransferState.SEEDING,
)

/** libtorrent's local service discovery (BEP 14), multicast on the Wi-Fi only (CX-51). */
private const val LSD_PORT = 6771

/** CX-56: how long after a network change I2P's peer test still speaks of the previous network. */
private const val I2P_RETEST_MS = 10 * 60_000L

/** RS-42: Jackett's aggregate indexer (/api/v2.0/indexers/all/…), which fans out to every tracker it fronts. */
private fun jackettAll(url: String): Boolean = url.contains("/indexers/all/", ignoreCase = true)

/** RS-42: the kinds of indexer that are not Torznab (every other kind is read as Torznab, as in the search). */
private val NOT_TORZNAB = setOf("rss", "peertube", "page")

/** Where the engines' background work runs; ended from the start in [rescue] (PN-21): whatever is launched there does nothing. */
internal fun engineScope(rescue: Boolean): CoroutineScope =
    CoroutineScope(SupervisorJob().also { if (rescue) it.cancel() } + Dispatchers.Default + BackgroundErrors.handler("Réseaux"))
>>>>>>> origin/claude/project-thread-dej9dj-automatisation
