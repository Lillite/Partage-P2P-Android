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
        scope.launch(Dispatchers.IO) { wifiAndMobile.step() } // VT-T15: the Wi-Fi left or came back
        torrent.apply(torrentSettings(l))
||||||| 3b14eba5
        torrent.apply(torrentSettings(l))
        applyBitTorrent()
