package fr.lillite.partage.ed2k

import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Chrono
import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.Seal
import fr.lillite.partage.core.files.TMP_PREFIX
import fr.lillite.partage.core.files.TMP_SUFFIX
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.net.Loopback
import fr.lillite.partage.core.net.MapMethod
import fr.lillite.partage.core.net.MapProtocol
import fr.lillite.partage.core.net.MapResult
import fr.lillite.partage.core.net.MethodMemory
import fr.lillite.partage.core.net.NetGuard
import fr.lillite.partage.core.net.OutsidePort
import fr.lillite.partage.core.net.OutsideState
import fr.lillite.partage.core.net.OutsideWays
import fr.lillite.partage.core.net.PortMapper
import fr.lillite.partage.core.net.PortMapping
import fr.lillite.partage.core.net.SharedPort
import fr.lillite.partage.core.readUpTo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.dkf.jed2k.AddTransferParams
import org.dkf.jed2k.DhtInitialData
import org.dkf.jed2k.PeerInfo
import org.dkf.jed2k.Session
import org.dkf.jed2k.Settings
import org.dkf.jed2k.TransferHandle
import org.dkf.jed2k.Utils
import org.dkf.jed2k.alert.Alert
import org.dkf.jed2k.alert.SearchResultAlert
import org.dkf.jed2k.alert.ServerAlert
import org.dkf.jed2k.alert.ServerConnectionAlert
import org.dkf.jed2k.alert.TransferDiskIOErrorAlert
import org.dkf.jed2k.alert.TransferResumeDataAlert
import org.dkf.jed2k.data.PieceBlock
import org.dkf.jed2k.disk.DesktopFileHandler
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.NodeEntry
import org.dkf.jed2k.protocol.Container
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.SearchEntry
import org.dkf.jed2k.protocol.TransferResumeData
import org.dkf.jed2k.protocol.UInt32
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadNodesDat
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.server.search.SearchRequest
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import org.dkf.jed2k.protocol.kad.PacketCombiner as KadPackets

/**
 * SOCKS5 proxy (eMule's Proxy settings) for every outgoing TCP connection: servers and
 * clients. It does not carry UDP (Kad, server UDP, callbacks) nor incoming connections:
 * those still use the phone's own address, so it is not an anonymity tool; a VPN is.
 */
data class ProxyConfig(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 1080,
    val user: String = "",
    val password: String = "",
    /** Tests: loopback and LAN through the proxy too. */
    val localToo: Boolean = false,
)

data class Ed2kOptions(
    val tcpPort: Int = 4662,
    val kadPort: Int = 4672,
    val connections: Int = 120,
    val connectionsPerSecond: Int = 15,
    val kad: Boolean = true,
    /** Opens the ports on the home router (PCP, NAT-PMP, then UPnP). */
    val portMapping: Boolean = true,
    /** Why the ports are not opened, shown instead of an error (mobile data: no box to ask). */
    val noMappingReason: String? = null,
    /** CX-31: the methods allowed to open the ports; the others are never asked. */
    val mapMethods: Set<MapMethod> = MapMethod.entries.toSet(),
    /** CX-31: lease asked of the box, in seconds (renewed at half, RFC 6886 and 6887). */
    val portLeaseSeconds: Long = 7200,
    /** CX-33: every 10 min, the box is asked whether it still forwards our ports; lost ones are opened again. */
    val portCheck: Boolean = true,
    /** CX-34: a UPnP public port already forwarded to another device: the next free one is taken (up to 10). */
    val portConflictMove: Boolean = true,
    /** Kad contacts with private (LAN) addresses: off on the Internet, as eMule's "filter LAN IPs". */
    val kadLan: Boolean = false,
    /** Connections being opened at once (eMule's half-open limit). */
    val halfOpen: Int = 50,
    /** Seconds to open a connection, and of silence before a client is dropped. */
    val connectTimeout: Int = 30,
    val idleTimeout: Int = 40,
    /** Write buffer for downloads, MiB (blocks of 190 KiB). */
    val diskBufferMb: Int = 32,
    /** Name and mod other clients see (never "eMule": NF-02). */
    val nickname: String = "Partage P2P",
    val modName: String = ModName.DEFAULT,
    /** Minutes between source requests to servers (never under 14) and exchanges with a client (never under 40). */
    val serverSourcesMinutes: Int = 20,
    val sxClientMinutes: Int = 40,
    /** CX-41: a listening port already taken on the phone: the next free one (up to 10) is used and kept. */
    val portBusyNext: Boolean = true,
    /** CX-41: buffers of the TCP links in KiB, 0 = the system's (it tunes them by itself, the best in most cases). */
    val socketSendKb: Int = 0,
    val socketReceiveKb: Int = 0,
    /** CX-41: TCP keep-alive on the server link. */
    val serverKeepAlive: Boolean = true,
    /** Seconds between pings of the server: a link silent for 1.5 times as long is dropped (dead link seen). */
    val serverPingSeconds: Int = 60,
    /** TM-11: a TCP port no box can open (mobile data, two boxes) is opened through the operator's own address translation. */
    val openWithoutBox: Boolean = false,
) {
    /** Server UDP port: eMule's convention is the TCP port + 4 (also used by jed2k). */
    val udpPort: Int get() = tcpPort + 4

    companion object {
        /** ED-83: the highest values the engine takes; the settings screens offer no more. */
        const val MAX_CONNECTIONS_PER_SECOND = 200
        const val MAX_HALF_OPEN = 1_000
    }
}

/**
 * eD2k + Kad engine. Connects to the most reliable server first and moves to
 * the next one on failure; Kad runs alongside so sources keep coming even
 * without a server.
 */
class Ed2kEngine(
    private val dataDir: File,
    downloadDir: File,
    /** The user's server list (server.met), shared with the eMule tab. */
    val serverList: ServerList,
    /** eMule nodes.dat shipped with the app, used when the saved Kad state is empty. */
    private val bundledNodes: () -> ByteArray?,
    options: Ed2kOptions = Ed2kOptions(),
    /** Router address of the current network; the app reads it from Android's routes. */
    private val gateway: () -> InetAddress? = PortMapper::defaultGateway,
    /** False while Android 17+ forbids talking to the home network: no port mapping then. */
    private val localNetworkAllowed: () -> Boolean = { true },
    /** How servers are used (secondary logins, UDP, favourites); read live. */
    serverPolicy: () -> ServerPolicy = { ServerPolicy() },
    /** Files to share besides finished downloads (folders the user picked); read at each scan. */
    private val extraShares: () -> List<ShareSource> = { emptyList() },
    /** Exclusion patterns for shared folders. */
    private val shareExclude: () -> List<String> = { ShareScan.DEFAULT_EXCLUDE },
    /** CM-3: what may be shared of the download folders; the second value tells whether the app downloaded a file. */
    private val ownShares: (List<ShareSource>, (ShareSource) -> Boolean) -> List<ShareSource> = { files, _ -> files },
    /** False pauses hashing (the app says so off the charger when the user wants it). */
    hashAllowed: () -> Boolean = { true },
    /** ED-98: days between two checks of a shared file, 0 while none may run. */
    shareRecheckDays: () -> Int = { 0 },
    /** Upload settings; read every few seconds (Wi-Fi / mobile data). */
    private val uploadConfig: () -> UploadConfig = { UploadConfig() },
    /** Most files offered to each server (servers refuse long lists). */
    private val maxOffered: () -> Int = { 2_000 },
    /** IP filter and bans settings; read every few seconds. */
    private val security: () -> SecurityConfig = { SecurityConfig() },
    /** Address every socket is bound to (the VPN's when eMule is tied to it), null for any. */
    private val bindAddress: () -> java.net.InetAddress? = { null },
    /** Kad settings; read every few seconds. */
    private val kadConfig: () -> KadConfig = { KadConfig() },
    /** Source settings (limits, exchange, dropping, saver); read every few seconds. */
    private val sourceConfig: () -> SourceConfig = { SourceConfig() },
    /** Download settings (queue, priorities, order); read every few seconds. */
    private val downloadConfig: () -> DownloadConfig = { DownloadConfig() },
    /** A download is complete and in its folder (the app copies it elsewhere, scans media…). */
    private val onFinished: (File, Ed2kCategory?) -> Unit = { _, _ -> },
    /** When set, called instead of [onFinished] with the download's id too (finished-file processing). */
    private val onFinishedDownload: ((String, File, Ed2kCategory?) -> Unit)? = null,
    /** Download limit, cross limits, scheduler and adaptive upload; read every second. */
    private val rateConfig: () -> RateConfig = { RateConfig() },
    /** Round trip to a host past the router, ms (null: no answer); blocking, called off the loop. */
    private val latencyProbe: () -> Long? = { null },
    /** Bytes the whole device has sent since boot (null: unknown), for NAFC. */
    private val deviceTxBytes: () -> Long? = { null },
    /** IPv6 and NAT traversal between Partage P2P clients; read every few seconds. */
    private val linksConfig: () -> LinksConfig = { LinksConfig() },
    /** Reserves [size] bytes for [file] on disk (Android: posix_fallocate); false when impossible. */
    private val reserve: (File, Long) -> Boolean = { f, n -> runCatching { java.io.RandomAccessFile(f, "rw").use { it.setLength(n) }; true }.getOrDefault(false) },
    /** SOCKS5 proxy for outgoing TCP; read every few seconds. */
    private val proxyConfig: () -> ProxyConfig = { ProxyConfig() },
    /** NF-09: seals the RSA key on disk (Android Keystore in the app); null keeps eMule's plain cryptkey.dat. */
    sealer: SecretSealer? = null,
    /** Tells two networks with the same router address apart, for the memory of what each box accepts (CX-9). */
    private val networkKey: () -> String? = { null },
    /** Every address the phone has now (CX-1); the JVM's interface list by default. */
    private val liveAddresses: () -> Set<InetAddress> = { interfaceAddresses() },
    /** Clock of the server links (anti-ban waits); moved forward only by tests. */
    private val serverClock: () -> Long = System::currentTimeMillis,
    /** CX-41: the ports were moved because the kept ones were taken on the phone (TCP, UDP): kept from now on. */
    private val onPortsMoved: (Int, Int) -> Unit = { _, _ -> },
    /** TM-11: STUN servers and outside test, null: the port is never opened without the box. */
    private val outsideWays: OutsideWays? = null,
) : TransferEngine {
    /**
     * Folder of new downloads (the user can change it). Downloads in progress stay where they are
     * and move here when they finish; earlier folders are remembered, so their files keep being
     * resumed and shared.
     */
    @Volatile var downloadDir: File = downloadDir
        set(v) {
            val old = field
            field = v
            runCatching { v.mkdirs() }
            if (old.absolutePath != v.absolutePath) {
                rememberFolder(old)
                noteFolder(v) // out of reach at the next start, it is still known as ours
            }
            scope.launch(Dispatchers.IO) { runCatching { shared.rescan() } }
        }
    private val foldersFile = File(dataDir, FOLDERS_FILE)

    /** Free bytes where a folder is (replaced by tests). */
    @Volatile internal var freeSpaceOf: (File) -> Long = { it.usableSpace }

    /** The largest file a folder holds, null without a limit (replaced by the tests). */
    @Volatile internal var largestFile: (File) -> Long? = fr.lillite.partage.core.files.FileLimit::of

    /** Test hook: runs right after a finished file reached its folder, where a kill used to hurt. */
    @Volatile internal var afterMove: ((File) -> Unit)? = null

    /** For tests: the transfer itself is paused, whatever the user asked. */
    internal fun pausedForTest(id: String): Boolean = handle(id)?.isPaused == true

    /** Adds a folder that may still hold downloads of ours (an earlier download folder). */
    @Synchronized
    fun rememberFolder(f: File) {
        if (f.absolutePath != downloadDir.absolutePath) noteFolder(f)
    }

    /**
     * Written at each start too, for the folder in use: when it is out of reach at the next start,
     * the app takes another one, and the downloads left here must still be known as ours.
     */
    @Synchronized
    private fun noteFolder(f: File) {
        val known = previousFolders().map { it.absolutePath }
        if (f.absolutePath in known) return
        runCatching { foldersFile.writeTextAtomically((known + f.absolutePath).takeLast(20).joinToString("\n", postfix = "\n")) }
    }

    private fun previousFolders(): List<File> =
        runCatching { foldersFile.readLines().filter { it.isNotBlank() }.map(::File) }.getOrDefault(emptyList())

    /** The current download folder first, then the earlier ones that still exist. */
    fun downloadFolders(): List<File> =
        (listOf(downloadDir) + previousFolders().filter { it.isDirectory }).distinctBy { it.absolutePath }

    override val network = NetworkId.ED2K
    private val identityStore = IdentityStore(dataDir, sealer)

    /** Ports and switches; the ports change when a VPN forwards other ones (restartOnPorts). */
    @Volatile internal var options: Ed2kOptions = options
        private set

    /** eD2k TCP port while the engine runs (also the port of the IPv6 links), else 0. */
    val runningTcpPort: Int get() = if (session != null) options.tcpPort else 0
    val currentOptions: Ed2kOptions get() = options

    /** CX-41: the server link's keep-alive and buffers (diagnostic and tests), null without a link. */
    internal fun serverLinkSocket(): Triple<Boolean?, Int?, Int?>? = session?.serverConnection?.let { c ->
        Triple(c.socketOption(java.net.StandardSocketOptions.SO_KEEPALIVE), c.socketOption(java.net.StandardSocketOptions.SO_SNDBUF), c.socketOption(java.net.StandardSocketOptions.SO_RCVBUF))
    }

    /**
     * Listens on other ports (the ones a VPN forwards): eMule restarts, its downloads go
     * on. TCP gives the high ID; [kadPort] is the UDP port (Kad, reasks, callbacks).
     */
    /**
     * New options from the settings. Ports, Kad and port mapping restart the engine when it
     * runs; the rest applies within seconds.
     */
    @Synchronized
    fun reconfigure(o: Ed2kOptions) {
        val cur = options
        if (o == cur) return
        val restart = o.tcpPort != cur.tcpPort || o.kadPort != cur.kadPort || o.kad != cur.kad ||
            o.kadLan != cur.kadLan || o.diskBufferMb != cur.diskBufferMb
        val running = session != null && restart
        if (running) { Journal.i(TAG, "Nouveaux réglages de connexion : redémarrage"); stop() }
        options = o
        if (running) start()
        // Port mapping on or off (Wi-Fi ↔ mobile data, or the setting): applied live, without
        // cutting the server and every source as a restart would.
        else if (session != null && o.portMapping != cur.portMapping) applyPortMapping()
        // CX-31: another set of methods or another lease: asked again at once, the rules of a
        // method now off are closed first (same job, so the close never removes a new rule)
        else if (session != null) mappingSettingsChanged(o, cur)
        applyOutside()
    }

    /** CX-31: another set of methods or another lease, port mapping still on (part of [reconfigure]). */
    private fun mappingSettingsChanged(o: Ed2kOptions, cur: Ed2kOptions) {
        val same = o.mapMethods == cur.mapMethods && o.portLeaseSeconds == cur.portLeaseSeconds && o.portConflictMove == cur.portConflictMove
        if (!o.portMapping || same) return
        Journal.i(TAG, "Méthodes d'ouverture ou bail changés : ports demandés à nouveau")
        // our own rules made by a method now off are closed (the only call it still gets: to undo
        // what it opened); the one made with it alongside another method too
        val close = mappings.values.filter { it.method !in o.mapMethods || (it.alsoBy != null && it.alsoBy !in o.mapMethods) }
            .map { if (it.method in o.mapMethods) it.copy(method = it.alsoBy!!, alsoBy = null) else it.copy(alsoBy = it.alsoBy?.takeIf { a -> a !in o.mapMethods }) }
        mapper.forgetFailures() // a method just turned on is not skipped by an old failure
        srv.portsTargetChanged()
        mappingJob?.cancel(); mappings.clear(); mappedFor = null; pendingTarget = mappingTarget(); mapPorts(close = close)
    }

    /**
     * CX-41: the kept ports are taken on the phone (another app, a crashed run): the next free TCP
     * port (with its UDP port + 4) and the next free UDP port are used, up to 10 tries each, and
     * kept (the app saves them). Off with the setting, or when a VPN forwards these very ports.
     */
    private fun movePortsIfTaken() {
        val o = options
        if (!o.portBusyNext) return
        // the address eMule will listen on (a VPN's), or every address
        val at = runCatching { bindAddress() }.getOrNull()
        fun keptFree() = PortProbe.allFree(o.tcpPort, o.udpPort, o.kadPort.takeIf { o.kad }, at)
        // our own previous run may still be letting go of them: a moment before moving, longer
        // right after a stop of ours (its threads are given up to 5 s to end)
        val waits = if (System.currentTimeMillis() - lastStopAt < RECENT_STOP_MS) KEPT_PORT_WAITS_AFTER_STOP else KEPT_PORT_WAITS
        var n = 0
        while (!keptFree() && n++ < waits) Thread.sleep(KEPT_PORT_WAIT_MS)
        if (keptFree()) return
        val tcp = PortProbe.next(o.tcpPort, avoid = emptySet(), max = 65_531) { PortProbe.tcpFree(it, at) && PortProbe.udpFree(it + 4, at) } ?: o.tcpPort
        val kad = if (!o.kad) o.kadPort else PortProbe.next(o.kadPort, avoid = setOf(tcp + 4)) { PortProbe.udpFree(it, at) } ?: o.kadPort
        if (tcp == o.tcpPort && kad == o.kadPort) return
        synchronized(this) {
            // the options changed meanwhile (a VPN's ports, the settings): they win, nothing is moved
            if (options !== o) return
            Journal.w(TAG, "Port déjà pris sur le téléphone : TCP ${o.tcpPort} → $tcp, UDP ${o.kadPort} → $kad (gardés)")
            options = o.copy(tcpPort = tcp, kadPort = kad)
            runCatching { onPortsMoved(tcp, kad) }
        }
    }

    /** When this engine last stopped (CX-41: its sockets may still be closing). */
    @Volatile private var lastStopAt = 0L

    @Synchronized
    fun restartOnPorts(tcpPort: Int, kadPort: Int) {
        if (tcpPort == options.tcpPort && kadPort == options.kadPort) return
        val running = session != null
        Journal.i(TAG, "Nouveaux ports : TCP $tcpPort, UDP $kadPort" + if (running) " (redémarrage)" else "")
        if (running) stop()
        // CX-41: the ports a VPN forwards are never moved
        options = options.copy(tcpPort = tcpPort, kadPort = kadPort, portBusyNext = false)
        if (running) start()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("eMule"))

    @Volatile private var session: Session? = null
    @Volatile private var kad: DhtTracker? = null
    /** Kad joined through the eD2k clients met (eMule sources report, SE-11). */
    private val kadPeers = KadPeerBootstrap({ kad })
    /**
     * LowID to LowID through servers that coordinate it (ed2k-server, Lugdunum), over the uTP of
     * [emuleAiNatT] (TM-1). Silent while Kad, whose socket it uses, or NAT traversal is off.
     */
    val serverNatT = ServerNatT(
        userHash = { session?.settings?.userAgent?.value },
        // a port nobody can reach is precisely the case this is for: no « open port » condition here.
        // Through a proxy the server would see its address, not ours.
        udpPort = { if (kad != null && emuleAiNatT.enabled && session?.proxy == null) session?.kadPort ?: 0 else 0 },
        cryptMode = { session?.obfuscationMode ?: 0 },
    )
    private var kadId: KadId? = null
    private var pump: Job? = null
    private val sourceSaver by lazy { SourceSaver(File(dataDir, "sources")) }
    private val survival by lazy { SourceSurvival(File(dataDir, "sources-suivi")) }
    private val resumeDir = File(dataDir, "resume").apply { mkdirs() }
    private val kadFile = File(dataDir, "kad.state")
    /** Last nodes.dat the user imported (file or nodeslist link). */
    private val userNodesFile = File(dataDir, "nodes.dat")
    private val hashFile = File(dataDir, "userhash")
    private val results = MutableSharedFlow<SearchResultAlert>(extraBufferCapacity = 32)
    private val serverSearchLock = Mutex()
    /** Kad searches at the same time: each has its own answer listener, so they can overlap. */
    private val kadSlotCount = kadConfig().parallelSearches.coerceIn(1, 10)
    internal val kadSearchSlots = kotlinx.coroutines.sync.Semaphore(kadSlotCount)
    /** Our recent keyword and notes searches, for the Kad screen. */
    private val kadSearches = java.util.ArrayDeque<KadSearchInfo>()
    /** Contacts once a minute over 24 h. */
    private val kadHistory = java.util.ArrayDeque<Int>()
    private val errors = ConcurrentHashMap<String, String>()

    private val srv = Ed2kServers(
        serverList, serverPolicy, lastHighFile = File(dataDir, "dernier-serveur-id-haute"), now = serverClock, asksFile = File(dataDir, "demandes-sources.bin"),
        restsFile = File(dataDir, "serveurs-au-repos.tsv"),
    )
    private val credits = Credits(File(dataDir, "clients.met"))
    /** Files we share, hashed once and kept in known.met. */
    val shared = SharedFiles(dataDir, ::shareSources, hashAllowed, recheckDays = shareRecheckDays)
    private val uploads = Ed2kUploads(shared, credits).also { u ->
        // AE-9: servers named by clients join the list, in quarantine (eMule's "from clients")
        val fromClients = ClientServers(serverList)
        u.serverSeen = { fromClients.seen(it) }
    }
    private val queueFile = File(dataDir, "file-attente.tsv")
    /** ipfilter.dat, loaded at start, updated from the configured address. */
    val ipFilter = IpFilter(dataDir)
    @Volatile private var rsaKey: RsaKey? = null
    /** Secure identification: proves who is who before credits count. */
    val identity = Ed2kIdentity({ rsaKey }, credits, { session?.clientId ?: 0 })
    /** Banned clients (by user hash and address). */
    val bans = Bans(dataDir, aside = { write -> scope.launch(Dispatchers.IO) { write() } })
    /** Leecher detection (ED-58): known mods and names, impossible hashes, stolen credits, hammering. */
    val antiLeech = AntiLeech(bans, identity::state)
    /** Friends, messages, shared-file listings and comments (ED-66 to ED-68). */
    /** Statistics and graphs (ED-69, ED-70). */
    val stats = Ed2kStats(File(dataDir, "stats.txt"))
    /** Countries of clients and servers (ED-76), from a local base the user downloads. */
    val geoIp = GeoIp(File(dataDir, "geoip.bin"))

    // ---- rates: download limit, cross limits, scheduler, USS / NAFC (ED-73 to ED-75) ----
    private val speedSense = SpeedSense()
    @Volatile private var probing = false
    @Volatile private var measuredLatency: Long? = null
    private var lastProbe = 0L
    @Volatile private var latencyFresh = false
    private var lastTx: Pair<Long, Long>? = null
    @Volatile private var deviceUpRate: Long? = null
    private val _rates = MutableStateFlow(RateStatus())
    val rateStatus: StateFlow<RateStatus> = _rates.asStateFlow()

    private fun applyRates(s: Session) {
        if (measuring) return
        val base = uploadConfig()
        val rc = rateConfig()
        val rule = Schedule.active(rc.schedule)
        val userUp = rule?.upKiB?.let { it * 1024L } ?: base.maxRate
        val ourRate = uploads.state.value.rate
        // NAFC: the device's upload rate from its byte counter.
        val now = System.currentTimeMillis()
        val tx = deviceTxBytes()
        deviceUpRate = if (tx == null) null else lastTx?.let { (t0, b0) -> if (now > t0) (tx - b0).coerceAtLeast(0) * 1000 / (now - t0) else null }
        if (tx != null) lastTx = now to tx
        // Probe every 5 s while eMule sends; idle, once a minute is enough for the quiet baseline.
        if (rc.speedSense == SpeedSenseMode.LATENCY && !probing && (ourRate > 0 || now - lastProbe >= 60_000)) {
            probing = true
            lastProbe = now
            scope.launch(Dispatchers.IO) {
                try { measuredLatency = runCatching { latencyProbe() }.getOrNull(); latencyFresh = true } finally { probing = false }
            }
        }
        val sensed = when {
            !base.enabled -> { speedSense.reset(); 0L }
            // Idle between two probes: the old reading must not move the limit again.
            rc.speedSense == SpeedSenseMode.LATENCY && ourRate == 0L && !latencyFresh -> speedSense.limit
            else -> speedSense.step(rc.speedSense, rc, userUp, ourRate, measuredLatency, deviceUpRate).also { latencyFresh = false }
        }
        val up = minLimit(minLimit(userUp, sensed), rc.cpuUpCap)
        val pause = rule?.pause == true
        uploads.config = base.copy(
            enabled = base.enabled && !pause,
            maxRate = up,
            slots = rule?.slots ?: base.slots,
        )
        // Cross limits follow the upload limit the user asked for, not the sensed one: a
        // saturated line must not cut the download too.
        val cross = if (rc.crossLimits && base.enabled) CrossLimit.downCap(userUp) else 0
        val userDown = rule?.downKiB?.let { it * 1024L } ?: rc.downLimit
        val ratioCap = if (rc.enforceRatio > 0) maxOf(ourRate * rc.enforceRatio, ENFORCE_FLOOR) else 0L
        val down = if (pause) 1L else minLimit(minLimit(minLimit(userDown, cross), ratioCap), rc.cpuDownCap)
        s.downloadRateLimit = down
        val conns = rule?.connections ?: options.connections
        val o = options
        s.configure {
            it.sessionConnectionsLimit = conns.coerceAtLeast(5)
            it.maxConnectionsPerSecond = o.connectionsPerSecond.coerceIn(1, Ed2kOptions.MAX_CONNECTIONS_PER_SECOND)
            it.maxHalfOpen = o.halfOpen.coerceIn(1, Ed2kOptions.MAX_HALF_OPEN)
            it.connectTimeout = o.connectTimeout.coerceIn(5, 120)
            it.peerConnectionTimeout = o.idleTimeout.coerceIn(10, 600)
            it.serverSourcesMinutes = o.serverSourcesMinutes
            it.sxClientMinutes = o.sxClientMinutes
            it.clientName = o.nickname.ifBlank { "Partage P2P" }
            it.modName = ModName.shown(o.modName)
        }
        _rates.value = RateStatus(
            upLimit = if (pause) 0 else up, downLimit = if (pause) 0 else down,
            crossRatio = if (rc.crossLimits && base.enabled && !pause) CrossLimit.ratio(userUp) else null,
            rule = rule?.let { it.name.ifBlank { it.describe() } }, paused = pause,
            senseLimit = sensed, latencyMs = speedSense.lastLatency, baselineMs = speedSense.baseline,
            otherAppsUp = speedSense.otherUp, ratioCap = ratioCap,
        )
    }

    /**
     * « Capacité de la ligne »: runs the speed test (blocking, a few tens of megabytes: Wi-Fi
     * only) and keeps its result. eMule's upload is paused meanwhile so it does not skew it.
     */
    fun measureLine(url: String = LineSpeed.DEFAULT_URL): Result<LineCapacity> {
        if (measuring) return Result.failure(IllegalStateException("mesure déjà en cours"))
        measuring = true
        val s = session
        val before = s?.downloadRateLimit
        val wasEnabled = uploads.config.enabled
        return try {
            uploads.config = uploads.config.copy(enabled = false)
            s?.downloadRateLimit = 1
            runCatching { LineSpeed.measure(url) }.onSuccess {
                stats.setLine(it); stats.save()
                Journal.i("eMule", "Capacité de la ligne : ${it.down * 8 / 1000} kbit/s en réception, ${it.up * 8 / 1000} kbit/s en envoi")
            }.onFailure { Journal.w("eMule", "Mesure de la ligne impossible : ${it.message}") }
        } finally {
            uploads.config = uploads.config.copy(enabled = wasEnabled)
            if (s != null && before != null) s.downloadRateLimit = before
            measuring = false
        }
    }

    /** True during the speed test: the rate loop leaves the limits alone. */
    @Volatile private var measuring = false

    private val _events = kotlinx.coroutines.flow.MutableSharedFlow<Ed2kEvent>(extraBufferCapacity = 16)
    /** What deserves a notification (ED-72): high ID lost, server lost, disk almost full, file finished. */
    val events: kotlinx.coroutines.flow.SharedFlow<Ed2kEvent> = _events

    @Volatile private var wasHighId = false

    @Volatile private var lastServer: String? = null

    /** Server lost and not back yet, with when (« Serveur eMule perdu » waits [serverLostGraceMs]). */
    @Volatile private var lostServer: String? = null

    @Volatile private var lostAt = 0L

    /**
     * A server link that drops and comes back by itself (a reconnection for a high ID or a new
     * public port, the next server after a failure) says nothing; a server still lost after this
     * wait is told (« Serveur eMule perdu »). Tests shorten it.
     */
    @Volatile internal var serverLostGraceMs = SERVER_LOST_GRACE
    private var diskWarnedAt = 0L

    private val MAX_FORBIDDEN = 500
    /** Files of a full backup (configuration only: small, and nothing that a new phone could not use). */
    private val backupNames = listOf(
        "amis.txt", "clients.met", "known.met", "fakes.txt", "notes-clients.tsv", "notes-en-cours.tsv", "bans.tsv",
        "categories.properties", "history.tsv", "server.met", "stats.txt", "aich-trusted.tsv",
        PrivateFiles.NAME, // without it, files for some people only would come back open to all
    )
    private val GRAPH_POINTS = 360
    /** Enforce Ratio never holds the download below this (a start needs some data to share). */
    private val ENFORCE_FLOOR = 10 * 1024L
    /** Clients met this session, and our private notes on them. */
    val metClients = MetClients(dataDir)
    /**
     * Per software (family: first word, "eMule", "aMule", a mod name…), among the clients met
     * this session: how many, and what we sent to them and got from them (all sessions).
     */
    fun softwareTraffic(): List<SoftwareTraffic> = metClients.clients.value
        .groupBy { (it.software ?: "inconnu").substringBefore(' ').ifBlank { "inconnu" } }
        .map { (name, list) ->
            var up = 0L; var down = 0L
            list.forEach { c -> if (c.key.length == 32) credits.get(c.key).let { up += it.uploaded; down += it.downloaded } }
            SoftwareTraffic(name, list.size, up, down)
        }.sortedByDescending { it.uploaded + it.downloaded + it.clients }

    /** What we sent to and received from [userHash], all sessions (clients.met). */
    fun creditOf(userHash: String): Credit = credits.get(userHash)
    val community = Community(dataDir, { shared.files.value }, { session }, { session?.clientId ?: 0 }, { advertisedTcpPort() })
    /** Attachments we send: copied here by the app, shared with their recipient only. */
    val attachmentDir = File(dataDir, "pieces-jointes")
    /** Address the sockets are bound to (VPN), null when not bound. */
    @Volatile var boundTo: String? = null
        private set

    /** Publishes our shared files on Kad (keywords, sources, notes). */
    /** The Partage P2P directory (voluntary profiles on Kad). */
    val directory = Directory({ kad }, ::directoryMe, file = File(dataDir, "annuaire.tsv"))

    /** Searches between users of the app in their shared DHT indexes (core SharedIndex). */
    val indexExchange = IndexExchange({ session })

    /** Directory members who share their index and can be reached directly. */
    fun indexPeers(): List<fr.lillite.partage.core.IndexPeer> =
        if (session == null) emptyList() else directory.members.value.filter { it.indexEntries > 0 && !it.firewalled }
            .sortedByDescending { it.indexEntries }.map(indexExchange::peer)
    /** Media details of shared files (length, bitrate…), published with the keywords. */
    val mediaInfo = MediaInfoStore(dataDir)
    /** Set by the app: reads a file's media details (Android's MediaMetadataRetriever). */
    @Volatile var mediaExtractor: ((KnownFile) -> MediaInfo?)? = null
    /** Rarity of the shared files on Kad (one lookup every 3 min, each file once a day). */
    val rarity = Rarity(dataDir, { md4, size ->
        val k = kad ?: return@Rarity null
        // An almost empty routing table would find nothing and call every file rare.
        val nodes = runCatching { k.routingTableSize.let { it.left + it.right } }.getOrDefault(0)
        if (nodes < 50) return@Rarity null
        val me = KadId(userHash())
        // a background search: each node's last allowed request of the minute stays the user's
        kadAsk(background = true) { l -> k.searchSources(Hash.fromString(md4.uppercase()), size, l) }.count { it.kid != me }
    })

    val kadPublisher = KadPublisher(dataDir, { kad }, ::kadFiles, ::kadMe, media = mediaInfo::get, aich = ::kadAichRoot)

    /** RS-44: the AICH root our keyword publishes carry (Kad 9): only one we verified, of a shared file. */
    private fun kadAichRoot(f: KnownFile): ByteArray? =
        runCatching { shared.get(f.md4Hex)?.let { aich.verifiedRoot(f.md4Hex, it) } }.getOrNull()

    /**
     * What Kad publishes: the shared files and, RS-91, the files being downloaded that already
     * have a complete part (eMule publishes its part files too; the servers get them already),
     * when « share incomplete files » is on. Files for some people only are never published.
     */
    private fun kadFiles(): List<KnownFile> {
        val partial = if (!uploads.config.shareIncomplete) emptyList() else runCatching {
            session?.transfers.orEmpty().filter { it.isValid && !it.isFinished && it.status.numPieces > 0 }
                .map { t -> partialKnown(t.hash.value, t.size, t.file?.name ?: t.hash.toString(), t.file?.absolutePath.orEmpty()) }
        }.getOrDefault(emptyList())
        return kadPublishList(shared.files.value.map { it.known }, partial) { community.privateFiles.isPrivate(it) }
    }


    /** Kad buddies: ours when firewalled, and the client we relay for when open. */
    val buddy = Ed2kBuddy(
        session = { session },
        kad = { kad },
        open = { kadTcpOpen() },
        needBuddy = { kad != null && !kadTcpOpen() && kadTcpFirewalled == true && !kadDirect() },
        hold = { kadDirect() },
        memory = File(dataDir, "kad_relais.txt"),
        hasFile = { h -> shared.get(h.toString().lowercase()) != null || runCatching { session?.transferHashes()?.contains(h) }.getOrNull() == true },
    )

    /** IPv6 and NAT traversal between Partage P2P clients (low ID mitigations, step 9). */
    val links: Ed2kLinks = Ed2kLinks(
        session = { session },
        kad = { kad },
        userHash = { userHash().getValue() },
        tcpPort = { options.tcpPort },
        bind = { session?.bindAddress },
        firewalled = { !kadTcpOpen() },
        blocked = { a -> peerFilter.blocked(a) },
        ownIpv6 = { Ipv6Link.announceable(vpnAddresses()) },
    )

    /**
     * VP-2: the addresses of the VPN that carries the app's traffic (empty when they are not known),
     * or null without a VPN; given by the app.
     */
    @Volatile var vpnAddresses: () -> List<InetAddress>? = { null }

    /** VP-2: the IPv6 addresses listened on and announced follow the VPN now, not at the next minute. */
    fun followVpn() { if (session != null && !mutedIfHeld()) scope.launch(Dispatchers.IO) { if (session != null && !muted) runCatching { links.tick() } } }

    /** VP-4: told to say nothing more (see [mute]), until the next start. */
    @Volatile var muted = false
        private set

    /** VP-4: everything may be held while the start, which nobody can stop, goes on: muted then. */
    private fun mutedIfHeld(): Boolean {
        if (!muted && NetGuard.why() != null) mute()
        return muted
    }

    /** End of a start that was muted under way: the servers' UDP channel opened after the cut. */
    private fun cutIfHeld() { if (mutedIfHeld()) srv.cutUdp() }

    /** VP-4: servers, clients and Kad closed at once, ahead of [stop], which then saves what it must. Never waits. */
    fun mute() {
        val s = session ?: return
        muted = true
        outside?.stop()
        // before the clients: their ends would go out by these sockets
        links.cut()
        srv.cutUdp()
        kad?.abort()
        s.mute()
    }

    /** eMuleAI's NAT traversal between low IDs (rendezvous through Kad buddies, uTP). */
    val emuleAiNatT = EmuleAiNatT(
        sendClientUdp = { op, p, to -> kad?.sendClientUdpNow(op, p, to) ?: false },
        sendFrame = { type, p, to -> kad?.sendNatFrame(type, p, to) ?: false },
        userHash = { userHash().getValue() },
        cryptOptions = { connectOptions() },
        publicIp = { kadExternalAddress?.takeIf { it.isNotBlank() && it != "0.0.0.0" }?.let { runCatching { java.net.InetAddress.getByName(it) }.getOrNull() } },
        kadPort = { options.kadPort },
        firewalled = { !kadTcpOpen() },
        blocked = { a -> peerFilter.blocked(a) },
        onOutgoing = { c, user, file -> links.bridgeSource(c, user, file, overKad = true) },
        onIncoming = { c, user -> links.bridgeIncoming(c, user, overKad = true) },
        onMet = { c, user, file, way -> links.bridgeMet(c, user, file, server = way == JoinWay.SERVER || way == JoinWay.OTHER_SERVER) },
        onAwaited = { user, file -> session?.expectCallback(user, file) },
        onMetIncoming = { c, user -> links.bridgeIncoming(c, user, overKad = true) },
        directRequest = ::directRequest,
        outside = { a -> options.kadLan || org.dkf.jed2k.kad.FirewallCheck.fromInternet(a) },
    )

    /** OP_DIRECTCALLBACKREQ's content: our TCP port, user hash and options, uTP NAT traversal said. */
    private fun directRequest(): ByteArray? {
        val s = session ?: return null
        return ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(s.advertisedPort.toShort()).put(userHash().getValue(), 0, 16).put(emuleAiNatT.options().toByte()).array()
    }

    /** What each way of joining a client nobody can connect to gave since the start (TM-1). */
    fun joins(): Map<JoinWay, JoinCount> = emuleAiNatT.counters.snapshot()

    init {
        serverNatT.udpSend = { _, op, p, to -> kad?.sendServerUdpNow(op, p, to) }
        serverNatT.rawSend = { d, to -> kad?.sendRawNow(d, to) }
        serverNatT.transport = NatPunchTransport { r -> emuleAiNatT.punch(r) }
        serverNatT.wantKey = { srv.wantKey(it) }
        serverNatT.linked = emuleAiNatT::linked
        srv.onAccess = serverNatT::onServerStatus
        srv.lowIdSources = { at, hash, ids ->
            val file = Hash.fromBytes(hash)
            ids.forEach { serverNatT.askForeign(at, it, file) }
        }
    }

    /**
     * eMule Qt's IPv6 extension on servers (SE-18): our IPv6 in the login, IPv6 sources dialled
     * directly through Partage's IPv6 link, the server's verdict and the IPv6 callback.
     */
    val serverIpv6 = ServerIpv6(
        ours = { links.ipv6Address() },
        reach = { file, at, hash, crypt -> links.reachIpv6(file, at, hash, crypt) },
        callBack = { at, obfuscate -> links.ipv6ForUpload(at, obfuscate) },
        blocked = { a -> peerFilter.blocked(a) },
        onServerAddress = { sc, v6 -> serverList.setIpv6(sc.identifier, v6.hostAddress.substringBefore('%')) },
        fallback = { sc, lowId, file -> serverNatT.lowToLow(sc, lowId, file) },
    )

    init {
        srv.ipv6Sources = { hash, list -> serverIpv6.udpSources(Hash.fromBytes(hash), list) }
    }

    /** AICH: answers for our files, repair of corrupt downloads. */
    val aich = Ed2kAich(dataDir, shared, bans, { session })
    /** Partage clients on the same local network (off unless [setLanCast]). */
    val lanCast = LanCast({ userHash().getValue() }, { options.tcpPort })
    @Volatile private var lanWanted = false

    /**
     * LanCast on or off (the app turns it on only on Wi-Fi, with the user's setting, and holds
     * a multicast lock meanwhile). Applied now if eMule runs, else at the next start.
     */
    fun setLanCast(on: Boolean) {
        if (on == lanWanted) return
        lanWanted = on
        if (session == null) return
        scope.launch(Dispatchers.IO) { if (on) lanCast.start() else { lanCast.stop(); lanGiven.clear() } }
    }

    /** "peer|download" pairs already given to jed2k, so a LAN client is added once per file. */
    private val lanGiven = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var filterServers = true
    @Volatile private var whitelist = IpRanges(emptyList())
    @Volatile private var whitelistRaw: List<String> = emptyList()
    @Volatile private var staticRaw: List<String> = emptyList()
    @Volatile private var staticBlock = IpRanges(emptyList())
    private val peerFilter: org.dkf.jed2k.PeerFilter = object : org.dkf.jed2k.PeerFilter {
        // Loopback while a bridge is open: our own bridges (IPv6, NAT traversal), whose real address was checked before.
        private fun bridged(a: java.net.InetAddress) = a.isLoopbackAddress && links.bridge.active
        // A Partage client heard on our own Wi-Fi (LanCast): IP filters list private ranges as bogons.
        private fun lanPeer(a: java.net.InetAddress) = lanCast.running && lanCast.isPeer(a)
        override fun blocked(address: java.net.InetAddress): Boolean =
            !bridged(address) && !whitelist.contains(address) && !lanPeer(address) &&
                (staticBlock.contains(address) || ipFilter.match(address) != null || bans.find(null, address.hostAddress) != null)

        override fun bannedUser(userHash: org.dkf.jed2k.protocol.Hash, address: java.net.InetAddress?): Boolean =
            bans.find(userHash.getValue().joinToString("") { "%02x".format(it) }, address?.takeIf { !bridged(it) }?.hostAddress) != null
    }
    /** Uploads and the waiting queue, for the Envois screen. */
    val uploadState: StateFlow<UploadState> get() = uploads.state

    /** Times each 180 KiB block of a shared file was sent in full this session (spread bar). */
    fun spreadOf(md4Hex: String): IntArray? = uploads.spreadOf(md4Hex)
    @Volatile private var offerWanted = true
    @Volatile private var lastOffer = 0L

    /** SV-39: servers that just took us in and do not have our files yet. */
    private val offerTo = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Paths of downloads in progress: never shared as if complete. */
    @Volatile private var activePaths: Set<String> = emptySet()
    @Volatile private var lastNodesFetch = 0L
    @Volatile private var sessionDeadLogged = false
    /** Transfers whose resume alert stop() is waiting for. */
    private val pendingResume = ConcurrentHashMap.newKeySet<String>()

    /** The same for [saveNow], which may run while the engine stops. */
    private val pendingSave = ConcurrentHashMap.newKeySet<String>()

    private val _status = MutableStateFlow(EngineStatus(false, "eMule arrêté"))
    override val status: StateFlow<EngineStatus> = _status.asStateFlow()
    private val _state = MutableStateFlow(Ed2kState(ports = ports()))
    /** Everything the eMule tab shows: server, ID, Kad, ports, rates. */
    val state: StateFlow<Ed2kState> = _state.asStateFlow()
    /** Replaced only by tests (a fake box on the loopback). */
    internal var mapper = PortMapper(
        gateway = { gateway() }, description = "Partage P2P eMule", log = { Journal.i(TAG, it) },
        memory = MethodMemory.InFile(File(dataDir, "box-methodes.tsv")), networkKey = networkKey,
        methods = { options.mapMethods }, moveOnConflict = { options.portConflictMove },
    ).also { it.onBoxRestart = { boxRestarted = true } }
        set(v) { field = v; v.onBoxRestart = { boxRestarted = true } }

    /** CX-32: set by the mapper when the box's epoch went back; the engine loop opens every port again. */
    @Volatile private var boxRestarted = false

    /** CX-32: when the ports were last asked again after a restart (monotonic ms). */
    @Volatile private var lastRestartRemap = Long.MIN_VALUE / 2

    /** CX-32: listener of the box's announcements (224.0.0.1:5350) while eMule runs with port mapping. */
    @Volatile private var announcements: AutoCloseable? = null

    /** CX-32: port the announcements are listened on; tests use a free one. */
    internal var announcePort = 5350

    /** CX-35: waits between two tries when the box did not open every port (5 s, 30 s, 2 min, 10 min, then every 30 min). */
    internal var portRetryDelaysMs = PORT_RETRY_DELAYS_MS
    /** The first server login waits for the ports until then at most (CX-7); 0 = no wait. */
    @Volatile private var portsWaitUntil = 0L
    /** How long the first login waits for the ports (CX-7); tests set 0 to measure the old behaviour. */
    @Volatile internal var portsWaitMs = PORTS_WAIT_MS
    /** Set by the mapping thread, read by the engine loop (CX-8). */
    @Volatile private var portsJustOpened = false
    /** The mapping attempt ended (opened or not): the waiting login goes now. */
    @Volatile private var portsSettled = false
    /** Box and local addresses the current mappings were made for (CX-2): another one = map again. */
    @Volatile private var mappedFor: String? = null
    /**
     * Generation of the mapping work (review of lot 1): a cancelled job's threads still finish,
     * and only the current generation may store results or end the login's wait.
     */
    private val mappingGen = java.util.concurrent.atomic.AtomicInteger()
    private val mappings = ConcurrentHashMap<String, PortMapping>()
    @Volatile private var mappingNote: String? = null
    @Volatile private var mappingJob: Job? = null
    private val _transfers = MutableStateFlow<List<TransferInfo>>(emptyList())
    override val transfers: StateFlow<List<TransferInfo>> = _transfers.asStateFlow()

    /** ED-17: every keyword answer, kept for offline searches. */
    val localIndex = Ed2kIndex(File(dataDir, "index-emule.tsv"))
    val localIndexSearch: SearchSource = Ed2kIndexSource(localIndex)

    /** Set by the app: why eMule is deliberately off (mobile data, quota, heat, VPN), so searches say so at once. */
    @Volatile var offReason: () -> String? = { null }

    /** The session, waiting a little while it starts (a search launched with the app). */
    private suspend fun awaitSession(): Session =
        session ?: offReason()?.let { error(it) } ?: withTimeoutOrNull(SEARCH_WAIT_START) { while (session == null) delay(250); session } ?: error("eMule n'est pas démarré")

    /**
     * The search for which the connected server keeps its « more results » state: it only
     * remembers the last search of the connection, so another search (or a new server) loses it.
     */
    @Volatile private var serverSearchOwner: Pair<Any, String>? = null

    /**
     * Search on the connected server (eMule's "Serveur" search). Each page is one answer of the
     * server; the next one is asked with OP_QUERY_MORE_RESULT (eMule's « Plus » button) for as long
     * as the server says it has more. How many it keeps is the server's own setting.
     */
    val serverSearch: SearchSource = object : fr.lillite.partage.core.PagedSearchSource {
        override val name = "Serveur eD2k"
        override val network = NetworkId.ED2K

        // The server keeps the « more results » of one search only: the other titles of a work
        // get their first page, never further pages (they would replay the main one's), and few
        // of them (server flood limits).
        override val maxTitles = SearchSource.CAREFUL_TITLES
        override val variantPages = false

        // RS-190: « Chercher encore plus » keeps the official client's pace on a server
        override val furtherGapMillis = SERVER_SEARCH_GAP_MS

        /** Alone (saved searches): every page the server has, as eMule's « Plus » until the end. */
        override fun search(query: SearchQuery): Flow<SearchHit> = flow {
            val p = pages(query, askAgain = false)
            var pages = 0
            while (pages++ < 100 && p.next { emit(it) }) Unit
        }

        override fun pager(query: SearchQuery) = pages(query, askAgain = true)

        /** [askAgain]: a server that stays silent is an error, asked the same page later; otherwise the end of its pages. */
        @Suppress("LongMethod") // one page: the primary server and the others, together
        private fun pages(query: SearchQuery, askAgain: Boolean): fr.lillite.partage.core.SearchPager {
            if (hashTarget(query.text) != null) return fr.lillite.partage.core.SearchPager { false }
            val owner = Any()
            var pages = 0
            var primaryDone = false
            val seen = HashSet<String>()
            // RS-147: each (link, server) told once
            val told = HashSet<String>()
            // RS-1: each secondary server's own pages, and those that said they have no more
            val secondaryPages = HashMap<String, Int>()
            val secondaryDone = HashSet<String>()
            return fr.lillite.partage.core.SearchPager { emit ->
                val s = awaitSession()
                // A search typed just after launch waits for the first login instead of failing.
                if (withTimeoutOrNull(SEARCH_WAIT_SERVER) { while (srv.primary?.loggedIn != true) delay(250); true } == null)
                    error("Aucun serveur eD2k connecté")
                val server = srv.primary?.entry?.let { "${it.host}:${it.port}" } ?: ""
                val primaryId = srv.primary?.entry?.id
                harvest.pace.userSearched()
                val others = if (kadConfig().search.allServers) {
                    srv.secondaries.filter { it.loggedIn && it.entry.id !in secondaryDone }.map { it.entry.id }
                } else emptyList()
                // RS-185: a server that stays silent is not one that has nothing: it is asked again
                var silent = false
                // RS-1: the secondary servers answer beside the primary one, each from its own files
                kotlinx.coroutines.coroutineScope {
                    val secondary = others.map { id ->
                        async(Dispatchers.IO) { id to secondaryPageOrNothing(s, id, query, owner, secondaryPages.getOrDefault(id, 0)) }
                    }
                    val (page, more) = if (primaryDone) emptyList<SearchHit>() to false else withContext(Dispatchers.IO) { serverSearchLock.withLock {
                        // RS-146: the server takes the user's search (a replay too): no next page of the harvest's on it
                        harvestMoreOn = null
                        // Subscribe before sending, so a fast answer cannot be missed.
                        suspend fun ask(first: Boolean) = withTimeoutOrNull(25_000) {
                            results.onSubscription { if (first) s.search(serverRequest(query)) else s.searchMore() }
                                // RS-1: the primary server's answer only (the secondary ones answer too now)
                                .first { r -> (primaryId == null || r.server == primaryId) && (r.results.isEmpty() || r.results.any { it.source == SearchEntry.SOURCE_SERVER }) }
                        }
                        if (pages > 0 && serverSearchOwner != (owner to server)) {
                            // Another search ran since, or the server changed: start again and skip
                            // back to where we were (the server answers in the same order).
                            var alert = ask(true)
                            repeat(pages - 1) { if (alert?.isHasMoreResults == true) alert = ask(false) }
                            silent = alert == null
                            if (alert?.isHasMoreResults != true) return@withLock emptyList<SearchHit>() to (silent && askAgain)
                        }
                        serverSearchOwner = owner to server
                        serverSearchAt = System.currentTimeMillis()
                        val alert = ask(pages == 0)
                        if (alert == null) {
                            silent = true
                            // what the server made of this request is unknown: the next page starts from a replay
                            serverSearchOwner = null
                            return@withLock emptyList<SearchHit>() to askAgain
                        }
                        pages++
                        alert.results.filter { it.source == SearchEntry.SOURCE_SERVER }.map { hit(it, NetworkId.ED2K, name).copy(via = listOfNotNull(primaryId)) } to alert.isHasMoreResults
                    } }
                    if (!more) primaryDone = true
                    localIndex.add(page)
                    harvest.userServerAnswers(page)
                    var fresh = 0
                    // RS-147: the same file from a second server is told again with that server (the results merge it)
                    for (h in page) {
                        val pair = told.add(h.link + "|" + primaryId)
                        if (seen.add(h.link)) { fresh++; emit(h) } else if (pair) emit(h)
                    }
                    var othersMore = false
                    for ((id, answer) in secondary.awaitAll()) {
                        val (hits, hasMore) = answer
                        secondaryPages[id] = secondaryPages.getOrDefault(id, 0) + 1
                        if (hasMore) othersMore = true else secondaryDone += id
                        localIndex.add(hits)
                        harvest.userServerAnswers(hits)
                        for (h in hits) {
                            if (seen.add(h.link)) { fresh++; searchGains.secondaryServers.incrementAndGet(); emit(h) } else if (told.add(h.link + "|" + id)) emit(h)
                        }
                    }
                    if (silent && askAgain && fresh == 0) error("Le serveur eD2k ne répond pas")
                    (more || othersMore) && fresh > 0
                }
            }
        }
    }

    /**
     * eMule's "global" search: the request goes by UDP to every server of the list at
     * once, not only the connected one. Same hash from several servers: shown once.
     */
    val globalSearch: SearchSource = object : fr.lillite.partage.core.FurtherSource {
        // asks every server by UDP: rare in a live search
        override val liveEveryMillis = fr.lillite.partage.core.LiveSearch.HEAVY_MS
        override val name = "Tous les serveurs eD2k"
        override val network = NetworkId.ED2K
        override fun search(query: SearchQuery): Flow<SearchHit> = ask(query, kadConfig().search.udpResend)

        /** RS-190: the same search, sent once more to the servers that stay silent; narrowed by a word: the usual way. */
        override fun further(query: SearchQuery, word: String?): fr.lillite.partage.core.SearchPager? =
            if (word != null) null else fr.lillite.partage.core.SearchPager { emit ->
                ask(query, resend = true).collect { emit(it) }
                false
            }

        private fun ask(query: SearchQuery, resend: Boolean): Flow<SearchHit> = callbackFlow {
            if (hashTarget(query.text) != null) { close(); awaitClose(); return@callbackFlow }
            awaitSession()
            val request = serverRequest(query)
            val seen = ConcurrentHashMap.newKeySet<String>()
            harvest.pace.userSearched()
            // RS-7: the servers that did not answer get the request once more
            val handle = srv.searches.globalSearch(request, resend, { searchGains.udpSecondSend.incrementAndGet() }) { id, entries ->
                // RS-76: UDP answers carry no request id: while a harvest UDP search runs, its answers are left out
                val mine = if (harvestGlobalWord == null) entries else entries.filter { e -> Ed2kHarvest.matchesAll(query.text, e.fileName ?: "") }
                // RS-147: each (file, server) once; a file already shown, given by one more server, names it too
                val told = mine.filter { e -> seen.add(e.hash.toString() + "|" + id) }
                val fresh = told.filter { e -> seen.add(e.hash.toString()) }.map { e -> hit(e, NetworkId.ED2K, name).copy(via = listOf(id)) }
                localIndex.add(fresh)
                harvest.userServerAnswers(fresh)
                told.forEach { e -> trySend(hit(e, NetworkId.ED2K, name).copy(via = listOf(id))) }
            }
            // Answers come within seconds; 20 s covers slow servers far away.
            // counted once the search is really open (globalSearch throws when it is off or without UDP)
            userGlobalOpen.incrementAndGet()
            // RS-7: the second send's answers too
            launch { delay(GLOBAL_SEARCH_WAIT + Ed2kServers.globalSendSpan(srv.searches.globalSearchTargets, resend))
                channel.close() }
            awaitClose {
                handle.close()
                userGlobalOpen.decrementAndGet()
            }
            // RS-147: one send for each (file, server): never dropped when a burst of servers answers
        }.buffer(kotlinx.coroutines.channels.Channel.UNLIMITED).flowOn(Dispatchers.IO)
    }

    /**
     * Serverless keyword search on Kad. Kad indexes single words: we ask for the longest
     * one (the most selective) and send the whole query as a search expression (the
     * other words, type, extension, sizes), which the storing nodes apply, as eMule does.
     * RS-2, RS-6: the other words of the query (3 in all) and the other spelling of each are
     * looked up too, each on other storing nodes, the union filtered again here.
     * Answers are filtered again here, since old clients ignore the expression.
     *
     * Further pages: the same search again with a start position (KADEMLIA2_SEARCH_KEY_REQ), the
     * storing nodes skipping the files they already sent: 300 more per node and per page, as eMule
     * and aMule answer. It stops when a page brings no new file, or at the protocol's 0x7FFF.
     * The search alone (saved searches) keeps the « Réponses max. » setting.
     */
    val kadSearch: SearchSource = object : fr.lillite.partage.core.PagedSearchSource, fr.lillite.partage.core.FurtherSource {
        override val name = "Kad"
        override val network = NetworkId.KAD

        override fun search(query: SearchQuery): Flow<SearchHit> = flow {
            val max = kadConfig().maxResults.let { if (it <= 0) Int.MAX_VALUE else it.coerceAtLeast(10) }
            var n = 0
            pager(query).next { if (n++ < max) emit(it) }
        }

        /**
         * RS-189: every word of the search and its other spelling, or the files published under an
         * added [word]: each keyword is kept by other nodes. One Kad search per page, each keyword in
         * turn, with its following pages; the nodes that stay mute are asked once more.
         */
        override fun further(query: SearchQuery, word: String?): fr.lillite.partage.core.SearchPager? {
            if (isRelated(query.text) || hashTarget(query.text) != null) return null
            val plans = furtherPlans(query, word, ::accentedSpelling)
            // an added word Kad cannot look up: no request, rather than the same search again
            if (plans.isEmpty()) return if (word == null) null else fr.lillite.partage.core.SearchPager { false }
            val left = ArrayDeque(plans.map { it to 0 })
            val seen = HashSet<String>()
            return fr.lillite.partage.core.SearchPager { emit ->
                awaitSession()
                val k = kad ?: error("Kad est désactivé")
                harvest.pace.userSearched()
                // at the back until it is answered: a failure asks the same keyword again, after the others
                val asked = left.removeFirstOrNull() ?: return@SearchPager false
                left.addLast(asked)
                val (plan, from) = asked
                val page = withContext(Dispatchers.IO) {
                    val started = System.currentTimeMillis()
                    val answer = kadSearchSlots.withPermit { kadAsk(tuning = SearchTuning.ALL, strict = true) { l -> k.searchKeywords(plan.keyword, plan.expression, from, l) } }
                    val files = answer.filter { kadMatches(query, KadNote.fixUtf8(it.fileName ?: ""), it.fileSize) && seen.add(it.hash.toString()) }
                        .map { hit(it, NetworkId.KAD, name) }
                    recordKadSearch(KadSearchInfo("Mots-clés (encore plus)", query.text, files.size, started, false))
                    localIndex.add(files)
                    harvest.userKadAnswers(files)
                    files
                }
                left.remove(asked)
                if (page.isNotEmpty() && from + KAD_PAGE <= 0x7FFF) left.addLast(plan to from + KAD_PAGE)
                page.forEach { emit(it) }
                left.isNotEmpty()
            }
        }

        override fun pager(query: SearchQuery): fr.lillite.partage.core.SearchPager {
            if (isRelated(query.text) || hashTarget(query.text) != null) return fr.lillite.partage.core.SearchPager { false }
            var start = 0
            val seen = HashSet<String>()
            return fr.lillite.partage.core.SearchPager { emit ->
                awaitSession()
                val k = kad ?: if (options.kad) withTimeoutOrNull(5_000) { while (kad == null) delay(250); kad } ?: error("Kad ne démarre pas") else error("Kad est désactivé")
                val tuning = kadConfig().search
                // RS-2, RS-6: every word of the query (3 at most) and the other spelling of each
                val plans = kadPlans(query, tuning, ::accentedSpelling).ifEmpty { error("Mot-clé trop court pour Kad (3 octets au moins)") }
                // RS-74: the harvest leaves Kad to the user's search from its start
                harvest.pace.userSearched()
                val hits = withContext(Dispatchers.IO) {
                    val started = System.currentTimeMillis()
                    val from = start
                    tuning.applyToKad()
                    // one search per word, each on its own slot (the user's other searches wait as before)
                    val answers = kotlinx.coroutines.coroutineScope {
                        plans.map { plan -> async { kadSearchSlots.withPermit { kadAsk { l -> k.searchKeywords(plan.keyword, plan.expression, from, l) } } } }.awaitAll()
                    }
                    fun files(e: List<KadSearchEntry>) = e.asSequence().filter { kadMatches(query, KadNote.fixUtf8(it.fileName ?: ""), it.fileSize) }.map { it.hash.toString() }.toSet()
                    countKadGains(plans, answers.map(::files), kadQuery(query)?.keyword)
                    val page = answers.flatten().asSequence()
                        .filter { kadMatches(query, KadNote.fixUtf8(it.fileName ?: ""), it.fileSize) }
                        .filter { seen.add(it.hash.toString()) }
                        .map { hit(it, NetworkId.KAD, name) }
                        .toList()
                    recordKadSearch(KadSearchInfo(if (from == 0) "Mots-clés" else "Mots-clés (suite)", query.text, page.size, started, false))
                    localIndex.add(page)
                    harvest.userKadAnswers(page)
                    page
                }
                hits.forEach { emit(it) }
                start += KAD_PAGE
                hits.isNotEmpty() && start <= 0x7FFF
            }
        }
    }

    /**
     * ED-23, search by hash: an ed2k link or a bare MD4 gives one result with the sources Kad
     * knows and the names people published notes under. A bare hash needs a name and a size
     * to make a link: from our own files, the notes, or else nothing is shown.
     */
    val hashSearch: SearchSource = object : SearchSource {
        override val liveEveryMillis: Long? = null
        override val name = "Empreinte (Kad)"
        override val network = NetworkId.KAD
        override fun search(query: SearchQuery): Flow<SearchHit> = flow {
            val label = name
            val target = hashTarget(query.text) ?: return@flow
            val k = kad ?: error("Kad est désactivé")
            val hash = Hash.fromString(target.md4.uppercase())
            val local = knownFile(target.md4)
            var name = target.name ?: local?.first
            val size = target.size ?: local?.second
            val sources = kadAsk { l -> k.searchSources(hash, size ?: 0, l) }.size
            if (name == null) {
                name = kadAsk { l -> k.searchNotes(hash, size ?: 0, l) }.mapNotNull { KadNote.of(it)?.fileName?.takeIf { n -> n.isNotBlank() } }
                    .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            }
            if (name == null || size == null || size <= 0) {
                if (sources > 0) error("$sources source(s) sur Kad, mais nom ou taille inconnus : colle le lien ed2k complet")
                return@flow
            }
            val safe = Links.safeName(name)
            emit(SearchHit(safe, size, Links.ed2kLink(safe, size, target.md4), NetworkId.KAD, label, ContentId.Ed2kHash(target.md4), sources = sources))
        }.flowOn(Dispatchers.IO)
    }

    /** Files the user marked as fake (ED-22). */
    val fakes = FakeList(File(dataDir, "fakes.txt"))

    /**
     * What we know about a result (ED-21, ED-22): shared, downloading, already downloaded,
     * or in the user's fake list. Called for every merged result: lookups only, no disk.
     */
    val searchInspector = fr.lillite.partage.core.HitInspector { links ->
        val marks = HashSet<fr.lillite.partage.core.HitMark>()
        val reasons = ArrayList<String>()
        for (md4 in links.mapNotNull { (it.id as? ContentId.Ed2kHash)?.hex?.lowercase() }.distinct()) {
            if (fakes.contains(md4)) { marks += fr.lillite.partage.core.HitMark.FAKE; reasons += "dans ta liste des faux" }
            if (shared.files.value.any { it.known.md4Hex.equals(md4, true) }) marks += fr.lillite.partage.core.HitMark.SHARED
            if (metas.containsKey(md4)) marks += fr.lillite.partage.core.HitMark.DOWNLOADING
            else if (_history.value.any { it.md4.equals(md4, true) }) marks += fr.lillite.partage.core.HitMark.DOWNLOADED
        }
        fr.lillite.partage.core.HitCheck(marks, reasons)
    }

    /** Name and size of a file we share, download or downloaded, by its MD4. */
    private fun knownFile(md4: String): Pair<String, Long>? {
        shared.files.value.firstOrNull { it.known.md4Hex.equals(md4, true) }?.let { return it.known.name to it.known.size }
        metas[md4.lowercase()]?.let { m ->
            val sz = handle(m.id)?.size ?: m.size
            if (sz > 0) return m.name to sz
        }
        _history.value.firstOrNull { it.md4.equals(md4, true) }?.let { return it.name to it.size }
        return null
    }

    /**
     * Runs one Kad search and waits for its answers (40 s at most). RS-5: while answers still come
     * (one within the last [KadWait.QUIET_MS]) it listens on, up to [KAD_SEARCH_MAX] in all, and what
     * came before the end is kept when the search does not end in time (before: nothing at all).
     * [strict]: a search that could not be made, or got no answer in time, is an error, not an empty list.
     */
    @Suppress("CyclomaticComplexMethod") // each way the search may end
    private suspend fun kadAsk(
        onPartial: ((List<KadSearchEntry>) -> Unit)? = null,
        background: Boolean = false,
        tuning: SearchTuning = kadConfig().search,
        strict: Boolean = false,
        start: (org.dkf.jed2k.kad.Listener) -> Unit,
    ): List<KadSearchEntry> {
        val done = kotlinx.coroutines.CompletableDeferred<List<KadSearchEntry>>()
        val started = System.currentTimeMillis()
        // RS-3, RS-4, RS-34: every Kad search (keywords, sources, notes) with the engine's choice
        tuning.applyToKad()
        val adaptive = tuning.adaptiveWait
        val came = java.util.concurrent.ConcurrentLinkedQueue<KadSearchEntry>()
        val lastAt = java.util.concurrent.atomic.AtomicLong(started)
        // #235: one Kad search per file at a time, this one may wait for another one to end first
        val queued = java.util.concurrent.atomic.AtomicBoolean(false)
        val reallyStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        // VF-20: each node's answer can be shown as it comes, the full list still ends the search
        val listener = object : org.dkf.jed2k.kad.PartialListener {
            override fun process(data: List<KadSearchEntry>?) { done.complete(data?.toList() ?: emptyList()) }
            override fun isBackground() = background
            override fun waiting() { queued.set(true) }
            override fun started() { reallyStarted.set(true) }
            override fun partial(data: List<KadSearchEntry>?) {
                if (done.isCompleted || data == null) return
                // kept only for RS-5 (what came before a search ran out of time)
                if (adaptive) came += data
                lastAt.set(System.currentTimeMillis())
                onPartial?.let { f -> runCatching { f(data) } }
            }
        }
        // DG-23: the same search still running waits for its end (within the search's own delay) instead of 0 result
        KadAsk.launch(KAD_SEARCH_WAIT / 2) { start(listener) }
            ?.let { Journal.w(TAG, "Recherche Kad impossible : ${KadAsk.describe(it)}"); return if (strict) error("Kad ne répond pas") else emptyList() }
        // #235: waiting for another search of this file (one search and its step, ~35 s at most) does
        // not eat the answers' delay: it counts from the real start
        var from = started
        if (queued.get()) {
            withTimeoutOrNull(KAD_SEARCH_WAIT) { while (!reallyStarted.get() && !done.isCompleted) delay(100) }
            if (!reallyStarted.get() && !done.isCompleted) {
                Journal.w(TAG, "Recherche Kad : toujours en attente d'une autre recherche du même fichier après ${KAD_SEARCH_WAIT / 1000} s")
                return if (strict) error("Kad ne répond pas") else emptyList()
            }
            from = System.currentTimeMillis()
            lastAt.set(from)
        }
        // 40 s in all: at most half waiting for the same search to end, the rest (20 s at least) for the answers
        val left = (KAD_SEARCH_WAIT - (System.currentTimeMillis() - from)).coerceAtLeast(KAD_SEARCH_WAIT / 2)
        // RS-5: slow nodes still answering: listened to on, never past 60 s, no request sent again
        val answer = withTimeoutOrNull(left) { done.await() } ?: if (adaptive) KadWait.listenOn(done, from, lastAt::get) else null
        if (strict && answer == null && came.isEmpty()) error("Kad ne répond pas")
        if (answer != null || !adaptive) return answer.orEmpty()
        return came.toList().also { late -> searchGains.lateAnswers.addAndGet(late.distinctBy { it.hash.toString() }.size.toLong()) }
    }

    private fun recordKadSearch(i: KadSearchInfo) = synchronized(kadSearches) {
        kadSearches.addFirst(i)
        while (kadSearches.size > 20) kadSearches.removeLast()
    }

    /**
     * Our rating (0 to 5) and comment of a file, shared or still downloading. A shared one is
     * published on Kad right away; a part file's note is sent to the clients that download it
     * from us, and published once the file is complete.
     */
    fun setNote(md4Hex: String, rating: Int, comment: String) {
        shared.setNote(md4Hex, rating, comment)
        if (shared.get(md4Hex.lowercase()) != null) kadPublisher.touch(md4Hex)
    }

    /** Our note of a file (shared or downloading): rating and comment, or null. */
    fun myNote(md4Hex: String): Pair<Int, String>? = shared.noteFor(md4Hex)

    /**
     * Notes (rating 1 to 5 and comment) other users published on Kad for a file, as
     * eMule's "Commentaires" window shows them. One per author; waits 40 s at most.
     */
    suspend fun kadNotes(md4Hex: String, size: Long): List<KadNote> = withContext(Dispatchers.IO) {
        val k = kad ?: return@withContext emptyList()
        val hash = runCatching { Hash.fromString(md4Hex) }.getOrNull() ?: return@withContext emptyList()
        val started = System.currentTimeMillis()
        val notes = kadAsk { l -> k.searchNotes(hash, size, l) }
            .distinctBy { it.kid.toString() }.mapNotNull { e -> KadNote.of(e) }
            // the name an author gave can differ from the result's: the protection filter holds for both
            .filterNot { fr.lillite.partage.core.Classifier.isBanned(it.fileName) || fr.lillite.partage.core.Classifier.isBanned(it.comment) }
        recordKadSearch(KadSearchInfo("Notes", shared.files.value.firstOrNull { it.known.md4Hex == md4Hex }?.known?.name ?: md4Hex, notes.size, started, false))
        notes
    }

    /** DG-51: whether the phone has a network at all, said by the app; the servers are left alone without one. */
    @Volatile var online: () -> Boolean = { true }

    /** DG-55: started (or starting) and not stopped, known at once; [status] says so only a moment later. */
    val sessionOpen: Boolean get() = session != null

    override fun start() {
        if (session != null) return
        NetGuard.check() // VP-8: whoever asks for the start
        muted = false
        links.resume()
        val t0 = System.currentTimeMillis()
        Chrono.begin(CHRONO_START)
        chronoRun = CHRONO_START
        portsJustOpened = false; portsSettled = false; mappedFor = null; pendingTarget = null; kadFallbackDone = false
        advertisedTcp = 0; advertisedChangedAt = 0L
        Journal.i(TAG, "Démarrage : port ${options.tcpPort}, Kad ${options.kad}, UPnP ${options.portMapping}")
        dataDir.mkdirs(); downloadDir.mkdirs()
        val steps = StartSteps()
        movePortsIfTaken()
        steps.mark("ports")
        val st = Settings().apply {
            userAgent = userHash()
            clientName = options.nickname.ifBlank { "Partage P2P" }
            modName = ModName.shown(options.modName)
            listenPort = options.tcpPort
            udpPort = options.udpPort
            sessionConnectionsLimit = options.connections
            maxConnectionsPerSecond = options.connectionsPerSecond
            maxHalfOpen = options.halfOpen
            connectTimeout = options.connectTimeout
            serverSourcesMinutes = options.serverSourcesMinutes
            sxClientMinutes = options.sxClientMinutes
            bufferPoolSize = (options.diskBufferMb.coerceIn(4, 512) * 1024 / 190).coerceAtLeast(20)
            maxPeerListSize = 300
            peerConnectionTimeout = options.idleTimeout.coerceIn(10, 600)
            reconnectoToServer = false // we pick the next server ourselves
            serverPingTimeout = options.serverPingSeconds.coerceIn(1, 600).toLong()
            socketSendBuffer = options.socketSendKb.coerceIn(0, 16 * 1024) * 1024
            socketReceiveBuffer = options.socketReceiveKb.coerceIn(0, 16 * 1024) * 1024
            serverKeepAlive = options.serverKeepAlive
            serverSearchTimeout = 25
            compressionVersion = 1
            sourceConfig().applyTo(this)
        }
        val s = Session(st)
        val bind = bindAddress()
        boundTo = bind?.hostAddress // before the session is seen open: the app compares it with the VPN's address
        session = s
        rsaKey = runCatching { identityStore.loadOrCreate() }
            .onFailure { Journal.w(TAG, "Clé d'identification sécurisée indisponible", it) }.getOrNull()
        steps.mark("clé d'identification")
        s.clientExtension = ClientExtensions(listOf(identity, aich, buddy, antiLeech, community, links, metClients, indexExchange, kadPeers, emuleAiNatT))
        s.obfuscationMode = security().obfuscation.coerceIn(0, 3)
        s.serverNatT = serverNatT
        s.serverIpv6 = serverIpv6
        s.bindAddress = bind
        proxyApplied = null
        applyProxy(s, now = true)
        if (bind != null) Journal.i(TAG, "Toutes les connexions passent par ${bind.hostAddress} (VPN)")
        // The user's protections (filters, captcha, anti-leech) hold from the first connection:
        // the session listens as soon as it starts, before the rest of start() (#109).
        applySecurity()
        // Same for the IP filter, the bans and the upload gates: set before the session listens,
        // never a moment where a filtered or banned peer gets through (no extra work: the same loads as
        // before, the IP list usually from its binary cache).
        steps.mark("proxy et protections")
        if (ipFilter.size == 0) ipFilter.load()
        steps.mark("filtre IP")
        bans.load()
        credits.load() // credits decide the slots and the anti-leech exemptions
        serverList.ipBlocked = { a -> filterServers && ipFilter.match(a) != null }
        uploads.creditGate = identity::creditsAllowed
        uploads.leechCheck = antiLeech::onSlotRequest
        uploads.uploadBanned = { u -> bans.find(u, null, forUpload = true) != null }
        uploads.onGranted = antiLeech::served
        uploads.friendSlot = community::hasFriendSlot
        uploads.aichRoot = aich::verifiedRoot
        uploads.aichParts = aich::partHashesOf
        checkContacts(s)
        uploads.onSxAbuse = antiLeech::sxAbuse
        uploads.country = geoIp::country
        antiLeech.myNick = { options.nickname }
        antiLeech.exempt = { u -> community.friends.value.any { it.userHash == u } || credits.get(u).downloaded >= 1_048_576L }
        community.members = { directory.members.value }
        s.peerFilter = peerFilter
        uploads.config = uploadConfig() // before loadQueue: the saved queue is capped at the user's maxQueue
        uploads.loadQueue(queueFile)
        uploads.sessionRef = s
        s.uploadHandler = uploads
        steps.mark("bannis, crédits et file d'attente")
        followListening(s)
        s.start()
        applyOutside()
        startPortsAndKad(s)
        if (lanWanted) scope.launch(Dispatchers.IO) { lanCast.start() }
        steps.mark("session et Kad")
        noteFolder(downloadDir)
        loadDownloadsState()
        restoreTransfers(s)
        restored = s
        steps.mark("téléchargements repris")
        serverList.ensureLoaded()
        applySecurity()
        if (geoIp.size == 0) geoIp.load()
        steps.mark("serveurs et pays")
        community.onAttachment = { c, a, auto -> if (auto) scope.launch(Dispatchers.IO) { runCatching { downloadAttachment(c.host, c.port, a) }.onFailure { Journal.w(TAG, "Pièce jointe ${Journal.hidden(a.name)} : ${it.message}") } } }
        uploads.reachLowId = links::reachForUpload
        buddy.onCallback = links::onBuddyCallback
        buddy.onRendezvous = emuleAiNatT::onRendezvous
        buddy.onOtherClientUdp = ::onClientUdp
        links.allowed = bind == null
        links.config = linksConfig()
        applyEmuleAiNatT()
        followVpn()
        activePaths = runCatching { s.transfers.filter { it.isValid && !it.isFinished }.mapNotNull { it.file?.absolutePath }.toSet() }.getOrDefault(emptySet())
        shared.onChange = { offerWanted = true }
        srv.onLogin = { id -> offerTo += id; markLogin() }
        srv.online = { online() && !muted } // muted: cut by us, no failure of the server
        s.online = java.util.function.BooleanSupplier { online() }
        networkMove.start(runCatching { liveAddresses() }.getOrDefault(emptySet()))
        srv.waitPorts = { portsWaitUntil != 0L && System.currentTimeMillis() < portsWaitUntil }
        shared.start()
        srv.start(s, options.udpPort)
        pump = scope.launch { loop(s) }
        harvestJob = scope.launch { harvest.run() }
        cutIfHeld()
        steps.mark("partage et serveurs")
        Journal.i(TAG, "Démarrage terminé en ${System.currentTimeMillis() - t0} ms" + steps.slow()?.let { " (étapes lentes : $it)" }.orEmpty())
    }

    private fun startPortsAndKad(s: Session) {
        if (mutedIfHeld()) return
        // The home router's ports are useless through a VPN (its own forwarding goes by NAT-PMP on its gateway).
        startPortMapping()
        if (options.kad) startKad(s)
    }

    override fun stop() {
        val s = session ?: return
        Journal.i(TAG, "Arrêt demandé")
        restored = null
        outside?.stop()
        // a restart starts with no server: not a loss (« Serveur eMule perdu » would follow a slow login)
        lostServer = null
        lastServer = null
        wasHighId = false
        pump?.cancel()
        harvestJob?.cancel()
        // Wait for each transfer's resume alert (3 s at most) before shutting down.
        pendingResume.clear()
        runCatching { s.transfers.filter { it.isValid && it.isNeedSaveResumeData }.forEach { pendingResume.add(it.hash.toString().lowercase()) } }
        s.saveResumeData()
        saveSources(s)
        stats.save()
        runCatching { community.stopBrowse() } // VF-4: a list request ends with « eMule arrêté »
        runCatching { community.save() }
        val deadline = System.currentTimeMillis() + 3_000
        while (pendingResume.isNotEmpty() && s.isAlive && System.currentTimeMillis() < deadline) {
            drain(s)
            if (pendingResume.isNotEmpty()) Thread.sleep(50)
        }
        drain(s)
        if (pendingResume.isNotEmpty()) Journal.w(TAG, "Reprise non sauvegardée pour ${pendingResume.size} fichier(s)")
        pendingResume.clear()
        kadPublisher.save()
        endKad()
        mappingJob?.cancel()
        mappingGen.incrementAndGet() // a mapping still running must not store its results
        unmapPorts()
        announcements?.close(); announcements = null
        srv.stop()
        links.stop()
        emuleAiNatT.reset()
        lanCast.stop(); lanGiven.clear()
        runCatching {
            val saved = java.util.concurrent.CountDownLatch(1)
            s.post { uploads.saveQueue(queueFile); saved.countDown() }
            if (!saved.await(2, java.util.concurrent.TimeUnit.SECONDS)) uploads.saveQueue(queueFile)
        }
        s.uploadHandler = null
        s.peerFilter = null
        s.clientExtension = null
        s.serverNatT = null
        s.serverIpv6 = null
        bans.save()
        saveLateHistory()
        uploads.sessionRef = null
        shared.stop()
        credits.save()
        s.abort()
        runCatching { s.join(5_000) }
        // the hooks left above never saw these connections close: kept, each held its whole old session
        serverNatT.stopped()
        serverIpv6.stopped()
        lastStopAt = System.currentTimeMillis()
        session = null
        sessionDeadLogged = false
        _status.value = EngineStatus(false, "eMule arrêté")
        _state.value = Ed2kState(ports = ports())
    }

    private fun endKad() {
        kad?.let { t ->
            runCatching { saveKad(t) }
            t.abort()
            runCatching { t.join(2_000) }
        }
        kad = null
    }

    fun close() { stop(); emuleAiNatT.close(); scope.cancel() }

    /** Connects to a specific server, picked by the user: it becomes the primary one. */
    fun connect(server: ServerEntry) {
        if (session == null) return
        srv.connect(server)
    }

    /** SV-37: the user wants a server left alone to be tried again. */
    fun retryServer(id: String) = srv.retry(id)

    /**
     * « Reconnecter »: logs in to the current server again, at most once in 2 minutes per server
     * (anti-ban). Returns 0 when it started, else the ms to wait before it is allowed.
     */
    fun reconnectServer(): Long = if (session == null) 0 else srv.reconnectPrimary()

    /** EM-14: true after « Déconnecter » until the user connects again (no automatic reconnection). */
    val serversStoppedByUser: Boolean get() = srv.stoppedByUser

    /**
     * « Réessayer l'ouverture du port »: forgets what is known of the box and opens the ports again,
     * without restarting eMule; once they are open, a low-ID login gets its one reconnection for a
     * high ID (same rules as at start). False when eMule is stopped or the setting is off.
     * [byUser] false (the automatic port test, CX-59): the ports are checked, no reconnection.
     */
    @Synchronized
    fun retryPortMapping(byUser: Boolean = true): Boolean {
        if (session == null || !options.portMapping) return false
        Journal.i(TAG, "Nouvel essai d'ouverture des ports demandé" + if (byUser) "" else " (test automatique)")
        if (byUser) srv.portsReopenedByUser()
        mappingJob?.cancel()
        mappings.clear(); mappedFor = null; mapper.forgetBox(); pendingTarget = mappingTarget(); mapPorts()
        return true
    }

    /** SV-16: asks [id] for its status now (users, files), even a less safe server. */
    fun askServerStatus(id: String) = srv.askStatus(id)

    /** Leaves every server (Kad keeps running); [connect] or a restart reconnects. */
    fun disconnectServers() = srv.disconnect()

    /** Last messages of the servers (welcome text, warnings). */
    val serverMessages: List<String> get() = srv.serverMessages

    override fun accepts(link: ParsedLink) = link is ParsedLink.Ed2kFile

    override suspend fun add(link: ParsedLink): String = add(link, AddOptions())

    /** Adds a download with the add screen's choices (category, priority, paused, order). */
    suspend fun add(link: ParsedLink, opts: AddOptions): String = withContext(Dispatchers.IO) {
        val f = link as? ParsedLink.Ed2kFile ?: error("Lien non pris en charge par eMule")
        checkSize(f.size)
        val s = restoredSession()
        val hash = Hash.fromString(f.hash.hex.uppercase())
        removalDone(s, hash)
        s.findTransfer(hash)?.takeIf { it.isValid }?.let { return@withContext f.hash.hex }
        // still on a storage that was out of reach at the start: taken back rather than started again
        // (still away: kept waiting with what it already received, never written over by an empty one)
        if (f.hash.hex.lowercase() in unreachable) {
            restoreIfReachable(s, f.hash.hex.lowercase())
            return@withContext f.hash.hex
        }
        val file = uniqueFile(f.name)
        val cfg = downloadConfig()
        if (cfg.reserveSpace) {
            val free = freeSpaceOf(downloadDir)
            if ((free > 0 || downloadDir.isDirectory) && free < f.size + cfg.minFreeBytes) error("Espace insuffisant : ${f.size / 1_048_576} Mo à réserver, ${free / 1_048_576} Mo libres")
            if (!reserve(file, f.size)) Journal.w(TAG, "Réservation de l'espace impossible pour ${Journal.hidden(f.name)}")
        }
        removedIds.remove(f.hash.hex.lowercase())
        val h = s.addTransfer(hash, f.size, file)
        newMeta(f.hash.hex, f.name, f.size, opts, h)
        Journal.i(TAG, "Fichier ajouté : ${Journal.hidden(f.name)} (${f.size} octets)")
        tellIfNoRoom(f.name, f.size, cfg)
        if (f.partHashes.isNotEmpty()) {
            val ok = h.with { t -> t.setPartHashes(f.partHashes.map { Hash.fromString(it.uppercase()) }) } == true
            if (!ok) Journal.w(TAG, "Empreintes de parties du lien incorrectes pour ${Journal.hidden(f.name)} : ignorées")
        }
        addLinkSources(s, hash, f.sources)
        // s6= (eMule Qt): IPv6 sources, dialled directly whatever our IPv4 ID
        if (f.sourcesV6.isNotEmpty()) serverIpv6.linkSources(hash, f.sourcesV6)
        aich.trustLink(f.hash.hex, f.aichRoot)
        // Record it now: jed2k only emits resume data once bytes have arrived,
        // and a queued download must survive a restart too.
        writeParams(f.hash.hex, AddTransferParams(hash, System.currentTimeMillis(), f.size, file, false))
        f.hash.hex
    }

    /** A file just added that the free space, or the kind of storage, cannot hold: said at once, not when a write fails. */
    private fun tellIfNoRoom(name: String, size: Long, cfg: DownloadConfig) {
        largestFile(downloadDir)?.let { if (size > it) _events.tryEmit(Ed2kEvent.TooLarge(name, size, it)) }
        val room = freeSpaceOf(downloadDir)
        if (!downloadDir.isDirectory || size <= room - cfg.minFreeBytes) return
        Journal.w(TAG, "Pas assez de place pour ${Journal.hidden(name)} : ${size / 1_048_576} Mo, ${room / 1_048_576} Mo libres")
        _events.tryEmit(Ed2kEvent.NoRoom(name, size, room))
    }

    override fun pause(id: String) {
        updateMeta(id) { it.copy(status = DownloadStatus.PAUSED) }
        diskPaused.remove(id) // the user's own pause now: it does not end by itself
        handle(id)?.pause(); session?.saveResumeData()
    }

    override fun resume(id: String) {
        updateMeta(id) { it.copy(status = DownloadStatus.ACTIVE, lastStarted = System.currentTimeMillis()) }
        writeErrors.remove(id)
        errors.remove(id)
        handle(id)?.resume()
    }

    /** eMule's stop: paused and its sources forgotten (searched again at the next start). */
    fun stop(id: String) {
        updateMeta(id) { it.copy(status = DownloadStatus.STOPPED) }
        diskPaused.remove(id)
        handle(id)?.with { t -> t.stopAndForgetSources() }
        sourceSaver.delete(id)
        survival.forget(id)
        session?.saveResumeData()
    }

    override fun remove(id: String, deleteFiles: Boolean) {
        synchronized(metaLock) {
            removedIds.add(id)
            unreachable.remove(id)
            val gone = metas.remove(id)
            // the file may be on its way to its folder at this moment ([complete]), or there already
            val moved = gone?.movingTo?.takeIf { deleteFiles && gone.finishedAt == 0L }?.let(::File)
            if (moved != null) {
                if (id in moving) deletedWhileMoving.add(id) else if (moved.length() == gone.size && handle(id)?.file?.isFile != true) moved.delete()
            }
            store.delete(id)
            gone
        }?.let { m ->
            // a finished file: only the list entry goes, unless the file is deleted too
            if (m.finishedAt > 0) {
                if (deleteFiles) m.path?.let { File(it).delete() } else store.marks.keep(listOf(m.name to m.size))
                publishDownloads()
                return
            }
        }
        val s = session
        // eMule stopped: nobody holds the file, it is known only from the saved state
        if (s == null && deleteFiles) savedFile(id)?.delete()
        s?.removeTransfer(Hash.fromString(id.uppercase()), deleteFiles)
        forgetResume(id)
        sourceSaver.delete(id)
        survival.forget(id)
        aich.forget(id)
        errors.remove(id)
        writeErrors.remove(id)
    }

    /** The session whose downloads are all back: null while eMule starts or stops. */
    @Volatile private var restored: Session? = null

    /**
     * The session, once its downloads are back in it: a file added while eMule starts or stops would
     * look new, and start again from nothing over what was already received.
     */
    private suspend fun restoredSession(): Session {
        withTimeoutOrNull(RESTORE_WAIT_MS) { while (session != null && restored !== session) delay(50) }
        return restored?.takeIf { it === session } ?: error("eMule n'est pas démarré")
    }

    /** eMule's own limit: a larger size, from a link or a message, is not that of a file. */
    private fun checkSize(size: Long) = require(size in 1..MAX_FILE_SIZE) { "Taille de fichier impossible pour eMule" }

    /** A file just removed leaves the session a moment later: taken back at once, it would be removed again. */
    private suspend fun removalDone(s: Session, hash: Hash) {
        if (hash.toString().lowercase() !in removedIds) return
        withTimeoutOrNull(5_000) { while (s.findTransfer(hash)?.isValid == true) delay(50) }
    }

    private fun applySources(s: Session) {
        val c = sourceConfig()
        val d = downloadConfig()
        s.configure { c.applyTo(it); it.a4afMode = d.a4af.ordinal; it.ics = d.ics }
    }

    // ---- downloads manager: priorities, categories, queue, completion, history ----

    private val store = DownloadStore(dataDir)
    private val metas = ConcurrentHashMap<String, DownloadMeta>()
    /** Downloads whose last part arrived (time seen): moved to their folder a moment later. */
    private val finishing = ConcurrentHashMap<String, Long>()
    @Volatile private var lastFinishedCategory: Int? = null
    private val _categories = MutableStateFlow<List<Ed2kCategory>>(listOf(Ed2kCategory(0, "Tous")))
    val categories: StateFlow<List<Ed2kCategory>> = _categories.asStateFlow()
    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    /** Finished downloads, most recent first. */
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()
    private val _downloads = MutableStateFlow<List<Ed2kDownload>>(emptyList())
    /** The eMule downloads with everything the eMule tab shows (part bar, sources, priority…). */
    val downloads: StateFlow<List<Ed2kDownload>> = _downloads.asStateFlow()

    /** Swapped in at once, then flushed to the disk aside: a pause of 100 files must not hold the screen. */
    private fun saveMeta(m: DownloadMeta) {
        store.save(m, sync = false)
        scope.launch(diskWriter) { store.sync(m.id) }
    }

    private fun loadDownloadsState() {
        _categories.value = store.categories()
        _history.value = store.history().sortedByDescending { it.finished }
        metas.clear()
        store.all().forEach { metas[it.id] = it }
    }

    /** The category whose rules match [name] (first one), else 0. */
    fun autoCategory(name: String): Int = _categories.value.firstOrNull { it.id != 0 && it.matches(name) }?.id ?: 0

    private fun activeCount(): Int = metas.values.count { it.finishedAt == 0L && it.status == DownloadStatus.ACTIVE && handle(it.id)?.isFinished == false }

    private fun newMeta(id: String, name: String, size: Long, opts: AddOptions, h: TransferHandle) {
        val cfg = downloadConfig()
        val cat = opts.category ?: autoCategory(name)
        val catPrio = _categories.value.firstOrNull { it.id == cat }?.priority
        val paused = opts.paused ?: cfg.addPaused
        val queued = !paused && cfg.maxActive > 0 && activeCount() >= cfg.maxActive
        val m = DownloadMeta(
            id = id.lowercase(), name = Links.safeName(name), category = cat,
            priority = opts.priority ?: catPrio ?: Ed2kPriority.NORMAL,
            autoPriority = opts.priority == null && catPrio == null && cfg.autoPriority,
            sequential = opts.sequential, firstLast = cfg.firstLastFirst,
            status = when { paused -> DownloadStatus.PAUSED; queued -> DownloadStatus.QUEUED; else -> DownloadStatus.ACTIVE },
            size = size, lastStarted = System.currentTimeMillis(),
        )
        metas[m.id] = m
        saveMeta(m)
        applyMeta(h, m)
        if (m.status != DownloadStatus.ACTIVE) h.pause()
    }

    private fun restoreMeta(id: String, h: TransferHandle) {
        val m = metas[id] ?: DownloadMeta(id, h.file?.name ?: id, size = h.size, status = if (h.isPaused) DownloadStatus.PAUSED else DownloadStatus.ACTIVE)
            .also { metas[id] = it; saveMeta(it) }
        applyMeta(h, m)
        if (m.status != DownloadStatus.ACTIVE && !h.isPaused) h.pause()
        if (m.status == DownloadStatus.ACTIVE && h.isPaused) h.resume()
    }

    private fun applyMeta(h: TransferHandle, m: DownloadMeta) {
        h.with { t ->
            t.priority = m.priority.value
            t.autoPriority = m.autoPriority
            t.a4afAuto = m.a4af
            t.setOrder(m.sequential, m.firstLast)
            t.maxSources = m.maxSources.coerceAtLeast(0)
            t.dropNoNeededMinutes = m.dropNoNeeded.coerceAtLeast(-1)
            m.forbidden.mapNotNull { endpointOf(it) }.forEach { t.forbidden.add(it) }
        }
    }

    private fun endpointOf(s: String): Endpoint? = runCatching {
        val host = s.substringBeforeLast(':')
        val port = s.substringAfterLast(':').toInt()
        Endpoint(InetSocketAddress(InetAddress.getByName(host), port))
    }.getOrNull()

    /** This file's own settings: most sources (0: global), "no needed part" delay (-1: global, 0: never). */
    fun setFileSettings(id: String, maxSources: Int, dropNoNeeded: Int) =
        updateMeta(id) { it.copy(maxSources = maxSources.coerceAtLeast(0), dropNoNeeded = dropNoNeeded.coerceAtLeast(-1)) }

    /** Drops now every unconnected source of one kind (Transfer.DROP_*); returns how many went. */
    fun dropSources(id: String, kind: Int, rank: Int = 0): Int = handle(id)?.with { t -> t.dropNow(kind, rank) } ?: 0

    /** Removes a source from a file and never asks it again for that file. */
    fun forbidSource(id: String, host: String, port: Int) {
        val key = "$host:$port"
        updateMeta(id) { if (key in it.forbidden) it else it.copy(forbidden = (it.forbidden + key).takeLast(MAX_FORBIDDEN)) }
        val ep = endpointOf(key) ?: return
        handle(id)?.with { t -> t.forbid(ep) }
    }

    fun unforbidSources(id: String) {
        updateMeta(id) { it.copy(forbidden = emptyList()) }
        handle(id)?.with { t -> t.forbidden.clear() }
    }

    /** Sources dropped as useless a moment ago: address and minutes before they may come back. */
    fun droppedSources(id: String): List<Pair<String, Int>> = handle(id)?.with { t ->
        t.droppedSources().map { (ep, left) -> "${Utils.int2Address(ep.ip).hostAddress}:${ep.port}" to ((left + 59_999) / 60_000).toInt() }
    }.orEmpty().sortedByDescending { it.second }

    /** A change by the user and the end of a download, at the same moment, do not undo each other. */
    private val metaLock = Any()

    private fun updateMeta(id: String, f: (DownloadMeta) -> DownloadMeta) {
        val m = synchronized(metaLock) {
            val old = metas[id] ?: handle(id)?.let { h -> DownloadMeta(id, h.file?.name ?: id, size = h.size) } ?: return
            f(old).also {
                metas[id] = it
                saveMeta(it)
            }
        }
        if (m.finishedAt == 0L) handle(id)?.let { applyMeta(it, m) }
    }

    fun setPriority(id: String, p: Ed2kPriority?, ) = updateMeta(id) { if (p == null) it.copy(autoPriority = true) else it.copy(priority = p, autoPriority = false) }
    fun setCategory(id: String, category: Int) = updateMeta(id) { it.copy(category = category) }
    fun setSequential(id: String, on: Boolean) = updateMeta(id) { it.copy(sequential = on) }
    fun setFirstLast(id: String, on: Boolean) = updateMeta(id) { it.copy(firstLast = on) }

    /** A4AF: sources shared with other downloads are asked for this one first ("auto" in eMule). */
    fun setA4af(id: String, on: Boolean) = updateMeta(id) { it.copy(a4af = on) }

    /** eMule's "swap every A4AF to this file now" (null: back to automatic). */
    fun forceA4af(id: String?) { session?.forceA4af(id?.let { Hash.fromString(it.uppercase()) }) }

    /** Files still being downloaded (the library and the space manager leave them alone). */
    fun unfinishedFiles(): Set<String> = metas.entries.filter { it.value.finishedAt == 0L }
        .mapNotNull { (id, _) -> runCatching { handle(id)?.file?.absolutePath }.getOrNull() }.toSet()

    /** Where a finished download's file is now (after a rename or a move), or null while it downloads. */
    fun finishedFile(id: String): File? = metas[id]?.takeIf { it.finishedAt > 0 }?.path?.let(::File)

    /** « Mes fichiers »: the finished downloads still on the disk, those taken off the list included. */
    fun finishedFiles(): List<File> {
        // only its name is known: a file of another size is another one
        val listed = metas.values.filter { it.finishedAt > 0 }.mapNotNull { m -> m.path?.let(::File)?.takeIf { m.size <= 0 || it.length() == m.size } }
        val before = _history.value.filter { it.path.isNotEmpty() }.map { File(it.path) to it.size }.filter { (f, size) -> f.length() == size }.map { it.first }
        return (listed + before).distinctBy { it.absolutePath }.filter { it.isFile }
    }

    /** The list and its file change together. */
    private val historyLock = Any()

    /** The history follows a finished file the app renames or moves. */
    private fun movedInHistory(id: String, from: File, to: File) = synchronized(historyLock) {
        if (_history.value.none { it.md4 == id && it.path == from.absolutePath }) return@synchronized
        _history.value = _history.value.map { if (it.md4 == id && it.path == from.absolutePath) it.copy(path = to.absolutePath) else it }
        historyLate = !store.rewriteHistory(_history.value.reversed())
    }

    /** The last change of the history could not be written: done with the next save. */
    @Volatile private var historyLate = false

    private fun saveLateHistory() {
        if (historyLate) synchronized(historyLock) { historyLate = !store.rewriteHistory(_history.value.reversed()) }
    }

    /** Renames a download (applied to the file once complete) or a finished file. */
    fun rename(id: String, name: String) {
        val safe = Links.safeName(name)
        val m = metas[id] ?: return
        if (m.finishedAt > 0 && m.path != null) {
            val f = File(m.path)
            if (f.name == safe) return // its own name: not « (1) » of itself
            val to = uniqueFile(safe, f.parentFile ?: downloadDir)
            if (putAt(m, f, to) { it.copy(name = to.name, path = to.absolutePath) }) store.marks.keep(listOf(to.name to m.size))
            scope.launch(Dispatchers.IO) { shared.rescan() }
        } else {
            updateMeta(id) { it.copy(name = safe) }
        }
    }

    /**
     * A finished file gets its new name or folder only if that can be written too: on a storage full to the last
     * byte, it would be lost to the list at the next start. Then it goes back where it was.
     */
    private fun putAt(m: DownloadMeta, from: File, to: File, change: (DownloadMeta) -> DownloadMeta): Boolean {
        if (!from.renameTo(to)) return false
        val kept = synchronized(metaLock) {
            val next = change(metas[m.id] ?: m)
            (store.save(next) || !to.renameTo(from)).also { if (it) metas[m.id] = next }
        }
        if (kept) movedInHistory(m.id, from, to) else Journal.w(TAG, "Nom ou dossier de ${Journal.hidden(from.name)} non enregistré : fichier laissé à sa place")
        return kept
    }

    /** Mass rename: same rule for every chosen download, in the given order. */
    fun renameMany(ids: List<String>, find: String, replace: String, prefix: String, suffix: String, numberFrom: Int?) {
        val names = ids.map { metas[it]?.name ?: it }
        MassRename.apply(names, find, replace, prefix, suffix, numberFrom).forEachIndexed { i, n -> rename(ids[i], n) }
    }

    /** Destination sub-folder (null: the category's); a finished file moves at once. */
    fun setFolder(id: String, folder: String?) {
        val clean = folder?.let { DownloadStore.safeFolder(it) }
        val m = metas[id] ?: return
        if (m.finishedAt > 0 && m.path != null) {
            val f = File(m.path)
            val dir = if (clean.isNullOrEmpty()) downloadDir else File(downloadDir, clean)
            if (f.parentFile?.canonicalFile == dir.canonicalFile) { // already there
                updateMeta(id) { it.copy(folder = clean) }
                return
            }
            dir.mkdirs()
            val to = uniqueFile(f.name, dir)
            putAt(m, f, to) { it.copy(folder = clean, path = to.absolutePath) }
            scope.launch(Dispatchers.IO) { shared.rescan() }
        } else {
            updateMeta(id) { it.copy(folder = clean) }
        }
    }

    fun saveCategory(c: Ed2kCategory): Ed2kCategory {
        val list = _categories.value
        val cat = if (c.id <= 0) c.copy(id = (list.maxOfOrNull { it.id } ?: 0) + 1) else c
        val next = list.filter { it.id != cat.id } + cat
        _categories.value = next.sortedBy { it.id }
        store.saveCategories(_categories.value)
        return cat
    }

    /** Removes a category; its downloads go back to "Tous". */
    fun deleteCategory(id: Int) {
        if (id == 0) return
        _categories.value = _categories.value.filter { it.id != id }
        store.saveCategories(_categories.value)
        metas.values.filter { it.category == id }.forEach { m -> updateMeta(m.id) { it.copy(category = 0) } }
    }

    /** Takes finished downloads off the list (files stay). */
    fun clearFinished() {
        store.marks.keep(metas.values.filter { it.finishedAt > 0 }.map { it.name to it.size })
        metas.values.filter { it.finishedAt > 0 }.forEach { metas.remove(it.id); store.delete(it.id) }
        publishDownloads()
    }

    fun removeHistory(md4: String): Unit = synchronized(historyLock) {
        store.marks.keep(_history.value.filter { it.md4 == md4 }.map { it.name to it.size })
        _history.value = _history.value.filter { it.md4 != md4 }
        store.rewriteHistory(_history.value.reversed())
    }

    fun clearHistory(): Unit = synchronized(historyLock) {
        store.marks.keep(_history.value.map { it.name to it.size })
        _history.value = emptyList()
        store.rewriteHistory(emptyList())
    }

    /** The partial file, once its first part is checked: a player can start reading it. */
    fun previewFile(id: String): File? {
        val h = handle(id) ?: return metas[id]?.path?.let { File(it) }?.takeIf { it.isFile }
        val ok = h.with { t -> t.hasPrefix(minOf(t.size(), org.dkf.jed2k.Constants.PIECE_SIZE)) } == true
        return if (ok) h.file else null
    }

    /**
     * ED-32: rebuilds a ZIP from the checked parts of an unfinished download, next to the
     * download folder as "<name> (récupéré).zip". Null when the file is not a running ZIP.
     */
    fun recoverArchive(id: String): RecoveryResult? {
        val h = handle(id) ?: return null
        val name = metas[id]?.name ?: h.file.name
        if (!name.lowercase().endsWith(".zip")) return null
        val (states, size) = h.with { t -> t.partStates() to t.size() } ?: return null
        val piece = org.dkf.jed2k.Constants.PIECE_SIZE
        val have = { from: Long, to: Long ->
            var i = (from / piece).toInt(); val last = ((to - 1) / piece).toInt()
            var ok = to <= size
            while (ok && i <= last) { ok = i < states.size && states[i].toInt() == 2; i++ }
            ok
        }
        val out = uniqueFile(name.removeSuffix(".zip").removeSuffix(".ZIP") + " (récupéré).zip", downloadDir)
        val r = ArchiveRecovery.recoverZip(h.file, size, have, out)
        if (r.output == null) out.delete()
        return r
    }

    /** Détails › Infos and Liens. */
    /** Text report of a download (ED-77), without any source's address or nickname. */
    fun fileReport(id: String): String? {
        val d = _downloads.value.firstOrNull { it.id == id } ?: return null
        return FileReport.build(d, fileInfo(id), runCatching { sources(id) }.getOrDefault(emptyList()))
    }

    fun fileInfo(id: String): Ed2kFileInfo? {
        val m = metas[id]
        val h = handle(id)
        val name = m?.name ?: h?.file?.name ?: return null
        val size = h?.size ?: m?.size ?: 0
        val parts = h?.with { t -> t.partHashes().map { it.toString().lowercase() } }.orEmpty()
        val aichRoot = aich.trusted(id)?.let { Base32.encode(it) }
        val me = session?.let { s -> if (!org.dkf.jed2k.Utils.isLowId(s.clientId)) Utils.int2Address(s.clientId).hostAddress + ":" + advertisedTcpPort() else null }
        return Ed2kFileInfo(
            id = id, name = name, size = size, md4 = id, aich = aichRoot, partHashes = parts,
            added = m?.added ?: 0, category = _categories.value.firstOrNull { it.id == (m?.category ?: 0) }?.name ?: "Tous",
            path = m?.path ?: h?.file?.absolutePath,
            link = Links.ed2kLink(name, size, id, aichRoot, parts, emptyList()),
            linkWithSources = Links.ed2kLink(name, size, id, aichRoot, parts, listOfNotNull(me)),
        )
    }

    /** Downloads paused for want of space (minimum free space), resumed when it comes back. */
    private val diskPaused = ConcurrentHashMap.newKeySet<String>()
    @Volatile var diskFull = false
        private set

    private fun checkFreeSpace() {
        val min = downloadConfig().minFreeBytes
        val free = freeSpaceOf(downloadDir)
        // 0 byte is « unknown » only for a folder that is not there: a storage can be full to the last byte
        val unknown = free <= 0 && !downloadDir.isDirectory
        if (min <= 0 || unknown) {
            if (diskFull || diskPaused.isNotEmpty()) resumeDiskPaused()
        } else if (!diskFull && free < min) {
            diskFull = true
            pauseForSpace()
            Journal.w(TAG, "Moins de ${min / 1_048_576} Mo libres : ${diskPaused.size} téléchargement(s) en pause")
            _events.tryEmit(Ed2kEvent.DiskLow(free))
        } else if (diskFull && free > min + 256L * 1024 * 1024) {
            resumeDiskPaused()
        } else if (diskFull) {
            pauseForSpace() // added or started since
        }
    }

    private fun pauseForSpace() {
        val active = metas.values.filter { it.finishedAt == 0L && it.status == DownloadStatus.ACTIVE }
        active.forEach { m -> handle(m.id)?.takeIf { !it.isPaused && !it.isFinished }?.let { it.pause(); diskPaused.add(m.id) } }
    }

    /** A download whose write failed: how many times in a row, and when it is tried again. */
    private class WriteError(val count: Int, val retryAt: Long)
    private val writeErrors = ConcurrentHashMap<String, WriteError>()

    /**
     * jed2k pauses a download at its first write error. The cause often goes away by itself (space
     * freed, card back): it is tried again after 30 s, then less and less often, never given up.
     */
    private fun noteWriteError(id: String) {
        val now = System.currentTimeMillis()
        val old = writeErrors[id]
        if (old != null && now < old.retryAt) return // the other blocks of the same failure
        // long after the last try: a new problem, not the same one going on
        val count = if (old == null || now - old.retryAt > WRITE_ERROR_FORGOTTEN_MS) 0 else old.count + 1
        writeErrors[id] = WriteError(count, now + WRITE_RETRY_MS[count.coerceAtMost(WRITE_RETRY_MS.size - 1)])
    }

    internal fun writeErrorForTest(id: String) {
        errors[id] = "plus de carte"
        writeErrors[id] = WriteError(0, 0)
    }

    private fun retryWriteErrors() {
        if (diskFull) return
        val now = System.currentTimeMillis()
        val due = writeErrors.filter { (id, e) -> now >= e.retryAt && errors.containsKey(id) && metas[id]?.status == DownloadStatus.ACTIVE }.keys
        for (id in due) handle(id)?.let { retryWrite(id, it) }
    }

    private fun retryWrite(id: String, h: TransferHandle) {
        val file = h.file
        if (file != null && isAway(file)) {
            noteWriteError(id) // the card is not back: nothing is forgotten, tried again later
            return
        }
        Journal.i(TAG, "Nouvel essai d'écriture pour ${Journal.hidden(metas[id]?.name)}")
        // the card may have come back repaired or replaced: what is no longer there is received again
        if (file != null) h.with { t -> forgetMissing(t, file, h.size) }
        errors.remove(id)
        h.resume()
    }

    private fun forgetMissing(t: org.dkf.jed2k.Transfer, f: File, size: Long) {
        val length = f.length()
        val piece = org.dkf.jed2k.Constants.PIECE_SIZE
        t.partStates().forEachIndexed { i, state -> if (state == 2.toByte() && minOf(size, (i + 1) * piece) > length) t.forgetPiece(i) }
        t.forgetSavedPast(length)
    }

    /** What the user reads on the download's line when it does not go on. */
    private fun problem(id: String): String? = errors[id] ?: when (id) {
        in unreachable -> Texts.get("ed2k.download.storageAway")
        in diskPaused -> Texts.get("ed2k.download.waitsForRoom")
        else -> null
    }

    private fun resumeDiskPaused() {
        diskFull = false
        val ids = diskPaused.toList()
        diskPaused.clear()
        ids.forEach { id -> if (metas[id]?.status == DownloadStatus.ACTIVE) handle(id)?.resume() }
        if (ids.isNotEmpty()) Journal.i(TAG, "Espace libre revenu : ${ids.size} téléchargement(s) repris")
    }

    /** Starts waiting downloads while fewer than the maximum run (same category first, then priority). */
    private fun manageQueue() {
        val cfg = downloadConfig()
        val waiting = metas.values.filter { it.status == DownloadStatus.QUEUED && it.finishedAt == 0L }
        if (waiting.isEmpty()) return
        var free = if (cfg.maxActive <= 0) waiting.size else cfg.maxActive - activeCount()
        if (free <= 0) return
        val last = lastFinishedCategory
        val order = waiting.sortedWith(
            compareByDescending<DownloadMeta> { cfg.startNextInCategory && last != null && it.category == last }
                .thenByDescending { it.priority.value }
                .thenBy { it.added },
        )
        for (m in order) {
            if (free-- <= 0) break
            Journal.i(TAG, "Démarrage du suivant dans la file : ${Journal.hidden(m.name)}")
            resume(m.id)
        }
    }

    /** Moves complete files to their folder (category or chosen), records them and drops the transfer. */
    private fun completeFinished(s: Session) {
        val now = System.currentTimeMillis()
        // jed2k closes the file on its disk thread after the alert: wait a little
        val ready = finishing.filterValues { now - it > 3_000 }.keys
        for (id in ready) {
            finishing.remove(id)
            runCatching { complete(s, id) }.onFailure { Journal.e(TAG, "Fin du téléchargement $id", it) }
        }
    }

    private fun complete(s: Session, id: String) {
        val h = handle(id)?.takeIf { it.isFinished } ?: return
        val partial = h.file ?: return
        val m = metas[id] ?: DownloadMeta(id, partial.name, size = h.size)
        moving.add(id)
        try {
            finish(s, h, m, partial)
        } finally {
            moving.remove(id)
            deletedWhileMoving.remove(id)
        }
    }

    /** Downloads whose end is running ([complete]). */
    private val moving: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun finish(s: Session, h: TransferHandle, m: DownloadMeta, partial: File) {
        val id = m.id
        val cat = _categories.value.firstOrNull { it.id == m.category && it.id != 0 }
        val dest = placeFinished(m, cat, partial, h.size)
        if (dest == null) {
            finishLater(id)
            if (isDoubtful(id)) proveAside(s, id, completeFile(m, partial, h.size), partial, h.size)
            return
        }
        afterMove?.invoke(dest)
        val problems = runCatching { FileCheck.check(dest, h.size) }.getOrElse { emptyList() }
        if (problems.isNotEmpty()) Journal.w(TAG, "Vérification de ${Journal.hidden(dest.name)} : " + problems.joinToString(" ; ") { it.label })
        // The end is recorded before the resume data goes: the download is never in neither of them.
        if (!recordEnd(m, dest, h.size, problems)) return
        s.removeTransfer(Hash.fromString(id.uppercase()), false)
        forgetResume(id)
        sourceSaver.delete(id)
        survival.forget(id)
        errors.remove(id)
        writeErrors.remove(id)
        lastFinishedCategory = m.category
        Journal.i(TAG, "Téléchargement terminé : ${Journal.hidden(dest.path)}")
        stats.fileFinished()
        _events.tryEmit(Ed2kEvent.Finished(dest.name, problems.map { it.label }))
        runCatching { onFinishedDownload?.invoke(id, dest, cat) ?: onFinished(dest, cat) }
        scope.launch(Dispatchers.IO) { shared.rescan() }
    }

    /** Where the complete file is: moved by a previous try whose record could not be written, or as it was received. */
    private fun completeFile(m: DownloadMeta, partial: File, size: Long): File =
        m.movingTo?.let(::File)?.takeIf { !partial.isFile && it.isFile && it.length() == size } ?: partial

    /** Puts the complete file in its folder (category or chosen); null when it is doubtful or cannot be noted first. */
    private fun placeFinished(m: DownloadMeta, cat: Ed2kCategory?, partial: File, size: Long): File? {
        val src = completeFile(m, partial, size)
        if (!src.isFile) { // the card out, or the file deleted: never finished without it
            doubt(m.id)
            return null
        }
        val folder = m.folder ?: cat?.folder.orEmpty()
        val dir = if (folder.isEmpty()) downloadDir else File(downloadDir, DownloadStore.safeFolder(folder))
        dir.mkdirs()
        // Killed after the move, before the end was recorded: the file is already in its place.
        val inPlace = m.movingTo == src.absolutePath || src.canonicalFile == File(dir.canonicalFile, m.name)
        if (m.id in proving) return null // its end is asked for again then
        if (!flushFile(m.id, src) || isDoubtful(m.id)) return null // not all on the storage: tried again, its resume data kept
        return if (inPlace) src else moveNoted(m, src, uniqueFile(m.name, dir))
    }

    /**
     * Downloads with a flush that failed: what the system had not written yet may be gone, and it says so only
     * once, the next flush succeeds. Their file is written again and read back before it is called complete. Noted beside the
     * resume data: the app may be killed in between.
     */
    private val doubtful = ConcurrentHashMap<String, Int>() // with how many times: one more during a proof, and it proves nothing

    private fun doubtFile(id: String) = File(resumeDir, "$id.$DOUBT")

    /** False when it cannot be noted now, on a full storage: asked again at the next save. */
    private fun doubt(id: String): Boolean = synchronized(resumeLock) {
        if (id in removedIds) return false
        doubtful.merge(id, 1, Int::plus)
        noted(id)
    }

    private fun noted(id: String): Boolean = doubtFile(id).isFile || runCatching { doubtFile(id).createNewFile() }.getOrDefault(false)

    private fun isDoubtful(id: String) = doubtful.containsKey(id) || doubtFile(id).isFile

    internal fun doubtForTest(id: String) = doubt(id)

    /** Downloads being proven, and those whose proof could not be made: tried again less and less often. */
    private val proving: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val proofTries = ConcurrentHashMap<String, WriteError>()

    /** Reading gigabytes again takes minutes: done aside, the network goes on. The end is asked for again once it is whole. */
    private fun proveAside(s: Session, id: String, src: File, partial: File, size: Long) {
        if ((proofTries[id]?.retryAt ?: 0) > System.currentTimeMillis() || !proving.add(id)) return
        scope.launch(Dispatchers.IO) {
            try {
                if (proveWhole(s, id, src, partial, size) && finishing.containsKey(id)) finishing[id] = 0
            } finally {
                proving -= id
            }
        }
    }

    /**
     * True when [src] is whole on the storage, and no longer doubtful. The parts that are not are received again; the
     * doubt stays until the whole file is proven: the resume data written before may still count them.
     */
    private fun proveWhole(s: Session, id: String, src: File, partial: File, size: Long): Boolean {
        val (times, added) = doubtful[id] to metas[id]?.added
        // removed and added again meanwhile: this proof is not about it
        val wrong = wrongIn(s, id, src, size)?.takeIf { metas[id]?.added == added } ?: return proveLater(id)
        if (wrong.isEmpty()) return proven(id, times)
        // moved by a previous try, to another storage perhaps: it goes on where it was received
        // (never for an eMule stopped meanwhile: the next start may hold the file where it is)
        if (session !== s || (src != partial && moveWhole(src, partial) != partial)) return proveLater(id)
        proofTries.remove(id)
        Journal.w(TAG, "Fichier pas entier sur le stockage : ${wrong.size} partie(s) à recevoir de nouveau")
        receiveAgain(id, wrong)
        return false
    }

    /** The parts of [src] that are not on the storage, its bytes written again first; null when it cannot be known now. */
    private fun wrongIn(s: Session, id: String, src: File, size: Long): List<Int>? = when {
        // the card is out, or the one the file was moved to: nothing is forgotten
        isAway(src) || (!src.isFile && metas[id]?.movingTo?.let { isAway(File(it)) } == true) -> null

        src.length() < size -> {
            val piece = org.dkf.jed2k.Constants.PIECE_SIZE
            (0..((size - 1) / piece).toInt()).filter { minOf(size, (it + 1) * piece) > src.length() }
        }

        else -> writtenAndRead(s, src, size)?.let { read ->
            if (read.md4Hex.equals(id, true)) emptyList() else handle(id)?.with { t -> wrongParts(t, read) }
        }
    }

    /** False when another flush failed during the proof: what was read may not be on the storage. */
    private fun proven(id: String, times: Int?): Boolean = synchronized(resumeLock) {
        proofTries.remove(id)
        (doubtful[id] == times).also {
            if (it) {
                doubtful.remove(id)
                doubtFile(id).delete()
            }
        }
    }

    private fun proveLater(id: String): Boolean {
        val count = (proofTries[id]?.count ?: -1) + 1
        proofTries[id] = WriteError(count, System.currentTimeMillis() + WRITE_RETRY_MS[count.coerceAtMost(WRITE_RETRY_MS.size - 1)])
        return false
    }

    /** What the storage really holds of [src], written again and flushed; null when it cannot be known now. */
    private fun writtenAndRead(s: Session, src: File, size: Long) = runCatching {
        java.nio.channels.FileChannel.open(src.toPath(), java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE).use { ch ->
            writeAgain(s, ch, size)
            syncFile(ch)
            Ed2kHasher.hash(ch, size, cancelled = { session !== s })
        }
    }.onFailure { Journal.w(TAG, "Vérification de ${Journal.hidden(src.name)} remise à plus tard", it) }.getOrNull()

    /** Goes on with a download without its [wrong] parts; one paused by the user stays so. */
    private fun receiveAgain(id: String, wrong: List<Int>) {
        val h = handle(id) ?: return
        h.with { t -> wrong.forEach(t::forgetPiece) }
        if (metas[id]?.status == DownloadStatus.ACTIVE) h.resume()
    }

    /** The same bytes again: only what is written again is flushed again. */
    private fun writeAgain(s: Session, ch: java.nio.channels.FileChannel, size: Long) {
        val buf = ByteBuffer.allocate(1 shl 20)
        var at = 0L
        while (at < minOf(size, ch.size())) {
            buf.clear()
            check(session === s) { "eMule arrêté" } // the next start may receive into this file
            val n = ch.read(buf, at)
            if (n <= 0) break
            buf.flip()
            var to = at
            while (buf.hasRemaining()) to += ch.write(buf, to)
            at += n
        }
    }

    /**
     * The parts of [read] that are not those of the download, whose hashes were checked against its own. None: it is
     * whole, its hash counted without the empty part that eMule adds to a size that is a multiple of the part's.
     */
    private fun wrongParts(t: org.dkf.jed2k.Transfer, read: FileHashes): List<Int> {
        val right = t.partHashes()
        return (0 until t.partStates().size).filter { i ->
            val got = read.parts.getOrNull(i) ?: read.md4.takeIf { i == 0 }
            got == null || right.getOrNull(i)?.getValue()?.contentEquals(got) != true
        }
    }

    /** Writes the end of a download: history, then its record. False: not written (tried again later), or removed meanwhile. */
    private fun recordEnd(m: DownloadMeta, dest: File, size: Long, problems: List<FileCheck.Problem>): Boolean {
        val now = System.currentTimeMillis()
        val e = HistoryEntry(m.id, dest.name, size, m.added, now, m.category, dest.absolutePath)
        val noted = _history.value.any { it.md4 == m.id && it.path == e.path && it.added == e.added } || remember(e)
        synchronized(metaLock) {
            // as it is now: the user may have changed or removed it during the move
            val cur = metas[m.id] ?: m
            if (m.id in removedIds) {
                if (deletedWhileMoving.remove(m.id)) dest.delete()
                return false
            }
            val done = cur.copy(
                finishedAt = now, path = dest.absolutePath, size = size, name = dest.name, status = DownloadStatus.ACTIVE,
                warnings = problems.map { it.name }, movingTo = null,
            )
            if (noted && store.save(done)) {
                metas[m.id] = done
                return true
            }
        }
        finishLater(m.id)
        return false
    }

    private fun remember(e: HistoryEntry): Boolean = synchronized(historyLock) {
        if (!store.addHistory(e)) return@synchronized false
        _history.value = listOf(e) + _history.value.filter { it.md4 != e.md4 }
        true
    }

    /** Storage full to the last byte: nothing is forgotten while the end cannot be written, tried again in a minute. */
    private fun finishLater(id: String) {
        Journal.w(TAG, "Fin de ${Journal.hidden(metas[id]?.name ?: id)} non enregistrée : nouvel essai dans une minute")
        finishing[id] = System.currentTimeMillis() + finishRetryMs
    }

    /** Shorter in the tests. */
    @Volatile internal var finishRetryMs = 60_000L

    /** Removed with their file by the user while it was moving: it goes once moved. */
    private val deletedWhileMoving: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Where the file goes is written first: a kill at any moment leaves enough to find it again. Null when it cannot be. */
    private fun moveNoted(m: DownloadMeta, src: File, planned: File): File? {
        synchronized(metaLock) {
            if (m.id in removedIds) return null
            val noted = (metas[m.id] ?: m).copy(movingTo = planned.absolutePath)
            if (!store.save(noted)) return null
            metas[m.id] = noted
        }
        return moveWhole(src, planned)
    }

    /** The temporary copies of [moveWhole] left by a kill: gigabytes, hidden, that an almost full phone needs. */
    private fun deleteCutCopies() {
        val folders = downloadFolders().flatMap { root -> listOf(root) + (_categories.value.map { it.folder } + metas.values.mapNotNull { it.folder }).filter { it.isNotEmpty() }.map { File(root, DownloadStore.safeFolder(it)) } }
        (folders + dataDir).distinct().flatMap { d -> d.listFiles { f -> f.name.startsWith(TMP_PREFIX) && f.name.endsWith(TMP_SUFFIX) }.orEmpty().toList() }
            .filter { it.lastModified() < createdAt } // never one being written now
            .forEach { if (it.delete()) Journal.i(TAG, "Copie coupée par un arrêt effacée : ${Journal.hidden(it.name)}") }
    }
    private val createdAt = System.currentTimeMillis()

    /**
     * Moves a complete file. To another storage it is copied under a temporary name first: a kill or
     * a full storage never leaves a cut file under the final name. Stays where it is when impossible.
     */
    private fun moveWhole(src: File, dest: File): File {
        if (src.renameTo(dest)) return dest
        return runCatching {
            // The original goes only once the copy is really on the other storage, and read back the same (DG-71).
            copyProven(src, dest)
            src.delete()
            dest
        }.getOrElse {
            Journal.w(TAG, "Déplacement impossible de ${Journal.hidden(src.name)} vers ${Journal.hidden(dest.parent)}", it)
            src
        }
    }

    /** A move to another storage never fills it. */
    private fun copyProven(src: File, dest: File) {
        val dir = dest.absoluteFile.parentFile
        check(dir == null || !dir.isDirectory || freeSpaceOf(dir) >= src.length() + MOVE_KEPT_FREE) { "pas assez de place" }
        var written: Seal? = null
        dest.writeAtomically(verify = { check(written == Seal.of(it) && it.length() == src.length()) { "copie différente de l'original" } }) { out ->
            written = src.inputStream().use { Seal.copy(it, out) }
        }
    }

    /** Adds sources typed by the user ("ip:port" or "host:port"). */
    fun addSources(id: String, sources: List<String>) {
        val s = session ?: return
        val list = sources.mapNotNull { e ->
            val host = e.substringBeforeLast(':').trim()
            val port = e.substringAfterLast(':').trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return@mapNotNull null
            if (host.isEmpty()) null else host to port
        }
        addLinkSources(s, Hash.fromString(id.uppercase()), list)
    }

    /** Imports an eMule / aMule download in progress: [met] is NNN.part.met, [data] the NNN.part already copied here. */
    suspend fun importPart(met: ByteArray, data: File, opts: AddOptions = AddOptions()): String = withContext(Dispatchers.IO) {
        val pm = PartMet.parse(met)
        checkSize(pm.size)
        val s = restoredSession()
        val id = pm.hashHex
        val hash = Hash.fromString(id.uppercase())
        removalDone(s, hash)
        require(s.findTransfer(hash)?.isValid != true) { "Ce fichier est déjà en téléchargement" }
        val (trd, complete) = pm.resumeData(data)
        val target = uniqueFile(pm.name ?: "$id.bin")
        if (data.canonicalPath != target.canonicalPath) {
            if (!data.renameTo(target)) {
                copyProven(data, target)
                data.delete()
            }
        }
        val atp = AddTransferParams(hash, System.currentTimeMillis(), pm.size, target, false)
        atp.resumeData.setData(trd)
        removedIds.remove(id)
        writeParams(id, atp)
        val h = s.addTransfer(atp)
        newMeta(id, pm.name ?: target.name, pm.size, opts.copy(paused = opts.paused ?: pm.paused), h)
        if (pm.lastSeenComplete > 0) updateMeta(id) { it.copy(lastSeenComplete = pm.lastSeenComplete * 1000) }
        if (h.isFinished) finishing.putIfAbsent(id, System.currentTimeMillis()) // jed2k only tells it for a last part received
        Journal.i(TAG, "Import de ${Journal.hidden(pm.name)} : $complete partie(s) complète(s) vérifiée(s) sur ${trd.pieces.size()}")
        id
    }

    private val seenComplete = SeenComplete()

    /** ED-97: whether the download can be finished with the sources known now; the date is kept with it. */
    private fun wholeNow(id: String, h: TransferHandle): Boolean {
        val whole = seenComplete.now(id) { since -> h.with { t -> t.everyPartSeen(since) } ?: false }
        if (whole) synchronized(metaLock) {
            val m = metas[id] ?: return@synchronized
            metas[id] = m.copy(lastSeenComplete = System.currentTimeMillis()).also { if (seenComplete.toSave(id)) saveMeta(it) }
        }
        return whole
    }

    /** Not at 100 % before a doubtful file is proven whole. */
    private fun shownDone(id: String, h: TransferHandle, done: Long): Long = if (h.isFinished && isDoubtful(id)) minOf(done, h.size / 100 * 99) else done

    private fun publishDownloads() {
        val s = session
        val handles = runCatching { s?.transfers?.filter { it.isValid }.orEmpty() }.getOrDefault(emptyList()).associateBy { it.hash.toString().lowercase() }
        val listed = ListedDownloads.of(handles.keys, HashMap(metas), unreachable)
        val list = ArrayList<Ed2kDownload>()
        for (id in listed.running) {
            val h = handles.getValue(id)
            val m = metas[id] ?: DownloadMeta(id, h.file?.name ?: id, size = h.size)
            val st = h.status
            val view = h.with { t ->
                val src = t.sources()
                Triple(t.partStates(), t.availability(), src) to t.effectivePriority()
            } ?: continue
            val (data, eff) = view
            val (parts, avail, src) = data
            val whole = wholeNow(id, h)
            list += Ed2kDownload(
                id = id, name = m.name, size = h.size, done = shownDone(id, h, st.totalDone), downRate = st.downloadPayloadRate.toLong(),
                status = m.status, finished = h.isFinished && !isDoubtful(id), error = problem(id),
                category = m.category, priority = m.priority, autoPriority = m.autoPriority, effectivePriority = Ed2kPriority.of(eff),
                sequential = m.sequential, firstLast = m.firstLast, a4af = m.a4af,
                sources = src.size, activeSources = src.count { it.connected && it.downloadRate > 0 },
                queuedSources = src.count { it.queueRank > 0 },
                bestRank = src.filter { it.queueRank > 0 }.minOfOrNull { it.queueRank } ?: 0,
                parts = parts.toList(), availability = avail.toList(),
                added = m.added, finishedAt = 0, etaSeconds = st.eta.takeIf { it in 1 until Long.MAX_VALUE / 2 },
                previewable = parts.isNotEmpty() && parts[0] == 2.toByte(), path = h.file?.absolutePath,
                maxSources = m.maxSources, dropNoNeeded = m.dropNoNeeded, forbiddenCount = m.forbidden.size,
                wholeNow = whole, lastSeenComplete = metas[id]?.lastSeenComplete ?: 0,
            )
        }
        for (m in listed.finished) {
            list += Ed2kDownload(
                id = m.id, name = m.name, size = m.size, done = m.size, downRate = 0, status = m.status, finished = true, error = null,
                category = m.category, priority = m.priority, autoPriority = m.autoPriority, effectivePriority = m.priority,
                sequential = m.sequential, firstLast = m.firstLast, a4af = false, sources = 0, activeSources = 0, queuedSources = 0, bestRank = 0,
                parts = emptyList(), availability = emptyList(), added = m.added, finishedAt = m.finishedAt, etaSeconds = null,
                previewable = m.path?.let { File(it).isFile } == true, path = m.path,
                warnings = m.warnings.mapNotNull { w -> runCatching { FileCheck.Problem.valueOf(w).label }.getOrNull() },
            )
        }
        list += listed.away.map { m ->
            Ed2kDownload(
                id = m.id, name = m.name, size = m.size, done = 0, downRate = 0, status = m.status, finished = false, error = problem(m.id),
                category = m.category, priority = m.priority, autoPriority = m.autoPriority, effectivePriority = m.priority,
                sequential = m.sequential, firstLast = m.firstLast, a4af = m.a4af, sources = 0, activeSources = 0, queuedSources = 0, bestRank = 0,
                parts = emptyList(), availability = emptyList(), added = m.added, finishedAt = 0, etaSeconds = null, previewable = false, path = null,
            )
        }
        seenComplete.keep(handles.keys)
        _downloads.value = list.sortedWith(compareBy<Ed2kDownload> { it.finished }.thenBy { it.added })
    }

    private fun saveSources(s: Session) {
        val c = sourceConfig()
        if (!c.saveSources) return
        watchSurvival(s)
        val now = System.currentTimeMillis()
        runCatching {
            s.transfers.filter { it.isValid && !it.isFinished }.forEach { h ->
                val list = h.with { t -> t.sourcesToSave(now, c.savedMaxAgeHours * 3_600_000L, c.savedPerFile) } ?: return@forEach
                sourceSaver.save(h.hash.toString().lowercase(), list)
            }
        }.onFailure { Journal.w(TAG, "Sauvegarde des sources", it) }
    }

    /** Kad keeps its contacts while the phone is cut off: they do not tell that there is a network. */
    private fun onANetwork(): Boolean = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().asSequence().any { n -> n.isUp && !n.isLoopback && n.inetAddresses.asSequence().any { !it.isLinkLocalAddress } }
    }.getOrDefault(true)

    /** AE-6: which sources answered since the last look; nothing is asked nor kept for it. */
    private fun watchSurvival(s: Session) {
        val now = System.currentTimeMillis()
        val running = org.dkf.jed2k.Time.currentTimeHiRes()
        val online = status.value.running && onANetwork() && (s.clientId != 0 || runCatching { kad?.routingTableSize?.left ?: 0 }.getOrDefault(0) > 0)
        runCatching {
            survival.keepOnly(metas.filterValues { it.finishedAt == 0L }.keys.toSet())
            s.transfers.filter { it.isValid && !it.isFinished }.forEach { h ->
                val id = h.hash.toString().lowercase()
                val list = h.with { t -> t.sources() } ?: return@forEach
                val seen = list.filter { !it.lowId }.associate { "${Utils.int2Address(it.endpoint.ip).hostAddress}:${it.endpoint.port}" to SourceSurvival.Sighting(it.lastSeen, it.connected) }
                survival.look(id, seen, now, running, active = online && !h.isPaused)
                // removed while it was looked at
                if (handle(id) == null) survival.forget(id)
            }
        }.onFailure { Journal.w(TAG, "Suivi des sources", it) }
    }

    /** AE-6: eMule sources that answered again after a silence, by its length. */
    fun sourceAges(): List<SourceAge> = survival.ages()

    /** Every known source of a download, with its state (Détails › Sources). */
    fun sources(id: String): List<SourceInfo> {
        val h = handle(id) ?: return emptyList()
        return h.with { t ->
            val total = t.numPieces()
            t.sources().map { r ->
                val ip = Utils.int2Address(r.endpoint.ip).hostAddress
                SourceInfo(
                    country = geoIp.country(ip),
                    address = ip,
                    port = r.endpoint.port,
                    client = r.clientName,
                    software = r.software,
                    userHash = r.userHash?.joinToString("") { "%02x".format(it) },
                    origins = SourceOrigin.of(r.sourceFlag),
                    connected = r.connected,
                    downRate = r.downloadRate,
                    downloaded = r.downloaded,
                    parts = r.parts?.let { if (it.size() == 0) total else it.count() },
                    totalParts = total,
                    queueRank = r.queueRank,
                    queueFull = r.queueFull,
                    noNeededParts = r.noNeededParts,
                    obfuscation = r.obfuscated || (r.cryptOptions and 0x02) != 0,
                    lowId = r.lowId,
                    a4af = r.a4af,
                    failures = r.failCount,
                    lastSeen = r.lastSeen,
                    reached = r.answered,
                    askedParts = r.askedParts.toList(),
                )
            }
        }.orEmpty()
    }

    /** IPv6 and NAT traversal links with other Partage P2P clients. */
    fun linksState(): LinksState = links.state()

    /** Source exchange counters (requests and answers, both ways). */
    fun sourceExchangeStats(): SxStats? = session?.sourceExchange?.let {
        SxStats(it.requestsSent, it.answersReceived, it.sourcesReceived, it.requestsReceived, it.answersSent, it.sourcesSent)
    }

    private fun handle(id: String): TransferHandle? =
        session?.findTransfer(Hash.fromString(id.uppercase()))?.takeIf { it.isValid }

    private suspend fun loop(s: Session) {
        var tick = 0
        // VF-21: the members kept on the phone are read here, off the main thread
        runCatching { directory.loadSaved() }
        while (scope.isActive) {
            // One failing step must not end the loop: the status would freeze on "stopped".
            try {
                drain(s)
                if (tick % 5 == 0) refresh(s)
                // Ports just opened: the login (or the reconnection for a high ID) goes at once, not at the next second.
                if (portsSettled || portsJustOpened) {
                    portsSettled = false
                    if (portsJustOpened) { portsJustOpened = false; srv.portsOpened() }
                    srv.connectIfIdle()
                }
                if (tick % 5 == 0) { srv.tick(); reachTick() }
                if (tick % 5 == 2) aich.tick()
                if (tick % 5 == 4) { buddy.tick(); kadPublisher.tick(); directory.tick() }
                // VF-23: the directory is searched once in the background as soon as Kad is ready
                if (tick % 5 == 4 && directory.autoRefreshDue()) scope.launch(Dispatchers.IO) { runCatching { directoryRefresh(auto = true) } }
                if (tick % 30 == 8) { links.config = linksConfig(); applyEmuleAiNatT(); scope.launch(Dispatchers.IO) { runCatching { links.tick() } } }
                if (tick % 1500 == 13) { kadPublisher.save(); kad?.let { runCatching { saveKad(it) } } }
                if (tick % 5 == 3) runCatching { applyRates(s) }.onFailure { Journal.w(TAG, "Débits", it) }
                if (tick % 25 == 3) { applySecurity(); applySources(s); offerIfDue(s); applyProxy(s) }
                if (tick % 1500 == 17) saveSources(s)
                if (tick % 1500 == 19) stats.save()
                if (tick % 5 == 1) { completeFinished(s); manageQueue() }
                if (tick % 3000 == 7) scope.launch(Dispatchers.IO) { shared.rescan() }
                if (tick % 3000 == 60) mediaExtractor?.let { ex -> scope.launch(Dispatchers.IO) { runCatching { mediaInfo.fill(shared.files.value.map { it.known }, ex) } } }
                if (tick % 1500 == 11) scope.launch(Dispatchers.IO) { shared.save(); credits.save() }
                if (tick % 300 == 0) kad?.let { maintainKad(it) }
                // CX-13: 20 s after the start, no contact answered (all the saved ones are gone):
                // nodes.dat (user's, then the app's) joins in, whatever the bootstrap timer says.
                if (!kadFallbackDone && tick >= KAD_FALLBACK_TICK) kad?.let { kadFallbackDone = true; kadFallback(it) }
                if (tick % 300 == 299) sampleKad()
                if (tick % 300 == 150 && options.portMapping) renewPorts()
                if (tick % 3000 == 1500 && options.portMapping && options.portCheck) checkPorts()
                if (boxRestarted) { boxRestarted = false; if (options.portMapping) remapAfterRestart() }
                if (tick % (downloadConfig().resumeEveryMinutes.coerceIn(1, 60) * 300) == 299) s.saveResumeData()
                if (tick % 25 == 13) { checkFreeSpace(); retryWriteErrors() }
                if (tick % 150 == 123) restoreWaiting(s)
                if (tick % 5 == 2) metClients.tick()
                if (tick % 5 == 0) community.browseTick() // VF-4, VF-5: a list request always ends
                if (tick % 25 == 6) {
                    community.rooms = directory.config.rooms.map { Directory.word(it) }.toSet()
                    community.reportedByMembers = Directory.reported(directory.members.value)
                    community.tick()
                }
                if (tick % 25 == 21) watchPublicAddress(s)
                if (tick % 50 == 9) sampleGraphs()
                if (tick % 150 == 77) { val f = shared.files.value; rarity.apply(f); scope.launch(Dispatchers.IO) { runCatching { rarity.tick(f) } } }
                if (tick % 1500 == 23) rarity.save(shared.files.value)
                if (tick % 25 == 17 && lanCast.running) { lanCast.tick(); giveLanPeers(s) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: VirtualMachineError) {
                throw e
            } catch (e: Exception) {
                if (tick % 50 == 0) Journal.e(TAG, "Erreur dans la boucle eMule", e)
            } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
                // not an ordinary failure, but the loop must not end for it either
                BackgroundErrors.note(TAG, "boucle eMule", e)
            }
            tick++
            delay(200)
        }
    }

    private fun drain(s: Session) {
        var a: Alert? = s.popAlert()
        while (a != null) {
            handleAlert(a)
            a = s.popAlert()
        }
    }

    /**
     * DG-35: a server's welcome draws banners with lines of dashes or blanks, and ServerInfoAlert says
     * nothing of what it holds: neither goes to the log (the messages stay whole on the servers' screen).
     */
    private fun worthALine(a: Alert): Boolean = when (a) {
        is SearchResultAlert, is org.dkf.jed2k.alert.ServerInfoAlert -> false
        is org.dkf.jed2k.alert.ServerMessageAlert -> a.msg.any(Char::isLetterOrDigit)
        else -> true
    }

    private fun handleAlert(a: Alert) {
        if (worthALine(a)) Journal.debug("jed2k") { a.javaClass.simpleName + " · " + a }
        when (a) {
            is SearchResultAlert -> results.tryEmit(a)
            is ServerConnectionAlert -> Unit
            is ServerAlert -> srv.onAlert(a)
            is TransferResumeDataAlert -> {
                val id = a.hash.toString().lowercase()
                // aside, one at a time and in order: flushing a big file must not hold the engine's loop
                scope.launch(diskWriter) {
                    try { writeResume(id, a.trd) } finally {
                        pendingResume.remove(id)
                        pendingSave.remove(id)
                    }
                }
            }
            is org.dkf.jed2k.alert.TransferFinishedAlert -> finishing.putIfAbsent(a.hash.toString().lowercase(), System.currentTimeMillis())
            is TransferDiskIOErrorAlert -> {
                val id = a.hash.toString().lowercase()
                errors[id] = "Erreur d'écriture sur le stockage"
                noteWriteError(id)
                doubt(id) // the blocks written just before may be lost with this one
                Journal.e(TAG, "Erreur d'écriture pour ${a.hash} : ${a.ec}")
            }
            // jed2k reports a failed listen only through this alert (details "" = listening): without
            // this line a port taken by another app left eMule silently unreachable from outside (#156).
            is org.dkf.jed2k.alert.ListenAlert -> if (a.details != "") {
                Journal.w(TAG, "Port TCP ${a.port} : eMule n'écoute pas (${a.details ?: "port refusé ou déjà pris"})")
            }
            else -> Unit
        }
    }

    private fun refresh(s: Session) {
        applyAdvertisedPort(s)
        // The jed2k thread can die on an unexpected error: report it instead of showing a frozen state.
        if (!s.isAlive) {
            if (!sessionDeadLogged) {
                sessionDeadLogged = true
                Journal.e(TAG, "Le moteur jed2k s'est arrêté de façon inattendue")
            }
            _status.value = EngineStatus(
                running = false,
                headline = "eMule s'est arrêté de façon inattendue",
                details = listOf("Redémarrez eMule ou l'application ; détails dans le Journal"),
            )
            return
        }
        val handles = s.transfers.filter { it.isValid }
        val nowActive = handles.filter { !it.isFinished }.mapNotNull { it.file?.absolutePath }.toSet()
        if (nowActive != activePaths) {
            val finished = activePaths - nowActive
            activePaths = nowActive
            // A download just finished: share it at once.
            if (finished.isNotEmpty()) scope.launch(Dispatchers.IO) { shared.rescan() }
        }
        _transfers.value = handles.map { h ->
            val st = h.status
            val id = h.hash.toString().lowercase()
            val status = metas[id]?.status
            val state = when {
                errors.containsKey(id) -> TransferState.ERROR
                h.isFinished -> if (isDoubtful(id)) TransferState.CHECKING else TransferState.FINISHED
                status == DownloadStatus.QUEUED -> TransferState.QUEUED
                h.isPaused -> TransferState.PAUSED
                st.downloadPayloadRate == 0 && st.numPeers == 0 -> TransferState.STALLED
                else -> TransferState.DOWNLOADING
            }
            TransferInfo(
                id = id,
                network = NetworkId.ED2K,
                name = metas[id]?.name ?: h.file?.name ?: id,
                state = state,
                totalBytes = h.size,
                doneBytes = shownDone(id, h, st.totalDone),
                downRate = st.downloadPayloadRate.toLong(),
                upRate = st.uploadRate.toLong(),
                peers = st.numPeers,
                seeds = st.numPeers,
                etaSeconds = st.eta.takeIf { it in 1 until Long.MAX_VALUE / 2 },
                error = problem(id),
            )
        } + metas.values.filter { it.finishedAt > 0 }.map { m ->
            TransferInfo(m.id, NetworkId.ED2K, m.name, TransferState.FINISHED, m.size, m.size, 0, 0, 0, 0, null)
        } + metas.values.filter { m -> m.id in unreachable && handles.none { it.hash.toString().equals(m.id, true) } }.map { m ->
            TransferInfo(m.id, NetworkId.ED2K, m.name, TransferState.ERROR, m.size, 0, 0, 0, 0, 0, null, problem(m.id))
        }
        runCatching { publishDownloads() }.onFailure { Journal.w(TAG, "Liste des téléchargements", it) }
        val rates = s.downloadUploadRate
        val st = Ed2kState(
            running = true,
            server = srv.primary?.takeIf { it.loggedIn }?.let { link(it) },
            connecting = srv.primary?.takeIf { !it.loggedIn }?.entry?.toServer(),
            secondary = srv.secondaries.filter { it.loggedIn }.map { link(it) },
            restingServers = srv.resting,
            knownServers = serverList.servers.value.size,
            messages = srv.serverMessages,
            kad = kad?.let { t ->
                val size = runCatching { t.routingTableSize }.getOrNull()
                KadInfo(contacts = size?.let { it.left + it.right } ?: 0, firewalled = runCatching { t.isFirewalled }.getOrDefault(true))
            },
            downRate = rates.left,
            upRate = rates.right,
            ports = ports(),
            portMapping = mappingNote,
            portStatus = portStatus(),
            portMethods = mappings.values.map { it.method }.distinct(),
            externalAddress = mappings.values.firstNotNullOfOrNull { it.externalAddress }?.hostAddress,
            externalTcpPort = outside?.port ?: mappings["${MapProtocol.TCP.name}:${options.tcpPort}"]?.externalPort,
            outside = outside?.state ?: OutsideState.Idle,
            externalUdpPorts = mappings.values.filter { it.protocol == MapProtocol.UDP }.associate { it.internalPort to it.externalPort },
            portsConfirmed = mappings.isNotEmpty() && mappings.values.all { it.confirmed },
            transfers = _transfers.value.size,
        )
        _state.value = st
        runCatching {
            stats.sample(rates.left.toLong(), rates.right.toLong(), s.connectionCount(), _downloads.value.filter { !it.finished }.sumOf { it.sources }, uploads.state.value.queue.size, deviceUpRate)
            watchEvents(s, st)
        }
        _status.value = EngineStatus(
            running = true,
            headline = Texts.get("ed2k.ed2kEngine.actif", st.serverLine()),
            details = listOf(st.kadLine(), Texts.get("ed2k.ed2kEngine.debits", Format.rate(rates.left), Format.rate(rates.right))),
        )
    }

    /** « Serveur eMule perdu » only for a server still lost after [serverLostGraceMs] (part of [watchEvents]). */
    private fun watchServerLost(server: String?, now: Long) {
        if (lastServer != null && server == null) {
            lostServer = lastServer
            lostAt = now
        }
        // back (any server), or left by hand: nothing to tell
        if (server != null || srv.stoppedByUser) lostServer = null
        lostServer?.takeIf { now - lostAt >= serverLostGraceMs }?.let {
            _events.tryEmit(Ed2kEvent.ServerLost(it))
            lostServer = null
        }
    }

    /** Turns state changes into events, once each (ED-72). */
    private fun watchEvents(s: Session, st: Ed2kState) {
        val high = st.server?.let { !org.dkf.jed2k.Utils.isLowId(it.clientId) } ?: false
        if (wasHighId && st.server != null && !high) _events.tryEmit(Ed2kEvent.HighIdLost)
        if (st.server != null) wasHighId = high
        val server = st.server?.server?.name
        val now = System.currentTimeMillis()
        watchServerLost(server, now)
        lastServer = server
        if (now - diskWarnedAt > 3_600_000L) {
            val free = freeSpaceOf(downloadDir)
            if (free in 1 until LOW_DISK && _downloads.value.any { !it.finished }) { diskWarnedAt = now; _events.tryEmit(Ed2kEvent.DiskLow(free)) }
        }
    }

    /**
     * Clients by software and version (ED-69): the sources of our downloads and the clients of our
     * upload queue and slots.
     */
    fun clientSoftware(): Map<String, Int> {
        val names = ArrayList<String>()
        _downloads.value.filter { !it.finished }.forEach { d -> runCatching { sources(d.id) }.getOrDefault(emptyList()).forEach { names += it.software ?: "inconnu" } }
        uploads.state.value.queue.forEach { names += it.software }
        uploads.state.value.uploads.forEach { names += it.software }
        return names.map { it.ifBlank { "inconnu" } }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.associate { it.key to it.value }
    }

    // ---- messages with attachments (CF-26, instant messaging between Partage P2P) ----

    /**
     * Sends [files] with a message: each is copied to [attachmentDir] by the app, hashed here,
     * shared with this contact only, then the message goes through the outbox. In a room
     * ([room] not null) the files are open to the room's members.
     */
    suspend fun sendWithFiles(host: String, port: Int, name: String, text: String, files: List<File>, room: String? = null, to: String? = null): Long = withContext(Dispatchers.IO) {
        val atts = files.filter { it.isFile }.take(fr.lillite.partage.core.chat.Attachment.MAX_PER_MESSAGE).map { f ->
            val h = java.nio.channels.FileChannel.open(f.toPath()).use { Ed2kHasher.hash(it, f.length()) }
            val md4 = h.md4.joinToString("") { "%02x".format(it) }
            fr.lillite.partage.core.chat.Attachment(f.name, f.length(), md4, mimeOf(f.name))
        }
        if (room != null) {
            val members = directory.members.value.filter { Directory.word(room) in it.rooms }.map { it.userHash }
            atts.forEach { community.privateFiles.allow(it.hash, members) }
        } else {
            val key = to ?: community.conversations.value.firstOrNull { it.host == host && it.port == port }?.key
                ?: community.friends.value.firstOrNull { it.host == host && it.port == port }?.userHash
                ?: directory.members.value.firstOrNull { it.host == host && it.port == port }?.userHash
            // an unknown user hash: the file stays private until it connects and asks (allowed by address below)
            atts.forEach { community.privateFiles.allow(it.hash, listOfNotNull(key?.takeIf { k -> k.length == 32 })) }
        }
        shared.rescan()
        if (room != null) community.sendToRoom(room, text, atts) else community.send(host, port, name, text, atts, to)
    }

    /** Fetches an attachment from the one who sent it (it is a source from the start). */
    suspend fun downloadAttachment(host: String, port: Int, a: fr.lillite.partage.core.chat.Attachment): String {
        val link = ParsedLink.Ed2kFile(fr.lillite.partage.core.ContentId.Ed2kHash(a.hash.lowercase()), fr.lillite.partage.core.chat.ChatCodec.safeName(a.name), a.size, listOfNotNull(if (port in 1..65535 && host.isNotBlank()) host to port else null), null)
        // sent to us, not to everybody: never published nor served, unless it was already ours
        val md4 = link.hash.hex
        val mark = shared.get(md4) == null && md4 !in ownDownloads() && !community.privateFiles.isPrivate(md4)
        if (mark) community.privateFiles.allow(md4, emptyList())
        return runCatching { add(link, AddOptions()) }.onFailure { if (mark) community.privateFiles.makePublic(md4) }.getOrThrow()
    }

    /** Shares [md4] with friends only (CF-25) or with everybody again. */
    fun setFriendsOnly(md4: String, on: Boolean) {
        community.privateFiles.setFriendsOnly(md4, on)
        offerWanted = true
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; "heic" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "ogg", "opus" -> "audio/ogg"; "flac" -> "audio/flac"
        "pdf" -> "application/pdf"; "zip" -> "application/zip"; "txt" -> "text/plain"
        else -> ""
    }

    // ---- sharing ----

    /** Finished downloads plus the user's shared folders, minus downloads in progress. */
    private fun shareSources(): List<ShareSource> {
        val skip = activePaths
        val own = ownShares(ShareScan.files(downloadFolders(), recursive = true, exclude = shareExclude(), skip = skip), downloadedHere())
        val extra = runCatching { extraShares() }.getOrDefault(emptyList()).filter { it.path !in skip }
        // attachments: private to their recipients (never published, see Community.privateFiles)
        val attached = if (attachmentDir.isDirectory) ShareScan.files(listOf(attachmentDir), recursive = false, exclude = emptyList()) else emptyList()
        return (own + extra + attached).distinctBy { it.path }
    }

    /** CM-3: files the app itself put in its folder (name, size), whatever lists still name them. */
    fun keepAsDownloaded(files: List<Pair<String, Long>>) = store.marks.keep(files)

    /** CM-3: a file an automatic rule of the user moves into a shared folder: meant to be shared. */
    fun keepAsMoved(names: List<String>) = store.marks.keep(names.map { it to DownloadMarks.ANY_SIZE })

    fun movedByRule(name: String): Boolean = store.marks.wasDownloaded(name, DownloadMarks.ANY_SIZE)

    /** CM-3: tells the files downloaded here from those the user put in the folder (moved or renamed folders included). */
    private fun downloadedHere(): (ShareSource) -> Boolean {
        val done = history.value
        val all = store.all()
        val paths = (done.map { it.path } + all.mapNotNull { it.path }).toHashSet()
        val files = (done.map { it.name to it.size } + all.map { it.name to it.size }).toHashSet()
        return { f -> f.path in paths || (f.name to f.size) in files || store.marks.wasDownloaded(f.name, f.size) }
    }

    /**
     * Publishes our files on the servers: on the one that just took us in (SV-39: on that one only, or
     * thirty logins would send the whole list hundreds of times), and on all of them at most once a
     * minute after a change.
     */
    private fun offerIfDue(s: Session) {
        val t = System.currentTimeMillis()
        val linked = (listOfNotNull(srv.primary) + srv.secondaries).filter { it.loggedIn }.map { it.entry.id }
        if (linked.isEmpty()) return
        val everyone = offerWanted && t - lastOffer >= 60_000
        val to = if (everyone) linked.toSet() else linked.filterTo(HashSet()) { it in offerTo }
        offerTo.removeAll(linked.toSet())
        if (to.isEmpty()) return
        if (everyone) { offerWanted = false; lastOffer = t }
        val max = maxOffered().coerceAtLeast(0)
        // files for some people only (attachments, files for friends) are never published
        val complete = shared.files.value.filterNot { community.privateFiles.isPrivate(it.known.md4Hex) }.map { e ->
            val k = e.known
            org.dkf.jed2k.OfferedFile(Hash.fromString(k.md4Hex.uppercase()), k.size, k.name, fileType(k.name), true)
        }
        val partial = if (!uploads.config.shareIncomplete) emptyList() else runCatching {
            s.transfers.filter { it.isValid && !it.isFinished && it.status.totalDone > 0 && !community.privateFiles.isPrivate(it.hash.toString()) }.map {
                org.dkf.jed2k.OfferedFile(it.hash, it.size, it.file?.name ?: it.hash.toString(), fileType(it.file?.name ?: ""), false)
            }
        }.getOrDefault(emptyList())
        // Most requested first when the list is too long for the server.
        val ordered = complete.sortedByDescending { shared.get(it.hash.toString().lowercase())?.requests?.get() ?: 0 } + partial
        publishOffer(s, ordered.take(max), minOf(ordered.size, max), linked, to)
    }

    /** SV-15: a less safe server the user did not choose never gets the list of our shared files. */
    private fun publishOffer(s: Session, files: List<org.dkf.jed2k.OfferedFile>, n: Int, linked: List<String>, to: Set<String>) {
        val skip = if (!serverList.rules.protectSharesOnRisky) emptySet() else to.filter { serverList.isRiskyForAuto(it) }.toSet()
        s.offerFiles(files, skip + (linked - to))
        Journal.i(
            TAG,
            when {
                skip.isEmpty() -> "$n fichier(s) publié(s) sur ${to.size} serveur(s)"
                skip.size >= to.size -> "Fichiers partagés non publiés : serveur(s) connecté(s) moins sûr(s)"
                else -> "$n fichier(s) publié(s) sur ${to.size - skip.size} serveur(s), pas sur ${skip.size} serveur(s) moins sûr(s)"
            },
        )
    }

    fun setSharePriority(md4Hex: String, p: SharePriority) = shared.setPriority(md4Hex, p)

    /** Settings → filter; a level change re-reads the saved list. */
    private fun applySecurity() {
        val c = security()
        ipFilter.enabled = c.ipFilter
        identity.enabled = c.secureIdent
        filterServers = c.filterServers
        aich.enabled = c.aich
        aich.corruptBanHours = c.corruptBanHours
        antiLeech.config = c.antiLeech
        community.config = c.community
        if (whitelistRaw != c.whitelist) { whitelistRaw = c.whitelist; whitelist = IpRanges(c.whitelist) }
        if (staticRaw != c.staticBlock) { staticRaw = c.staticBlock; staticBlock = IpRanges(c.staticBlock) }
        directory.config = c.directory
        directory.minContacts = kadPublisher.minContacts
        session?.obfuscationMode = c.obfuscation.coerceIn(0, 3)
        kad?.setClientInfo(userHash(), (connectOptions() and 0x07).toByte(), advertisedTcpPort())
        val k = kadConfig()
        kadPublisher.enabled = k.publish
        buddy.serve = k.serveBuddy
        kad?.guard?.maxPerSubnetBucket = k.perSubnet
        if (c.ipFilterLevel != ipFilter.level) { ipFilter.level = c.ipFilterLevel; scope.launch(Dispatchers.IO) { ipFilter.reapply() } }
    }

    /**
     * Full backup (ScarAngel, eMule AI): every small file of eMule's configuration, by name,
     * plus the identity as text ("identite.txt", the RSA key in clear: the backup is secret).
     * Downloads in progress, Kad state and caches are not in it.
     */
    fun backupFiles(): Map<String, ByteArray> {
        runCatching { saveSmallState() }
        val out = LinkedHashMap<String, ByteArray>()
        // Files sealed with this phone's Keystore key (CF-80) go out opened: another phone, or this
        // one after a reinstall, has another key; the next save seals them again there.
        backupNames.forEach { n ->
            File(dataDir, n).takeIf { it.isFile && it.length() < 32L * 1_048_576 }?.let { f ->
                val bytes = if (fr.lillite.partage.core.security.PrivateStore.isSealed(f)) fr.lillite.partage.core.security.PrivateStore.readBytes(f) else f.readBytes()
                bytes?.let { out[n] = it }
            }
        }
        out["identite.txt"] = exportIdentity().toByteArray()
        return out
    }

    /** Puts back a [backupFiles] set; eMule must be stopped (its files are replaced). Returns how many files. */
    fun restoreFiles(files: Map<String, ByteArray>): Int {
        check(session == null) { "Arrête eMule avant la restauration" }
        var n = 0
        val written = HashSet<String>()
        try {
            files.forEach { (name, bytes) ->
                when {
                    name == "identite.txt" -> {
                        importIdentity(String(bytes))
                        n++
                    }

                    // the marks set since that backup stay: a file for some people only never becomes open to all
                    name == PrivateFiles.NAME -> {
                        community.privateFiles.merge(String(bytes))
                        n++
                    }

                    name in backupNames -> {
                        File(dataDir, name).writeBytesAtomically(bytes)
                        written += name
                        n++
                    }
                }
            }
        } finally { // one that fails does not leave the others to be written over
            cachedHash = null
            reloadRestored(written)
        }
        Journal.i(TAG, "Sauvegarde restaurée : $n fichier(s)")
        return n
    }

    /** What is kept in memory is read again: its next save would take the place of what was restored. */
    private fun reloadRestored(names: Set<String>) {
        if ("amis.txt" in names) community.reloadFriends()
        if ("stats.txt" in names) stats.reload()
        if ("bans.tsv" in names) bans.reload()
        if ("clients.met" in names) credits.load()
        if ("fakes.txt" in names) fakes.reload()
        if ("notes-clients.tsv" in names) metClients.reloadNotes()
        if ("notes-en-cours.tsv" in names) shared.reloadPendingNotes()
        if ("aich-trusted.tsv" in names) aich.reload()
        if ("server.met" in names) serverList.load()
        if ("categories.properties" in names) _categories.value = store.categories()
        if ("history.tsv" in names) synchronized(historyLock) {
            historyLate = false
            _history.value = store.history().sortedByDescending { it.finished }
        }
    }

    /** PN-22: writes everything now, eMule going on; waits for the downloads' answers at most [waitMs]. True when all came. */
    fun saveNow(waitMs: Long): Boolean {
        val s = session ?: return true
        val deadline = System.currentTimeMillis() + waitMs
        val ids = runCatching { s.transfers.filter { it.isValid && it.isNeedSaveResumeData }.map { it.hash.toString().lowercase() } }.getOrDefault(emptyList())
        pendingSave += ids
        s.saveResumeData()
        runCatching { saveSources(s) }
        runCatching { saveSmallState() }
        runCatching { community.save() }
        runCatching { shared.save(force = true) }
        // the loop that reads the answers goes on: only waited for here
        while (ids.any { it in pendingSave } && s.isAlive && System.currentTimeMillis() < deadline) Thread.sleep(20)
        runCatching { kadPublisher.save() }
        kad?.let { runCatching { saveKad(it) } }
        return ids.none { it in pendingSave }.also { pendingSave -= ids.toSet() }
    }

    private fun saveSmallState() {
        credits.save()
        bans.save()
        stats.save()
        saveLateHistory()
    }

    /**
     * Our eMule identity as one text file: the user hash and the RSA key (eMule's
     * cryptkey.dat, base64). Keeping it keeps the credits other clients gave us.
     */
    fun exportIdentity(): String {
        val key = identityStore.read()?.toString(Charsets.US_ASCII)?.lines()?.joinToString("") { it.trim() }.orEmpty()
        return "# Identité eMule (Partage P2P) : à garder secrète\nuserhash=$userHashHex\ncryptkey=$key\n"
    }

    /**
     * Installs an identity exported by [exportIdentity] (or an eMule/aMule cryptkey.dat with
     * the user hash typed in). Takes effect at the next start of eMule.
     */
    fun importIdentity(text: String) {
        val kv = text.lines().map { it.trim() }.filter { '=' in it && !it.startsWith("#") }
            .associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim() }
        val hash = kv["userhash"]?.lowercase()?.takeIf { Regex("[0-9a-f]{32}").matches(it) } ?: error("Hash utilisateur absent ou invalide")
        val key = kv["cryptkey"]?.takeIf { it.isNotBlank() }
        if (key != null) {
            val raw = key.chunked(72).joinToString("\n", postfix = "\n").toByteArray()
            RsaKey.fromCryptKeyDat(raw) // refuses a damaged key before anything is replaced
            identityStore.write(raw)
        }
        hashFile.writeTextAtomically(hash.uppercase())
        cachedHash = null
        kadPublisher.reset()
        Journal.i(TAG, "Identité eMule importée (effective au prochain démarrage)")
    }

    /**
     * ED-65: imports the configuration of eMule or aMule, file by file (name → content):
     * servers, Kad contacts, credits, identity (cryptkey.dat with preferences.dat), the
     * statistics of known.met, the IP filter, and the settings of preferences.ini / amule.conf
     * (returned for the app to apply). Blocking: call it off the main thread.
     */
    fun importConfig(files: Map<String, ByteArray>): ConfigImportReport {
        val lines = ArrayList<String>()
        val byName = files.mapKeys { it.key.substringAfterLast('/').lowercase() }
        fun step(label: String, block: () -> String) {
            runCatching(block).onSuccess { lines += "$label : $it" }.onFailure { lines += "$label : échec (${it.message})" }
        }
        byName["server.met"]?.let { b -> step("server.met") { "${serverList.import(b)} serveur(s) ajouté(s)" } }
        byName["nodes.dat"]?.let { b -> step("nodes.dat") { "${kadImportNodes(b)} contact(s) Kad" } }
        byName["staticservers.dat"]?.let { b ->
            step("staticservers.dat") {
                val l = ConfigImport.staticServers(String(b, Charsets.UTF_8))
                l.forEach { e -> if (!serverList.add(e)) serverList.setStatic(e.id, true) }
                "${l.size} serveur(s) statique(s)"
            }
        }
        val listUrls = byName["addresses.dat"]?.let { ConfigImport.addresses(String(it, Charsets.UTF_8)) }.orEmpty()
        if ("addresses.dat" in byName) lines += "addresses.dat : ${listUrls.size} adresse(s) de liste de serveurs"
        byName["emfriends.met"]?.let { b ->
            step("emfriends.met") {
                val f = ConfigImport.friends(b)
                f.forEach { runCatching { community.addFriend(it.name, it.host, it.port, it.userHash) } }
                "${f.size} ami(s)"
            }
        }
        byName["clients.met"]?.let { b -> step("clients.met") { "${credits.importMerge(Credits.read(b))} client(s) et leurs crédits" }; credits.save() }
        byName["known.met"]?.let { b -> step("known.met") { "statistiques de ${shared.importStats(KnownMet.read(b))} fichier(s) (reprises une fois chaque fichier haché ici)" } }
        (byName["ipfilter.dat"] ?: byName["guarding.p2p"] ?: byName["ipfilter_static.dat"])?.let { b ->
            step("Filtre IP") { "${ipFilter.replace(b, null)} plage(s)" }
        }
        var identity = false
        val key = byName["cryptkey.dat"]
        val hash = byName["preferences.dat"]?.let { ConfigImport.userHash(it) }
        if (key != null || hash != null) step("Identité") {
            if (key != null) {
                RsaKey.fromCryptKeyDat(key) // refuses a damaged key before anything is replaced
                identityStore.write(key)
            }
            if (hash != null) {
                hashFile.writeTextAtomically(hash.uppercase())
                cachedHash = null
                kadPublisher.reset()
            }
            identity = true
            when {
                key != null && hash != null -> "hash utilisateur et clé RSA repris : tes crédits chez les autres te suivent"
                key != null -> "clé RSA reprise (sans preferences.dat, le hash utilisateur reste celui-ci)"
                else -> "hash utilisateur repris (sans cryptkey.dat, les crédits ne peuvent pas être prouvés)"
            }
        }
        val ini = (byName["preferences.ini"] ?: byName["amule.conf"])?.let { ConfigImport.parseIni(String(it, Charsets.UTF_8)) }
        val settings = ini?.let { ConfigImport.settings(it) }
        if (settings != null) lines += "Réglages : ports, limites, connexions, sources et chiffrement repris"
        val ignored = byName.keys.filter { it !in ConfigImport.KNOWN }
        if (ignored.isNotEmpty()) lines += "Ignorés : " + ignored.joinToString(", ")
        if (identity && session != null) {
            Journal.i(TAG, "Identité importée : redémarrage d'eMule")
            synchronized(this) { stop(); start() }
        }
        Journal.i(TAG, "Import de configuration : " + lines.joinToString(" ; "))
        return ConfigImportReport(lines, settings, identity, listUrls)
    }

    /** Tests the TCP port from the Internet and explains the result (blocking work off the caller's thread). */
    suspend fun testPorts(url: String = PortTest.DEFAULT_URL): PortTestResult = kotlinx.coroutines.withContext(Dispatchers.IO) {
        // CX-36: the public port, the one servers and peers are told
        val port = advertisedTcpPort()
        PortTest.diagnose(PortTest.tcp(port, url), state.value, boundTo != null, port)
    }

    /** Downloads the IP filter from [url]; returns the number of ranges. */
    suspend fun updateIpFilter(url: String): Int = kotlinx.coroutines.withContext(Dispatchers.IO) { ipFilter.update(url) }

    /** Installs an ipfilter.dat / P2P list picked by the user. */
    suspend fun importIpFilter(bytes: ByteArray): Int = kotlinx.coroutines.withContext(Dispatchers.IO) { ipFilter.replace(bytes, null) }

    fun rescanShared() { scope.launch(Dispatchers.IO) { shared.rescan() } }

    /** Credits of every known client (Clients screen, step 8). */
    fun creditCount(): Int = credits.size

    private fun link(p: ServerSlot) = ServerLink(
        p.entry.toServer(), p.clientId,
        (if (p.users > 0) p.users else p.entry.users).toInt(), (if (p.files > 0) p.files else p.entry.files).toInt(),
    )

    // ---- sources and ports ----

    private fun addLinkSources(s: Session, hash: Hash, sources: List<Pair<String, Int>>) {
        if (sources.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            // Host names in links are resolved off the engine thread; bad entries are skipped.
            val points = sources.take(MAX_LINK_SOURCES).mapNotNull { (host, port) ->
                runCatching { Endpoint(InetSocketAddress(InetAddress.getByName(host), port)) }.getOrNull()
            }
            if (points.isNotEmpty()) {
                s.addPeers(hash, points, PeerInfo.LINK)
                Journal.i(TAG, "${points.size} source(s) du lien ajoutée(s)")
            }
        }
    }

    @Volatile private var proxyApplied: ProxyConfig? = null

    /**
     * Gives the proxy to jed2k. A name that does not resolve blocks outgoing TCP instead of
     * going direct: someone who set a proxy does not want his address shown by surprise.
     */
    private fun applyProxy(s: Session, now: Boolean = false) {
        val c = proxyConfig()
        if (c == proxyApplied) return
        proxyApplied = c
        val work = {
            val on = c.enabled && c.host.isNotBlank() && c.port in 1..65535
            val addr = if (!on) null else runCatching { InetSocketAddress(InetAddress.getByName(c.host.trim()), c.port) }
                .onFailure { Journal.w(TAG, "Proxy ${c.host} introuvable : connexions sortantes bloquées") }
                .getOrElse { InetSocketAddress(Loopback.IPV4, 9) }
            s.proxyUser = c.user.takeIf { on && it.isNotEmpty() }
            s.proxyPass = c.password
            s.proxyLocalToo = c.localToo
            s.proxy = addr
            if (addr != null) Journal.i(TAG, "Connexions sortantes par le proxy SOCKS5 ${c.host}:${c.port}")
        }
        if (now) work() else scope.launch(Dispatchers.IO) { work() }
    }

    /** Adds every LAN client to every unfinished download, once (LanCast). */
    private fun giveLanPeers(s: Session) {
        val peers = lanCast.peers()
        if (peers.isEmpty()) return
        val ids = metas.values.filter { it.finishedAt == 0L }.map { it.id }
        for (id in ids) {
            val fresh = peers.filter { lanGiven.add(it.userHash + "|" + it.address.hostAddress + ":" + it.tcpPort + "|" + id) }
            if (fresh.isEmpty()) continue
            val points = fresh.mapNotNull { runCatching { Endpoint(InetSocketAddress(it.address, it.tcpPort)) }.getOrNull() }
            runCatching { s.addPeers(Hash.fromString(id.uppercase()), points, PeerInfo.LINK) }
        }
        if (lanGiven.size > 20_000) lanGiven.clear()
    }

    private fun ports() = Ed2kPorts(options.tcpPort, options.udpPort, if (options.kad) options.kadPort else null)

    private fun wantedMappings(): List<Pair<MapProtocol, Int>> = buildList {
        add(MapProtocol.TCP to options.tcpPort)
        add(MapProtocol.UDP to options.udpPort)
        if (options.kad) add(MapProtocol.UDP to options.kadPort)
    }

    /**
     * Opens every eMule port on the router, off the engine thread, all at once (CX-10), with the
     * method that worked on this box last time tried first (CX-9). The first server login waits
     * for it, [PORTS_WAIT_MS] at most (CX-7), so the server sees the port open.
     */
    private fun mapPorts(attempt: Int = 0, close: List<PortMapping> = emptyList()) {
        val gen = mappingGen.incrementAndGet()
        // No wait where no box answers (mobile data) or where nothing worked last time; nor for a new try (CX-35).
        val skipWait = attempt > 0 || portsWaitMs <= 0 || runCatching { mapper.boxWithoutMapping() }.getOrDefault(true)
        if (attempt == 0) portsWaitUntil = if (skipWait) 0L else System.currentTimeMillis() + portsWaitMs
        mappingJob = scope.launch(Dispatchers.IO) {
            fun current() = isActive && mappingGen.get() == gen
            try {
                if (!localNetworkAllowed()) {
                    mappingNote = "Ports non ouverts : accès au réseau local refusé"
                    Journal.w(TAG, mappingNote!!)
                    return@launch
                }
                close.forEach { mapper.unmap(it) }
                // a new try (CX-35) asks only for what is still closed
                val wanted = wantedMappings().filter { (p, port) -> !mappings.containsKey("${p.name}:$port") }
                val forWhat = mappingTarget()
                val results = mapper.mapAll(wanted, options.portLeaseSeconds, lastExternal)
                // eMule stopped or another network came meanwhile: nothing to keep.
                if (!current()) return@launch
                mappedFor = forWhat
                recordMappings(wanted, results)
                // the port goes to jed2k before the loop logs in; a new login, if needed, is the loop's
                session?.let { applyAdvertisedPort(it, relog = false) }
                if (results.any { it is MapResult.Failed }) retryLater(gen, attempt)
                // the wait ends before the loop is told, so the login it triggers is not held again
                portsWaitUntil = 0L
                if (mappings.isNotEmpty()) {
                    Chrono.mark(chronoRun, "ports ouverts")
                    portsJustOpened = true
                }
            } finally {
                if (mappingGen.get() == gen) {
                    portsWaitUntil = 0L
                    portsSettled = true
                }
            }
        }
    }

    /**
     * CX-35: the box did not open every port (Wi-Fi just up, box busy or silent): a new try after
     * 5 s, 30 s, 2 min, 10 min, then every 30 min, local traffic only. Stops when every port is
     * open, at a network change or a new mapping (both change [mappingGen]) and at the stop.
     */
    private fun retryLater(gen: Int, attempt: Int) {
        // every method off (a restored backup): nothing a new try could change
        if (options.mapMethods.isEmpty()) return
        val delays = portRetryDelaysMs
        val wait = delays[attempt.coerceAtMost(delays.size - 1)]
        mappingNote = (mappingNote ?: "Ports non ouverts") + " ; nouvel essai dans " + shortDelay(wait)
        scope.launch {
            delay(wait)
            synchronized(this@Ed2kEngine) {
                if (mappingGen.get() != gen || session == null || !options.portMapping) return@launch
                Journal.i(TAG, "Ouverture des ports : nouvel essai n° ${attempt + 1}")
                mapper.forgetFailures()
                mapPorts(attempt + 1)
            }
        }
    }

    /** At the start: the ports are asked of the box, and its announcements listened to (CX-32). */
    private fun startPortMapping() {
        if (!options.portMapping) { mappingNote = options.noMappingReason; return }
        pendingTarget = mappingTarget(); mapPorts()
        if (announcements == null) announcements = mapper.listenAnnouncements(announcePort)
    }

    /** CX-32: the box restarted and forgot every rule: all the ports are asked again at once. */
    @Synchronized
    private fun remapAfterRestart() {
        if (session == null) return
        // at most once every 30 s: a forged announcement repeated cannot keep the box busy
        val now = System.nanoTime() / 1_000_000
        if (now - lastRestartRemap < RESTART_REMAP_GAP_MS) return
        lastRestartRemap = now
        Journal.i(TAG, "La box a redémarré : tous les ports eMule sont rouverts")
        srv.portsTargetChanged()
        mappingJob?.cancel(); mappings.clear(); mappedFor = null; pendingTarget = mappingTarget(); mapPorts()
    }

    /**
     * CX-33: every 10 min, the box is asked whether it still forwards our ports (UPnP rules read
     * back, one local request each; NAT-PMP and PCP by their epoch). A lost rule is opened again.
     */
    private fun checkPorts() {
        if (mappingJob?.isActive == true || mappings.isEmpty()) return
        val gen = mappingGen.get()
        mappingJob = scope.launch(Dispatchers.IO) {
            val nat = mappings.values.any { it.method != MapMethod.UPNP || (it.alsoBy != null && it.alsoBy != MapMethod.UPNP) }
            // a restart seen here calls remapAfterRestart through the loop: nothing more to check
            if (nat && mapper.checkEpoch() == true) return@launch
            val lost = mappings.filterValues { mapper.stillMapped(it) == false }
            if (!isActive || mappingGen.get() != gen || lost.isEmpty()) return@launch
            Journal.i(TAG, "Box : ${lost.size} port(s) disparu(s) de la box, rouvert(s) : " + lost.values.joinToString { "${it.internalPort} ${it.protocol.name}" })
            reopen(lost, gen)
        }
    }

    /** CX-33: the rules the box lost, asked again (part of [checkPorts]). */
    private suspend fun reopen(lost: Map<String, PortMapping>, gen: Int) {
        for ((key, m) in lost) {
            val r = mapper.map(m.protocol, m.internalPort, options.portLeaseSeconds, m.externalPort)
            if (!kotlin.coroutines.coroutineContext.isActive || mappingGen.get() != gen) return
            when (r) {
                is MapResult.Mapped -> mappings[key] = r.mapping
                is MapResult.Failed -> { mappings.remove(key); mappingNote = "Port retiré par la box et non rouvert : ${m.protocol.name} ${m.internalPort}" }
            }
        }
        // CX-35: what could not be opened again is tried later, like at the start
        if (lost.keys.any { !mappings.containsKey(it) }) retryLater(gen, 0)
    }

    /**
     * CX-36: the TCP port others must reach: the public one the box gave (NAT-PMP or PCP may give
     * another one, CX-34 may move a UPnP one), else the local one. The local port stays for the
     * local network (LanCast, the links of this phone).
     */
    internal fun advertisedTcpPort(): Int {
        outside?.port?.let { return it }
        mappings["${MapProtocol.TCP.name}:${options.tcpPort}"]?.externalPort?.takeIf { it in 1..65535 }?.let { return it }
        // ports being asked again (box restart, retry, new settings): the last public port stays
        // announced until the box answers, never a passing fall back to the local one
        val last = advertisedTcp
        val asking = mappingJob?.isActive == true || mappedFor == null
        return if (last > 0 && options.portMapping && asking) last else options.tcpPort
    }

    /** TM-11: the socket eMule listens on, null while it does not. */
    @Volatile private var listener: java.nio.channels.ServerSocketChannel? = null

    /** TM-11: clients that came in from the Internet while the port was open without the box. */
    private val outsideIncoming = java.util.concurrent.atomic.AtomicLong()

    private val outside: OutsidePort? = outsideWays?.let { w ->
        OutsidePort(
            "eMule",
            object : OutsidePort.How {
                // a proxy carries our connections: the way in would not be the one of the outgoing ones
                override fun localPort() = listener?.takeIf { it.isOpen && !muted && !proxyConfig().enabled }?.socket()?.localPort?.takeIf { it > 0 }
                override fun bind() = session?.bindAddress
                override fun reachable(): Boolean? {
                    val server = srv.primary?.takeIf { it.loggedIn }?.let { Ed2kState.isHighId(it.clientId) }
                    val kad = kadTcpFirewalled?.not()
                    return if (server == true || kad == true) true else server ?: kad
                }
                override fun servers() = w.servers
                override fun ours() = OutsidePort.ownAddresses()
                override fun test(public: java.net.InetSocketAddress) = w.test(public.port, bind(), public.address)
            },
            { Journal.i(TAG, it) }, w.times,
        )
    }

    private fun followListening(s: Session) {
        s.onListening = java.util.function.Consumer { l ->
            SharedPort.allow(l)
            listener = l
        }
        s.onIncoming = java.util.function.Consumer { a -> if (outside?.port != null && org.dkf.jed2k.kad.FirewallCheck.fromInternet(a)) outsideIncoming.incrementAndGet() }
    }

    /** TM-11: on or off as the setting says, while eMule runs. */
    private fun applyOutside() {
        val o = outside ?: return
        if (session != null && !muted && options.openWithoutBox) o.start() else o.stop()
    }

    /** CX-34: public port each moved local port got last time, asked first at the next opening. */
    private val lastExternal = ConcurrentHashMap<Pair<MapProtocol, Int>, Int>()

    /** Public TCP port last given to jed2k and Kad; 0 before the first. */
    @Volatile private var advertisedTcp = 0

    /** TM-11: the port last announced was the one opened without the box. */
    @Volatile private var advertisedOutside = false

    /** When it last changed (ms): a server login older than that lists us with the old port. */
    @Volatile private var advertisedChangedAt = 0L

    /**
     * CX-36: the public TCP port goes to the server login, the hello to peers, the callbacks, Kad
     * and the directory. When it changes while logged in, the server is logged in to again (once,
     * with the anti-ban wait), so the sources it gives point to the right port.
     */
    @Synchronized
    private fun applyAdvertisedPort(s: Session, relog: Boolean = true) {
        val port = advertisedTcpPort()
        if (port != advertisedTcp) {
            val first = advertisedTcp == 0
            advertisedTcp = port
            s.setAdvertisedPort(if (port == options.tcpPort) 0 else port)
            kad?.setClientInfo(userHash(), (connectOptions() and 0x07).toByte(), port)
            val from = portChangedAt()
            if (!first || port != options.tcpPort) {
                advertisedChangedAt = from
                Journal.i(TAG, "Port public TCP $port" + (if (port != options.tcpPort) " (port local ${options.tcpPort})" else "") + " annoncé aux serveurs, aux pairs et à Kad")
            }
        }
        val p = srv.primary?.takeIf { relog && serverClock() >= advertisedChangedAt } ?: return
        if (advertisedChangedAt == 0L || !p.loggedIn || p.since >= advertisedChangedAt) return
        // a reconnection for a high ID (CX-8) or by the user since: nothing more; else at most one per 2 min
        if (srv.reconnectPrimary(byUser = false) == 0L) Journal.i(TAG, "Port public changé après la connexion à ${p.entry.name} : nouvelle connexion")
    }

    /** From when the server must know of the port that just changed; Kad tries the new one now, not in an hour. */
    private fun portChangedAt(): Long {
        val was = advertisedOutside
        advertisedOutside = outside?.port != null
        if (was || advertisedOutside) kad?.tcpPortChanged()
        // TM-11: lost, it may come back within minutes: the server is told only if it does not (anti-ban)
        return serverClock() + if (was && !advertisedOutside) LOST_PORT_WAIT else 0
    }

    /** Keeps the ports the box opened and writes the summary shown in the state (part of [mapPorts]). */
    private fun recordMappings(wanted: List<Pair<MapProtocol, Int>>, results: List<MapResult>) {
        val failures = mutableListOf<String>()
        wanted.zip(results).forEach { (w, r) ->
            val (proto, port) = w
            when (r) {
                is MapResult.Mapped -> {
                    mappings["${proto.name}:$port"] = r.mapping
                    if (r.mapping.externalPort != port) lastExternal[proto to port] = r.mapping.externalPort else lastExternal.remove(proto to port)
                }
                is MapResult.Failed -> failures += "${proto.name} $port"
            }
        }
        val done = mappings.values.map { it.method.label }.distinct()
        mappingNote = when {
            failures.isEmpty() -> "Ports ouverts sur la box (${done.joinToString()})"
            mappings.isEmpty() -> "Ports non ouverts sur la box : ouverture automatique refusée ou absente"
            else -> "Ports ouverts en partie (${done.joinToString()}) ; échec : ${failures.joinToString()}"
        }
    }

    /** Opens or forgets the router's ports after [Ed2kOptions.portMapping] changed while running. */
    /** Structured twin of [mappingNote], for the screens. */
    private fun portStatus(): PortStatus {
        if (session == null) return PortStatus.UNKNOWN
        if (!options.portMapping) return PortStatus.OFF
        val open = mappings.size
        return when {
            open == 0 && mappingJob?.isActive == true -> PortStatus.PENDING
            open == 0 && mappingNote == null -> PortStatus.UNKNOWN
            open == 0 -> PortStatus.CLOSED
            open < runCatching { wantedMappings().size }.getOrDefault(open) -> PortStatus.PARTIAL
            else -> PortStatus.OPEN
        }
    }

    private fun applyPortMapping() {
        Journal.i(TAG, "Ouverture des ports : ${if (options.portMapping) "activée" else "coupée"}, sans redémarrer eMule")
        mappingJob?.cancel()
        if (options.portMapping) {
            srv.portsTargetChanged()
            mappings.clear(); mappedFor = null; mapper.forgetBox(); pendingTarget = mappingTarget(); mapPorts()
            if (announcements == null) announcements = mapper.listenAnnouncements(announcePort)
        } else {
            mappingGen.incrementAndGet()
            announcements?.close(); announcements = null
            // With the setting off, close what we opened; on mobile data the old box is out of reach.
            if (gateway() != null) unmapPorts() else mappings.clear()
            mappedFor = null
            portsWaitUntil = 0L
            mappingNote = options.noMappingReason
        }
    }

    /** Renews leases that reach half their lifetime. */
    private fun renewPorts() {
        if (mappingJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val due = mappings.filterValues { it.renewAtMillis() <= now }
        if (due.isEmpty()) return
        val gen = mappingGen.get()
        mappingJob = scope.launch(Dispatchers.IO) {
            for ((key, m) in due) {
                if (!isActive || mappingGen.get() != gen) return@launch
                // the same public port as before (one moved by CX-34 or CX-36 stays where it is)
                val r = mapper.map(m.protocol, m.internalPort, options.portLeaseSeconds, m.externalPort)
                // a network change meanwhile: this lease belonged to the old box
                if (!isActive || mappingGen.get() != gen) return@launch
                when (r) {
                    is MapResult.Mapped -> mappings[key] = r.mapping
                    is MapResult.Failed -> { mappings.remove(key); mappingNote = "Bail de port non renouvelé : ${m.protocol.name} ${m.internalPort}" }
                }
            }
        }
    }

    private fun unmapPorts() {
        val list = mappings.values.toList()
        mappings.clear()
        mappingNote = null
        if (list.isEmpty()) return
        // Removal is best effort and must not delay the stop: the leases expire on their own.
        Thread({ list.forEach { mapper.unmap(it) } }, "ed2k-unmap").apply { isDaemon = true }.start()
    }

    // ---- Network changes (CX-1 to CX-3) ----

    /** Run the chronometer notes go to: the start, or the last network change. */
    @Volatile private var chronoRun = CHRONO_START

    private fun markLogin() {
        val high = srv.primary?.let { it.loggedIn && Ed2kState.isHighId(it.clientId) } ?: false
        Chrono.mark(chronoRun, "1re connexion serveur")
        if (high) Chrono.mark(chronoRun, "ID haute")
    }

    /** Tests: the ports open again (CX-8 must not reconnect twice). */
    internal fun portsOpenedAgainForTest() { portsJustOpened = true }

    /** Tests: the 10-minute check of the ports (CX-33), now. */
    internal fun checkPortsNowForTest() = checkPorts()

    /** Reconnections made for a high ID (tests, diagnostic). */
    val relogsForHighId: Int get() = srv.relogsForHighId

    /** The box the mapping in progress is for. */
    @Volatile private var pendingTarget: String? = null

    /**
     * The box and this device's IPv4 addresses on it: a mapping points to one local address, so
     * a new address from the DHCP, or another box at the same router address, maps again (CX-2).
     */
    private fun mappingTarget(): String {
        val gw = gateway() ?: return "aucune box"
        val local = runCatching { liveAddresses() }.getOrDefault(emptySet())
            .filterIsInstance<java.net.Inet4Address>().map { it.hostAddress }.sorted()
        return mapper.boxKey(gw) + "|" + local.joinToString(",")
    }

    private val networkMove = fr.lillite.partage.core.net.NetworkMove()

    /** CX-66: no network any more. The sources lost or called in vain until the next one are not to blame. */
    fun networkLost() = networkMove.lost()

    /** CX-66: another network took the place of the one before, maybe with the same addresses. */
    fun networkReplaced() = networkMove.replaced()

    /** Network changes handled since start (tests, diagnostic). */
    @Volatile var networkChanges = 0
        private set

    /**
     * The phone changed network (Wi-Fi ↔ mobile data, another Wi-Fi, a new IPv6 prefix). What
     * leaves from an address the phone no longer has is closed at once, without counting as a
     * failure: the primary server is logged in to again on the new network, every source stays
     * known and is asked again. The ports are opened on the new box (the old mappings were on the
     * old one), and Kad checks its firewall again. Connections from addresses still present are
     * left alone, so a new IPv6 privacy address cuts nothing.
     */
    @Synchronized
    fun networkChanged() {
        val s = session ?: return
        outside?.networkChanged()
        val live = runCatching { liveAddresses() }.getOrDefault(emptySet())
        // No address known (no network yet, or the list failed): nothing can be judged stale.
        if (live.isEmpty()) { Journal.i(TAG, "Réseau changé : aucune adresse connue, rien n'est coupé"); return }
        networkChanges++
        chronoRun = CHRONO_NETWORK
        Chrono.begin(CHRONO_NETWORK)
        // CX-66: the sources lost with the old network are called again at once, those that were sending first
        val move = networkMove.moved(live)
        s.closeStaleConnections(live, move?.trusted ?: live, (move?.windowS ?: 0) * 1_000L) { servers, clients ->
            srv.onNetworkDropped(servers)
            Journal.i(TAG, "Réseau changé : ${servers.size} lien(s) serveur et $clients connexion(s) client sur l'ancienne adresse fermés, reprise sur la nouvelle")
            if (clients > 0) Chrono.mark(CHRONO_NETWORK, "anciennes connexions fermées")
        }
        if (options.portMapping && session === s) {
            val target = mappingTarget()
            val sameBoxPending = mappingJob?.isActive == true && target == pendingTarget
            if (!sameBoxPending && (target != mappedFor || mappings.isEmpty())) {
                // The old box is out of reach: its leases expire on their own.
                mappingJob?.cancel()
                mappings.clear()
                mappedFor = null
                srv.portsTargetChanged()
                mapper.forgetBox()
                pendingTarget = target
                mapPorts()
            }
        }
        lanCast.networkChanged()
        followVpn()
        // CX-56: what Kad proved of the old network is forgotten, and checked again now
        serverNatT.networkChanged()
        buddy.networkChanged()
        srv.networkChanged()
        directUntil = 0
        kad?.let { t -> runCatching { t.networkChanged() } }
    }

    // ---- Kad ----

    /**
     * eMuleAI's NAT traversal follows the NAT traversal setting. Off when obfuscation is
     * required (eMule over uTP is never obfuscated) and through a VPN binding (the bridge to
     * jed2k needs the loopback, like our own NAT traversal).
     */
    /** Over the Kad socket only (bound with the rest of Kad): stays on when our other sockets are off for a binding. */
    private fun applyEmuleAiNatT() {
        emuleAiNatT.enabled = links.config.natTraversal && security().obfuscation < 3
    }

    /** eMule's GetMyConnectOptions(true, true): crypt supported / requested / required, direct UDP callback. */
    private fun connectOptions(): Int {
        val o = security().obfuscation.coerceIn(0, 3)
        var b = 0
        if (o >= 1) b = b or 0x01
        if (o >= 2) b = b or 0x02
        if (o >= 3) b = b or 0x04
        if (kadReach() == KadReach.DirectCallback) b = b or 0x08
        return b
    }

    /** How Kad users can reach us: open TCP (Kad test or server high ID), UDP callback, buddy, or not at all. */
    private val graphs = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<GraphPoint>>()

    private fun sampleGraphs() {
        val now = System.currentTimeMillis()
        val live = _downloads.value.filter { !it.finished }
        graphs.keys.retainAll(live.map { it.id }.toSet())
        for (d in live) {
            val q = graphs.getOrPut(d.id) { ArrayDeque() }
            synchronized(q) {
                q.addLast(GraphPoint(now, d.sources, d.activeSources, d.downRate))
                while (q.size > GRAPH_POINTS) q.removeFirst()
            }
        }
    }

    /** Sources and speed of a download over the last hour (Scar's source graph). */
    fun graph(id: String): List<GraphPoint> = graphs[id]?.let { q -> synchronized(q) { q.toList() } }.orEmpty()

    @Volatile private var lastPublic: String? = null

    /**
     * Wi-Fi to mobile data and back: our public address changes, and the sources whose queue
     * we wait in no longer recognise us. They are asked again (TCP, 10 min after the last ask at
     * the earliest), and the directory profile and Kad sources are published again.
     */
    private fun watchPublicAddress(s: Session) {
        val now = s.clientId.takeIf { Ed2kState.isHighId(it) }?.let { Utils.int2Address(it).hostAddress }
            ?: kadExternalAddress?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
            ?: return
        val before = lastPublic
        lastPublic = now
        if (before == null || before == now) return
        Journal.i(TAG, "Adresse publique changée : les sources en file sont relancées")
        s.post {
            val n = s.queued.onAddressChanged(org.dkf.jed2k.Time.currentTime())
            Journal.debug(TAG) { "$n source(s) en file relancée(s) après le changement d'adresse" }
        }
        kadPublisher.resetSources()
        directory.republishSoon()
    }

    /** Our address for the directory profile: Kad's view, else the server's high ID, else the router's. */
    private fun directoryMe(): DirectoryMe? {
        val s = session ?: return null
        val host = kadExternalAddress?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
            ?: s.clientId.takeIf { Ed2kState.isHighId(it) }?.let { Utils.int2Address(it).hostAddress }
            ?: _state.value.externalAddress
            ?: return null
        return DirectoryMe(userHash(), host, advertisedTcpPort(), shared.files.value.size, !kadTcpOpen())
    }

    /**
     * Lists the Partage P2P directory members on Kad (40 s at most). Members show as each Kad
     * node answers (VF-20); the search has its own slot instead of queueing behind the
     * background Kad searches (VF-22), and one directory search runs at a time.
     */
    suspend fun directoryRefresh(auto: Boolean = false): List<DirectoryEntry> {
        awaitSession()
        val k = kad ?: error("Kad est désactivé : l'annuaire passe par Kad")
        // a background refresh never queues behind one in progress nor repeats a fresh one (VF-23)
        if (auto) {
            val st = directory.state.value
            if (st.searching || System.currentTimeMillis() - st.lastSearch < DIRECTORY_FRESH_MS || !directorySlot.tryAcquire()) return directory.members.value
            try { return directoryRound(k) } finally { directorySlot.release() }
        }
        return directorySlot.withPermit { directoryRound(k) }
    }

    private suspend fun directoryRound(k: org.dkf.jed2k.kad.DhtTracker): List<DirectoryEntry> =
        directory.refreshLive({ key, partial -> kadAsk(partial) { l -> k.searchKeywords(key, l) } }, KadId(userHash()).toString().lowercase())

    /** One directory search at a time, apart from the background Kad searches (VF-22). */
    private val directorySlot = kotlinx.coroutines.sync.Semaphore(1)

    private fun kadReach(): KadReach {
        if (session == null || kad == null) return KadReach.Unreachable
        if (kadTcpOpen()) return KadReach.Open
        // AE-1, eMule's order: asked straight over UDP when that port is open, with no relay to depend on
        if (kadDirect()) return KadReach.DirectCallback
        // Firewalled: reachable through our buddy's callbacks, else not at all (eMule publishes nothing then).
        return buddy.reach() ?: KadReach.Unreachable
    }

    /** AE-1: our TCP port is closed and our UDP port open, both proven by Kad nodes. */
    private fun kadDirect(): Boolean {
        val t = kad ?: return false
        return kadTcpFirewalled == true && runCatching { t.isUdpProven }.getOrDefault(false)
    }

    private val directCallbacks = DirectCallbacks(allowed = { a -> !peerFilter.blocked(a) && org.dkf.jed2k.kad.FirewallCheck.fromInternet(a) })
    /** Sources published with « ask me over UDP » live five hours in Kad: their readers are answered that long. */
    @Volatile private var directUntil = 0L

    private fun onClientUdp(op: Byte, p: ByteArray, from: java.net.InetSocketAddress): Boolean =
        if (op == EmuleAiNatT.OP_DIRECTCALLBACKREQ) onDirectCallback(p, from) else emuleAiNatT.onClientUdp(op, p, from)

    /** OP_DIRECTCALLBACKREQ: a downloader read our source entry (type 6) and asks us to connect to it. */
    private fun onDirectCallback(p: ByteArray, from: java.net.InetSocketAddress): Boolean {
        val s = session ?: return true
        if (System.currentTimeMillis() > directUntil) return true
        val r = directCallbacks.read(p, from) ?: return true
        // it may be as closed as we are (TM-10): it then opens a uTP stream, which we expect meanwhile
        if (r.options and EmuleAiNatT.CONNECT_OPT_NAT_TRAVERSAL_UTP != 0) emuleAiNatT.onDirectRequest(Hash.fromBytes(r.userHash), from)
        val crypt = r.options and 0x01 != 0 && security().obfuscation > 0
        s.post { s.connectForUpload(Endpoint(java.net.InetSocketAddress(r.address, r.tcpPort)), if (crypt) r.userHash else null) }
        return true
    }

    private val reachTimes = ReachTimes()

    /** How long we were reachable and how, since the start (AE-1, TM-8). */
    val reachStats: ReachStats get() = reachTimes.stats

    /** Every second: the measures, and a high ID asked again when the port is open after all (TM-8). */
    private fun reachTick() {
        val t = kad
        val closed = kadTcpFirewalled
        val server = srv.primary?.takeIf { it.loggedIn }
        reachTimes.sample(System.currentTimeMillis(), server?.let { Ed2kState.isHighId(it.clientId) }, closed, t != null && kadUdpOpen)
        if (kadReach() == KadReach.DirectCallback) directUntil = System.currentTimeMillis() + DIRECT_LIFE
        srv.retryHighId(closed?.not(), t?.let { k -> { k.checkFirewall() } })
    }

    /** What the diagnostic says of the ways in without an open port (step 2 of the plan). */
    fun reachReport(): List<String> {
        fun min(ms: Long) = "${ms / 60_000} min"
        val r = reachStats
        val b = buddy.state()
        val n = serverNatT.stats
        return listOf(
            "eMule joignable : ID haute ${min(r.highId)}, ID basse ${min(r.lowId)} (dont ${min(r.lowIdPortOpen)} port ouvert, ${srv.highIdRelogs} reconnexions) ; " +
                "port TCP fermé ${min(r.tcpClosed)}, dont UDP ouvert ${min(r.tcpClosedUdpOpen)} (${r.directShare} %)",
            "eMule relais Kad : ${min(b.withMs)} sur ${min(b.needMs)}, dernier trouvé en ${b.lastHuntMs?.let { "${it / 1000} s" } ?: "jamais"}, ${b.offers} offres, ${b.remembered} connus",
            "eMule clients bloqués rejoints (demandés / rejoints / venus à nous) : " + joins().entries.joinToString { (w, c) -> "$w ${c.asked}/${c.joined}/${c.received}" },
            "eMule présentations par serveur : ${n.answers}/${n.requests} perçages (${n.failures} refus), ${n.callbackAnswers}/${n.callbacks} rappels, " +
                "${n.foreignAnswers}/${n.foreign} par un autre serveur, ${n.wakes} réveils ; rappels UDP directs : ${directCallbacks.accepted} (${directCallbacks.refused} refusés)",
        ) + listOfNotNull(outside?.takeIf { options.openWithoutBox }?.let { "eMule " + it.report(outsideIncoming.get()) })
    }

    /** Our TCP port is reachable: a server gave us a high ID, or Kad nodes reached it. */
    private fun kadTcpOpen(): Boolean {
        val s = session ?: return false
        return Ed2kState.isHighId(s.clientId) || kadTcpFirewalled == false || outside?.port != null
    }

    /** Our UDP port as others must write it: the one Kad nodes see when the box changes it. */
    private fun externalKadPort(): Int = kad?.let { runCatching { it.externalUdpPort }.getOrDefault(0) }?.takeIf { it != 0 } ?: options.kadPort

    private fun kadMe(): KadMe? {
        if (session == null) return null
        return KadMe(userHash(), advertisedTcpPort(), externalKadPort(), emuleAiNatT.options(), kadReach(), links.tags())
    }

    /** Called for each file another client publishes at our Kad node (from Kad's thread: keep it short). */
    @Volatile var onKadPublished: ((SearchHit) -> Unit)? = null

    /** RS-73: files Kad answers bring (the user's searches, the harvest, names found by notes). */
    @Volatile var onKadSeen: ((SearchHit) -> Unit)? = null

    /** RS-75: files the eD2k servers send back (the user's searches and the gentle harvest). */
    @Volatile var onServerSeen: ((SearchHit) -> Unit)? = null

    /** RS-73 to RS-78: the eMule side of the live feed (keyword harvest, server harvest, naming). */
    val harvest: Ed2kHarvest = Ed2kHarvest(
        config = { kadConfig().harvest },
        words = HarvestWords({ localIndex.frequentWords() }, balanced = { localIndex.frequentWords(share = it) }),
        kadSearch = ::harvestKad,
        notesName = ::harvestNotesName,
        serverSearch = { harvestServer(it) },
        globalSearch = ::harvestGlobal,
        serverMessages = { srv.serverMessages },
        connectedServer = { srv.primary?.takeIf { it.loggedIn }?.entry?.id },
        onKad = { h -> onKadSeen?.let { f -> runCatching { f(h) } } },
        onServer = { h -> onServerSeen?.let { f -> runCatching { f(h) } } },
        // RS-74: the semaphore keeps the slot count it was made with; the user keeps 3 of them
        kadInFlightMax = { kadSlotCount - Ed2kHarvest.USER_KAD_SLOTS },
        roundTargets = { srv.searches.harvestTargets },
        round = ::harvestRound,
        roundOpen = { session != null && userGlobalOpen.get() == 0 && srv.searches.harvestRoundOpen },
        knownServers = { srv.list.servers.value.map { it.id } },
        serverMore = { harvestServer("", more = true) },
        // RS-146: the connected server still holds the harvest's search (no search of the user since)
        serverHasMore = { harvestMoreHeld },
    )
    private var harvestJob: Job? = null

    /**
     * RS-146: the login (server id and its start) whose last answer to a harvest search said it has
     * more (null: none); a new login to the same server holds no search.
     */
    @Volatile private var harvestMoreOn: String? = null

    private fun primaryLogin(): String? = srv.primary?.let { "${it.entry.id}@${it.since}" }

    /** RS-76: global searches of the user now open, and the word of the harvest's own while it runs. */
    private val userGlobalOpen = java.util.concurrent.atomic.AtomicInteger()

    @Volatile private var harvestGlobalWord: String? = null

    /** When the user's server search last asked for a page. */
    @Volatile private var serverSearchAt = 0L

    /** RS-77: Kad answers on our UDP port: other nodes keep us in their tables and publish at our node. */
    val kadOpenForPublishes: Boolean get() = kad != null && kadUdpOpen

    /** RS-1: one search at a time on each secondary server, who holds its « more » results, and when it was asked. */
    private val secondaryLocks = ConcurrentHashMap<String, Mutex>()
    private val secondaryOwners = ConcurrentHashMap<String, Any>()
    private val secondaryAskedAt = ConcurrentHashMap<String, Long>()

    /**
     * RS-1: page [pages] + 1 of [query] on the secondary server [id] (its own files), with the
     * official client's pace: one search at a time and [SERVER_SEARCH_GAP_MS] between two on it.
     * Another search took the server since: started again and skipped back, as on the primary one.
     */

    /** A secondary server that fails or drops leaves the others and the primary one going: nothing from it. */
    private suspend fun secondaryPageOrNothing(s: org.dkf.jed2k.Session, id: String, query: SearchQuery, owner: Any, pages: Int): Pair<List<SearchHit>, Boolean> = try {
        secondaryPage(s, id, query, owner, pages)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Journal.d(TAG, "Recherche sur le serveur secondaire $id : ${e.message}")
        emptyList<SearchHit>() to false
    }

    private suspend fun secondaryPage(s: org.dkf.jed2k.Session, id: String, query: SearchQuery, owner: Any, pages: Int): Pair<List<SearchHit>, Boolean> =
        secondaryLocks.getOrPut(id) { Mutex() }.withLock {
            // a server dropped meanwhile is not waited for (its request would go nowhere)
            fun up() = srv.secondaries.any { it.entry.id == id && it.loggedIn }
            suspend fun ask(first: Boolean): SearchResultAlert? {
                val wait = SERVER_SEARCH_GAP_MS - (System.currentTimeMillis() - (secondaryAskedAt[id] ?: 0L))
                if (wait > 0) delay(wait)
                if (!up()) return null
                secondaryAskedAt[id] = System.currentTimeMillis()
                return withTimeoutOrNull(SECONDARY_ANSWER_MS) {
                    results.onSubscription { s.searchOn(id, serverRequest(query), !first) }.first { r -> r.server == id }
                }
            }
            if (pages > 0 && secondaryOwners[id] !== owner) {
                var alert = ask(true)
                repeat(pages - 1) { if (alert?.isHasMoreResults == true) alert = ask(false) }
                if (alert?.isHasMoreResults != true) return@withLock emptyList<SearchHit>() to false
            }
            secondaryOwners[id] = owner
            val alert = ask(pages == 0) ?: return@withLock emptyList<SearchHit>() to false
            alert.results.filter { it.source == SearchEntry.SOURCE_SERVER }.map { hit(it, NetworkId.ED2K, serverSearch.name).copy(via = listOf(id)) } to alert.isHasMoreResults
        }

    /** RS-1 to RS-7: what each addition of the searches brought (bench and diagnostic). */
    val searchGains = SearchGains()

    /** RS-2, RS-6: the files only the other words, or only the other spellings, found. */
    private fun countKadGains(plans: List<KadPlan>, found: List<Set<String>>, before: String?) {
        if (plans.size < 2) return
        // what the search of before (its keyword alone) found; nothing when it is not among the plans
        val first = plans.indexOfFirst { it.keyword == before }.let { if (it < 0) emptySet() else found[it] }
        val byWords = plans.indices.filter { plans[it].variant == null }.flatMapTo(HashSet()) { found[it] }
        searchGains.otherWords.addAndGet((byWords - first).size.toLong())
        val bySpellings = plans.indices.filter { plans[it].variant != null }.flatMapTo(HashSet()) { found[it] }
        searchGains.otherSpellings.addAndGet((bySpellings - byWords).size.toLong())
    }

    /** RS-6: the accented spelling of [word] seen most in the names of the local index, null when none. */
    private fun accentedSpelling(word: String): String? = runCatching {
        localIndex.search(word, limit = 50).asSequence()
            .flatMap { KadPublisher.words(it.name).asSequence() }
            .filter { it != word && fr.lillite.partage.core.normalize(it) == word }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    }.getOrNull()

    /** RS-74: one keyword search of the harvest; null when Kad is off or every search slot is taken. */
    private suspend fun harvestKad(word: String): List<SearchHit>? {
        val k = kad ?: return null
        if (!kadSearchSlots.tryAcquire()) return null
        try {
            val plan = kadQuery(SearchQuery(word)) ?: return emptyList()
            // the harvest leaves each node's last allowed search of the minute to the user
            val entries = withContext(Dispatchers.IO) { kadAsk(background = true) { l -> k.searchKeywords(plan.keyword, plan.expression, 0, l) } }
            // not in the local index nor in the Kad searches list: those stay the user's own
            return entries.map { hit(it, NetworkId.KAD, kadSearch.name) }.distinctBy { it.link }
        } finally {
            kadSearchSlots.release()
        }
    }

    /** RS-78: the name most Kad notes of [md4] give, null when none. */
    private suspend fun harvestNotesName(md4: String, size: Long): String? {
        val k = kad ?: return null
        val notes = withContext(Dispatchers.IO) { kadAsk(background = true) { l -> k.searchNotes(Hash.fromString(md4.uppercase()), size, l) } }
        return notes.mapNotNull { noteName(it) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    }

    /**
     * RS-76: one search on the connected server, when the user's server search is idle and has not
     * paged for [HARVEST_AFTER_USER_MS] (taking the server back makes their next « more » start again).
     */
    private suspend fun harvestServer(word: String, more: Boolean = false): List<SearchHit>? {
        val s = session
        val userPaging = serverSearchOwner != null && System.currentTimeMillis() - serverSearchAt < HARVEST_AFTER_USER_MS
        // RS-146: the next page of the harvest's own search, only while the same server still holds it
        val barred = userPaging || (more && !harvestMoreHeld)
        if (s == null || barred) return null
        if (srv.primary?.loggedIn != true || !serverSearchLock.tryLock()) return null
        return try {
            // read again under the lock: a search of the user may have taken the server meanwhile
            if (more && !harvestMoreHeld) null else harvestAnswer(harvestAsk(s, word, more))
        } finally {
            serverSearchLock.unlock()
        }
    }

    /** RS-76: what the harvest keeps of the connected server's [alert] ([Ed2kHarvest.NO_ANSWER] when none came). */
    private fun harvestAnswer(alert: SearchResultAlert?): List<SearchHit> {
        // the server now holds our harvest search: a « more » of the user starts again
        serverSearchOwner = null
        val server = srv.primary?.entry?.id
        harvestMoreOn = primaryLogin()?.takeIf { alert?.isHasMoreResults == true }
        alert ?: return Ed2kHarvest.NO_ANSWER
        // RS-147: each file says which server gave it
        return alert.results.filter { it.source == SearchEntry.SOURCE_SERVER }.map { hit(it, NetworkId.ED2K, serverSearch.name).copy(via = listOfNotNull(server)) }
    }

    /** RS-146: the connected server still holds the harvest's search (no search of the user since) and has more of it. */
    private val harvestMoreHeld: Boolean get() = harvestMoreOn != null && harvestMoreOn == primaryLogin() && serverSearchOwner == null

    /** RS-76, RS-146: the connected server's answer to [word], or to the next page of the harvest's search when [more]. */
    private suspend fun harvestAsk(s: org.dkf.jed2k.Session, word: String, more: Boolean): SearchResultAlert? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(HARVEST_SERVER_WAIT) {
            val primaryId = srv.primary?.entry?.id
            results.onSubscription { if (more) s.searchMore() else s.search(serverRequest(SearchQuery(word))) }
                .first { r -> (primaryId == null || r.server == primaryId) && (r.results.isEmpty() || r.results.any { it.source == SearchEntry.SOURCE_SERVER }) }
        }
    }

    /** RS-76: one UDP search to the server list (as the user's global search), when it is allowed. */
    private suspend fun harvestGlobal(word: String): List<SearchHit>? {
        if (session == null || userGlobalOpen.get() > 0) return null
        val found = ConcurrentHashMap<String, SearchHit>()
        harvestGlobalWord = word
        val handle = runCatching {
            srv.searches.globalSearch(serverRequest(SearchQuery(word))) { id, entries ->
                // answers of a search of the user that starts meanwhile are theirs, not the harvest's
                // RS-147: a file given by several servers names them all
                entries.filter { e -> Ed2kHarvest.matchesAll(word, e.fileName ?: "") }
                    .forEach { e -> found.compute(e.hash.toString()) { _, had -> viaAdded(had ?: hit(e, NetworkId.ED2K, globalSearch.name), id) } }
            }
        }.getOrNull()
        if (handle == null) {
            harvestGlobalWord = null
            return null
        }
        try {
            delay(GLOBAL_SEARCH_WAIT)
        } finally {
            handle.close()
            harvestGlobalWord = null
        }
        return found.values.toList()
    }

    /**
     * RS-140: one UDP round of the harvest, a word for each server; the answers by server, each kept
     * only when it holds its word (a server that answered appears, even with nothing kept: not silent).
     */
    private suspend fun harvestRound(words: Map<String, String>): Map<String, List<SearchHit>>? {
        if (session == null || userGlobalOpen.get() > 0) return null
        val found = ConcurrentHashMap<String, ConcurrentHashMap<String, SearchHit>>()
        harvestGlobalWord = words.values.firstOrNull()
        val handle = runCatching {
            srv.searches.harvestRound(words.mapValues { serverRequest(SearchQuery(it.value)) }) { id, entries ->
                val word = words[id] ?: return@harvestRound
                val mine = found.getOrPut(id) { ConcurrentHashMap() }
                entries.filter { e -> Ed2kHarvest.matchesAll(word, e.fileName ?: "") }
                    .forEach { e -> mine.putIfAbsent(e.hash.toString(), hit(e, NetworkId.ED2K, globalSearch.name)) }
            }
        }.getOrNull()
        if (handle == null) {
            harvestGlobalWord = null
            return null
        }
        try {
            delay(GLOBAL_SEARCH_WAIT + words.size * Ed2kServers.GLOBAL_SEND_GAP_MS)
        } finally {
            handle.close()
            harvestGlobalWord = null
        }
        return found.mapValues { it.value.values.toList() }
    }

    private fun startKad(s: Session) {
        val saved = runCatching {
            if (!kadFile.isFile) null else DhtInitialData().apply { get(ByteBuffer.wrap(kadFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN)) }
        }.getOrNull()
        val id = saved?.target?.takeIf { !it.isAllZeros } ?: KadId(Hash.random(false))
        kadId = id
        val t = DhtTracker(options.kadPort, id, null)
        t.bindAddress = s.bindAddress
        // RS-44: Kad 0x0a with its duties, or the 0x05 fallback; the verify-key secret stays the same across starts
        t.kadVersion = if (kadConfig().legacyKad05) KadPackets.KADEMLIA_VERSION_LEGACY else KadPackets.KADEMLIA_VERSION
        keepUdpKeySecret(t, id, saved)
        t.setClientInfo(userHash(), (connectOptions() and 0x07).toByte(), advertisedTcpPort())
        t.buddyListener = buddy
        // Files other clients publish at our node: the live feed shows them (Kad's only « what's new »).
        t.publishListener = java.util.function.Consumer { e ->
            harvest.node.keywordPublished()
            onKadPublished?.let { f -> runCatching { f(hit(e, NetworkId.KAD, "Kad (publié chez nous)")) } }
        }
        // RS-78: sources (hash and size) and notes (with the file's name) published at our node
        t.publishSourceListener = java.util.function.BiConsumer { id, size -> runCatching { harvest.node.sourcePublished(id.toString(), size ?: 0L) } }
        t.publishNoteListener = java.util.function.BiConsumer { id, note ->
            runCatching { harvest.node.notePublished(id.toString(), note.fileSize, noteName(note) ?: "") }
        }
        t.serverDatagramHandler = DhtTracker.ServerDatagramHandler { d, from -> serverNatT.onServerDatagram(d, from) }
        t.natFrameHandler = DhtTracker.NatFrameHandler { type, payload, from -> emuleAiNatT.onNatFrame(type, payload, from) }
        t.guard.isAllowLan = options.kadLan
        t.guard.setBlocked { a -> peerFilter.blocked(a) }
        t.start()
        s.dhtTracker = t
        s.kadPort = options.kadPort
        kad = t
        if (mutedIfHeld()) t.abort() // muted while it opened: [mute] did not see it
        saved?.entries?.list?.let { if (it.isNotEmpty()) t.addEntries(it) }
        if (saved?.entries?.list.isNullOrEmpty()) {
            userNodes()?.let { addNodesDat(t, it) }
            bundledNodes()?.let { addNodesDat(t, it) }
        }
    }

    /**
     * Joins Kad through one known node (IP:port): a hello puts each of us in the other's
     * table, then a bootstrap request brings its contacts.
     */
    fun kadBootstrap(host: String, port: Int): Boolean {
        val t = kad ?: return false
        return runCatching {
            val ep = Endpoint.fromString(java.net.InetAddress.getByName(host).hostAddress, port)
            t.bootstrapFrom(ep)
        }.onFailure { Journal.w(TAG, "Démarrage Kad par $host:$port impossible : ${it.message}") }.isSuccess
    }

    /**
     * Adds the contacts of an eMule nodes.dat (file picked by the user or downloaded from a
     * nodeslist link). The file is also kept: Kad starts from it when it has no table of its
     * own (first start, or every saved contact gone). Throws when the file holds no contact.
     */
    fun kadImportNodes(bytes: ByteArray): Int {
        val nodes = KadNodesDat()
        runCatching { nodes.get(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)) }
            .onFailure { throw IllegalArgumentException("Ce fichier n'est pas un nodes.dat") }
        val all = nodes.contacts + (nodes.bootstrapEntries?.list ?: emptyList())
        require(all.isNotEmpty()) { "Aucun contact Kad dans ce fichier" }
        runCatching { userNodesFile.writeBytesAtomically(bytes) }
        kad?.let { t -> runCatching { t.addKadEntries(all) } }
        Journal.i(TAG, "nodes.dat importé : ${all.size} contacts")
        return all.size
    }

    /**
     * EM-14, EM-18: puts the contacts of the nodes.dat shipped with the app (and of the last one
     * the user imported) back into the live Kad table. At start they are only used when the saved
     * table is empty; a saved table whose contacts all went away leaves Kad with nobody to ask.
     * Returns the number of contacts given to Kad (0 when Kad is off).
     */
    fun kadReloadBundled(): Int {
        val t = kad ?: return 0
        var n = 0
        for (bytes in listOfNotNull(userNodes(), bundledNodes())) {
            runCatching {
                val nodes = KadNodesDat()
                nodes.get(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
                val all = nodes.contacts + (nodes.bootstrapEntries?.list ?: emptyList())
                t.addKadEntries(all)
                n += all.size
            }
        }
        Journal.i(TAG, "Contacts Kad rechargés depuis la liste livrée : $n")
        return n
    }

    /** ed2k://|nodeslist|URL|/ : downloads the nodes.dat (1 Mio at most) and imports it. */
    fun kadImportNodesFrom(url: String): Int = kadImportNodes(ServerList.download(url, 1 shl 20))

    /** Our Kad UDP port (bootstrap address for other nodes). */
    val kadUdpPort: Int get() = options.kadPort

    /** Sources that hold us in their queue: file, address, rank, UDP answers. */
    fun queuedSources(): List<QueuedSource> = session?.let { s ->
        runCatching {
            s.queued.snapshot().map { e ->
                QueuedSource(e.transfer.toString().lowercase(), e.endpoint?.toString() ?: "?", e.rank, e.since, e.lastAck, e.acks, e.udpPort > 0, e.isKept, e.tcpReasks)
            }
        }.getOrNull()
    } ?: emptyList()

    /** Runs the Kad firewall test now (Kad screen). */
    fun kadRecheckFirewall(): Boolean = kad?.let { runCatching { it.checkFirewall() }.isSuccess } ?: false

    /** Tests: our Kad ID (to write a nodes.dat for another client). */
    internal val kadSelfId: KadId? get() = kadId

    /** Tests: the running Kad tracker. */
    internal val kadTracker: DhtTracker? get() = kad

    /** Tests: pretend Kad found our TCP port closed (or open); null for real checks. */
    internal fun kadForceFirewalled(firewalled: Boolean?) { kad?.forceFirewalled(firewalled) }

    val kadTcpFirewalled: Boolean? get() = kad?.let { runCatching { it.tcpFirewalled }.getOrNull() }
    val kadUdpOpen: Boolean get() = kad?.let { runCatching { it.isUdpOpen }.getOrDefault(false) } ?: false
    /**
     * CF-82: the public addresses the eMule side really sees: the server's HighID (our address as
     * the server saw the connection) and the address Kad contacts report.
     */
    fun seenAddresses(): List<fr.lillite.partage.core.security.LeakCheck.Seen> = buildList {
        session?.clientId?.takeIf { Ed2kState.isHighId(it) }?.let { add(fr.lillite.partage.core.security.LeakCheck.Seen("Serveur eMule", Utils.int2Address(it).hostAddress)) }
        kadExternalAddress?.takeIf { it.isNotBlank() && it != "0.0.0.0" }?.let { add(fr.lillite.partage.core.security.LeakCheck.Seen("Kad", it)) }
    }

    val kadExternalAddress: String? get() = kad?.let { runCatching { it.externalAddress }.getOrNull() }

    private fun sampleKad() {
        val n = kad?.let { t -> runCatching { t.routingTableSize.let { it.left + it.right } }.getOrNull() } ?: return
        synchronized(kadHistory) {
            kadHistory.addLast(n)
            while (kadHistory.size > 24 * 60) kadHistory.removeFirst()
        }
    }

    /** Everything the Kad screen shows; null when Kad is off. Cheap enough to call every 2 s. */
    fun kadDetails(): KadDetails? {
        val t = kad ?: return null
        return runCatching {
            val buckets = t.buckets.map { KadBucket(it[0], it[1]) }
            val running = t.runningSearches.map { r ->
                KadSearchInfo(traversalKind(r[0] as String), shortKey(r[1] as String), r[2] as Int, r[3] as Long, true)
            }
            val idx = t.indexCounts
            val g = t.guard
            KadDetails(
                kadId = (kadId ?: t.self).toString(),
                udpPort = options.kadPort,
                contacts = buckets.sumOf { it.live },
                replacements = buckets.sumOf { it.replacements },
                buckets = buckets,
                tcpFirewalled = t.tcpFirewalled,
                udpOpen = t.isUdpOpen,
                firewallChecking = t.isFirewallCheckRunning,
                externalAddress = t.externalAddress,
                buddy = buddy.state(),
                publish = kadPublisher.stats(),
                searches = running + synchronized(kadSearches) { kadSearches.toList() },
                stored = Triple(idx[0], idx[1], idx[2]),
                droppedRequests = g.dropped,
                bannedIps = g.banned,
                refusedContacts = g.refusedContacts,
                history = synchronized(kadHistory) { kadHistory.toList() },
            )
        }.onFailure { Journal.w(TAG, "État Kad illisible : ${it.message}") }.getOrNull()
    }

    private fun maintainKad(t: DhtTracker) {
        if (!runCatching { t.needBootstrap() }.getOrDefault(false)) return
        runCatching { t.bootstrap(emptyList()) }
        userNodes()?.let { addNodesDat(t, it) }
        bundledNodes()?.let { addNodesDat(t, it) }
        val now = System.currentTimeMillis()
        if (now - lastNodesFetch > 3600_000) {
            lastNodesFetch = now
            scope.launch(Dispatchers.IO) { fetchNodes()?.let { addNodesDat(t, it) } }
        }
    }

    /** Saved contacts all silent 20 s after the start: the nodes.dat contacts are added too (CX-13). */
    internal fun kadFallback(t: DhtTracker): Boolean {
        val live = runCatching { t.routingTableSize.left }.getOrDefault(0)
        if (live > 0) return false
        Journal.i(TAG, "Kad : aucun contact enregistré n'a répondu en 20 s, ajout des nodes.dat")
        runCatching { t.bootstrap(emptyList()) }
        userNodes()?.let { addNodesDat(t, it) }
        bundledNodes()?.let { addNodesDat(t, it) }
        kadFallbacks++
        return true
    }
    @Volatile internal var kadFallbacks = 0
        private set
    /** The 20 s check ran for this start (reset by start()). */
    @Volatile private var kadFallbackDone = false

    private fun userNodes(): ByteArray? = runCatching { userNodesFile.takeIf { it.isFile }?.readBytes() }.getOrNull()

    private fun addNodesDat(t: DhtTracker, bytes: ByteArray) {
        runCatching {
            val nodes = KadNodesDat()
            nodes.get(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
            t.addKadEntries(nodes.contacts)
            nodes.bootstrapEntries?.list?.let { t.addKadEntries(it) }
        }
    }

    /** nodes.dat from the first address of the list that gives a valid one (1 Mio at most). */
    private fun fetchNodes(): ByteArray? {
        for (url in kadConfig().nodesUrls) {
            val b = runCatching { ServerList.download(url, 1 shl 20) }.getOrNull() ?: continue
            // A bootstrap nodes.dat (version 3) holds its contacts in bootstrapEntries only.
            val ok = runCatching {
                KadNodesDat().apply { get(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)) }
                    .let { it.contacts.isNotEmpty() || !it.bootstrapEntries?.list.isNullOrEmpty() }
            }.getOrDefault(false)
            if (ok) return b
            Journal.w(TAG, "nodes.dat refusé (vide ou illisible) : $url")
        }
        return null
    }

    /**
     * RS-44: the saved verify-key secret, or a new one (first start, or a kad.state from before
     * RS-44) written at once with the contacts we start from: the keys we give from now on must
     * outlive a crash before the next periodic save.
     */
    private fun keepUdpKeySecret(t: DhtTracker, id: KadId, saved: DhtInitialData?) {
        val secret = saved?.udpKeySecret ?: 0
        t.udpKeySecret = secret
        if (secret != 0) return
        val drawn = t.udpKeySecret
        runCatching { writeKadState(id, saved?.entries ?: DhtInitialData().entries, drawn) }
            .onFailure { Journal.w(TAG, "kad.state non écrit : ${it.message}") }
    }

    /** Test hook run halfway through the Kad state write, to stand for a kill there (CX-12). */
    @Volatile internal var kadWriteCut: (() -> Unit)? = null

    /** Writes the Kad state now (test hook). */
    internal fun saveKadNow() { kad?.let { saveKad(it) } }

    private fun saveKad(t: DhtTracker) {
        val state = t.trackerState
        // muted or stopped before it took its contacts: the ones of the file stay
        if (state.list.isNullOrEmpty() && kadFile.isFile) return
        writeKadState(kadId ?: return, state, t.udpKeySecret)
    }

    private fun writeKadState(id: KadId, entries: Container<UInt32, NodeEntry>, secret: Int) {
        val data = DhtInitialData()
        data.target = id
        data.entries = entries
        data.udpKeySecret = secret
        val buf = ByteBuffer.allocate(data.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        data.put(buf)
        // Atomic (CX-12): a kill during the write used to leave a cut file, and the next start lost its Kad id and contacts.
        val bytes = buf.array()
        kadFile.writeAtomically { out ->
            out.write(bytes, 0, bytes.size / 2)
            kadWriteCut?.invoke() // test hook: a kill in the middle of the write
            out.write(bytes, bytes.size / 2, bytes.size - bytes.size / 2)
        }
    }

    // ---- persistence ----

    /** Our eD2k user hash (hex), shown in the identity settings. */
    val userHashHex: String get() = userHash().getValue().joinToString("") { "%02x".format(it) }

    @Volatile private var cachedHash: Hash? = null

    /** What is meant for one contact goes to that contact only (ED-94). */
    private fun checkContacts(s: Session) {
        val keys = ContactKeys(File(dataDir, "cles-contacts.tsv"))
        if (keys.isNew) keys.adopt(community.contacts.users(), credits)
        identity.keys = keys
        community.identity = identity
        community.addressOf = { c ->
            val a = c.socketAddress()
            val link = links.bridge.linkOf(a)
            if (link != null) realAddress(link.remote) else a?.address?.takeUnless { it.isLoopbackAddress || it == s.bindAddress }
        }
        identity.atKnownAddress = { c, u -> community.contacts.at(u, community.addressOf(c)?.hostAddress) }
        val gate = community.uploadGate()
        uploads.gate = gate
        uploads.tick = identity::tick
        aich.mayGet = { c, md4 -> gate.access(c, md4) == true }
    }

    /** "1.2.3.4:4662" or "[2001:db8::1]:4662", as our links say it; never a name to look up. */
    private fun realAddress(remote: String): InetAddress? =
        remote.substringBeforeLast(':').trim('[', ']').takeIf { h -> h.isNotEmpty() && (':' in h || h.all { it.isDigit() || it == '.' }) }
            ?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }

    private fun userHash(): Hash {
        cachedHash?.let { return it }
        runCatching { if (hashFile.isFile) return Hash.fromString(hashFile.readText().trim()).also { cachedHash = it } }
        val h = Hash.random(true)
        hashFile.writeTextAtomically(h.toString())
        return h
    }

    /** Resume data are written one at a time, in order (see [handleAlert]). */
    private val diskWriter = Dispatchers.IO.limitedParallelism(1)

    /** Downloads removed or complete: resume data still on their way must not bring them back. */
    private val removedIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val resumeLock = Any()

    /** Downloads whose storage is out of reach: left as they are, taken back when it returns. */
    private val unreachable: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun writeResume(id: String, atp: AddTransferParams) {
        if (id in removedIds) return
        // The parts are on the disk before the resume data says so: after a power cut nothing is
        // declared received that is not there.
        // Nor is anything more counted on a doubtful file while the doubt itself cannot be noted.
        val f = File(atp.filepath.asString())
        if (!f.isFile && countsParts(atp)) doubt(id) // the card is out: its last parts may not be on it
        if (flushFile(id, f) && (!doubtful.containsKey(id) || noted(id))) writeParams(id, atp)
    }

    /** Replaced in the tests. */
    @Volatile internal var syncFile: (java.nio.channels.FileChannel) -> Unit = { it.force(true) }

    private fun countsParts(atp: AddTransferParams): Boolean =
        atp.resumeData.data?.pieces?.let { p -> (0 until p.size()).any(p::getBit) } == true

    private val flushLocks = ConcurrentHashMap<String, Any>()

    /** One flush of a file at a time: the system tells a failure once, and the next one must already find the doubt. */
    private fun flushFile(id: String, f: File): Boolean = !f.isFile || synchronized(flushLocks.computeIfAbsent(id) { Any() }) {
        runCatching { f.inputStream().use { syncFile(it.channel) } }.onFailure { doubt(id) }
    }.onFailure { Journal.w(TAG, "${Journal.hidden(f.name)} pas encore écrit sur le stockage", it) }.isSuccess

    private fun writeParams(id: String, atp: AddTransferParams) {
        synchronized(resumeLock) { if (id !in removedIds) swapParams(id, atp) }
    }

    private fun swapParams(id: String, atp: AddTransferParams) {
        val tmp = File(resumeDir, "$id.tmp")
        runCatching {
            val buf = ByteBuffer.allocate(atp.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
            atp.put(buf)
            // NF-07: written aside, synced, then swapped; the previous one stays as .bak
            java.io.FileOutputStream(tmp).use { o -> o.write(buf.array()); o.fd.sync() }
            val cur = File(resumeDir, "$id.atp")
            if (cur.isFile) { val bak = File(resumeDir, "$id.bak"); bak.delete(); cur.renameTo(bak) }
            if (!tmp.renameTo(cur)) error("renommage impossible")
        }.onFailure {
            tmp.delete()
            Journal.w(TAG, "Enregistrement de la reprise impossible pour $id", it)
        }
    }

    private fun forgetResume(id: String) {
        synchronized(resumeLock) {
            removedIds.add(id)
            unreachable.remove(id)
            doubtful.remove(id)
            proofTries.remove(id)
            flushLocks.remove(id)
            listOf("atp", "bak", "tmp", DOUBT).forEach { File(resumeDir, "$id.$it").delete() }
        }
    }

    /** The partial file of a download, from its saved state (eMule stopped). */
    private fun savedFile(id: String): File? = runCatching { File(readParams(File(resumeDir, "$id.atp"), id).filepath.asString()) }
        .getOrNull()?.takeIf(::inOurFolders)

    /**
     * The downloads this phone knows, finished ones whose file is still there included (PN-16): what an
     * older backup says of them is out of date, and would download again what is already here.
     */
    fun ownDownloads(): Set<String> =
        resumeDir.list().orEmpty().filter { it.endsWith(".atp") }.map { it.removeSuffix(".atp") }.toSet() +
            store.all().map { it.id } + store.history().filter { File(it.path).isFile }.map { it.md4.lowercase() }

    /** Files of the downloads in progress, from their saved state: eMule may be stopped (PN-5, moving to another phone). */
    fun savedUnfinishedFiles(): Set<File> = resumeDir.listFiles { f -> f.name.endsWith(".atp") }.orEmpty()
        .map { it.name.removeSuffix(".atp") }.filter { (metas[it]?.finishedAt ?: 0L) == 0L }
        .mapNotNull { id -> runCatching { File(savedParams(File(resumeDir, "$id.atp"), id).filepath.asString()) }.getOrNull() }
        .filterTo(LinkedHashSet()) { it.isFile }

    /** PN-26: files of the finished downloads that are still where eMule put them, and shared there. */
    fun savedFinishedFiles(): Set<File> = store.all().filter { it.finishedAt > 0 }.mapNotNull { it.path?.let(::File) }
        .filterTo(LinkedHashSet()) { it.isFile && inOurFolders(it) }

    private fun inOurFolders(f: File) = downloadFolders().any { f.canonicalPath.startsWith(it.canonicalPath + File.separator) }

    /** The state in [f]; a file full of zeros (power cut) reads too, but is not that of [id]. */
    private fun readParams(f: File, id: String): AddTransferParams {
        val p = AddTransferParams().apply { get(ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)) }
        val size = metas[id]?.size?.takeIf { it > 0 } ?: p.size.toLong()
        check(p.hash.toString().equals(id, true) && p.size.toLong() == size && size > 0 && p.filepath.asString().isNotEmpty()) { "contenu abîmé" }
        return p
    }

    private fun restoreTransfers(s: Session) {
        // What the previous run was still writing comes first.
        runBlocking { withTimeoutOrNull(5_000) { scope.launch(diskWriter) {}.join() } }
        unreachable.clear()
        // A crash between the swap steps leaves only the .bak: take it back.
        resumeDir.listFiles { f -> f.name.endsWith(".bak") }?.forEach { b ->
            val atp = File(resumeDir, b.name.removeSuffix(".bak") + ".atp")
            if (!atp.isFile) b.renameTo(atp)
        }
        resumeDir.listFiles { f -> f.name.endsWith(".atp") }?.filterNot(::droppedAsImpossible)?.forEach { restoreTransfer(s, it) }
        scope.launch(Dispatchers.IO) { runCatching { deleteCutCopies() } }
    }

    private fun isAway(target: File) =
        target.parentFile?.isDirectory != true || !inOurFolders(target) || (target.exists() && !target.canRead())

    private fun restoreSources(id: String, h: TransferHandle) {
        val c = sourceConfig()
        if (!c.saveSources) return
        val saved = sourceSaver.load(id, c.savedMaxAgeHours * 3_600_000L)
        if (saved.isNotEmpty()) h.with { t -> t.loadSources(saved) }
    }

    /** A size saved by an earlier version that no file has: nothing was received of it. */
    private fun droppedAsImpossible(f: File): Boolean {
        val id = f.name.removeSuffix(".atp")
        val size = runCatching { readParams(f, id).size.toLong() }.getOrNull() ?: return false
        if (size <= MAX_FILE_SIZE) return false
        Journal.w(TAG, "Téléchargement d'une taille impossible retiré : ${Journal.hidden(metas[id]?.name ?: id)}")
        forgetResume(id)
        metas.remove(id)
        store.delete(id)
        return true
    }

    /** [waiting]: it was [unreachable] until now. */
    private fun restoreTransfer(s: Session, f: File, waiting: Boolean = false) {
        val id = f.name.removeSuffix(".atp")
        // Killed between the two last steps of the end: only the leftover goes.
        if ((metas[id]?.finishedAt ?: 0) > 0) { forgetResume(id); return }
        runCatching {
            val atp = savedParams(f, id)
            val target = File(atp.filepath.asString())
            if (outOfReach(id, target)) {
                // A card not mounted yet, a folder of another run: nothing is touched, tried again later.
                // shown in the list all the same
                val status = if (atp.paused.toInt() != 0) DownloadStatus.PAUSED else DownloadStatus.ACTIVE
                metas.putIfAbsent(id, DownloadMeta(id, target.name, size = atp.size.toLong(), status = status))
                if (unreachable.add(id)) Journal.w(TAG, "Dossier hors d'atteinte pour ${Journal.hidden(metas[id]?.name)} : téléchargement gardé tel quel")
                return
            }
            // The serialized form keeps the path only; reattach the file handler.
            atp.setExternalFileHandler(DesktopFileHandler(movedFile(id, atp, target) ?: target.also { dropMissingParts(id, atp, it) }))
            val h = s.addTransfer(atp)
            // removed by the user at this very moment: it stays removed
            val kept = synchronized(metaLock) {
                (!waiting || unreachable.remove(id)).also {
                    if (it) {
                        removedIds.remove(id)
                        restoreMeta(id, h)
                    }
                }
            }
            if (!kept) {
                s.removeTransfer(atp.hash, false)
                return
            }
            // Complete, but killed before its end: jed2k says nothing for parts it already had.
            if (h.isFinished) finishing.putIfAbsent(id, System.currentTimeMillis())
            restoreSources(id, h)
        }.onFailure {
            Journal.e(TAG, "Reprise impossible pour ${Journal.hidden(metas[id]?.name ?: id)}", it)
            f.renameTo(File(f.path + ".bad"))
        }
    }

    /** The saved state, else its spare copy, else the download from its beginning rather than nothing. */
    private fun savedParams(f: File, id: String): AddTransferParams =
        runCatching { readParams(f, id) }.recoverCatching {
            Journal.w(TAG, "Reprise abîmée pour ${Journal.hidden(f.name)} : copie de secours utilisée")
            readParams(File(resumeDir, "$id.bak"), id)
        }.getOrElse { e ->
            val m = metas[id]?.takeIf { it.size > 0 } ?: throw e
            Journal.w(TAG, "Reprise perdue pour ${Journal.hidden(m.name)} : le téléchargement repart du début", e)
            f.copyTo(File(f.path + ".bad"), overwrite = true)
            AddTransferParams(Hash.fromString(id.uppercase()), m.added, m.size, uniqueFile(m.name), m.status != DownloadStatus.ACTIVE)
        }

    /** Where it is received, or the folder its complete file was already moved to: waited for. */
    private fun outOfReach(id: String, partial: File): Boolean {
        if (isAway(partial)) return true
        val moved = metas[id]?.movingTo?.takeUnless { partial.isFile }?.let { File(it).canonicalPath } ?: return false
        return (previousFolders() + downloadDir).any { !it.isDirectory && moved.startsWith(it.canonicalPath + File.separator) }
    }

    /** The complete file already moved to its folder when the app was killed, or null. */
    private fun movedFile(id: String, atp: AddTransferParams, partial: File): File? {
        val size = atp.size.toLong()
        val moved = metas[id]?.movingTo?.let(::File)?.takeIf { it.isFile && it.length() == size && inOurFolders(it) } ?: return null
        if (moved.canonicalFile == partial.canonicalFile) return null // taken back there by a previous start: as its own saved state says
        if (partial.isFile) {
            // copied to another storage, the original not deleted yet
            if (partial.length() != size) return null
            partial.delete()
        }
        // It moves only once complete: the saved parts may be a few minutes older.
        val trd = atp.resumeData.data ?: TransferResumeData().also { atp.resumeData.setData(it) }
        trd.pieces.resize(((size + org.dkf.jed2k.Constants.PIECE_SIZE - 1) / org.dkf.jed2k.Constants.PIECE_SIZE).toInt())
        trd.pieces.setAll()
        trd.downloadedBlocks = Container.makeShort(PieceBlock::class.java)
        return moved
    }

    /** Parts beyond the end of the partial file (deleted, cut by a power failure) are downloaded again. */
    private fun dropMissingParts(id: String, atp: AddTransferParams, partial: File) {
        val trd = atp.resumeData.data ?: return
        val size = atp.size.toLong()
        val length = partial.length() // 0 when it is gone
        val piece = org.dkf.jed2k.Constants.PIECE_SIZE
        var lost = 0
        for (i in 0 until trd.pieces.size()) {
            if (trd.pieces.getBit(i) && minOf(size, (i + 1) * piece) > length) { trd.pieces.clearBit(i); lost++ }
        }
        val blocks = trd.downloadedBlocks.toList()
        val there = blocks.filter { it.blocksOffset() * org.dkf.jed2k.Constants.BLOCK_SIZE + it.size(size) <= length }
        if (there.size < blocks.size) {
            trd.downloadedBlocks = Container.makeShort(PieceBlock::class.java)
            there.forEach { trd.downloadedBlocks.add(it) }
        }
        if (lost > 0 || there.size < blocks.size) {
            Journal.w(TAG, "Fichier partiel effacé ou coupé pour ${Journal.hidden(metas[id]?.name ?: id)} : $lost partie(s) à recevoir de nouveau")
        }
    }

    /** Takes back a download whose storage returned; true when it is running again. */
    private fun restoreIfReachable(s: Session, id: String): Boolean {
        if (id !in unreachable) return false
        restoreTransfer(s, File(resumeDir, "$id.atp"), waiting = true)
        return handle(id) != null
    }

    private fun restoreWaiting(s: Session) {
        unreachable.toList().forEach { if (restoreIfReachable(s, it)) Journal.i(TAG, "Stockage revenu : ${Journal.hidden(metas[it]?.name ?: it)} repris") }
    }

    private fun uniqueFile(name: String, dir: File = downloadDir): File {
        val safe = Links.safeName(name)
        var f = File(dir, safe)
        var i = 1
        while (f.exists()) {
            val base = safe.substringBeforeLast('.', safe)
            val ext = safe.substringAfterLast('.', "").let { if (it.isEmpty() || it == safe) "" else ".$it" }
            f = File(dir, "$base ($i)$ext")
            i++
        }
        return f
    }

    companion object {
        private const val DOUBT = "doute"
        private const val MOVE_KEPT_FREE = 16L * 1024 * 1024

        /** TM-11: a port lost for this long is given up, and the server told. */
        private const val LOST_PORT_WAIT = 600_000L

        /** AE-1: a source entry lives five hours in Kad. */
        private const val DIRECT_LIFE = 5 * 3_600_000L
        /** Folders that may hold downloads of ours, one a line. */
        const val FOLDERS_FILE = "dossiers-precedents.txt"

        /** Waits before each new try after a write error, the last one for all that follow. */
        private val WRITE_RETRY_MS = longArrayOf(30_000, 60_000, 2 * 60_000, 5 * 60_000, 10 * 60_000, 30 * 60_000)
        private const val WRITE_ERROR_FORGOTTEN_MS = 10 * 60_000L

        /** The first server login waits this long at most for the router's ports (CX-7). */
        const val PORTS_WAIT_MS = 8_000L

        /** CX-41: waits for kept ports our previous run may still hold, before moving them. */
        private const val KEPT_PORT_WAITS = 3
        private const val KEPT_PORT_WAITS_AFTER_STOP = 10
        private const val RECENT_STOP_MS = 10_000L
        private const val KEPT_PORT_WAIT_MS = 500L

        /** CX-32: shortest time between two re-openings after a box restart. */
        private const val RESTART_REMAP_GAP_MS = 30_000L

        /** CX-35: waits between the tries of a box that did not open every port; the last one repeats. */
        val PORT_RETRY_DELAYS_MS = longArrayOf(5_000, 30_000, 120_000, 600_000, 1_800_000)

        /** « 5 s », « 2 min », for the notes. */
        internal fun shortDelay(ms: Long): String = if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min"
        /** Engine ticks (200 ms each) after the start at which a silent Kad gets the nodes.dat contacts (20 s, CX-13). */
        const val KAD_FALLBACK_TICK = 100
        const val CHRONO_START = "eMule · démarrage"
        const val CHRONO_NETWORK = "eMule · changement de réseau"

        /** Every address of every interface that is up (the JVM's view; the app may give Android's). */
        fun interfaceAddresses(): Set<InetAddress> = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
                .flatMap { it.inetAddresses.toList() }.map { a -> if (a is java.net.Inet6Address && a.scopeId != 0) InetAddress.getByAddress(a.address) else a }.toSet()
        }.getOrDefault(emptySet())

        const val NODES_URL = "https://upd.emule-security.org/nodes.dat"
        /**
         * Where Kad finds contacts when it has none (eMule sources report, 9 Dec. 2026):
         * eMule Security (updated almost daily, aMule's default), then Emule-Mods.it (by hand,
         * older, but a few live contacts are enough to join Kad), then the emule_helper project's
         * copy on GitHub (May 2023: 8 of its 175 contacts still answered a Kad ping on
         * 31 Dec. 2026; last resort, always reachable).
         */
        val DEFAULT_NODES_URLS = listOf(
            NODES_URL,
            "http://upd.emule-security.org/nodes.dat",
            "https://emulemods.altervista.org/download/nodes.dat",
            "https://raw.githubusercontent.com/chenjia404/emule_helper/master/config/nodes.dat",
        )

        /**
         * Former defaults that never give a nodes.dat, taken out of saved lists once:
         * nodes-dat.com answers this address with its HTML page (the file needs a "trace"
         * value that changes), checked on 9 Dec. 2026. It can still be imported by hand.
         */
        val RETIRED_NODES_URLS = listOf("http://www.nodes-dat.com/dl.php?load=nodes")

        /** A saved list of nodes.dat addresses with the new defaults added once and the retired ones gone. */
        fun withNewNodesDefaults(saved: List<String>, offered: List<String>): List<String> {
            val out = saved.filterNot { it in RETIRED_NODES_URLS }.toMutableList()
            for (u in DEFAULT_NODES_URLS) if (u !in offered && u !in out) out += u
            return out
        }
        /** Sources taken from one link; eMule caps a link's source list too. */
        const val MAX_LINK_SOURCES = 100
        /** A background directory search is skipped when the last one is younger (VF-23). */
        const val DIRECTORY_FRESH_MS = 10 * 60_000L
        private const val KAD_SEARCH_WAIT = 40_000L

        /** RS-1: a secondary server's answer is waited for this long (the primary one's: 25 s). */
        const val SECONDARY_ANSWER_MS = 15_000L

        /** RS-5: a Kad search still answering is listened to up to this, in all. */
        const val KAD_SEARCH_MAX = KadWait.MAX_MS

        /** RS-1: two searches on one secondary server are at least this far apart (the official client's pace). */
        const val SERVER_SEARCH_GAP_MS = 10_000L

        const val GLOBAL_SEARCH_WAIT = 20_000L

        /** RS-76: the connected server's answer to a harvest search. */
        const val HARVEST_SERVER_WAIT = 25_000L

        /** RS-76: the TCP harvest waits this long after the user's last server page. */
        const val HARVEST_AFTER_USER_MS = 30 * 60_000L


        /** RS-78: the file name a Kad note carries (TAG_FILENAME), null when it has none. */
        fun noteName(e: KadSearchEntry): String? =
            e.info.firstOrNull { it.id == org.dkf.jed2k.protocol.tag.Tag.TAG_FILENAME }?.asStringValue()?.let { KadNote.fixUtf8(it) }?.takeIf { it.isNotBlank() }
        const val SEARCH_WAIT_START = 15_000L
        /** Files a storing node sends per keyword request (eMule, aMule): the step of the start position. */
        const val KAD_PAGE = 300
        const val SEARCH_WAIT_SERVER = 30_000L

        /** eD2k file type from the extension, as eMule publishes it. */
        fun fileType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "avi", "mkv", "mp4", "m4v", "mov", "wmv", "webm", "mpg", "mpeg", "ts", "flv", "rm", "rmvb", "ogm", "divx", "vob" -> "Video"
            "mp3", "ogg", "opus", "flac", "aac", "m4a", "wma", "wav", "ape" -> "Audio"
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "tif", "tiff", "heic" -> "Image"
            "exe", "msi", "apk", "dmg", "deb", "rpm", "appimage" -> "Pro"
            "pdf", "doc", "docx", "odt", "txt", "epub", "mobi", "rtf", "xls", "xlsx", "ppt", "pptx", "cbr", "cbz" -> "Doc"
            "zip", "rar", "7z", "gz", "bz2", "xz", "tar", "ace", "arj" -> "Arc"
            "iso", "bin", "cue", "nrg", "img", "mdf", "mds" -> "Iso"
            else -> ""
        }

        /**
         * What a Kad keyword search sends: one keyword and the full expression. [variant]: the
         * word of the query this keyword is the other spelling of (RS-6), null for a word of the query.
         */
        class KadPlan(val keyword: String, val expression: SearchRequest?, val variant: String? = null)

        /**
         * RS-2, RS-6: the Kad searches of one query: its longest word first (the search of before),
         * then its other words (3 in all), then the other spelling of each, whose expression has
         * that spelling too (the storing nodes match the words of the expression as they are).
         */
        fun kadPlans(q: SearchQuery, t: SearchTuning, accented: (String) -> String?): List<KadPlan> {
            val base = kadQuery(q) ?: return emptyList()
            if (!t.everyKeyword && !t.accentVariants) return listOf(base)
            // the words as typed (kadQuery's are without accents, and Kad hashes the word as published)
            val required = fr.lillite.partage.core.SearchExpr.requiredTerms(q.expr).toSet()
            val typed = KadPublisher.words(q.plainText).filter { required.isEmpty() || fr.lillite.partage.core.normalize(it) in required }
            val words = if (t.everyKeyword) SearchTuning.kadWords(typed.joinToString(" "), every = true) else emptyList()
            // the search of before always first, never cut (the gains are counted against it)
            val plans = arrayListOf(base)
            for (w in words) {
                if (w == base.keyword) continue
                // a typed accented word whose plain spelling is the search of before is its other spelling
                val spelling = base.keyword.takeIf { fr.lillite.partage.core.normalize(w) == it }
                plans += KadPlan(w, base.expression, variant = spelling)
            }
            if (t.accentVariants) addSpellings(q, base, (listOf(base.keyword) + words).distinct(), plans, accented)
            return plans.take(SearchTuning.MAX_KAD_PLANS)
        }

        /**
         * RS-189: the Kad searches that go further than [kadPlans] for [q]: without [word], its words and
         * their spellings (the longest first, asked again with more patience); with one, that keyword
         * and the whole search as its expression.
         */
        fun furtherPlans(q: SearchQuery, word: String?, accented: (String) -> String?): List<KadPlan> = when {
            word == null -> kadPlans(q, SearchTuning.ALL, accented)
            KadPublisher.words(word).none { it == word.lowercase() } -> emptyList()
            else -> listOf(KadPlan(word.lowercase(), kadQuery(q)?.expression))
        }

        /** RS-6: the other spelling of each of [words] not looked up yet, its expression with that spelling. */
        private fun addSpellings(q: SearchQuery, base: KadPlan, words: List<String>, plans: MutableList<KadPlan>, accented: (String) -> String?) {
            val variants = words.mapNotNull { w -> SearchTuning.accentVariant(w, accented)?.let { w to it } }
            for ((w, v) in variants) {
                if (plans.any { it.keyword == v }) continue
                // the whole word only: « ete » in « ete complete » leaves « complete » as typed
                val text = q.text.replace(Regex("""(?<![\p{L}\p{N}])""" + Regex.escape(w) + """(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE), Regex.escapeReplacement(v))
                plans += KadPlan(v, kadQuery(q.copy(text = text))?.expression ?: base.expression, variant = w)
            }
        }

        fun kadQuery(q: SearchQuery): KadPlan? {
            // Kad looks up one word: the longest of those every result must hold (with OR, of any branch;
            // the expression sent along and our own check keep only real matches)
            val required = fr.lillite.partage.core.SearchExpr.requiredTerms(q.expr).joinToString(" ")
            val keyword = KadPublisher.words(required.ifBlank { q.plainText }).maxByOrNull { it.toByteArray(Charsets.UTF_8).size } ?: return null
            val type = when (q.category) {
                Category.ALL -> ""
                // Kad publishes archives and disc images as "Pro" (eMule): filtered again on the extension here.
                Category.ARCHIVE, Category.PROGRAM -> "Pro"
                else -> ed2kType(q.category)
            }
            val expr = runCatching {
                SearchRequest.makeRequest(q.minSize ?: 0, q.maxSize ?: 0, q.minSources, q.minComplete, type, q.extension ?: "", q.codec ?: "", q.minDuration, q.minBitrate, q.text)
            }.getOrNull()
            return KadPlan(keyword, expr)
        }

        /** Our own check of a Kad answer: every word, the type, the extension and the sizes. */
        fun kadMatches(q: SearchQuery, fileName: String, size: Long): Boolean {
            val name = fr.lillite.partage.core.normalize(fileName)
            if (!q.expr.matches(name)) return false
            q.minSize?.let { if (size < it) return false }
            q.maxSize?.let { if (it > 0 && size > it) return false }
            q.extension?.takeIf { it.isNotBlank() }?.let { ext ->
                if (!fileName.substringAfterLast('.', "").equals(ext.trimStart('.'), ignoreCase = true)) return false
            }
            val t = fileType(fileName)
            return when (q.category) {
                Category.ALL -> true
                Category.ARCHIVE -> t == "Arc" || t == "Iso"
                else -> t == ed2kType(q.category)
            }
        }

        fun traversalKind(cls: String) = when (cls) {
            "FindKeywords", "SearchKeywords" -> "Mots-clés"
            "FindSources", "SearchSources" -> "Sources"
            "FindNotes", "SearchNotes" -> "Notes"
            "FindPublish", "Publish" -> "Publication"
            "FindBuddy" -> "Buddy"
            "Bootstrap" -> "Amorçage"
            "Refresh" -> "Rafraîchissement"
            else -> cls
        }

        private fun shortKey(hex: String) = if (hex.length > 12) hex.take(12) + "…" else hex

        /** The server request: eMule's « related:: » search, or the text with every filter. */
        fun isRelated(text: String) = text.trim().startsWith("related::", ignoreCase = true)

        /** Text of a related search (ED-23): servers answer with files often downloaded together. */
        fun relatedQuery(md4: String) = "related::" + md4.lowercase()

        fun serverRequest(q: SearchQuery): SearchRequest {
            q.text.trim().takeIf { it.startsWith("related::", ignoreCase = true) }?.let { t ->
                val hex = t.substringAfter("::").trim()
                return SearchRequest.makeRelatedSearchRequest(Hash.fromString(hex.uppercase()))
            }
            return SearchRequest.makeRequest(
                q.minSize ?: 0, q.maxSize ?: 0, q.minSources, q.minComplete,
                ed2kType(q.category), q.extension ?: "", q.codec ?: "", q.minDuration, q.minBitrate, q.text,
            )
        }

        data class HashTarget(val md4: String, val name: String?, val size: Long?)

        private val MD4 = Regex("^(?:ed2k:)?([0-9a-fA-F]{32})$")

        /** An ed2k file link or a bare MD4 (32 hex digits) typed in the search box. */
        fun hashTarget(text: String): HashTarget? {
            val t = text.trim()
            (Links.parse(t) as? fr.lillite.partage.core.ParsedLink.Ed2kFile)?.let { return HashTarget(it.hash.hex.lowercase(), it.name, it.size) }
            return MD4.find(t)?.let { HashTarget(it.groupValues[1].lowercase(), null, null) }
        }

        fun ed2kType(c: Category) = when (c) {
            Category.ALL -> ""
            Category.VIDEO -> "Video"
            Category.AUDIO -> "Audio"
            Category.DOCUMENT -> "Doc"
            Category.ARCHIVE -> "Arc"
            Category.PROGRAM -> "Pro"
            Category.IMAGE -> "Image"
        }

        fun hit(e: SearchEntry, network: NetworkId, origin: String): SearchHit {
            val hex = e.hash.toString().lowercase()
            val raw = e.fileName ?: "fichier"
            val name = Links.safeName(if (network == NetworkId.KAD) KadNote.fixUtf8(raw) else raw)
            return SearchHit(
                title = name,
                size = e.fileSize,
                link = Links.ed2kLink(name, e.fileSize, hex),
                network = network,
                origin = origin,
                id = ContentId.Ed2kHash(hex),
                sources = e.sources,
                completeSources = e.completeSources,
                meta = meta(e),
            )
        }

        private fun meta(e: SearchEntry): fr.lillite.partage.core.FileMeta? {
            val codec = runCatching { e.mediaCodec }.getOrNull()?.takeIf { it.isNotBlank() }
            val length = runCatching { e.mediaLength }.getOrDefault(0)
            val bitrate = runCatching { e.mediaBitrate }.getOrDefault(0)
            val rating = runCatching { e.fileRating }.getOrDefault(0)
            val aich = runCatching { e.aichHash }.getOrNull()
            if (codec == null && length <= 0 && bitrate <= 0 && rating <= 0 && aich == null) return null
            return fr.lillite.partage.core.FileMeta(codec, length.coerceAtLeast(0), bitrate.coerceAtLeast(0), rating, aich)
        }
    }
}

private const val TAG = "eMule"

/** eMule's own limit (256 GiB). */
private const val MAX_FILE_SIZE = 0x4000000000L

/** Longest wait for the downloads to be back after a start. */
private const val RESTORE_WAIT_MS = 60_000L

/** Below this free space with downloads running, the user is warned. */
private const val LOW_DISK = 2L * 1024 * 1024 * 1024

/** A server lost longer than this is told to the user (1 min). */
private const val SERVER_LOST_GRACE = 60_000L
