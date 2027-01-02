package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.I2pCatalogue
import fr.lillite.partage.bittorrent.i2p.I2pDhtService
import fr.lillite.partage.bittorrent.i2p.I2pUdpTracker
import fr.lillite.partage.bittorrent.i2p.I2pUdpTrackers
import fr.lillite.partage.bittorrent.importer.ImportLayout
import fr.lillite.partage.bittorrent.importer.ImportedTorrent
import fr.lillite.partage.bittorrent.importer.QbtBackup
import fr.lillite.partage.bittorrent.mutable.Bep44
import fr.lillite.partage.bittorrent.mutable.FolderLook
import fr.lillite.partage.bittorrent.mutable.KeepAnswer
import fr.lillite.partage.bittorrent.mutable.KeepResult
import fr.lillite.partage.bittorrent.mutable.MutableFolder
import fr.lillite.partage.bittorrent.mutable.MutableFolders
import fr.lillite.partage.bittorrent.mutable.MutableHost
import fr.lillite.partage.bittorrent.mutable.MutableKeeper
import fr.lillite.partage.bittorrent.mutable.MutableLink
import fr.lillite.partage.bittorrent.mutable.MutablePublication
import fr.lillite.partage.bittorrent.mutable.MutablePublications
import fr.lillite.partage.bittorrent.mutable.MutableRead
import fr.lillite.partage.bittorrent.mutable.MutableTorrents
import fr.lillite.partage.bittorrent.mutable.MutableValue
import fr.lillite.partage.bittorrent.mutable.SignedItem
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.TMP_PREFIX
import fr.lillite.partage.core.files.TMP_SUFFIX
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.media.NextUp
import fr.lillite.partage.core.net.NetGuard
import fr.lillite.partage.core.net.OutsideState
import fr.lillite.partage.core.net.OutsideWays
import fr.lillite.partage.core.net.SecondPath
import fr.lillite.partage.core.readUpTo
import fr.lillite.partage.core.trackers.FamilyChoice
import fr.lillite.partage.core.trackers.NetworkContext
import fr.lillite.partage.core.trackers.TrackerUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.libtorrent4j.AlertListener
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TrackerErrorAlert
import org.libtorrent4j.alerts.TrackerReplyAlert
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.session_handle
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_handle
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * BitTorrent engine. Keeps the DHT routing table and every torrent's resume data
 * on disk, so a restart resumes at once without re-checking or re-bootstrapping.
 */
class TorrentEngine(
    private val dataDir: File,
    downloadDir: File,
    settings: BtSettings = BtSettings(),
    /** DG-39: who may sign the certificate of an HTTPS tracker or web seed; changed only by tests. */
    private val authorities: () -> List<java.security.cert.X509Certificate> = CaCertificates::system,
    /** TM-11: STUN servers and outside test, null: the port is never opened without the box. */
    outsideWays: OutsideWays? = null,
) : TransferEngine {
    /** Default folder of new torrents; torrents already added keep theirs. */
    @Volatile var downloadDir: File = downloadDir

    override val network = NetworkId.BITTORRENT

    private val session = SessionManager(false)
    /** A failure in background work is logged and reported, never allowed to take the whole app down. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + fr.lillite.partage.core.BackgroundErrors.handler(TAG))
    private var ticker: Job? = null
    private val resumeDir = File(dataDir, "resume").apply { mkdirs() }
    /** Original .torrent files, kept as they came for export. */
    private val torrentsDir = File(dataDir, "torrents").apply { mkdirs() }
    private val stateFile = File(dataDir, "session.state")
    private val errors = ConcurrentHashMap<String, String>()
    /** The ids of [errors] that come from libtorrent: gone from the list as soon as it reports none. */
    private val torrentErrors = ConcurrentHashMap.newKeySet<String>()
    private val rechecked = ConcurrentHashMap.newKeySet<String>()
    /** Downloads held in upload mode because their disk is almost full (they keep seeding). */
    private val heldForSpace = ConcurrentHashMap.newKeySet<String>()
    // Upload mode is kept in the resume data: the held list is kept too, so that a torrent held
    // when the app stopped is released once space comes back after a restart.
    private val heldFile = File(dataDir, "suspendus-espace.txt").also { f ->
        runCatching { if (f.isFile) f.readLines().filter { it.isNotBlank() }.forEach { heldForSpace += it.trim() } }
    }
    private fun saveHeld() {
        runCatching { heldFile.writeTextAtomically(heldForSpace.joinToString("\n")) }.onFailure { Journal.w(TAG, "Liste des téléchargements suspendus non enregistrée", it) }
    }
    private val _lowSpace = MutableStateFlow(false)
    /** True while downloads are held because free space is under the threshold. */
    val lowSpace: StateFlow<Boolean> = _lowSpace.asStateFlow()
    private val lastBoost = ConcurrentHashMap<String, Long>()
    private val boosted = ConcurrentHashMap.newKeySet<String>()
    /** Public trackers added to a magnet whose file list was still unknown (taken back if it turns out private). */
    private val fallbackAdded = ConcurrentHashMap<String, List<String>>()
    /** Every working public tracker (catalogue checked each day by our robot), for public torrents only. */
    internal val publicTrackers = PublicTrackers(dataDir) { settings.sideProxy() }
    /** The user's own list ([BtSettings.fallbackTrackersUrl]), added like the catalogue. */
    @Volatile private var personalTrackers: List<String> = emptyList()
    /** Torrents being restored at start: their public trackers are added by [trackerLoop], spread out. */
    private val restoring = ConcurrentHashMap.newKeySet<String>()
    private var trackerJob: Job? = null
    private var fullScrapeJob: Job? = null
    @Volatile var settings: BtSettings = settings
        private set

    /** Port actually used this session (differs from the setting when it is 0 or random). */
    @Volatile private var sessionPort: Int = 0
        set(v) {
            if (field != 0 && field != v) leftPorts += field
            field = v
        }

    /**
     * Ports this start listened on before the current one (the VPN's, the user's…). A late « listen
     * succeeded » for one of them is not libtorrent falling back from ours: never adopted nor kept.
     */
    private val leftPorts = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /**
     * A port libtorrent says it listens on is taken as ours: a fallback of ours, never a port we
     * left nor libtorrent's fallback of one (the next ports, max_retry_port_bind).
     */
    internal fun adoptsListenPort(port: Int): Boolean {
        val known = port <= 0 || port == sessionPort || port in leftPorts
        if (known || !portIsOurs()) return false
        val retries = settings.maxRetryPortBind.coerceIn(0, 1000)
        val nextToOurs = port - sessionPort in 1..retries
        return nextToOurs || leftPorts.none { port - it in 1..retries }
    }

    /**
     * Port drawn for the « 0 = au hasard » setting, kept from one start to the next as qBittorrent
     * does (CX-11): trackers, the DHT and known peers still have our address after a restart, and
     * the box keeps one mapping. « Port aléatoire à chaque démarrage » still draws a new one each time.
     */
    private val portFile = File(dataDir, "port-ecoute")

    /**
     * CX-22/23: speed each peer gave for each public torrent (10 000 entries at most), so that the
     * fastest of last time are contacted first when the torrent comes back. Never for a private one.
     */
    internal val peerSpeeds = fr.lillite.partage.core.net.PeerSpeedMemory(File(dataDir, "vitesses-pairs.tsv"))

    /** Connections asked to peers remembered as fast (tests, journal). */
    @Volatile internal var rememberedConnects = 0
        private set
    @Volatile private var portFromMemory = false

    internal fun startPort(): Int {
        portFromMemory = false
        return when {
            settings.randomPortOnStart -> randomPort()
            settings.listenPort != 0 -> settings.listenPort
            else -> rememberedPort()?.also { portFromMemory = true } ?: randomPort().also { rememberPort(it) }
        }
    }

    /** CX-61: the other networks' ports (eMule, I2P, web interface…), never drawn for BitTorrent; set by the app. */
    @Volatile var otherNetworksPorts: () -> Set<Int> = { emptySet() }

    /**
     * CX-61: a new port of [RANDOM_PORT_FIRST]..[RANDOM_PORT_LAST], out of the phone's dynamic range
     * (its outgoing connections would take it), free on the phone and not another network's.
     */
    private fun randomPort() = fr.lillite.partage.core.net.PortDraw.draw(
        RANDOM_PORT_FIRST..RANDOM_PORT_LAST,
        runCatching { otherNetworksPorts() }.getOrDefault(emptySet()),
    )

    private fun rememberedPort(): Int? = runCatching {
        portFile.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.takeIf { it in RANDOM_PORT_FIRST..RANDOM_PORT_LAST }
    }.getOrNull()

    private fun rememberPort(port: Int) {
        runCatching { portFile.writeTextAtomically(port.toString()) }.onFailure { Journal.w(TAG, "Port d'écoute non mémorisé", it) }
    }

    /** Starts of the session, so work queued for one start never touches the next (CX-11). */
    @Volatile private var startGen = 0

    /** The port comes from the « 0 » setting: drawn by us, so we may draw or adopt another one. */
    private fun portIsOurs() = settings.listenPort == 0 && !settings.randomPortOnStart

    /**
     * libtorrent listens on the next ports by itself when ours is taken (max_retry_port_bind,
     * listen_system_port_fallback): the port it really got is adopted and kept, so the screens, the
     * port mapping and the next start all use the port peers can reach (CX-11).
     */
    private fun onListenSucceeded(a: org.libtorrent4j.alerts.ListenSucceededAlert) {
        if (runCatching { a.socketType() }.getOrNull() != org.libtorrent4j.alerts.SocketType.TCP) return
        val port = runCatching { a.port() }.getOrDefault(0)
        if (!adoptsListenPort(port)) return
        val gen = startGen
        scope.launch {
            synchronized(sessionLock) {
                val stale = gen != startGen || !session.isRunning
                if (stale || !adoptsListenPort(port)) return@synchronized
                Journal.i(TAG, "Port $sessionPort occupé : libtorrent écoute sur $port, gardé pour les prochains démarrages")
                if (port in RANDOM_PORT_FIRST..RANDOM_PORT_LAST) rememberPort(port)
                sessionPort = port
            }
        }
    }

    /**
     * Every port libtorrent tried is taken (address in use only, never another error such as an
     * IPv6 socket a device cannot open): a new port is drawn and kept, once per start, so the
     * session never stays deaf. A port chosen by the user is left as it is.
     */
    private fun onListenFailed(a: org.libtorrent4j.alerts.ListenFailedAlert) {
        // DG-46: not a listen at all, AlertJournal already says it has no effect
        if (isRouteListingRefused(runCatching { a.message() }.getOrDefault(""))) return
        val port = runCatching { a.port() }.getOrDefault(-1)
        val err = runCatching { a.error() }.getOrNull()
        Journal.w(TAG, "Écoute impossible sur le port $port : ${err?.message ?: "?"}")
        val inUse = err != null && (err.value == EADDRINUSE || err.message.contains("in use", ignoreCase = true))
        val ours = portIsOurs() && port == sessionPort
        if (!inUse || !ours || portRedrawn) return
        portRedrawn = true
        val gen = startGen
        scope.launch {
            synchronized(sessionLock) {
                if (gen != startGen || !session.isRunning || !portIsOurs()) return@synchronized
                val p = randomPort()
                rememberPort(p)
                portFromMemory = false
                sessionPort = p
                session.applySettings(effectivePack())
                Journal.i(TAG, "Port gardé occupé : nouveau port $p, mémorisé")
            }
        }
    }
    @Volatile private var portRedrawn = false
    /** The DHT table was saved once it reached [DHT_EARLY_SAVE_NODES] in this run (CX-17). */
    @Volatile private var dhtSavedEarly = false
    /** Network changes that asked libtorrent to map the ports again (test hook, CX-5). */
    @Volatile internal var reopenedWithMapping = 0
        private set
    /** Threshold of [DHT_EARLY_SAVE_NODES], lowered by tests that have no DHT around. */
    @Volatile internal var dhtEarlySaveNodes = DHT_EARLY_SAVE_NODES
    @Volatile internal var dhtEarlySaves = 0
        private set

    /** RS-38: host names that did not resolve at the previous start ([DhtBootstrap.recordOf]). */
    private val bootstrapRecordFile = File(dataDir, "dht-amorcage-muets.txt")
    /** RS-38: those host names, read once per start: the start list stays the same during a run. */
    @Volatile private var bootstrapDead: Set<String> = emptySet()

    private val _bootstrapPlan = MutableStateFlow(DhtBootstrap.planFor(settings, emptySet()))

    /**
     * RS-38: the bootstrap nodes of this run, those skipped (kept in the list) and those added from
     * the catalogue; follows the settings ([apply]).
     */
    val bootstrapPlan: StateFlow<DhtBootstrap.Plan> = _bootstrapPlan.asStateFlow()

    /** RS-38: the plan from the settings and the record, the record ignored where it cannot be refreshed ([DhtBootstrap.planFor]). */
    private fun refreshBootstrapPlan() { _bootstrapPlan.value = DhtBootstrap.planFor(settings, bootstrapDead) }

    /** RS-38: reads the record of the previous start, once per start, and says what this start skips and adds. */
    private fun loadBootstrapRecord() {
        bootstrapDead = runCatching { if (bootstrapRecordFile.isFile) DhtBootstrap.parseRecord(bootstrapRecordFile.readText()) else emptySet() }.getOrDefault(emptySet())
        refreshBootstrapPlan()
        val p = _bootstrapPlan.value
        if (p.skipped.isEmpty() && p.added.isEmpty()) return
        Journal.i(TAG, "Nœuds d'amorçage : ${p.skipped.size} muet(s) sauté(s) (${p.skipped.joinToString()}), gardés dans la liste ; ${p.added.size} ajouté(s) du catalogue")
    }

    /** RS-38: what the check at start found ([DhtRoutersCheck.run]), used from the next start on; never beside a proxy, I2P or the anonymous mode. */
    fun recordBootstrapCheck(r: DhtRoutersCheck.Result) {
        if (!DhtRoutersCheck.allowed(settings)) return
        val text = DhtBootstrap.recordOf(r) ?: return
        runCatching { bootstrapRecordFile.writeTextAtomically(text) }.onFailure { Journal.w(TAG, "Nœuds d'amorçage muets non enregistrés : ${it.message}") }
    }

    private val _dhtHundredNodes = MutableStateFlow(DhtBootstrap.HundredNodes())

    /**
     * Time from the session start to 100 DHT nodes in the routing table, and whether the session
     * started from a saved table (measure of RS-38: a start that skips mute bootstrap nodes should
     * get there sooner). Reset by [stop].
     */
    val dhtHundredNodes: StateFlow<DhtBootstrap.HundredNodes> = _dhtHundredNodes.asStateFlow()

    /** RS-22: the lower DHT storage limits sent while the stored peers pass [DhtStorageGuard.budget], null otherwise. */
    @Volatile private var dhtStorageLimits: DhtStorageGuard.Limits? = null

    /** RS-22: whether [DhtStorageGuard] holds the DHT storage limits down now. */
    val dhtStorageGuarded: Boolean get() = dhtStorageLimits != null

    /** RS-22: reads the stored DHT peers (`dht.dht_peers`, posted every 2 s) and lowers or restores the limits. */
    private fun dhtStorageWatch() {
        if (!settings.dht && dhtStorageLimits == null) return
        val peers = insights.counters.value["dht.dht_peers"] ?: return
        val budget = DhtStorageGuard.budget()
        val was = dhtStorageLimits != null
        val on = DhtStorageGuard.guarded(was, peers, budget)
        if (on == was) return
        dhtStorageLimits = if (on) DhtStorageGuard.limits(budget) else null
        val l = dhtStorageLimits
        if (l != null) {
            Journal.i(TAG, "DHT : $peers pairs stockés pour les autres nœuds (budget $budget), limites abaissées à ${l.torrents} torrents et ${l.peers} pairs par torrent")
        } else {
            Journal.i(TAG, "DHT : $peers pairs stockés pour les autres nœuds, limites réglées rétablies")
        }
        session.applySettings(effectivePack())
    }

    /** Port libtorrent listens on (TCP and UDP, IPv4 and IPv6), or 0 while stopped. */
    val listenPort: Int get() = if (session.isRunning) sessionPort else 0

    /** The session runs (lot 3a: the watched folders wait for it). */
    val isRunning: Boolean get() = session.isRunning

    private val _status = MutableStateFlow(EngineStatus(false, "BitTorrent arrêté"))
    override val status: StateFlow<EngineStatus> = _status.asStateFlow()
    val meta = MetaStore(File(dataDir, "meta.json"))
    /** Every torrent ever added, kept after removal, with a copy of its .torrent (maintainer's rule, 9 Dec.). */
    val history = TorrentHistory(File(dataDir, "historique-bt.json"), File(dataDir, "historique"))
    private val _torrents = MutableStateFlow<List<BtTorrent>>(emptyList())
    /** Detailed list for the BitTorrent screens. */
    val torrents: StateFlow<List<BtTorrent>> = _torrents.asStateFlow()
    private val _transfers = MutableStateFlow<List<TransferInfo>>(emptyList())
    override val transfers: StateFlow<List<TransferInfo>> = _transfers.asStateFlow()

    private val statsFile = File(dataDir, "stats.json")
    private val statsJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    /** All-time totals from earlier sessions; this session's totals are added on top. */
    @Volatile private var statsBase = BtStats()
    private val _stats = MutableStateFlow(BtStats())
    val stats: StateFlow<BtStats> = _stats.asStateFlow()

    private val ipFilterFile = File(dataDir, "ipfilter.txt")
    private val bansFile = File(dataDir, "bans.txt")
    @Volatile private var ipRanges: List<IpRange>? = null

    /** Called (off the alert thread) with a torrent's id each time it finishes downloading. */
    @Volatile var onTorrentFinished: ((String) -> Boolean)? = null

    /** Whether the alternative ("turtle") limits are in force right now. */
    @Volatile private var altActive = false

    /** Every useful alert to the log, by category, and the session counters once a minute (diagnostics only). */
    private val alertJournal = AlertJournal { _torrents.value.isNotEmpty() }

    /** Counters, DHT, listen sockets, port openings and torrent errors, for the BitTorrent tab (lot 1a). */
    val insights = BtInsights()

    /** Each torrent's own log and rates (lot 1b, LB-12, LB-13), kept while the app runs. */
    val torrentLog = TorrentLog()
    val torrentRates = TorrentRates()
    private val recentRate = RecentRate()
    private val torrentLogListener = TorrentLogListener(torrentLog)

    /** CF-82: the public addresses (IPv4, IPv6) the other BitTorrent clients report seeing. */
    val externalIps: Collection<String> get() = alertJournal.externalIps.values

    /** The VPN came or went: the addresses learnt before are forgotten (no false « leak »). */
    fun forgetExternalIps() = alertJournal.forgetExternalIps()

    /**
     * LH-14, LH-15: the tunnels of the Tribler network, set by the app while its Tribler node runs them;
     * null: no anonymous torrent can run (they wait, never in the clear).
     */
    @Volatile var anonymousTunnels: AnonymousTunnels? = null
        set(value) {
            // new tunnels (the Tribler node restarted): every hidden swarm is joined again on them
            if (value !== field) joinedSwarms.clear()
            field = value
        }

    /** LH-14: the anonymous torrents and their own sessions, behind the tunnels' SOCKS5 servers. */
    private val anonymous by lazy { AnonymousSessions(dataDir, listener) }

    /** LH-14: anonymous sessions counted by the last [effectivePack] (their share of the rates). */
    @Volatile private var anonymousSessionsSeen = 0

    /** LH-15: the hidden-service swarms joined, id to its v1 hash and « seeding » (joined again when it starts or stops seeding). */
    private val joinedSwarms = ConcurrentHashMap<String, Pair<String, Boolean>>()

    /**
     * LH-14: relays of a torrent being added: the add's own choice, else « Nouveaux torrents anonymes »
     * (never for a private torrent, which the setting leaves in the clear).
     */
    private fun hopsFor(atp: add_torrent_params, opts: AddOptions): Int {
        opts.anonymousHops?.let { return it.coerceIn(0, AnonymousSessions.HOPS.last) }
        val tunnels = settings.tribler && settings.triblerTunnels
        return if (settings.triblerAnonymousByDefault && tunnels && !isPrivate(atp)) settings.triblerHops.coerceIn(AnonymousSessions.HOPS) else 0
    }

    /** LH-14: whether torrent [id] goes through the tunnels (added or waiting for them). */
    fun isAnonymous(id: String) = anonymous.isAnonymous(id)

    /** LH-17: anonymous torrents waiting for their tunnels, and the rates of the anonymous sessions. */
    fun anonymousWaiting(): Set<String> = anonymous.waiting()

    fun anonymousRates(): Pair<Long, Long> = synchronized(sessionLock) { anonymous.rates() }

    /** LH-15: a hidden seeder of [infohash] reached by an end-to-end circuit: dialled at its virtual address, through the SOCKS5 server. */
    fun addHiddenSeeder(infohash: ByteArray, ip: String, port: Int) {
        val v1 = infohash.joinToString("") { "%02x".format(it) }
        synchronized(sessionLock) {
            val h = anonymous.all().firstOrNull { runCatching { it.swig().info_hashes().let { x -> x.has_v1() && x.getV1().to_hex() == v1 } }.getOrDefault(false) } ?: return
            runCatching {
                peerFinds.found(idOf(h), PeerFinds.address(ip, port), PeerOrigin.TRIBLER)
                h.swig().connect_peer(org.libtorrent4j.TcpEndpoint(ip, port).swig())
            }
        }
    }

    /** LH-15: each anonymous torrent is in its hidden-service swarm, as a seeder once complete (Tribler's safe seeding). */
    private fun syncSwarms() {
        val t = anonymousTunnels ?: return
        val seen = HashSet<String>()
        anonymous.all().forEach { h ->
            val id = idOf(h)
            val hashes = h.swig().info_hashes()
            if (!hashes.has_v1() || isTemporary(h)) return@forEach
            seen += id
            val st = h.status()
            if (st.flags().and_(TorrentFlags.PAUSED).non_zero()) {
                // a paused torrent leaves its swarm: nothing announced for it meanwhile
                seen.remove(id)
                return@forEach
            }
            val seeding = st.isSeeding
            val v1 = hashes.getV1().to_hex()
            if (joinedSwarms[id]?.second != seeding) {
                val ih = hexBytes(v1) ?: return@forEach
                // remembered only once the engine took it: a refusal is tried again at the next round
                if (runCatching { t.joinSwarm(ih, anonymous.hopsOf(id), seeding) }.getOrDefault(false)) joinedSwarms[id] = v1 to seeding
            }
        }
        (joinedSwarms.keys - seen).forEach { id ->
            // left with its v1 hash, the one it joined with (the id of a hybrid torrent is its v2)
            joinedSwarms.remove(id)?.let { (v1, _) -> hexBytes(v1)?.let { runCatching { t.leaveSwarm(it) } } }
        }
    }

    private val listener = object : AlertListener {
        override fun types() = intArrayOf(
            AlertType.ADD_TORRENT.swig(),
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.SAVE_RESUME_DATA_FAILED.swig(),
            AlertType.DHT_SAMPLE_INFOHASHES.swig(),
            AlertType.DHT_GET_PEERS.swig(),
            AlertType.DHT_ANNOUNCE.swig(),
            AlertType.DHT_STATS.swig(),
            AlertType.DHT_LIVE_NODES.swig(),
            AlertType.CACHE_FLUSHED.swig(),
            AlertType.TORRENT_ERROR.swig(),
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.TORRENT_REMOVED.swig(),
            AlertType.FILE_COMPLETED.swig(),
            AlertType.FILE_RENAMED.swig(),
            AlertType.FILE_RENAME_FAILED.swig(),
            AlertType.STORAGE_MOVED.swig(),
            AlertType.STORAGE_MOVED_FAILED.swig(),
            AlertType.TORRENT_CHECKED.swig(),
            AlertType.DHT_DIRECT_RESPONSE.swig(),
            AlertType.TRACKER_REPLY.swig(),
            AlertType.TRACKER_ERROR.swig(),
            AlertType.SESSION_STATS.swig(),
            AlertType.ALERTS_DROPPED.swig(),
            AlertType.LISTEN_FAILED.swig(),
            AlertType.LISTEN_SUCCEEDED.swig(),
            AlertType.HASH_FAILED.swig(),
        )

        override fun alert(alert: Alert<*>) {
            if (Journal.enabled(Journal.Level.DEBUG, "libtorrent") && !isNoisyAlert(alert) && !writtenByAlertJournal(alert.type().name)) {
                val said = runCatching { alert.message() }.getOrDefault("")
                // it starts with the torrent's name, and may hold those of its files
                Journal.d("libtorrent", "${alert.type()} · ${if (alert is org.libtorrent4j.alerts.TorrentAlert<*>) Journal.hidden(said) else said}")
            }
            // Resume data must be written even while closing; nothing else may touch native objects then.
            if (alert is SaveResumeDataAlert) {
                val id = runCatching { idOf(alert.handle()) }.getOrNull()
                queueResume(alert)
                id?.let { awaitingResume -= it }
                return
            }
            if (onIndexAlert(alert)) return
            if (alert is org.libtorrent4j.alerts.CacheFlushedAlert) { synchronized(alertLock) { if (!closing) onFlushed(alert) }; return }
            if (alert is org.libtorrent4j.alerts.ListenFailedAlert) { synchronized(alertLock) { if (!closing) onListenFailed(alert) }; return }
            if (alert is org.libtorrent4j.alerts.ListenSucceededAlert) { synchronized(alertLock) { if (!closing) onListenSucceeded(alert) }; return }
            if (alert is org.libtorrent4j.alerts.SaveResumeDataFailedAlert) { runCatching { awaitingResume -= idOf(alert.handle()) }; return }
            synchronized(alertLock) {
                if (closing) return
                runCatching { handleAlert(alert) }.onFailure {
                    if (isGoneTorrent(it)) Journal.debug(TAG) { "Alerte ${alert.type()} : torrent retiré entre-temps" }
                    else Journal.w(TAG, "Alerte ${alert.type()} non traitée", it)
                }
            }
        }

        private fun handleAlert(alert: Alert<*>) {
            when (alert) {
                // LF-15: a piece given by swarm merging and refused settles its pair (under the lock: never while closing)
                is org.libtorrent4j.alerts.HashFailedAlert -> mergeHashFailed(idOf(alert.handle()), alert.pieceIndex())

                is AddTorrentAlert -> {
                    val err = alert.error()
                    if (err.isError) { Journal.w(TAG, "Ajout refusé par libtorrent : ${err.message}"); return }
                    val h = alert.handle()
                    if (h.isValid && !isTemporary(h) && h.inSession()) {
                        if (topOfQueue.remove(idOf(h))) h.swig().queue_position_top()
                        applyPerTorrent(h)
                        if (h.torrentFile() != null) applyFirstLast(h)
                        // LC-4: back after a stop between its metadata and the end of its hold
                        if (h.torrentFile() != null && meta[idOf(h)].heldForPatterns) resumeHeld(h)
                        if (h.torrentFile() != null) indexOwnLater(h)
                        // a restored torrent gets them from trackerLoop, one every 2 s; a magnet once its file list is in
                        if (idOf(h) !in restoring) addPublicTrackers(h)
                        // LC-11: « stop at metadata » for a .torrent: it already has them
                        if (h.torrentFile() != null && meta[idOf(h)].stopCondition == StopCondition.METADATA) stopNow(h, idOf(h), "Arrêt demandé à la réception des métadonnées")
                        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                    }
                }
                is org.libtorrent4j.alerts.TorrentFinishedAlert -> {
                    val h = alert.handle()
                    if (!h.isValid || isTemporary(h)) return
                    val id = idOf(h)
                    // LC-4: a magnet held at « download nothing » is « finished » with nothing wanted, and
                    // that alert may only be read after the hold ended: only a torrent finished now counts
                    if (isHeld(h, id) || !h.status().isFinished) return
                    // its end was already run after the hold (late alert of the same completion)
                    if (!finishSeen.add(id) && endedByRelease.remove(id)) return
                    // LC-8: the end action is for a download seen running in this run, once (not a restart nor a recheck)
                    history.recordFinished(id)
                    // One check per completion: the finished alert comes again when that check ends.
                    if (settings.recheckOnCompletion && ownsItsFiles(id) && rechecked.add(id)) {
                        Journal.i(TAG, "Téléchargement terminé, revérification de $id")
                        h.swig().force_recheck()
                    } else {
                        rechecked.remove(id)
                        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                        // finished-file processing (lot F) and lot 3a: once the data is complete and checked
                        // LF-12, LF-16: files of another torrent or of a shared folder: no rename, move nor end action
                        if (ownsItsFiles(id)) organizeFinished(h, id, id in sawIncomplete && !meta[id].endDone)
                    }
                }
                is org.libtorrent4j.alerts.FileCompletedAlert, is org.libtorrent4j.alerts.FileRenamedAlert, is org.libtorrent4j.alerts.FileRenameFailedAlert -> onFileAlert(alert)
                is org.libtorrent4j.alerts.StorageMovedAlert -> if (alert.handle().isValid) onStorageMoved(alert.handle())
                is org.libtorrent4j.alerts.StorageMovedFailedAlert -> if (alert.handle().isValid) onStorageMoveFailed(alert.handle(), alert.error().message)
                is org.libtorrent4j.alerts.TorrentCheckedAlert -> {
                    val h = alert.handle()
                    // its own time: the first blocks may be there already when it is read here
                    if (h.isValid && !isTemporary(h)) noteAlreadyThere(h, System.currentTimeMillis() - (System.nanoTime() / 1_000_000 - alert.timestamp()).coerceIn(0, 60_000))
                    if (h.isValid && !isTemporary(h) && meta[idOf(h)].stopCondition == StopCondition.CHECKED) stopNow(h, idOf(h), "Arrêt demandé après la vérification des fichiers")
                    if (h.isValid && onlyChecked.remove(idOf(h))) stopNow(h, idOf(h), "Fichiers revérifiés à la demande")
                    if (h.isValid && !isTemporary(h) && meta[idOf(h)].rebuilt) rebuiltChecked(h, idOf(h))
                    // LF-16: a cross-seed candidate waits for this check to be judged
                    if (h.isValid) crossChecks[idOf(h)]?.complete(Unit)
                }
                is org.libtorrent4j.alerts.DhtDirectResponseAlert -> onDirectAnswer(alert)
                is TrackerReplyAlert -> onTrackerReply(alert)
                is TrackerErrorAlert -> onTrackerError(alert)
                is TorrentErrorAlert -> onTorrentError(alert)
                else -> {
                    val h = (alert as? org.libtorrent4j.alerts.TorrentAlert<*>)?.handle()
                    if (h != null && h.isValid) {
                        if (alert.type() == AlertType.METADATA_RECEIVED) onMetadata(h)
                        if (!isTemporary(h) && alert.type() != AlertType.TORRENT_REMOVED) h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                    }
                }
            }
        }
    }

    /** TM-11: the setting; read every second. */
    @Volatile var openWithoutBox: () -> Boolean = { false }

    private val outside = outsideWays?.let { BtOutside(it, ::outsideTarget, { networkChanges }, { Journal.i(TAG, it) }) }

    /** TM-11: the TCP port opened without the box: its state, and the lines of the diagnostic. */
    val outsideState: OutsideState get() = outside?.port?.state ?: OutsideState.Idle

    fun outsideReport(): String? = outside?.takeIf { openWithoutBox() }?.let { "BitTorrent " + it.port.report(it.incoming) }

    /** Where BitTorrent listens and whether nothing but the box stands in the way; null: no try. */
    private fun outsideTarget(): BtOutside.Target? {
        val s = settings
        val direct = s.tcpIncoming && s.proxyType == ProxyType.NONE
        if (!session.isRunning || silent || !direct) return null
        val vpn = runCatching { vpnAddresses() }.getOrNull()
        val chosen = s.networkInterface.trim()
        return BtOutside.Target(
            // libtorrent answers with the box's port when it opened one: not the one we listen on
            port = sessionPort,
            outer = listenPort().takeIf { it > 0 } ?: return null,
            bind = if (chosen.isNotEmpty()) BtOutside.addressOf(chosen) ?: return null else vpn?.firstOrNull { it is java.net.Inet4Address },
            // no box on mobile data: the operator lets nobody in, no need to ask the test service
            surelyClosed = onMetered() && vpn == null && chosen.isEmpty(),
        )
    }

    /** Every second: on or off as the setting says, and the public port announced as soon as it changes. */
    private fun outsideStep() {
        val o = outside ?: return
        if (!o.step(openWithoutBox() && !silent, incomingTotal.get())) return
        session.applySettings(effectivePack())
        val n = announceAgain()
        Journal.i(TAG, "Port annoncé : ${if (o.announced > 0) "${o.announced}, public" else "$sessionPort, celui d'écoute"} ; $n torrents réannoncés")
    }

    /** VT-T15: the second network in use; every settings pack carries it. Never given to the anonymous sessions. */
    @Volatile var secondPath: SecondPath? = null
        private set

    /** VT-T15: null stops it, and closes at once what went through it. False when the engine cannot take it. */
    fun useSecondPath(path: SecondPath?): Boolean = synchronized(sessionLock) {
        if (path == secondPath) return true
        secondPath = path
        if (session.isRunning && !silent) session.applySettings(SecondPathSetting.put(SettingsPack(), path))
        return SecondPathSetting.known
    }

    /** VT-T15: what went through the second network since the session started. */
    val secondPathCounts: SecondPathCounts get() = SecondPathCounts.of(insights.counters.value)

    /** VT-T15: BitTorrent has its own way out (proxy, chosen interface, anonymous mode), or no outgoing TCP. */
    val hasOwnRoute: Boolean
        get() = settings.let { it.proxyType != ProxyType.NONE || it.networkInterface.isNotBlank() || it.anonymousMode || !it.tcpOutgoing }

    /** VT-T15: a torrent the engine lets through the second network is downloading, or waits for people: it has work. */
    fun secondPathHasWork(): Boolean = session.isRunning && !silent && _torrents.value.any {
        it.secondPathAllowed && (it.state == TransferState.DOWNLOADING || it.state == TransferState.STALLED)
    }

    /** The same rules as torrent::second_path_allowed() of patch 0025, the state of the download left out. */
    private fun secondPathAllowed(h: TorrentHandle, s: TorrentStatus, id: String): Boolean {
        val f = s.flags()
        fun has(flag: torrent_flags_t) = f.and_(flag).non_zero()
        return s.hasMetadata() && !privateFlagOrTracker(h) && !anonymous.isAnonymous(id) && !has(TorrentFlags.I2P_TORRENT) &&
            !(has(TorrentFlags.DISABLE_DHT) && has(TorrentFlags.DISABLE_PEX))
    }

    /**
     * VT-T15: the second network is left at once, without waiting for whatever holds [sessionLock] (a
     * restart can hold it for seconds); then once more in turn, over what was being applied meanwhile.
     */
    fun dropSecondPath() {
        if (secondPath != null) {
            secondPath = null
            runCatching { if (session.isRunning) session.applySettings(SecondPathSetting.put(SettingsPack(), null)) }
        }
        scope.launch(Dispatchers.IO) {
            synchronized(sessionLock) { if (secondPath == null && session.isRunning) session.applySettings(SecondPathSetting.put(SettingsPack(), null)) }
        }
    }

    /** VT-T15: what the second network carried up to the very end, read before the counters go. */
    private fun lastSecondPathBytes() {
        if (secondPath == null && secondPathCounts.used == 0L) return
        val before = insights.counters.value
        runCatching { session.postSessionStats() }
        val end = System.currentTimeMillis() + 500
        while (insights.counters.value === before && System.currentTimeMillis() < end) Thread.sleep(10)
    }

    private fun announceAgain(): Int {
        var n = 0
        forEachHandle { h ->
            if (isTemporary(h) || h.status().flags().and_(TorrentFlags.PAUSED).non_zero()) return@forEachHandle
            h.forceReannounce()
            h.forceDHTAnnounce()
            h.forceLSDAnnounce()
            n++
        }
        return n
    }

    override fun start(): Unit = synchronized(sessionLock) {
        if (session.isRunning) return
        NetGuard.check() // VP-8: whoever asks for the start
        silent = false
        savedTorrents.clear()
        dhtSavedEarly = false; portRedrawn = false; startGen++
        _dhtHundredNodes.value = DhtBootstrap.HundredNodes()
        dhtStorageLimits = null
        forgetBox()
        loadBootstrapRecord()
        val t0 = System.currentTimeMillis()
        Journal.i(TAG, "Démarrage : libtorrent ${runCatching { org.libtorrent4j.LibTorrent.version() }.getOrDefault("?")}, profil ${settings.profile}, dossier ${downloadDir.absolutePath}")
        dataDir.mkdirs(); downloadDir.mkdirs()
        dropCutWrites()
        val params = if (stateFile.isFile) runCatching { SessionParams(stateFile.readBytes()) }.getOrNull() else null
        val sp = params ?: SessionParams()
        // RS-38: whether the routing table starts from the saved one (shown beside the time to 100 nodes)
        val fromSaved = params != null && runCatching { params.swig().getDht_state().let { it.getNodes().size + it.getNodes6().size } > 0 }.getOrDefault(false)
        _dhtHundredNodes.value = DhtBootstrap.HundredNodes(fromSaved = fromSaved)
        sessionPort = startPort()
        leftPorts.clear()
        Journal.i(TAG, "État de session " + (if (params != null) "restauré" else "neuf") + ", port $sessionPort" + if (portFromMemory) " (gardé du démarrage précédent)" else "")
        sp.settings = effectivePack()
        networkMove.start(liveAddressesNow())
        // before the I2P session opens: it adds the DHT's datagram subsessions
        syncI2pDht()
        // Never memory-mapped files: on Android the download folder is on shared storage (FUSE),
        // a fault on a mapped page arrives as SIGBUS, which libtorrent's own handler re-raises with
        // the default action, killing the whole app with no crash report (exit reason "signaled").
        // pread_disk_io (libtorrent 2.1) runs reads, writes and hashing on thread pools.
        when (settings.diskIo) {
            DiskIo.PREAD -> sp.setPreadDiskIO()
            DiskIo.POSIX -> sp.setPosixDiskIO()
        }
        session.addListener(listener)
        session.addListener(alertJournal)
        // once only, even after a restart of the session (stop() keeps its own listeners)
        session.removeListener(insights)
        session.addListener(insights)
        session.removeListener(torrentLogListener)
        session.addListener(torrentLogListener)
        insights.forgetNetwork()
        sessionStartedAt = System.currentTimeMillis()
        CaCertificates.install(authorities)
        synchronized(resumeLock) { resumeClosed = false }
        session.start(sp)
        Journal.i(TAG, "Session libtorrent démarrée (${System.currentTimeMillis() - t0} ms, disque ${if (settings.diskIo == DiskIo.PREAD) "pread multi-fils" else "mono-fil"})")
        session.applySettings(effectivePack())
        statsBase = runCatching { statsFile.takeIf { it.isFile }?.let { statsJson.decodeStored(BtStats.serializer(), it.readText(), it) } }.getOrNull() ?: BtStats()
        applyIpFilter()
        applyPeerClasses()
        restoreTorrents()
        silenceIfHeld()
        Journal.i(TAG, "Démarrage terminé en ${System.currentTimeMillis() - t0} ms")
        trackerJob = scope.launch(Dispatchers.IO) { trackerLoop() }
        fullScrapeJob = scope.launch(Dispatchers.IO) { fullScrapeLoop() }
        ticker = scope.launch { tick() }
        // a new session has none of the classes of the one before
        utpClass = -1
        applyUtpClass()
        startLoopsOnce()
    }

    /** The loops started with the first session and kept across restarts (they wait while it is stopped). */
    private fun startLoopsOnce() {
        if (!automationStarted) { automationStarted = true; scope.launch(Dispatchers.IO) { automationLoop() } }
        if (!crawlerStarted) { crawlerStarted = true; startCrawler(); startScraper() }
        // LF-10: the BEP 46 links followed, read again while the session runs (never cancelled: it waits while stopped)
        if (!mutableStarted) {
            mutableStarted = true
            scope.launch(Dispatchers.IO) { mutableLoop() }
        }
        // Loading the index parses the whole file: done here in the background, not by the first search.
        if (File(dataDir, "dht-index.jsonl").isFile) scope.launch(Dispatchers.IO) { runCatching { dhtIndex.size } }
    }

    /** Serialises the once-a-second refresh with stop(): native calls on a stopped session crash the process. */
    private val sessionLock = Any()

    @Volatile private var crawlerStarted = false

    /** Held by the alert callback; stop() takes it to be sure no callback is using a handle while the session closes. */
    private val alertLock = Any()
    @Volatile private var closing = false
    /** Torrents whose resume data stop() is waiting for: exact ids, so an answer to an earlier request cannot end the wait too soon. */
    private val awaitingResume = ConcurrentHashMap.newKeySet<String>()

    /** VP-4: the session was told to say nothing more (see [silence]); every settings pack keeps it so until it stops. */
    @Volatile private var silent = false

    /** True between [silence] and the end of [stop]. */
    val isSilent: Boolean get() = silent

    /** VP-4: the VPN fell during the start, which holds the lock [silence] waits for. */
    private fun silenceIfHeld() { if (!silent && NetGuard.why() != null) silence() }

    /**
     * VP-4: the session goes quiet at once, ahead of [stop]: peers, trackers, DHT and listening
     * sockets. The session itself stays, for [stop] to save what it must; only [stop] ends it.
     */
    fun silence(): Unit = synchronized(sessionLock) {
        if (!session.isRunning || silent) return
        silent = true
        outside?.stop()
        session.applySettings(SettingsPack().setInteger(settings_pack.int_types.stop_tracker_timeout.swigValue(), 0))
        // the DHT's nodes go with its sockets: saved before; a session just started has none yet, the file keeps its own
        val nodes = runCatching { session.stats().dhtNodes() }.getOrDefault(0L)
        session.pause()
        runCatching { anonymous.pause() }
        if (nodes > 0) saveSessionState()
        session.applySettings(silenced(SettingsPack()))
        ftpSeeds.stopAll()
        bep17Seeds.stopAll()
        Journal.i(TAG, "Session muette : plus rien ne part jusqu'à l'arrêt")
    }

    private fun silenced(p: SettingsPack): SettingsPack = SecondPathSetting.put(p, null)
        .setInteger(settings_pack.int_types.stop_tracker_timeout.swigValue(), 0)
        .setBoolean(settings_pack.bool_types.enable_dht.swigValue(), false)
        .setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), false)
        .setString(settings_pack.string_types.listen_interfaces.swigValue(), "")

    override fun stop(): Unit = synchronized(sessionLock) {
        if (!session.isRunning) return
        Journal.i(TAG, "Arrêt demandé")
        stunChoice.forget() // BD-7: the next start may be on another network; the user's server first
        outside?.stop()
        _dhtHundredNodes.value = DhtBootstrap.HundredNodes()
        dhtStorageLimits = null
        ticker?.cancel()
        ticker = null
        trackerJob?.cancel()
        trackerJob = null
        fullScrapeJob?.cancel()
        fullScrapeJob = null
        webTorrentJob?.cancel()
        webTorrentJob = null
        restoring.clear()
        away.clear()
        backAgain.clear()
        forced.clear()
        ftpSeeds.stopAll()
        bep17Seeds.stopAll()
        i2pDht.stop()
        // Orderly shutdown, as libtorrent recommends: stop callbacks from acting, pause,
        // ask every torrent for its resume data and wait for the answers before closing.
        synchronized(alertLock) { closing = true }
        runCatching { session.pause() }
        awaitingResume.clear()
        runCatching { anonymous.pause() }
        forEachHandle(anonymousToo = true) { if (it.needSaveResumeData()) { awaitingResume += idOf(it)
            it.saveResumeData(TorrentHandle.SAVE_INFO_DICT) } }
        val deadline = System.currentTimeMillis() + 10_000
        while (awaitingResume.isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        resumeWriter.retry()
        resumeWriter.await(deadline)
        // an answer later than that is not written: looking its torrent up would touch a closing session
        synchronized(resumeLock) { resumeClosed = true }
        val missing = awaitingResume.size
        lastSecondPathBytes()
        saveStats()
        if (!silent) saveSessionState() // saved by silence() while the DHT still had its nodes
        runCatching { peerSpeeds.save() }
        session.removeListener(listener)
        session.removeListener(alertJournal)
        runCatching { anonymous.stop() }
        joinedSwarms.clear()
        session.stop()
        forgetMoves()
        closing = false
        silent = false
        Journal.i(TAG, "Arrêté ($missing données de reprise non reçues)")
        _status.value = EngineStatus(false, "BitTorrent arrêté")
    }

    fun close() { streamServer?.close(); streamServer = null; stop(); scope.cancel() }

    fun apply(newSettings: BtSettings) { synchronized(sessionLock) { applyLocked(newSettings) } }

    private fun applyLocked(newSettings: BtSettings) {
        val portChanged = newSettings.listenPort != settings.listenPort && newSettings.listenPort != 0
        // CX-60: a port set from outside (the VPN's, or the user's) given back: our own port again, now
        val portBack = newSettings.listenPort == 0 && settings.listenPort != 0
        val filterChanged = newSettings.ipFilterEnabled != settings.ipFilterEnabled
        val lanChanged = newSettings.limitLanPeers != settings.limitLanPeers
        val webTorrentChanged = webTorrentInputs(newSettings) != webTorrentInputs(settings)
        // BD-7: another STUN server or list: the user's is used again until the next check
        if (stunInputs(newSettings) != stunInputs(settings) || !stunCheckAllowed(newSettings)) stunChoice.forget()
        val a0 = settings.automation
        settings = newSettings
        applyAutomationChange(a0, newSettings.automation)
        if (filterChanged && session.isRunning) applyIpFilter()
        if (lanChanged && session.isRunning) applyPeerClasses()
        if (portChanged) sessionPort = newSettings.listenPort else if (portBack) sessionPort = startPort()
        refreshBootstrapPlan()
        if (session.isRunning) {
            syncI2pDht()
            session.applySettings(effectivePack())
            anonymous.apply(newSettings)
            forEachHandle(anonymousToo = true) { applyPerTorrent(it) }
            // RS-28: the WebTorrent trackers follow the change now, not at the next round of trackerLoop
            if (webTorrentChanged) webTorrentPass()
        }
    }

    /** The settings [webTorrentAllowed] reads. */
    private fun webTorrentInputs(s: BtSettings) =
        listOf(s.webtorrent, s.addWebTorrentTrackers, s.anonymousMode, s.proxyType, s.proxyPeers, s.proxyTrackers, s.i2pMixed)

    @Volatile private var webTorrentJob: Job? = null

    /** Every torrent brought in line with [webTorrentAllowed], one change every 2 s (as trackerLoop). */
    private fun webTorrentPass() {
        webTorrentJob?.cancel()
        webTorrentJob = scope.launch {
            val ids = synchronized(sessionLock) {
                if (!session.isRunning) emptyList()
                // LH-14: the anonymous torrents too, so that the app's WebTorrent trackers leave them
                else (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid }.map { idOf(it) }.distinct()
            }
            for (id in ids) {
                // a newer pass or stop() cancelled this one: no more change on its behalf
                ensureActive()
                if (id in restoring) continue
                val changed = withHandle(id) { h -> if (isTemporary(h)) 0 else runCatching { syncPublicTrackers(h) }.getOrDefault(0) } ?: 0
                if (changed > 0) delay(2_000)
            }
        }
    }

    /** Lot 3b: what changes in the session when the automation settings change (under [sessionLock]). */
    private fun applyAutomationChange(a0: BtAutomationSettings, a1: BtAutomationSettings) {
        val utpChanged = a0.utpDownloadLimit != a1.utpDownloadLimit || a0.utpUploadLimit != a1.utpUploadLimit
        val rangesChanged = a0.countryFilter != a1.countryFilter || a0.blocklistUrls != a1.blocklistUrls
        // a list taken off stops at once: the merged file of the old addresses is dropped
        if (a0.blocklistUrls != a1.blocklistUrls) { blocklist = emptyList(); blocklistsAt = 0; blocklistsNotBefore = 0; runCatching { blocklistFile.delete() } }
        if (rangesChanged && session.isRunning) applyIpFilter()
        if (utpChanged && session.isRunning) applyUtpClass()
        if (a0.autoUpload.floorKiB != a1.autoUpload.floorKiB || a0.autoUpload.highDeltaMs != a1.autoUpload.highDeltaMs) autoUpload = autoUploadOf(a1.autoUpload)
    }

    private fun altNow() = settings.altSpeed || settings.schedule.isActive(java.time.LocalDateTime.now())

    /**
     * VP-1, VP-3: the addresses of the VPN that carries the app's traffic (empty when they are not
     * known), or null without a VPN; given by the app.
     */
    @Volatile var vpnAddresses: () -> List<java.net.InetAddress>? = { null }

    /** What listen_interfaces was last set to for the VPN, null = the user's setting (under [sessionLock]). */
    private var vpnListening: String? = null

    /** Where to listen while a VPN is up and the user chose no interface; null = as the settings say. */
    private fun vpnListen(): String? {
        if (settings.networkInterface.isNotBlank()) return null
        val vpn = runCatching { vpnAddresses() }.getOrNull() ?: return null
        return VpnListen.interfaces(vpn, VpnListen.phoneAddresses(), sessionPort, settings.ipVersion)
    }

    /** VP-1, VP-3: called when the VPN or the addresses of the phone may have changed; does nothing when they did not. */
    fun followVpn(): Unit = synchronized(sessionLock) {
        if (!session.isRunning || silent || vpnListen() == vpnListening) return
        session.applySettings(effectivePack())
        Journal.i(TAG, if (vpnListening != null) "VPN actif : écoute et annonces limitées à son adresse et au réseau local" else "Écoute sur toutes les adresses, comme réglé")
    }

    private fun effectivePack(): SettingsPack {
        val p = settingsPackNow()
        if (outside != null) p.setInteger(settings_pack.int_types.announce_port.swigValue(), outside.announced)
        if (silent) return silenced(p)
        SecondPathSetting.put(p, secondPath)
        vpnListening = vpnListen()?.also { p.setString(settings_pack.string_types.listen_interfaces.swigValue(), it) }
        // BD-7: a fallback STUN server while the user's does not answer
        stunChoice.chosen?.let { p.setString(settings_pack.string_types.webtorrent_stun_server.swigValue(), it) }
        return p
    }

    /** BD-7: the STUN server WebRTC uses beside the user's, when theirs is silent. */
    internal val stunChoice = fr.lillite.partage.core.net.StunChoice()

    /** BD-7: a torrent that may use WebRTC now: not paused, with a WebTorrent tracker (under [sessionLock]). */
    private fun webRtcInUse(): Boolean = session.isRunning && !session.isPaused &&
        TorrentHandle.all(session.swig()).any { h ->
            h.isValid && runCatching {
                !h.status().flags().and_(TorrentFlags.PAUSED).non_zero() && h.trackers().any { isWebTorrentTracker(it.url()) }
            }.getOrDefault(false)
        }

    /** BD-7: whether a STUN check may run now. */
    private fun stunCheckNow(s: BtSettings): Boolean {
        // never while the network is cut on purpose (VPN lost, data not allowed) nor in silent mode
        val open = session.isRunning && !silent && fr.lillite.partage.core.net.NetGuard.why() == null
        // only while something may use WebRTC: an active torrent with a WebTorrent tracker, session not paused
        return open && stunCheckAllowed(s) && stunChoice.due() && synchronized(sessionLock) { webRtcInUse() }
    }

    /** BD-7: the user's STUN server checked now and then; the first fallback that answers while it is silent. */
    private fun stunDue() {
        val s = settings
        if (!stunCheckNow(s)) return
        val started = stunChoice.generation
        val picked = fr.lillite.partage.core.net.StunFallback.pick(s.webtorrentStunServer, s.webtorrentStunFallbacks) {
            fr.lillite.partage.core.net.StunFallback.answers(it)
        }
        synchronized(sessionLock) {
            // the STUN settings changed during the check: its result is for the old ones (the network
            // changing meanwhile is caught by the generation)
            if (stunInputs(settings) != stunInputs(s) || !session.isRunning) return
            if (!stunChoice.settle(s.webtorrentStunServer, picked, started)) {
                if (picked == null && started == stunChoice.generation) Journal.w(TAG, "STUN : aucun serveur ne répond (${s.webtorrentStunServer} et ${s.webtorrentStunFallbacks.size} de repli) ; rien de changé")
                return
            }
            session.applySettings(effectivePack())
            val now = stunChoice.chosen
            Journal.i(TAG, if (now != null) "STUN : ${s.webtorrentStunServer} ne répond pas, repli sur $now" else "STUN : ${s.webtorrentStunServer} répond de nouveau")
        }
    }

    private fun settingsPackNow(): org.libtorrent4j.SettingsPack {
        val alt = altNow()
        altActive = alt
        val base = paced(packBase(settings, alt, _bootstrapPlan.value, dhtStorageLimits))
        // LD-12: floor and ceiling of the latency limit chosen by the user
        val bounds = settings.automation.autoUpload
        val auto = if (base.autoUploadLimit) bounds.bound(autoUploadApplied).let { if (it > 0) it.coerceAtLeast(bounds.floorKiB * 1024) else it } else 0
        val up = if (auto > 0 && base.autoUploadLimit) (if (base.uploadLimit > 0) minOf(base.uploadLimit, auto) else auto) else base.uploadLimit
        // LD-14 to LD-19: network, roaming, call, charger, week grid
        val (dl0, ul0) = automationLimits(base.downloadLimit, up)
        // LH-14: the anonymous sessions take an equal share of the same limits (never more in all)
        val parts = anonymous.runningCount() + 1
        anonymousSessionsSeen = parts - 1
        fun share(v: Int) = if (v > 1 && parts > 1) (v / parts).coerceAtLeast(2) else v
        val dl = share(dl0)
        val ul = share(ul0)
        runCatching { anonymous.setLimits(dl, ul) }
        // « no upload » (Wi-Fi or charger only, download-only hours): no peer is unchoked, rather
        // than 1 byte/s, which would also hold back the requests of our own download
        if (ul == 1) {
            return base.copy(listenPort = sessionPort, downloadLimit = dl, uploadLimit = 0).toSettingsPack()
                .setInteger(org.libtorrent4j.swig.settings_pack.int_types.unchoke_slots_limit.swigValue(), 0)
        }
        return base.copy(listenPort = sessionPort, downloadLimit = dl, uploadLimit = ul).toSettingsPack()
    }

    /** Pauses every torrent at once without touching their own states (quick settings tile, widget). */
    /** Closes and reopens the listen sockets (after a network permission is granted, for instance). */
    fun reopenNetwork() { synchronized(sessionLock) { if (session.isRunning) { Journal.i(TAG, "Réouverture des sockets réseau"); insights.forgetNetwork(); session.reopenNetworkSockets() } } }

    @Volatile var networkChanges = 0
        private set

    /** How many times the ports were asked again after a restart of the box (CX-39, tests and diagnostic). */
    @Volatile var remappedAfterRestart = 0
        private set

    /**
     * CX-39: the box restarted and forgot its rules. libtorrent's NAT-PMP/PCP does not watch the
     * box's epoch and its UPnP only renews at the end of the lease, so the ports are asked again
     * now (the registry of the ports noticed the restart, PortRegistry).
     */
    fun remapPorts(): Unit = synchronized(sessionLock) {
        if (!session.isRunning) return@synchronized
        insights.forgetMappings()
        session.swig().reopen_network_sockets(session_handle.reopen_map_ports)
        remappedAfterRestart++
    }

    /**
     * The phone changed network (Wi-Fi ↔ mobile data, another Wi-Fi, a VPN): new sockets on the new
     * addresses and a fresh announce everywhere, so peers and trackers learn the new address now.
     * libtorrent cannot see it by itself on Android 11 and later: apps may not listen to netlink.
     */
    fun networkChanged() = synchronized(sessionLock) {
        if (!session.isRunning || silent) return@synchronized
        networkChanges++
        followVpn()
        // the automatic upload limit measured on the old network is lifted at once, not left as it was
        val hadOutside = outside?.networkChanged() == true
        val hadLimit = autoUploadApplied != 0 || hadOutside
        autoUpload.reset(); autoUploadApplied = 0; pingNodes = emptyList()
        stunChoice.reset() // BD-7: the new network may reach the user's STUN server again, or not
        forgetBox()
        if (hadLimit) session.applySettings(effectivePack())
        // CX-5: the ports are mapped again on the new box (UPnP, NAT-PMP), asked for explicitly
        // rather than left to the default argument of libtorrent's reopen_network_sockets.
        insights.forgetMappings() // the old box's answers say nothing of the new one
        session.swig().reopen_network_sockets(session_handle.reopen_map_ports)
        reopenedWithMapping++
        // CX-65: the peers lost with the old network are called again at once, those that gave the most first
        networkMove.moved(liveAddressesNow())?.let { m ->
            // tied to an interface the user chose: its address is not the one of the phone's network
            val move = if (settings.networkInterface.isBlank()) m else m.copy(trusted = null)
            session.applySettings(NetworkChangeSetting.put(SettingsPack(), move, alwaysHere))
        }
        val n = announceAgain()
        Journal.i(TAG, "Réseau changé : sockets rouvertes, $n torrents réannoncés")
    }

    /** The addresses of the phone's network in use; empty: unknown. Given by the app. */
    @Volatile var liveAddresses: () -> Set<java.net.InetAddress> = { emptySet() }

    /** Tests: on this machine every peer is reached from the loopback address. */
    @Volatile internal var alwaysHere: List<String> = NetworkChangeSetting.LOOPBACK

    private val networkMove = fr.lillite.partage.core.net.NetworkMove()

    private fun liveAddressesNow() = runCatching { liveAddresses() }.getOrDefault(emptySet())

    /** CX-65: no network any more. Whoever is called in vain until the next one is not to blame. */
    fun networkLost() = networkMove.lost()

    /** CX-65: another network took the place of the one before, maybe with the same addresses. */
    fun networkReplaced() = networkMove.replaced()

    // the user's own choice: the automation (LD-19, LD-30) no longer resumes on its own after it
    fun pauseAll() = synchronized(sessionLock) {
        autoPaused = false
        if (session.isRunning) session.pause()
        anonymous.pause()
    }
    fun resumeAll() = synchronized(sessionLock) {
        autoPaused = false
        if (silent) return@synchronized
        if (session.isRunning) session.resume()
        anonymous.resume()
    }
    val isAllPaused: Boolean get() = runCatching { session.isRunning && session.isPaused }.getOrDefault(false)

    // ---- Statistics ----

    private fun updateStats() {
        val st = session.stats()
        val list = _torrents.value
        val cur = BtStats(
            sessionDownload = st.totalDownload(),
            sessionUpload = st.totalUpload(),
            downloadRate = st.downloadRate(),
            uploadRate = st.uploadRate(),
            dhtNodes = st.dhtNodes(),
            trackerSent = st.trackerSent(),
            trackerReceived = st.trackerReceived(),
            peers = list.sumOf { it.peers },
            altSpeedActive = altActive,
        )
        _stats.value = cur.copy(
            allTimeDownload = statsBase.allTimeDownload + cur.sessionDownload,
            allTimeUpload = statsBase.allTimeUpload + cur.sessionUpload,
        )
    }

    private fun saveStats() = runCatching {
        val s = _stats.value
        statsFile.writeTextAtomically(statsJson.encodeToString(BtStats.serializer(), BtStats(allTimeDownload = s.allTimeDownload, allTimeUpload = s.allTimeUpload)))
    }.onFailure { Journal.w(TAG, "Totaux non enregistrés", it) }

    // ---- IP filter ----

    /** Number of ranges in the stored block list. */
    fun ipFilterSize(): Int = ranges().size

    /** Replaces the block list with [text] (any supported format) and applies it. Returns the number of ranges. */
    fun setIpFilter(text: String): Int {
        val parsed = IpFilterParser.parse(text)
        ipFilterFile.writeTextAtomically(text)
        ipRanges = parsed
        reapplyIpFilter()
        return parsed.size
    }

    /** Downloads the block list from [url] (HTTPS, gzip accepted, 64 MiB max). */
    suspend fun loadIpFilter(url: String): Int = withContext(Dispatchers.IO) {
        require(url.startsWith("https://")) { "Adresse HTTPS requise" }
        val c = NetGuard.open(URI(url).toURL())
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "PartageP2P")
        try {
            require(c.responseCode == 200) { "Le serveur a répondu HTTP ${c.responseCode}" }
            val raw = c.inputStream.use { it.readUpTo(64 * 1024 * 1024 + 1) }
            require(raw.size <= 64 * 1024 * 1024) { "Liste trop grosse" }
            val gz = raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()
            val bytes = if (gz) java.util.zip.GZIPInputStream(raw.inputStream()).use { it.readUpTo(256 * 1024 * 1024) } else raw
            setIpFilter(bytes.toString(Charsets.UTF_8))
        } finally { c.disconnect() }
    }

    fun clearIpFilter() { ipFilterFile.delete(); ipRanges = emptyList(); reapplyIpFilter() }

    private fun reapplyIpFilter() { synchronized(sessionLock) { if (session.isRunning) applyIpFilter() } }

    /** Blocks one address for good, whatever the filter setting. */
    fun banPeer(ip: String): Boolean {
        val r = IpFilterParser.parseLine(ip) ?: return false
        val address = r.first.hostAddress
        synchronized(bansLock) {
            // storage full: the ban holds for this run all the same, written with the next one that can be
            runCatching { bansFile.appendText((unsavedBans + address).joinToString("") { it + "\n" }) }
                .onSuccess { unsavedBans.clear() }
                .onFailure {
                    unsavedBans += address
                    Journal.w(TAG, "Bannissement non enregistré", it)
                }
        }
        reapplyIpFilter()
        return true
    }

    fun bannedPeers(): List<String> = synchronized(bansLock) { (if (bansFile.isFile) bansFile.readLines().filter { it.isNotBlank() } else emptyList()) + unsavedBans }

    /** Bans that could not be written yet (under [bansLock]). */
    private val unsavedBans = LinkedHashSet<String>()

    /** When the ban list last changed (log/peers of the qBittorrent API, LE-22); 0 = never. */
    fun bansSince(): Long = if (bansFile.isFile) bansFile.lastModified() else 0L

    fun unbanPeer(ip: String) {
        // read, filter and rewrite in one turn: a ban added at the same time is never lost
        synchronized(bansLock) {
            bansFile.writeTextAtomically(bannedPeers().filter { it != ip }.joinToString("") { it + "\n" })
            unsavedBans.clear()
        }
        reapplyIpFilter()
    }

    /** Bans and unbans of bans.txt take turns. */
    private val bansLock = Any()

    /** Whether the running session refuses [ip]. */
    fun isBlocked(ip: String): Boolean = runCatching {
        val ec = error_code()
        val a = org.libtorrent4j.swig.address.from_string(ip, ec)
        ec.value() == 0 && synchronized(sessionLock) { session.isRunning && session.swig().get_ip_filter().access(a) != 0L }
    }.getOrDefault(false)

    private fun ranges(): List<IpRange> = ipRanges ?: (if (ipFilterFile.isFile) IpFilterParser.parse(ipFilterFile.readText()) else emptyList()).also { ipRanges = it }

    private fun applyIpFilter() = runCatching {
        val f = org.libtorrent4j.swig.ip_filter()
        val blocked = org.libtorrent4j.swig.ip_filter.access_flags.blocked.swigValue().toLong()
        val rules = (if (settings.ipFilterEnabled) ranges() else emptyList()) +
            (bannedPeers() + tempBans.addresses).mapNotNull { IpFilterParser.parseLine(it) } +
            automationRanges()
        for (r in rules) {
            val ec = error_code()
            val a = org.libtorrent4j.swig.address.from_string(r.first.hostAddress, ec)
            val b = org.libtorrent4j.swig.address.from_string(r.last.hostAddress, ec)
            if (ec.value() == 0) f.add_rule(a, b, blocked)
        }
        session.swig().set_ip_filter(f)
    }

    // ---- Automatic upload limit (OPT-3) ----

    // LD-12: the floor and the delay chosen by the user (OPT-3's values by default)
    @Volatile private var autoUpload = autoUploadOf(settings.automation.autoUpload)

    private fun autoUploadOf(b: AutoUploadBounds): AutoUpload {
        val high = b.highDeltaMs.coerceIn(30, 2000)
        return AutoUpload(floor = b.floorKiB.coerceIn(1, 1_000_000) * 1024, highDelta = high, lowDelta = minOf(50, high / 3))
    }
    /** Limit set by [AutoUpload] and applied now, in bytes/s; 0 = none. */
    @Volatile var autoUploadApplied = 0
        internal set
    private val pingSent = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val pingTimes = java.util.concurrent.ConcurrentLinkedDeque<Pair<Long, Int>>()
    private var pingSeq = 1L
    private var pingNodes: List<org.libtorrent4j.UdpEndpoint> = emptyList()
    private var pingNodesAt = 0L
    private var pingTurn = 0

    @Volatile private var pingResponseHeld: Any? = null

    /**
     * Every 2 s: three DHT pings (an ordinary, tiny DHT query) to known nodes, then one step of
     * [AutoUpload] with the median round trip of the last answers and the current upload rate.
     */
    /** The last saved DHT state, held so the nodes copied from it never outlive it. */
    @Volatile private var dhtStateHeld: Any? = null

    private fun autoUploadStep() {
        val now = System.nanoTime() / 1_000_000
        val seconds = if (starting) 1 else 2
        if (settings.dht && !silent) sendPings(now, seconds)
        boxStep(now)
        latencyStep(now)
    }

    /** OPT-21: until when a download that starts is followed every second instead of every two. */
    private var startUntil = 0L
    private var wasHurried = false
    private val starting: Boolean get() = System.nanoTime() / 1_000_000 < startUntil

    /** The seconds between two steps of [autoUploadStep]: only the calls are looked at, not the line. */
    private fun startStep() {
        val now = System.nanoTime() / 1_000_000
        if (settings.dht && !silent && settings.protectBox) pingForBox(now, 1)
        boxStep(now)
    }

    /** Downloads start to want peers: the next minute decides how fast they get going. */
    private fun followStart() {
        // a line that fills up and empties is not a new start
        val hurried = wantsPeers()
        if (hurried && !wasHurried) startUntil = System.nanoTime() / 1_000_000 + START_MS
        wasHurried = hurried
    }

    /**
     * OPT-21: a download was just added or resumed (under [sessionLock]). The fast pace is set at
     * once, not at the next step: the first peers called count against the pace of each second.
     */
    private fun startSoon() {
        val now = System.nanoTime() / 1_000_000
        startUntil = now + START_MS
        hurryUntil = now + LISTED_MS
        // before the first step the network's box is not known yet: that step will do
        if (boxNetwork != null && boxPace != null) runCatching { applyPace(boxGuard.paceNow(now, wantedPace()), settings) }
    }

    /** A download just added counts as wanting peers until the list shows it. */
    private var hurryUntil = 0L

    private fun latencyStep(now: Long) {
        while (pingTimes.peekFirst()?.let { now - it.first > 4_000 } == true) pingTimes.pollFirst()
        if (!settings.autoUploadLimit || !settings.dht) {
            if (autoUploadApplied != 0) { autoUpload.reset(); autoUploadApplied = 0; session.applySettings(effectivePack()) }
            return
        }
        val rtts = pingTimes.map { it.second }.sorted()
        val rtt = if (rtts.isEmpty()) null else rtts[rtts.size / 2]
        val applied = autoUpload.step(now, rtt, session.uploadRate().toInt(), session.downloadRate().toInt())
        if (applied != autoUploadApplied) {
            if (applied == 0 || autoUploadApplied == 0) Journal.i(TAG, "Limite d'envoi automatique : ${if (applied == 0) "levée" else "${applied / 1024} Kio/s"} (délai ${rtt} ms, ligne libre ${autoUpload.baseline} ms)")
            autoUploadApplied = applied
            session.applySettings(effectivePack())
        }
    }

    /** Tells the networks apart, for what is remembered of each box (OPT-16); set by the app, null when unknown. */
    @Volatile var networkKey: () -> String? = { null }
    private val boxMemory by lazy { BoxMemory(File(dataDir, "box.json")) }

    /** The network [boxGuard] watches, "" when unknown; null = to be read again. */
    private var boxNetwork: String? = null
    private var boxGuard = BoxGuard()

    @Volatile private var boxPace: BoxGuard.Pace? = null

    /** [BtSettings.utpConnectTimeoutMs] as the delay of the line allows it now (OPT-21), null = as set. */
    @Volatile private var utpWait: Int? = null

    /** Pings answered since the last step: the alerts' thread never waits for [sessionLock]. */
    private val boxAnswers = java.util.concurrent.ConcurrentLinkedQueue<Long>()

    /** OPT-16: the box no longer takes new connections, the calls are held back. */
    val boxSaturated: Boolean get() = boxGuard.saturated
    internal val boxLoad: Int get() = boxGuard.load
    internal val boxState: String get() = synchronized(sessionLock) { boxGuard.toString() }
    internal val freshCount: Int get() = freshNodes.size
    internal val boxKnown: BoxGuard.Memory get() = boxGuard.memory
    internal val callPace: BoxGuard.Pace? get() = boxPace

    /** Value of a libtorrent setting in the running session, by its name (tests). */
    internal fun appliedSetting(name: String): String = RawSettings.valueOf(session.settings(), RawSettings.all.first { it.name == name })

    /** The user's settings with the pace [BoxGuard] allows now. */
    private fun paced(s: BtSettings): BtSettings {
        val pace = boxPace
        return s.copy(
            connectionsPerSecond = pace?.perSecond ?: s.connectionsPerSecond, unansweredPerTorrent = s.effectiveUnanswered, torrentConnectBoost = pace?.boost ?: s.torrentConnectBoost,
            utpConnectTimeoutMs = utpWait ?: s.utpConnectTimeoutMs,
        )
    }

    /** A download wants peers and more of them could help: its line is not full yet. */
    private fun hurry(): Boolean {
        val limit = settings.downloadLimit
        val lineFull = autoUpload.holding || (limit > 0 && session.downloadRate() >= limit * 0.9)
        return !lineFull && wantsPeers()
    }

    private fun wantsPeers(): Boolean =
        System.nanoTime() / 1_000_000 < hurryUntil || _torrents.value.any { it.state == TransferState.DOWNLOADING || it.state == TransferState.STALLED || it.state == TransferState.METADATA }

    private fun wantedPace(): BoxGuard.Wanted {
        val s = settings
        val trips = pingTimes.map { it.second }
        return BoxGuard.Wanted(
            s.connectionsPerSecond, s.effectiveBurst, s.torrentConnectBoost.coerceIn(0, BtSettings.CONNECT_BOOST_MAX), hurry(), s.protectBox, s.dht,
            utpWaitMs = s.rawOverrides["utp_connect_timeout"]?.trim()?.toIntOrNull() ?: utpWait ?: s.utpConnectTimeoutMs,
            answerMs = if (trips.isEmpty()) null else UtpWait.slowTrip(trips),
        )
    }

    private fun boxStep(now: Long) {
        if (boxNetwork == null) {
            val network = networkKey().orEmpty()
            boxNetwork = network
            boxGuard = BoxGuard(boxMemory.of(network.ifEmpty { null }))
        }
        while (true) boxGuard.nodes.answered(boxAnswers.poll() ?: break)
        val c = insights.counters.value
        val called = (c["peer.connection_attempts"] ?: return) + (c["peer.boost_connection_attempts"] ?: 0)
        val s = settings
        val wasSaturated = boxGuard.saturated
        val next = boxGuard.step(now, called, (c["peer.num_peers_connected"] ?: 0).toInt(), wantedPace())
        if (boxGuard.saturated != wasSaturated) {
            Journal.i(TAG, if (wasSaturated) "Box : elle répond de nouveau, les appels reprennent" else "Box saturée (environ ${boxGuard.load} connexions) : appels de pairs suspendus, plafond ${boxGuard.memory.ceiling}")
        }
        boxMemory.save(boxNetwork?.ifEmpty { null }, boxGuard.memory)
        applyPace(next, s)
    }

    private fun applyPace(next: BoxGuard.Pace, s: BtSettings) {
        val wait = UtpWait.of(pingTimes.map { it.second }, s.utpConnectTimeoutMs, utpWait)
        if (next == boxPace && wait == utpWait) return
        boxPace = next
        utpWait = wait
        // only these: the whole set is built from them too (settingsPackNow)
        val pack = SettingsPack()
        val forced = s.rawOverrides.keys
        fun put(name: String, v: Int) { if (name !in forced) RawSettings.apply(pack, name, v.toString()) }
        put("connection_speed", next.perSecond)
        put("torrent_connect_boost", next.boost)
        put("utp_connect_timeout", (wait ?: s.utpConnectTimeoutMs).coerceIn(100, 60_000))
        session.applySettings(pack)
    }

    private fun sendPings(now: Long, seconds: Int) {
        if (!settings.autoUploadLimit && !settings.protectBox) return
        // a young table is read again soon: the same few nodes say nothing of a box, which already knows them
        val readAgain = if (pingNodes.size < BoxGuard.FEW_NODES) 10_000 else 5 * 60_000
        if (pingNodes.isEmpty() || now - pingNodesAt > readAgain) {
            pingNodesAt = now
            pingNodes = runCatching {
                // dht_state and its vectors point into the session_params: each node is copied
                // (an owned udp_endpoint) while that object is still reachable
                val params = session.swig().session_state(org.libtorrent4j.swig.session_handle.save_dht_state)
                val st = params.getDht_state()
                val v4 = st.getNodes(); val v6 = st.getNodes6()
                val copied = (0 until v4.size).map { org.libtorrent4j.UdpEndpoint(org.libtorrent4j.swig.udp_endpoint(v4.get(it))) } +
                    (0 until v6.size).map { org.libtorrent4j.UdpEndpoint(org.libtorrent4j.swig.udp_endpoint(v6.get(it))) }
                // kept reachable past the copies (Reference.reachabilityFence needs Android 9)
                dhtStateHeld = params
                copied.shuffled()
            }.getOrDefault(emptyList())
        }
        pingSent.entries.removeIf { now - it.value > 20_000 }
        // more of them while many peers are called: the answer about the box must come fast (OPT-16)
        val guarded = settings.protectBox
        // the known nodes give the delay of the line, and name others that the box has never seen
        val askKnown = starting || freshNodes.size < FreshNodes.ENOUGH
        val asks = if (settings.autoUploadLimit || (guarded && askKnown)) 3 else 0
        if (pingNodes.isNotEmpty()) repeat(asks) {
            val node = pingNodes[(pingTurn++).mod(pingNodes.size)]
            val seq = pingSeq++
            pingSent[seq] = now
            pingsSentCount++
            query(node, seq, if (guarded) "find_node" else "ping")
        }
        if (guarded) pingForBox(now, seconds)
    }

    /** The questions [boxGuard] wants answered in the next [seconds]: nodes it knows, then new ones. */
    private fun pingForBox(now: Long, seconds: Int) {
        for (node in witnesses.take(boxGuard.witnessesWanted * seconds / 2, now)) {
            val seq = pingSeq++
            boxGuard.nodes.askedAgain(seq, now)
            query(node, seq, "ping")
        }
        repeat((boxGuard.pingsWanted * seconds + 1) / 2) {
            val node = freshNodes.take() ?: return
            val seq = pingSeq++
            boxGuard.nodes.asked(seq, now)
            query(org.libtorrent4j.UdpEndpoint(node.host, node.port), seq, "ping")
        }
    }

    /** Nodes named by others and not asked by us yet: a ping to one is a new connection for the box (OPT-16). */
    private val freshNodes = FreshNodes()
    private val witnesses = BoxWitnesses<org.libtorrent4j.UdpEndpoint>()

    /** Another network or another session: its own box, read at the next step, and the user's own pace until then. */
    private fun forgetBox() {
        boxNetwork = null
        boxPace = null
        // the answers of the old network say nothing of the new line
        utpWait = null
        pingTimes.clear()
        pingSent.clear()
        wasHurried = false
        witnesses.clear()
    }

    private fun query(node: org.libtorrent4j.UdpEndpoint, seq: Long, q: String) {
        val e = org.libtorrent4j.swig.entry()
        e.set("q", q)
        val a = org.libtorrent4j.swig.entry(org.libtorrent4j.swig.entry.data_type.dictionary_t)
        if (q == "find_node") a.set("target", Vectors.bytes2byte_vector(kotlin.random.Random.nextBytes(20)))
        e.set("a", a)
        if (settings.protectBox) witnesses.asked(seq, node)
        session.swig().dht_direct_request(node.swig(), e, seq)
    }

    private fun onPingAnswer(a: org.libtorrent4j.alerts.DhtDirectResponseAlert) {
        val sent = pingSent.remove(a.userdata())
        val response = a.response()
        // A timeout comes back as an empty answer: no round trip to count.
        if (!isAnswer(response.swig())) return
        witnesses.answered(a.userdata(), System.nanoTime() / 1_000_000)
        if (sent == null) {
            boxAnswers += a.userdata()
            return
        }
        if (settings.protectBox) {
            readScrapeAnswer(response.swig())?.let { freshNodes.add(it.nodes) }
            // the nodes read point into this object's memory: kept reachable until they are copied
            pingResponseHeld = response
        }
        val now = System.nanoTime() / 1_000_000
        pingTimes.addLast(now to (now - sent).toInt())
        pingAnswers++
    }

    @Volatile var pingsSentCount = 0
        private set
    internal fun pingNodeCount() = pingNodes.size
    internal fun dhtNodeCount() = synchronized(sessionLock) { session.dhtNodes() }
    /** DHT pings answered since start (test hook and diagnostics). */
    @Volatile var pingAnswers = 0
        private set

    /**
     * Which peers the speed limits cover. libtorrent puts local-network peers in a class of
     * their own with no limit; with [BtSettings.limitLanPeers] every address shares the global
     * class instead. The default layout below is libtorrent's own (session_impl.cpp).
     */
    private fun applyPeerClasses() = runCatching {
        val f = org.libtorrent4j.swig.ip_filter()
        fun rule(a: String, b: String, cls: Int) {
            val ec = error_code()
            val x = org.libtorrent4j.swig.address.from_string(a, ec)
            val y = org.libtorrent4j.swig.address.from_string(b, ec)
            if (ec.value() == 0) f.add_rule(x, y, 1L shl cls)
        }
        rule("0.0.0.0", "255.255.255.255", GLOBAL_PEER_CLASS)
        rule("::", "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff", GLOBAL_PEER_CLASS)
        if (!settings.limitLanPeers) for ((a, b) in LOCAL_RANGES) rule(a, b, LOCAL_PEER_CLASS)
        session.swig().set_peer_class_filter(f)
    }

    // ---- Streaming ----

    /** Where file [index] lies, its priority left as it is. */
    private fun layout(id: String, index: Int): StreamFile? = synchronized(sessionLock) {
        val h = handle(id) ?: return null
        val ti = h.torrentFile() ?: return null
        val fs = ti.files()
        if (index !in 0 until fs.numFiles() || fs.padFileAt(index)) return null
        namesOf(h, fs).let { n -> StreamFile(File(n.path(index, h.savePath())), fs.fileSize(index), fs.fileOffset(index), fs.pieceLength(), n.path(index)) }
    }

    /** Engine side of the stream server: file layout, pieces we have, urgent pieces. */
    val streamSource = object : StreamSource {
        override fun file(id: String, index: Int): StreamFile? {
            val f = layout(id, index) ?: return null
            // a file left out is downloaded once a player really opens it
            if (!leftOut(id, index)) return f
            synchronized(sessionLock) { handle(id)?.filePriority(index, org.libtorrent4j.Priority.DEFAULT) }
            // libtorrent shows the new priority once the pieces already there are copied into the file: zeros until then
            val deadline = System.currentTimeMillis() + 10_000
            while (leftOut(id, index) && System.currentTimeMillis() < deadline) Thread.sleep(20)
            return layout(id, index) // renamed or moved meanwhile
        }

        private fun leftOut(id: String, index: Int): Boolean =
            synchronized(sessionLock) { handle(id)?.filePriority(index) == org.libtorrent4j.Priority.IGNORE }

        /**
         * A piece counts only once it is hashed AND written out: libtorrent keeps fresh pieces
         * in its write buffer for a while, and the file would read as zeros until then.
         */
        override fun have(id: String, piece: Int): Boolean = synchronized(sessionLock) {
            val h = handle(id) ?: return false
            if (!h.havePiece(piece)) return false
            val st = flushState.getOrPut(id) { FlushState() }
            synchronized(st) {
                if (piece in st.flushed) return true
                if (st.requested.isEmpty()) {
                    // Everything we have now will be on disk when the flush completes.
                    val total = h.torrentFile()?.numPieces() ?: 0
                    for (p in 0 until total) if (h.havePiece(p)) st.requested += p
                    h.flushCache()
                }
            }
            false
        }

        override fun want(id: String, first: Int, count: Int): Unit = synchronized(sessionLock) {
            val h = handle(id) ?: return
            val total = h.torrentFile()?.numPieces() ?: return
            val missing = (0 until count).filter { first + it < total && !h.havePiece(first + it) }
            // nothing to fetch: a paused torrent stays paused
            if (missing.isEmpty()) return
            if (h.status().flags().and_(TorrentFlags.PAUSED).non_zero() && !errors.containsKey(id)) resume(id)
            for (i in missing) h.setPieceDeadline(first + i, 300 + i * 150)
        }
    }

    @Volatile private var streamServer: StreamServer? = null

    private class FlushState { val flushed = HashSet<Int>(); val requested = HashSet<Int>() }
    private val flushState = ConcurrentHashMap<String, FlushState>()

    private fun onFlushed(a: org.libtorrent4j.alerts.CacheFlushedAlert) = runCatching {
        val st = flushState[idOf(a.handle())] ?: return@runCatching
        synchronized(st) { st.flushed += st.requested; st.requested.clear() }
    }

    /** Address a video player can open to play file [index] while it downloads. */
    fun streamUrl(id: String, index: Int): String? {
        val f = layout(id, index) ?: return null
        val srv = streamServer ?: synchronized(this) { streamServer ?: StreamServer(streamSource).also { streamServer = it } }
        return srv.url(id, index, f.name)
    }

    /**
     * LG-2: which parts of file [index] are already downloaded, in [buckets] slices, for the
     * progress bar of the built-in player; null when the torrent or the file is unknown.
     */
    fun fileAvailability(id: String, index: Int, buckets: Int = 200): BooleanArray? {
        val f = layout(id, index) ?: return null
        return fr.lillite.partage.core.media.Availability.buckets(f.offset, f.size, f.pieceLength, buckets) { streamSource.have(id, it) }
    }

    /**
     * LG-32: asks for the parts that let file [index] start at once ([ask]; its start, its end, and
     * the place [resumeShare] it resumes at), behind the urgent pieces of the file playing. True when
     * its first seconds can be read without asking the network for anything (the stream asks for
     * what lies ahead of it too). A paused torrent, or a file the user left out, stays as it is.
     */
    fun prepareFile(id: String, index: Int, resumeShare: Double, ask: Boolean): Boolean = synchronized(sessionLock) {
        val h = handle(id) ?: return false
        val fs = h.torrentFile()?.files() ?: return false
        if (index !in 0 until fs.numFiles() || fs.padFileAt(index)) return false
        if (h.filePriority(index) == org.libtorrent4j.Priority.IGNORE) return false
        if (ask && !h.status().flags().and_(TorrentFlags.PAUSED).non_zero()) {
            NextUp.pieces(fs.fileOffset(index), fs.fileSize(index), fs.pieceLength(), resumeShare).filterNot { h.havePiece(it) }
                .forEachIndexed { i, p -> h.setPieceDeadline(p, 5_000 + i * 500) }
        }
        return NextUp.toLoad(fs.fileOffset(index), fs.fileSize(index), fs.pieceLength()).all { h.havePiece(it) }
    }

    /**
     * LG-32: what [prepareFile] asked for file [index] is no longer urgent: its pieces go back to the
     * priority of the file, except those shared with file [playing] (-1: none).
     */
    fun unprepareFile(id: String, index: Int, playing: Int): Unit = synchronized(sessionLock) {
        val h = handle(id) ?: return
        val fs = h.torrentFile()?.files() ?: return
        if (index !in 0 until fs.numFiles()) return
        fun pieces(i: Int) = (fs.fileOffset(i) / fs.pieceLength()).toInt()..((fs.fileOffset(i) + maxOf(fs.fileSize(i), 1) - 1) / fs.pieceLength()).toInt()
        val kept = if (playing in 0 until fs.numFiles()) pieces(playing) else IntRange.EMPTY
        val priority = h.filePriority(index)
        for (p in pieces(index)) if (p !in kept && !h.havePiece(p)) {
            h.resetPieceDeadline(p)
            // libtorrent leaves a piece whose deadline is taken back at its lowest priority
            h.piecePriority(p, priority)
        }
    }

    // ---- Torrent creation ----

    /**
     * Creates a .torrent from [req]. With [seed], it is added at once, already complete,
     * so the files are shared from where they are.
     */
    @Suppress("LongParameterList") // LF-12: a shared folder's torrent is seeded in place
    suspend fun createTorrent(
        req: CreateRequest,
        seed: Boolean,
        cancelled: () -> Boolean = { false },
        inPlace: Boolean = false,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): ByteArray =
        withContext(Dispatchers.IO) {
            if (seed) NetGuard.check() // VP-8: said at once, not after the files were read
            val bytes = TorrentCreator.create(withPublicTrackers(req), cancelled, progress)
            if (seed) {
                if (!session.isRunning) start()
                addTorrentBytesEx(
                    bytes,
                    AddOptions(
                        savePath = req.source.absoluteFile.parentFile.absolutePath, skipHashCheck = true, origin = TorrentOrigin.CREATED,
                        superSeeding = req.seedSuperSeeding, category = req.seedCategory.trim(), tags = req.seedTags, inPlace = inPlace,
                    ),
                )
            }
            bytes
        }

    /** Limits that libtorrent keeps per torrent rather than per session. */
    private fun applyPerTorrent(h: TorrentHandle) {
        h.swig().set_max_connections(settings.connectionsPerTorrent)
        h.swig().set_max_uploads(settings.uploadSlotsPerTorrent)
    }

    /**
     * Top priority for the first and last pieces of every wanted file ([firstLastPieces]).
     * Changing file priorities resets piece priorities, so this runs again after each change.
     */
    private fun applyFirstLast(h: TorrentHandle) {
        if (!(meta[idOf(h)].firstLast ?: settings.firstLastPiecesFirst)) return
        val fs = h.torrentFile()?.files() ?: return
        val files = (0 until fs.numFiles()).map { FileSpan(fs.fileOffset(it), fs.fileSize(it), fs.padFileAt(it)) }
        val wanted = h.filePriorities().map { it != org.libtorrent4j.Priority.IGNORE }
        val pieces = firstLastPieces(files, wanted, fs.pieceLength(), fs.numPieces())
        if (pieces.isEmpty()) return
        val prios = h.piecePriorities()
        var changed = false
        for (p in pieces) if (p < prios.size && prios[p] != org.libtorrent4j.Priority.TOP_PRIORITY) {
            prios[p] = org.libtorrent4j.Priority.TOP_PRIORITY; changed = true
        }
        if (changed) h.prioritizePieces(prios)
    }

    /**
     * Every torrent of the clear session; with [anonymousToo], the anonymous ones as well. LH-14: off by
     * default, so that no work of ours beside libtorrent (scrapes, FTP and web seeds, the Vuze DHT, mirrors…)
     * ever touches an anonymous torrent from our own address; only the safe local work asks for them.
     */
    private fun forEachHandle(anonymousToo: Boolean = false, block: (TorrentHandle) -> Unit) {
        val all = TorrentHandle.all(session.swig()) + if (anonymousToo) anonymous.all() else emptyList()
        all.filter { it.isValid && !isTemporary(it) }.forEach { runCatching { block(it) } }
    }

    override fun accepts(link: ParsedLink) = link is ParsedLink.Magnet || link is ParsedLink.TorrentUrl

    override suspend fun add(link: ParsedLink): String = withContext(Dispatchers.IO) {
        check(session.isRunning) { "BitTorrent n'est pas démarré" }
        when (link) {
            is ParsedLink.Magnet -> addMagnet(link.raw, AddOptions(origin = TorrentOrigin.LINK)).id
            is ParsedLink.TorrentUrl -> addTorrentBytes(fetchTorrent(link.url), AddOptions(origin = TorrentOrigin.LINK, originDetail = PrivateTrackers.hostOf(link.url).orEmpty()))
            else -> error("Lien non pris en charge par BitTorrent")
        }
    }

    /** Adds a .torrent file's content (opened from the phone or downloaded). */
    suspend fun addTorrentBytes(data: ByteArray, opts: AddOptions = AddOptions()): String =
        addTorrentBytesEx(data, opts).id

    suspend fun addTorrentBytesEx(data: ByteArray, opts: AddOptions = AddOptions()): AddResult = withContext(Dispatchers.IO) {
        check(session.isRunning) { "BitTorrent n'est pas démarré" }
        addParams(loadTorrent(data), opts, data).also {
            Journal.i(TAG, "Fichier .torrent ajouté : ${it.id}" + if (it.duplicate) " (déjà présent)" else "")
            if (!it.duplicate) keepTorrent(it.id, data)
        }
    }

    /** The torrent is added already: a copy that cannot be written (storage full) is no failure of the add. */
    private fun keepTorrent(id: String, bytes: ByteArray) {
        runCatching { File(torrentsDir, "$id.torrent").writeBytesAtomically(bytes) }.onFailure { Journal.w(TAG, "Copie du .torrent de $id non gardée", it) }
    }

    /** Adds a magnet link with the add screen's choices. */
    suspend fun addMagnet(uri: String, opts: AddOptions = AddOptions()): AddResult = withContext(Dispatchers.IO) {
        check(session.isRunning) { "BitTorrent n'est pas démarré" }
        // LF-10: a BEP 46 link is followed, wherever a magnet is accepted; the torrent it points to is added
        MutableLink.parse(uri)?.let { link ->
            val known = mutables.subscriptions.value.any { it.key == link.key }
            val sub = mutables.subscribe(link)
            if (sub.torrentId.isEmpty()) throw MutableWaiting()
            // followed before, its torrent taken out of the list by the user: it comes back with a new version only
            check(withHandle(sub.torrentId) { true } == true) { fr.lillite.partage.core.i18n.Texts.get("bt.mutable.removed") }
            return@withContext AddResult(sub.torrentId, duplicate = known)
        }
        val ec = error_code()
        val atp = libtorrent.parse_magnet_uri(uri, ec)
        if (ec.value() != 0) error("Lien magnet invalide : " + ec.message())
        // LC-14: the .torrent named by « xs= », when it really is this torrent, spares the metadata wait
        // LH-14: an anonymous magnet fetches nothing itself (« xs= », web seeds): only its tunnels speak for it
        val clear = hopsFor(atp, opts) <= 0
        if (clear) exactSource(uri, atp)?.let { bytes -> return@withContext addExact(bytes, atp, opts) }
        if (clear && settings.organize.magnetWebSeeds && !isPrivate(atp)) MagnetSources.of(uri).acceptable.takeIf { it.isNotEmpty() }?.let { seeds ->
            seeds.forEach { atp.url_seeds.add(it) }
            magnetSeeds[atp.info_hashes.get_best().to_hex()] = seeds
        }
        addParams(atp, opts).also { Journal.i(TAG, "Magnet ajouté : ${it.id}" + if (it.duplicate) " (déjà présent)" else "") }
    }

    /** LC-14: the .torrent of « xs= », with the magnet's own trackers and web seeds for a public torrent. */
    private fun addExact(bytes: ByteArray, magnet: add_torrent_params, opts: AddOptions): AddResult {
        val atp = loadTorrent(bytes)
        if (!isPrivate(atp)) {
            val known = trackerUrls(atp).toSet()
            trackerUrls(magnet).filter { it !in known && Trackers.valid(it) }.forEach { atp.trackers.add(it) }
            val seeds = magnet.url_seeds
            for (i in 0 until seeds.size) atp.url_seeds.add(seeds.get(i))
            val peers = magnet.getPeers()
            for (i in 0 until peers.size) atp.getPeers().add(peers.get(i))
        }
        return addParams(atp, opts, bytes).also {
            Journal.i(TAG, "Magnet ajouté depuis son lien xs= : ${it.id}" + if (it.duplicate) " (déjà présent)" else "")
            if (!it.duplicate) keepTorrent(it.id, bytes)
        }
    }

    /** LC-14, LC-22: the magnet's « xs= » .torrent (HTTPS, 10 Mo at most), only if its hash is the magnet's; a private one only from its tracker's host. */
    private fun exactSource(uri: String, atp: add_torrent_params): ByteArray? {
        if (!settings.organize.magnetExactSource) return null
        val trackers = trackerUrls(atp)
        val private = isPrivate(atp)
        val want = atp.info_hashes.get_best().to_hex()
        // two addresses at most: the add must not wait long
        for (url in MagnetSources.of(uri).exact.take(2)) {
            if (!MagnetSources.allowed(url, private, trackers)) continue
            val bytes = runCatching { fetchTorrent(url) }.getOrNull()?.takeIf { it.size <= EXACT_SOURCE_MAX } ?: continue
            val got = runCatching { TorrentInfo(bytes).swig().info_hashes().get_best().to_hex() }.getOrNull()
            if (got == want) return bytes
            Journal.w(TAG, "Lien xs= ignoré : ce n'est pas le même torrent")
        }
        return null
    }

    private fun trackerUrls(atp: add_torrent_params): List<String> = atp.trackers.let { v -> (0 until v.size).map { v.get(it) } }

    /** Reads a .torrent without adding it: name, size, files, hashes, for the add screen. */
    fun preview(data: ByteArray): TorrentPreview {
        val atp = loadTorrent(data) // validates size and format
        val trackers = trackerUrls(atp)
        val ti = TorrentInfo(data)
        val fs = ti.files()
        val hashes = ti.swig().info_hashes()
        return TorrentPreview(
            id = hashes.get_best().to_hex(),
            v1Hash = if (hashes.has_v1()) hashes.getV1().to_hex() else null,
            v2Hash = if (hashes.has_v2()) hashes.getV2().to_hex() else null,
            name = ti.name(),
            totalSize = ti.totalSize(),
            pieceLength = ti.pieceLength(),
            pieces = ti.numPieces(),
            isPrivate = PrivateTrackers.isPrivate(ti.isPrivate, trackers),
            trackers = trackers,
            files = (0 until fs.numFiles()).map { i ->
                TorrentFileEntry(i, fs.filePath(i), fs.fileSize(i), fs.padFileAt(i))
            },
            torrentBytes = data,
        )
    }

    /**
     * Gets a magnet's metadata from peers (DHT, trackers, x.pe) so the add screen can
     * show its files. Returns null when no peer answered within [timeoutSeconds].
     */
    /**
     * Asks peers for the file list of a magnet without downloading anything. Cancellable:
     * cancelling the coroutine removes the temporary torrent at once, so the same magnet
     * can be added for real right after (the add screen does exactly that).
     */
    suspend fun fetchMetadata(magnet: String, timeoutSeconds: Int = 60, anonymousHops: Int = 0, i2pOnly: Boolean = false): TorrentPreview? = withContext(Dispatchers.IO) {
        check(session.isRunning) { "BitTorrent n'est pas démarré" }
        val ec = error_code()
        val atp = libtorrent.parse_magnet_uri(magnet, ec)
        require(ec.value() == 0) { "Lien magnet invalide" }
        Journal.debug(TAG) { "Métadonnées demandées pour ${atp.info_hashes.get_best().to_hex()}" }
        val hashes = idsOf(atp)

        // Already in the list for real: show what it has, add nothing.
        fun known(): ByteArray? {
            val h = handleOf(hashes)
            // LH-14: an anonymous torrent waiting for its tunnels is never read in the clear
            if (h == null) return if (hashes.any { anonymous.isAnonymous(it) }) ByteArray(0) else null
            return if (isTemporary(h)) null else h.torrentFile()?.let(::torrentBytesOf) ?: ByteArray(0)
        }
        synchronized(sessionLock) { known() }?.let { return@withContext if (it.isEmpty()) null else preview(it) }

        atp.save_path = metadataDir.apply { mkdirs() }.absolutePath
        atp.flags = atp.flags.and_(TorrentFlags.AUTO_MANAGED.inv()).and_(TorrentFlags.PAUSED.inv()).or_(TorrentFlags.UPLOAD_MODE)
        // A magnet of a private tracker: its file list comes from that tracker's peers only.
        if (isPrivate(atp)) atp.flags = atp.flags.or_(PRIVATE_FLAGS)
        // IP-1: a read for the I2P catalogue stays on I2P whatever « torrents mixtes » says: never asked
        // on the clear DHT, LSD or PEX, so a hash heard on the I2P DHT never links it to our address
        if (i2pOnly) atp.flags = atp.flags.or_(TorrentFlags.I2P_TORRENT).or_(PRIVATE_FLAGS)
        var h: TorrentHandle? = null
        // LH-14: the file list of an anonymous torrent is asked through its tunnels too, never in the clear
        val target = if (anonymousHops <= 0) {
            session
        } else {
            synchronized(sessionLock) { anonymous.sessionFor(anonymousHops, settings, anonymousTunnels) }
                ?: error("Les tunnels anonymes ne sont pas encore prêts : réessayez dans un instant")
        }
        val reading = MetadataClaims.Reading(target)
        try {
            var added: ByteArray? = null
            h = synchronized(sessionLock) {
                check(session.isRunning) { "BitTorrent n'est pas démarré" }
                // added for real since the first look: libtorrent would give back the user's own torrent, removed at the end
                added = known()
                if (added != null) return@synchronized null
                hashes.forEach { fetching.claim(it, reading) }
                TorrentHandle(target.swig().add_torrent(atp, ec))
            }
            added?.let { return@withContext if (it.isEmpty()) null else preview(it) }
            require(ec.value() == 0 && h?.isValid == true) { ec.message() }
            val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
            while (System.currentTimeMillis() < deadline) {
                val bytes = synchronized(sessionLock) {
                    check(session.isRunning) { "BitTorrent arrêté" }
                    // the user added it for real meanwhile: this copy is gone
                    if (!h.isValid) return@withContext known()?.takeIf { it.isNotEmpty() }?.let { preview(it) }
                    h.torrentFile()?.let(::torrentBytesOf)
                }
                if (bytes != null) return@withContext preview(bytes)
                kotlinx.coroutines.delay(250)
            }
            null
        } finally {
            h?.let { handle ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    // another reading of the same torrent goes on with it, and removes it
                    val last = synchronized(sessionLock) {
                        val last = !fetching.shared(reading)
                        if (last && session.isRunning && target.isRunning) runCatching { target.swig().remove_torrent(handle.swig()) }
                        if (last) fetching.end(reading) else fetching.release(reading)
                        last
                    }
                    // Wait until it is really gone, so that adding the same torrent next is not taken for a duplicate.
                    val until = System.currentTimeMillis() + if (last) 5_000 else 0
                    while (System.currentTimeMillis() < until && synchronized(sessionLock) { session.isRunning && runCatching { handle.isValid }.getOrDefault(false) }) kotlinx.coroutines.delay(50)
                }
            }
            fetching.release(reading)
        }
    }

    /** A minimal .torrent around the info dictionary received from peers. */
    private fun torrentBytesOf(ti: TorrentInfo): ByteArray {
        val span = ti.swig().get_info_section()
        val n = span.size().toInt()
        val info = ByteArray(n) { span.at(it.toLong()) }
        return "d4:info".toByteArray() + info + "e".toByteArray()
    }

    /** Info-hashes being fetched for their metadata only. */
    private val fetching = MetadataClaims()

    /** Every id a torrent about to be added may be known by: a hybrid one has two (v1, truncated v2). */
    private fun idsOf(atp: add_torrent_params): Set<String> = atp.info_hashes.let {
        setOfNotNull(it.get_best().to_hex(), if (it.has_v1()) it.getV1().to_hex() else null)
    }

    private fun handleOf(ids: Set<String>): TorrentHandle? = ids.firstNotNullOfOrNull { handle(it) }

    /** Takes out of the sessions the copies of [ids] that are there for their file list only (under [sessionLock]). */
    private fun dropTemporary(ids: Set<String>) {
        var h = handleOf(ids)
        // at most one in the clear session and one in each anonymous one
        var left = 1 + AnonymousSessions.HOPS.count()
        while (h != null && isTemporary(h) && left-- > 0) {
            if (session.find(h.infoHash()) != null) session.remove(h) else anonymous.remove("", h, false)
            h = handleOf(ids)
        }
        fetching.drop(ids)
    }

    /** Where the torrents of [fetching] are put: no download of the user's is ever there. */
    private val metadataDir = File(dataDir, "metadata")

    /**
     * In the session for its file list only. Asked by every id of the torrent: that of a hybrid one
     * changes (v1 to v2) as soon as its file list comes, before [fetchMetadata] can note the new one.
     */
    private fun isTemporary(h: TorrentHandle): Boolean = !fetching.isEmpty && idsBeforeMetadata(h).any { it in fetching }

    // ---- DHT crawler (BEP 51) feeding the local index ----

    /** Called for each torrent the DHT crawler adds to the index (the live feed). */
    @Volatile var onDhtFound: ((DhtEntry) -> Unit)? = null

    /** RS-43 bench only: each hash queued for its metadata (sampled or heard passively, not yet indexed). */
    @Volatile internal var onDhtHeard: ((String) -> Unit)? = null

    /** RS-79: a « name only » torrent taken out of the index (private or banned): the feeds forget it too. */
    @Volatile var onDhtRemoved: ((String) -> Unit)? = null

    val dhtIndex: DhtIndex by lazy { DhtIndex(File(dataDir, "dht-index.jsonl"), sizeChoice = { indexSize }) }

    /** RS-109: the size of the index the user chose (null: automatic), read by the index at each look. */
    @Volatile var indexSize: DhtIndex.SizeChoice? = null

    data class CrawlStatus(
        val running: Boolean = false, val nodes: Int = 0, val sampled: Long = 0, val fetched: Long = 0, val indexed: Int = 0,
        /** RS-8: info-hashes heard from other nodes' lookups and announces (no request of ours). */
        val passive: Long = 0,
        /** RS-9/RS-13: crawl and metadata fetches at the faster pace (Wi-Fi on the charger). */
        val boosted: Boolean = false,
        /** RS-14: samples that came from IPv6 nodes. */
        val sampledV6: Long = 0,
        /** RS-55: full power (app on screen, or Wi-Fi on the charger). */
        val fullPower: Boolean = false,
        /** RS-51/RS-52: metadata workers and BEP 51 requests per second right now. */
        val workers: Int = 0,
        val rate: Int = 0,
        /** Torrents waiting for their metadata. */
        val waiting: Int = 0,
        /** RS-49: the funnel, step by step. */
        val funnel: IndexFunnel.Snapshot = IndexFunnel.Snapshot(),
        /** RS-64/RS-70: where the index is kept, its size on disk and how many torrents it may hold. */
        val store: String = "",
        val storeBytes: Long = 0,
        val capacity: Int = 0,
    )
    private val _crawl = MutableStateFlow(CrawlStatus())
    val crawl: StateFlow<CrawlStatus> = _crawl.asStateFlow()

    private val crawlNodes = java.util.ArrayDeque<Pair<String, Int>>()
    private val crawlAsked = java.util.Collections.newSetFromMap(object : java.util.LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Boolean>?) = size > CRAWL_ASKED_MAX
    })
    /** RS-11: hashes waiting for their metadata, the most seen first (see [PopularQueue]). */
    @Volatile private var metaQueue = PopularQueue(META_QUEUE_MAX)

    /** Bench only: the metadata queue in plain arrival order, as before RS-11. */
    internal fun arrivalOrderIndex() {
        metaQueue = PopularQueue(META_QUEUE_MAX, popularFirst = false)
    }

    /** Metadata fetches tried by the index, and how many found the metadata (RS-11 bench). */
    internal val metaTried = java.util.concurrent.atomic.AtomicLong()
    private val sampled = java.util.concurrent.atomic.AtomicLong()
    /** Hashes already tried, so the same sample is not fetched again from every node that holds it. */
    private val triedHashes = RecentHashes()
    /**
     * Nodes worth asking again, by due time: a node that brought new hashes is asked again once the
     * interval it gives is over (BEP 51; its sample does not change before), at least 1 min later.
     */
    private val resample = java.util.PriorityQueue<Triple<Long, String, Int>>(compareBy { it.first })
    private val fetched = java.util.concurrent.atomic.AtomicLong()

    /** RS-8: new torrents heard passively (dht_get_peers / dht_announce alerts), each counted once. */
    private val passiveHeard = java.util.concurrent.atomic.AtomicLong()
    /** RS-14: samples received from IPv6 nodes. */
    private val sampledV6 = java.util.concurrent.atomic.AtomicLong()

    /**
     * Whether the phone is on its charger: the app sets it (Engines). With [BtSettings.dhtCrawlBoost],
     * the crawler then asks more nodes per second and fetches more metadata at once (RS-9, RS-13).
     */
    @Volatile var onCharger: () -> Boolean = { false }

    internal fun crawlBoosted(): Boolean = settings.dhtCrawlBoost && runCatching { onCharger() }.getOrDefault(false)

    /** RS-55: whether the app is on screen; whether the link is mobile data; whether the phone is cool. The app sets them. */
    @Volatile var appForeground: () -> Boolean = { false }
    @Volatile var onMetered: () -> Boolean = { false }
    @Volatile var thermalOk: () -> Boolean = { true }

    /**
     * RS-51/RS-52/RS-55: the index at full power: Wi-Fi on the charger (RS-9), or the app on screen
     * (on mobile data too unless the user excludes it). In the background the usual pace stays.
     */
    internal fun indexFullPower(): Boolean {
        if (!settings.dhtIndexer) return false
        if (crawlBoosted()) return true
        if (!settings.dhtFullPowerForeground || !runCatching { appForeground() }.getOrDefault(false)) return false
        return settings.dhtFullPowerMobile || !runCatching { onMetered() }.getOrDefault(false)
    }

    @Volatile internal var pace = IndexPace()
        private set

    /** Bench only (lot 11): a fixed pace, as before the adaptive one (8 workers, 10 requests per second). */
    internal fun fixedPace(workers: Int, rate: Int) {
        pace = IndexPace(minWorkers = workers, maxWorkers = workers, minRate = rate, maxRate = rate)
    }
    internal val funnel = IndexFunnel()
    private val parked = ParkedHashes()

    /** Metadata workers allowed right now. */
    internal fun indexWorkers(): Int = when {
        !indexFullPower() -> META_WORKERS
        // Only libtorrent reads (proxy, forced encryption…): 8 at once, more workers would just wait.
        !fastMetadataAllowed() -> minOf(pace.workers, META_WORKERS_BOOSTED)
        else -> pace.workers
    }

    /** BEP 51 requests per second right now. */
    internal fun crawlRate(): Int = if (indexFullPower()) pace.rate else CRAWL_RATE

    /**
     * RS-50: our own BEP 9 reader goes over plain TCP from the phone's address: never when the
     * user wants peers behind a proxy, on a chosen interface, encrypted only, or anonymous.
     */
    internal fun fastMetadataAllowed(): Boolean = settings.dhtFastMetadata && settings.dht &&
        (settings.proxyType == ProxyType.NONE || !settings.proxyPeers) &&
        settings.encryption != Encryption.REQUIRED && settings.networkInterface.isBlank() && !settings.anonymousMode

    @Volatile private var fingerprint: String? = null

    /** The peer id prefix libtorrent uses, read once (our reader shows the same client as the session). */
    private fun peerFingerprint(): String = fingerprint ?: (
        runCatching {
            synchronized(sessionLock) { session.swig().get_settings().get_str(org.libtorrent4j.swig.settings_pack.string_types.peer_fingerprint.swigValue()) }
        }.getOrNull()?.takeIf { it.length >= 8 } ?: "-LT2130-"
        ).also { fingerprint = it }

    /**
     * RS-8: an info-hash another node asked us about, or announced to us. It costs no request of ours:
     * the torrent is alive right now, so its metadata is worth fetching for the index.
     */
    internal fun onPassiveHash(hex: String): Boolean {
        val h = hex.lowercase()
        val wanted = settings.dhtIndexer && settings.dhtPassiveHarvest && settings.dht && h.length == 40
        // Asked about again while waiting: one more sign it is alive (RS-11); otherwise queued if new.
        if (!wanted || metaQueue.bump(h) || isKnownOrQueuedFull(h)) return false
        passiveHeard.incrementAndGet() // distinct new torrents only
        funnel.queued.incrementAndGet()
        onDhtHeard?.let { f -> runCatching { f(h) } }
        return true
    }

    /** The DHT index's alerts (crawler, passive harvest, counters); true when [alert] was one of them. */
    private fun onIndexAlert(alert: Alert<*>): Boolean {
        when (alert) {
            is org.libtorrent4j.alerts.DhtSampleInfohashesAlert -> onSamples(alert)
            // RS-8: info-hashes other nodes look up or announce through us, for the index.
            is org.libtorrent4j.alerts.DhtGetPeersAlert -> runCatching { onPassiveHash(alert.infoHash().toHex()) }
            is org.libtorrent4j.alerts.DhtAnnounceAlert -> runCatching { onAnnounce(alert) }
            // RS-49: DHT traffic and what libtorrent ignored or lost (incoming DHT messages, alerts).
            is org.libtorrent4j.alerts.SessionStatsAlert -> runCatching { onSessionStats(alert) }
            is org.libtorrent4j.alerts.AlertsDroppedAlert -> funnel.alertsDropped.incrementAndGet()
            // The crawler starts from our own routing table (see bootstrapCrawl).
            is org.libtorrent4j.alerts.DhtStatsAlert -> runCatching { onDhtStats(alert) }
            is org.libtorrent4j.alerts.DhtLiveNodesAlert -> runCatching { onLiveNodes(alert) }
            else -> return false
        }
        return true
    }

    /** RS-50: the announcing peer has the torrent: it is the first one asked for its metadata. */
    private fun onAnnounce(a: org.libtorrent4j.alerts.DhtAnnounceAlert) {
        val h = a.infoHash().toHex().lowercase()
        // Written before the hash is queued, so the worker that takes it finds the hint. The address
        // is not verified by libtorrent at this point: it only costs one connection to a public peer.
        val ip = a.ip().toString()
        val port = a.port()
        announcers.put(h, ip, port)
        if (!onPassiveHash(h)) announcers.take(h)
        giveHeardPeer(h, ip, port)
    }

    /** RS-87: peers heard announcing torrents we have (public ones only), see [HeardPeers]. */
    private val heardPeers = HeardPeers()

    /** RS-87: a peer heard announcing torrent [h] is given to it, off the alert thread (plain values only). */
    internal fun giveHeardPeer(h: String, ip: String, port: Int): Boolean {
        if (!settings.dht) return false
        val t = _torrents.value.firstOrNull { it.id == h } ?: return false
        if (!heardPeers.take(h, ip, port, t.isPrivate)) return false
        scope.launch(Dispatchers.IO) {
            runCatching { if (!isPrivate(h)) connectPeer(h, ip, port, PeerOrigin.DHT) }
        }
        funnel.heardPeersGiven.incrementAndGet()
        return true
    }

    private val dhtMetrics by lazy {
        listOf("dht.dht_messages_out", "dht.dht_messages_in", "dht.dht_messages_in_dropped")
            .map { runCatching { libtorrent.find_metric_idx_ex(it) }.getOrDefault(-1) }
    }

    /** CX-56: libtorrent's counter of incoming connections (-1 when this build has none). */
    private val incomingMetric by lazy { runCatching { libtorrent.find_metric_idx_ex("peer.incoming_connections") }.getOrDefault(-1) }

    private fun onSessionStats(a: org.libtorrent4j.alerts.SessionStatsAlert) {
        // -1 without the counter: every look reads the peers
        incomingTotal.set(if (incomingMetric >= 0) a.value(incomingMetric) else incomingRead + 1)
        val (out, inc, dropped) = dhtMetrics
        if (out >= 0) funnel.dhtOut.set(a.value(out))
        if (inc >= 0) funnel.dhtIn.set(a.value(inc))
        if (dropped >= 0) funnel.dhtInDropped.set(a.value(dropped))
    }

    /** Already indexed or tried, or the queue refuses it; queued otherwise. */
    private fun isKnownOrQueuedFull(h: String) = seenAgainIfKnown(h) || triedHashes.testAndAdd(h) || !metaQueue.offer(h)

    /** RS-60: new hashes per sampling node and per network block (anti-poisoning). */
    private val sampleQuota = SampleQuota()

    /** RS-69: indexed torrents sampled again, their « last seen » written once a minute (one transaction). */
    private val seenAgain: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** One sampled torrent: queued if new (seen again while waiting is one more point, RS-11). */
    private fun queueSampled(h: String, from: org.libtorrent4j.UdpEndpoint?): Boolean {
        if (metaQueue.bump(h) || seenAgainIfKnown(h)) return false
        val charged = chargeQuota(h, from) ?: return false
        // RS-50: that node keeps the torrent's peers: asked first, with one question. Written before
        // the hash is queued, so the worker that takes it finds the hint.
        from?.let { sampleSources.put(h, it.address().toString(), it.port()) }
        if (triedHashes.testAndAdd(h) || !metaQueue.offer(h)) {
            sampleSources.take(h)
            // RS-60: an honest node does not spend its quota on hashes that never entered the queue
            if (charged) ipOf(from)?.let(sampleQuota::refund)
            return false
        }
        funnel.queued.incrementAndGet()
        onDhtHeard?.let { f -> runCatching { f(h) } }
        return true
    }

    /** RS-69: an indexed torrent sampled again is noted (its « last seen » is written once a minute); true when known. */
    private fun seenAgainIfKnown(h: String): Boolean {
        if (!dhtIndex.known(h)) return false
        if (seenAgain.size < SEEN_AGAIN_MAX) seenAgain += h
        return true
    }

    /**
     * RS-60: a node (or its block) flooding new hashes is cut once over its quota. Null when refused;
     * true when the hash was counted against its quota; false when it is not counted (no address,
     * or a hash already tried).
     */
    private fun chargeQuota(h: String, from: org.libtorrent4j.UdpEndpoint?): Boolean? {
        val ip = ipOf(from)
        if (ip == null || triedHashes.mightContain(h)) return false
        if (sampleQuota.take(ip)) return true
        funnel.poisonRefused.incrementAndGet()
        return null
    }

    private fun ipOf(from: org.libtorrent4j.UdpEndpoint?): String? = from?.let { runCatching { it.address().toString() }.getOrNull() }

    private fun onSamples(a: org.libtorrent4j.alerts.DhtSampleInfohashesAlert) = runCatching {
        var fresh = 0
        val from = runCatching { a.endpoint() }.getOrNull()
        if (runCatching { a.endpoint().address().isV6 }.getOrDefault(false)) sampledV6.addAndGet(a.numSamples().toLong())
        a.samples().forEach { s ->
            val h = s.toHex()
            sampled.incrementAndGet()
            // Seen again while waiting: one more point (RS-11); otherwise queued if new.
            if (queueSampled(h, from)) fresh++
        }
        if (fresh > 0) runCatching {
            val ep = a.endpoint()
            // RS-52: never asked again before the interval it gives (its sample does not change before).
            val wait = a.interval().toLong().coerceIn(60, 21_600)
            synchronized(resample) {
                if (resample.size < 20_000) resample.add(Triple(System.currentTimeMillis() + wait * 1000, ep.address().toString(), ep.port()))
            }
        }
        synchronized(crawlNodes) {
            a.nodes().forEach { p ->
                val ep = p.second
                val key = ep.address().toString() + ":" + ep.port()
                if (crawlNodes.size < 5000 && key !in crawlAsked) crawlNodes.add(ep.address().toString() to ep.port())
            }
        }
    }

    private fun startCrawler() {
        scope.launch(Dispatchers.IO) {
            delay(60_000) // let the user's own torrents get going first
            while (isActive) {
                val on = settings.dhtIndexer && settings.dht && session.isRunning
                if (on) {
                    if (synchronized(crawlNodes) { crawlNodes.isEmpty() }) bootstrapCrawl()
                    repeat(crawlRate()) {
                        val now = System.currentTimeMillis()
                        val again = synchronized(resample) { resample.peek()?.takeIf { it.first <= now }?.let { resample.poll() } }
                        val n = again?.let { it.second to it.third } ?: synchronized(crawlNodes) { crawlNodes.pollFirst() } ?: return@repeat
                        synchronized(crawlNodes) { crawlAsked += "${n.first}:${n.second}" }
                        val target = Sha1Hash.fromBytes(ByteArray(20).also { kotlin.random.Random.nextBytes(it) })
                        synchronized(sessionLock) {
                            if (session.isRunning) runCatching { session.swig().dht_sample_infohashes(org.libtorrent4j.UdpEndpoint(n.first, n.second).swig(), target.swig()) }
                        }
                    }
                }
                if (on) flushSeenAgain()
                if (on) {
                    // RS-53: torrents without peers an hour ago get their second chance.
                    parked.due(crawlRate()).forEach { h -> if (metaQueue.offer(h)) funnel.retried.incrementAndGet() }
                    // RS-57: the full scrape's torrents come in as the queue has room, never pushing others out.
                    drainScrapeBacklog()
                    adjustPace()
                } else {
                    pace.reset()
                }
                val full = on && indexFullPower()
                _crawl.value = CrawlStatus(
                    on, synchronized(crawlNodes) { crawlNodes.size }, sampled.get(), fetched.get(), if (on || _crawl.value.indexed > 0) dhtIndex.size else 0,
                    passiveHeard.get(), on && crawlBoosted(), sampledV6.get(),
                    fullPower = full, workers = if (on) indexWorkers() else 0, rate = if (on) crawlRate() else 0,
                    waiting = metaQueue.size, funnel = funnel.snapshot(),
                    store = dhtIndex.engine, storeBytes = dhtIndex.diskBytes, capacity = dhtIndex.capacity,
                )
                delay(1000)
            }
        }
        repeat(META_WORKERS_MAX) { worker ->
            scope.launch(Dispatchers.IO) {
                while (isActive) {
                    // Workers past the allowed number wait (RS-9: 2 normally; RS-51: up to 64 at full power).
                    if (worker >= indexWorkers()) {
                        delay(5_000)
                    } else {
                        val h = metaQueue.receive() ?: return@launch
                        // Full power may have ended while this worker waited: the torrent goes back.
                        if (worker >= indexWorkers()) metaQueue.offer(h) else indexSafely(h)
                    }
                }
            }
        }
    }

    /** One torrent; a failure never stops the worker (only cancellation does). */
    private suspend fun indexSafely(h: String) {
        runCatching { indexHash(h) }.onFailure { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            Journal.debug(TAG) { "Index DHT : $h non lu (${e.javaClass.simpleName})" }
        }
    }

    @Volatile private var paceWindowAt = 0L
    @Volatile private var paceFetchedAt = 0L

    /** RS-51/RS-52: every 30 s at full power, the pace follows what the last window brought. */
    private fun adjustPace() {
        if (!indexFullPower()) {
            pace.reset()
            paceWindowAt = 0
            return
        }
        val now = System.currentTimeMillis()
        if (paceWindowAt == 0L) {
            paceWindowAt = now
            paceFetchedAt = fetched.get()
            return
        }
        if (now - paceWindowAt < IndexPace.WINDOW_MS) return
        val rt = Runtime.getRuntime()
        val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
        pace.adjust(
            fetched = fetched.get() - paceFetchedAt,
            queueFull = metaQueue.size >= META_QUEUE_MAX * 9 / 10,
            hot = !runCatching { thermalOk() }.getOrDefault(true),
            lowMemory = free < rt.maxMemory() / 8,
        )
        paceWindowAt = now
        paceFetchedAt = fetched.get()
    }

    /** RS-58: names given before the metadata (sites, feeds, DHT nodes), for torrents whose metadata cannot be read. */
    private val nameHints = NameHints()

    /** RS-58: the metadata could not be read: the torrent is kept by its name, when one was given. */
    internal fun keepByName(h: String) {
        if (!settings.dhtNames) return
        val (name, size) = nameHints.take(h) ?: return
        if (!dhtIndex.addNameOnly(h, name, size)) return
        funnel.nameOnly.incrementAndGet()
        // RS-79: shown in the live feed with its mark; completed in place if its file list comes later.
        dhtIndex.get(h)?.let { e -> onDhtFound?.let { f -> runCatching { f(e) } } }
    }

    /** RS-80: hashes the app saw on a public site, feed or shared index (not on the DHT), most recent kept. */
    private val elsewhere: MutableSet<String> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(object : LinkedHashMap<String, Boolean>(1024, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > ELSEWHERE_MAX
        }),
    )

    /** RS-80: true when the live feed should say the torrent was first seen outside the DHT. */
    fun foundElsewhere(hash: String): Boolean = hash.lowercase() in elsewhere

    /**
     * RS-56: a public torrent the app saw elsewhere (a public site's result, a public feed's entry,
     * another user's shared index): its metadata is read for the index like a sampled one. [name]
     * and [size] are kept in case the metadata cannot be read (RS-58). Never called for a private
     * source: the app only passes public sites and feeds.
     */
    fun noteSeen(hex: String, name: String? = null, size: Long = 0, score: Int = 1): Boolean {
        val h = hex.lowercase()
        // RS-69: an indexed torrent seen again elsewhere (a site, a feed) is « seen » now too
        if (!seenWanted(h) || seenAgainIfKnown(h)) return false
        elsewhere += h
        name?.let { nameHints.put(h, it, size) }
        if (metaQueue.bump(h, score) || !queueHasRoom()) return false
        if (triedHashes.testAndAdd(h) || !metaQueue.offer(h, score)) {
            // Already tried (its metadata did not come): kept by its name at least.
            if (h !in dhtIndex) keepByName(h)
            return false
        }
        funnel.seenElsewhere.incrementAndGet()
        funnel.queued.incrementAndGet()
        return true
    }

    private fun seenWanted(h: String): Boolean {
        val on = settings.dhtIndexer && settings.indexEverything && settings.dht
        return on && h.length == 40 && h.all { it in '0'..'9' || it in 'a'..'f' }
    }

    /** RS-56: [noteSeen] for many at once (a page of results, a feed). */
    fun noteSeen(torrents: List<Triple<String, String?, Long>>): Int = torrents.count { (h, n, size) -> noteSeen(h, n, size) }

    /**
     * RS-56: the user's own torrent joins the index; only the disk write leaves the alert thread.
     * The entry is read here, on the alert thread: an alert's handle points into the alert's memory,
     * which libtorrent frees at the next pop, so it must never be kept for later (that crashed in
     * torrent_handle::is_valid under coverage).
     */
    private fun indexOwnLater(h: TorrentHandle) {
        // LH-14: an anonymous torrent stays out of the index (its rescrapes go out in the clear)
        if (anonymous.isAnonymous(idOf(h))) return
        val entry = runCatching { ownEntryOf(h) }.getOrNull() ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                // Never given to other users (RS-31), even when the DHT brought it too.
                dhtIndex.markOwn(entry.hash)
                if (dhtIndex.add(entry)) funnel.ownTorrents.incrementAndGet()
            }
        }
    }

    /** RS-56: the user's own public torrent as an index entry (its v1 hash), or null (private, no v1, unknown). */
    private fun ownEntryOf(h: TorrentHandle): DhtEntry? {
        val indexed = settings.dhtIndexer && settings.indexEverything && h.isValid && !isPrivate(h)
        if (!indexed) return null
        val ti = h.torrentFile() ?: return null
        val hashes = ti.swig().info_hashes()
        if (!hashes.has_v1()) return null
        val fs = ti.files()
        val files = (0 until fs.numFiles()).filter { !fs.padFileAt(it) }.map { fs.filePath(it) to fs.fileSize(it) }
        val release = fr.lillite.partage.core.Classifier.classify(ti.name(), files.take(500).map { fr.lillite.partage.core.Classifier.File(it.first, it.second) })
        return DhtEntry(hashes.getV1().to_hex(), ti.name(), ti.totalSize(), files.size, files.take(20).map { it.first }, kind = release.kind.name)
    }

    /** Fetches one queued torrent's metadata and adds it to the DHT index (never a banned or private one). */
    private suspend fun indexHash(h: String) {
        if (!settings.dhtIndexer || !session.isRunning || dhtIndex.known(h)) return
        metaTried.incrementAndGet()
        funnel.tried.incrementAndGet()
        val p = metadataOf(h) ?: return keepByName(h)
        fetched.incrementAndGet()
        val files = p.files.filter { !it.padding }
        val release = fr.lillite.partage.core.Classifier.classify(p.name, files.take(500).map { fr.lillite.partage.core.Classifier.File(it.path, it.size) })
        // A private torrent seen on the DHT leaked from its tracker: never spread further.
        if (release.banned || p.isPrivate) return forgetLeaked(h)
        val entry = DhtEntry(h, p.name, p.totalSize, files.size, files.take(20).map { it.path }, kind = release.kind.name)
        nameHints.take(h)
        val wasNameOnly = dhtIndex.get(h)?.files == 0
        if (dhtIndex.add(entry)) {
            if (wasNameOnly) funnel.nameCompleted.incrementAndGet()
            onDhtFound?.let { f -> runCatching { f(entry) } }
            scrapeSoon(listOf(h), fromSearch = false)
        }
    }

    /** RS-58: a « name only » entry made before for a private or banned torrent goes too (never a private torrent's name). */
    private fun forgetLeaked(h: String) {
        if (dhtIndex.get(h)?.files == 0 && dhtIndex.remove(h)) onDhtRemoved?.let { f -> runCatching { f(h) } }
        nameHints.take(h)
    }

    /** RS-50: our own BEP 9 reader first, then libtorrent; a torrent without peers is set aside (RS-53). */
    private suspend fun metadataOf(h: String): TorrentPreview? {
        val fast = if (fastMetadataAllowed()) fetchFast(h) else FastFetch.NotTried
        return when (fast) {
            is FastFetch.Got -> runCatching { preview(fast.torrent) }.getOrNull()
            FastFetch.NoPeers -> {
                if (parked.park(h)) funnel.parked.incrementAndGet()
                null
            }
            // Not tried, or peers that our reader could not read (encrypted or uTP only): libtorrent,
            // which knows both, at most 8 at once so it never holds every worker.
            else -> slowFetches.withPermit {
                funnel.slowTried.incrementAndGet()
                runCatching { fetchMetadata("magnet:?xt=urn:btih:$h", 20) }.getOrNull()?.also { funnel.slowOk.incrementAndGet() }
            }
        }
    }

    private val slowFetches = kotlinx.coroutines.sync.Semaphore(META_WORKERS_BOOSTED)

    private sealed class FastFetch {
        object NotTried : FastFetch()
        object NoPeers : FastFetch()
        object Failed : FastFetch()
        class Got(val torrent: ByteArray) : FastFetch()
    }

    /**
     * RS-50: our BEP 9 reads block a thread each (up to 64 workers x 3 peers): they get their own
     * threads, so the app's shared IO pool is never starved.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val bep9Io = Dispatchers.IO.limitedParallelism(META_WORKERS_MAX * FAST_PARALLEL)

    /** RS-50: where each queued torrent's peers are asked first (see [PeerHints]). */
    private val sampleSources = PeerHints()
    private val announcers = PeerHints()

    /** RS-50: full DHT searches at once; the shortcuts above need none (the crawler keeps its share). */
    @Volatile private var fullSearches = kotlinx.coroutines.sync.Semaphore(FULL_SEARCHES_MAX)

    /** Bench only (lot 13): another number of full searches at once. */
    internal fun fixedFullSearches(n: Int) {
        fullSearches = kotlinx.coroutines.sync.Semaphore(n.coerceIn(1, META_WORKERS_MAX))
    }

    /**
     * RS-50: the peer that announced the torrent, then one get_peers to the node that sampled it,
     * and only then a full DHT search (stops at 16 peers); our BEP 9 reader then asks up to 9
     * public peers, 3 at once; the first verified info dictionary wins. Blocked addresses are never asked.
     */
    private suspend fun fetchFast(h: String): FastFetch {
        val hash = hexBytes(h) ?: return FastFetch.NotTried
        fromAnnouncer(h, hash)?.let { return it }
        funnel.peerSearches.incrementAndGet()
        val search = findPeersOf(h)
        // RS-58: the name a node keeps for it (« n »), used if the metadata cannot be read.
        if (settings.dhtNames) search?.name?.let { nameHints.put(h, it) }
        return when {
            search == null || (search.peers.isEmpty() && !search.answered) -> FastFetch.NotTried
            search.peers.isEmpty() -> FastFetch.NoPeers.also { funnel.noPeers.incrementAndGet() }
            else -> {
                funnel.withPeers.incrementAndGet()
                tryPeers(hash, usable(search.peers).take(FAST_PEERS_TRIED))
            }
        }
    }

    /** RS-50: the torrent read from the peer that announced it, or null (none, or it did not answer). */
    private suspend fun fromAnnouncer(h: String, hash: ByteArray): FastFetch.Got? {
        val peer = announcers.take(h) ?: return null
        val got = tryPeers(hash, usable(listOf(peer))) as? FastFetch.Got ?: return null
        funnel.fromAnnouncer.incrementAndGet()
        return got
    }

    private fun usable(peers: List<Pair<String, Int>>) = peers.filter { Bep9Fetcher.isPublic(it.first) && !isBlocked(it.first) }

    /** RS-50: one question to the sampling node when it is known; a full search otherwise or if it gave nobody. */
    private suspend fun findPeersOf(h: String): DhtScraper.PeerSearch? = runCatching {
        val source = sampleSources.take(h)?.let { DhtNode(null, it.first.substringBefore('%'), it.second) }
        val quick = source?.let { scraper.askNode(h, it) }
        if (quick != null && quick.peers.isNotEmpty()) {
            funnel.fromSource.incrementAndGet()
            quick
        } else {
            fullSearches.withPermit {
                funnel.fullSearches.incrementAndGet()
                scraper.findPeers(h)
            }
        }
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()

    /**
     * RS-50: asks [peers] 3 at a time; once one answers, the others' sockets are closed at once.
     * [counted]: the index funnel counts the outcome (RS-49); the Flux's readings (RS-43) stay out of it.
     */
    private suspend fun tryPeers(hash: ByteArray, peers: List<Pair<String, Int>>, counted: Boolean = true): FastFetch {
        if (peers.isEmpty()) return FastFetch.Failed
        val queue = java.util.concurrent.ConcurrentLinkedQueue(peers)
        val reader = Bep9Fetcher(peerFingerprint())
        val got = java.util.concurrent.atomic.AtomicReference<ByteArray?>()
        val open = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.Socket>()
        kotlinx.coroutines.coroutineScope {
            repeat(minOf(FAST_PARALLEL, peers.size)) { launch(bep9Io) { readFirst(reader, hash, queue, got, open, counted) } }
        }
        val info = got.get() ?: return FastFetch.Failed
        if (counted) funnel.fastOk.incrementAndGet()
        return FastFetch.Got("d4:info".toByteArray() + info + "e".toByteArray())
    }

    private fun readFirst(
        reader: Bep9Fetcher,
        hash: ByteArray,
        queue: java.util.Queue<Pair<String, Int>>,
        got: java.util.concurrent.atomic.AtomicReference<ByteArray?>,
        open: MutableSet<java.net.Socket>,
        counted: Boolean = true,
    ) {
        var next = if (got.get() == null) queue.poll() else null
        while (next != null) {
            when (val r = reader.fetch(hash, next.first, next.second, open)) {
                is Bep9Fetcher.Result.Ok -> if (got.compareAndSet(null, r.info)) open.forEach { runCatching { it.close() } }
                is Bep9Fetcher.Result.Failed -> if (got.get() == null && counted) funnel.fail(r.why)
            }
            next = if (got.get() == null) queue.poll() else null
        }
    }

    /**
     * The crawler's starting points. The bootstrap routers do not answer BEP 51 (the RS bench saw
     * 0 samples in 30 min when the crawler started from them alone), so the live nodes of our own
     * routing table are asked for too: post_dht_stats gives our node ids, dht_live_nodes their tables.
     */
    @Volatile private var liveNodesAskedAt = 0L

    private fun onDhtStats(a: org.libtorrent4j.alerts.DhtStatsAlert) {
        val forKeeping = System.currentTimeMillis() - keepTableAt < KEEP_TABLE_MS
        val forCounting = settings.dhtScrape && liveTableWanted
        if (!settings.dhtIndexer && !forKeeping && !forCounting) return
        val nid = org.libtorrent4j.swig.sha1_hash(a.swig().nid)
        if (nid.is_all_zeros()) return
        scope.launch(Dispatchers.IO) { synchronized(sessionLock) { if (session.isRunning) runCatching { session.swig().dht_live_nodes(nid) } } }
    }

    private fun onLiveNodes(a: org.libtorrent4j.alerts.DhtLiveNodesAlert) {
        rememberLiveNodes(a)
        if (!settings.dhtIndexer) return
        val added = synchronized(crawlNodes) {
            a.nodes().count { p ->
                val ep = p.second
                val key = ep.address().toString() + ":" + ep.port()
                val n = ep.address().toString() to ep.port()
                if (crawlNodes.size < 5000 && key !in crawlAsked && n !in crawlNodes) { crawlNodes.add(n); true } else false
            }
        }
        liveNodesSeen.addAndGet(added.toLong())
    }

    /** Starting points taken from our routing table (diagnostics and bench). */
    internal val liveNodesSeen = java.util.concurrent.atomic.AtomicLong()

    // ---- BEP 33 scrape (RS-10, RS-11) ----

    /** Nodes of our routing table with their ids, the starting points of a scrape (newest kept). */
    private val liveTable = object : java.util.LinkedHashMap<String, DhtNode>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, DhtNode>?) = size > LIVE_TABLE_MAX
    }
    @Volatile private var liveTableAt = 0L
    @Volatile private var liveTableWanted = false

    private fun rememberLiveNodes(a: org.libtorrent4j.alerts.DhtLiveNodesAlert) {
        val nodes = runCatching {
            a.nodes().map { p -> DhtNode(hexBytes(p.first.toHex()), p.second.address().toString().substringBefore('%'), p.second.port()) }
        }.getOrDefault(emptyList())
        // Removed then put back, so a node seen again counts as new and the oldest seen goes first.
        synchronized(liveTable) {
            nodes.forEach {
                liveTable.remove(it.key)
                liveTable[it.key] = it
            }
        }
        if (nodes.isNotEmpty()) liveTableAt = System.currentTimeMillis()
    }

    /** RS-10: one BEP 33 scrape at a time, through libtorrent's own DHT socket (dht_direct_request). */
    internal val scraper = DhtScraper(
        send = { n, t, seq -> sendGetPeers(n, t, seq, scrape = true) },
        startNodes = ::scrapeStart,
        sendGetPeers = { n, t, seq -> sendGetPeers(n, t, seq, scrape = false) },
    )

    private fun scrapeStart(target: ByteArray): List<DhtNode> {
        if (System.currentTimeMillis() - liveTableAt > LIVE_TABLE_REFRESH_MS) {
            liveTableWanted = true
            synchronized(sessionLock) { if (session.isRunning) runCatching { session.postDhtStats() } }
        }
        val known = synchronized(liveTable) { liveTable.values.toList() }
        return ScrapeLookup.closest(known, target, SCRAPE_START_NODES)
    }

    /** A get_peers through libtorrent's DHT socket: with scrape=1 (RS-10) or plain, for peers (RS-50). */
    private fun sendGetPeers(node: DhtNode, target: ByteArray, seq: Long, scrape: Boolean): Boolean = synchronized(sessionLock) {
        if (!session.isRunning || !settings.dht) return false
        val e = org.libtorrent4j.swig.entry()
        e.set("q", "get_peers")
        val a = org.libtorrent4j.swig.entry(org.libtorrent4j.swig.entry.data_type.dictionary_t)
        a.set("info_hash", Vectors.bytes2byte_vector(target))
        if (scrape) a.set("scrape", 1L)
        e.set("a", a)
        session.swig().dht_direct_request(org.libtorrent4j.UdpEndpoint(node.host, node.port).swig(), e, seq)
        true
    }

    /** Reads a scrape answer while the alert is alive (its nodes point into the alert's memory). */
    private fun onScrapeAnswer(a: org.libtorrent4j.alerts.DhtDirectResponseAlert) {
        val seq = a.userdata()
        val response = a.response()
        val answer = readScrapeAnswer(response.swig())
        // The nodes read above point into this object's memory: kept reachable until they are copied.
        scrapeResponseHeld = response
        if (answer == null) scraper.onTimeout(seq) else scraper.onAnswer(seq, answer.nodes, answer.seeds, answer.peers, answer.values, answer.name)
    }

    /**
     * The swarm of one public torrent as the DHT knows it (BEP 33), or null if no node near it
     * keeps peers for it. Never for a torrent of ours that is private: its peers stay off the DHT.
     */
    suspend fun dhtScrape(hash: String, deadlineMs: Long = 12_000): DhtSwarm? {
        val h = hash.lowercase()
        if (!settings.dht || !settings.dhtScrape || !session.isRunning) return null
        if (withHandle(h) { it.torrentFile()?.isPrivate == true } == true) return null
        return scraper.scrape(h, deadlineMs)
    }

    /**
     * RS-26, RS-27: counts the sources of the public search results that came without any (UDP
     * scrape of the best public trackers, then the DHT). Never through a proxy, on a chosen
     * interface (a VPN: the packets and their DNS would leave beside it), with the VPN cut, or in
     * anonymous mode.
     */
    val searchSourceCounter: SearchSourceCounter = SearchSourceCounter(
        trackers = ::searchTrackers,
        dht = { h -> dhtScrape(h, SEARCH_DHT_SCRAPE_MS) },
        allowed = ::searchCountAllowed,
    )

    /**
     * RS-43: the metadata of a public Flux entry that came as a magnet only: our BEP 9 reader (one
     * DHT search, then up to 9 public peers, 3 at once) when it may leave from here, as for the
     * index but outside its counters; otherwise, or when those peers did not answer, libtorrent
     * (proxy, encryption and interface kept) for 20 s at most, never more than the index's slow
     * readings at once. Null when nothing came; never asked for a private torrent of ours.
     */
    suspend fun feedMetadata(hash: String, magnet: String): fr.lillite.partage.core.feed.FeedMeta? {
        val h = hash.lowercase()
        if (!session.isRunning || hexBytes(h) == null || isPrivate(h)) return null
        val fast = if (fastMetadataAllowed()) feedFast(h) else null
        val p = fast ?: slowFetches.withPermit {
            try {
                fetchMetadata(magnet.takeIf { it.startsWith("magnet:") } ?: "magnet:?xt=urn:btih:$h", FEED_METADATA_S)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return null
        return fr.lillite.partage.core.feed.FeedMeta(p.name, p.totalSize, p.files.count { !it.padding }, p.isPrivate)
    }

    /** RS-43: our BEP 9 reader for a Flux entry, its outcome out of the index funnel. */
    private suspend fun feedFast(h: String): TorrentPreview? {
        val hash = hexBytes(h) ?: return null
        val search = try {
            fullSearches.withPermit { scraper.findPeers(h) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val peers = usable(search?.peers.orEmpty()).take(FAST_PEERS_TRIED)
        if (peers.isEmpty()) return null
        val got = tryPeers(hash, peers, counted = false) as? FastFetch.Got ?: return null
        return runCatching { preview(got.torrent) }.getOrNull()
    }

    /**
     * RS-43: what the local DHT index already read of [hash] (no peer asked), or null; null too
     * with the indexer off, whose index is then never loaded for this.
     */
    fun indexedMeta(hash: String): fr.lillite.partage.core.feed.FeedMeta? {
        if (!settings.dhtIndexer) return null
        return dhtIndex.get(hash.lowercase())?.takeIf { it.files > 0 }?.let { fr.lillite.partage.core.feed.FeedMeta(it.name, it.size, it.files) }
    }

    /**
     * RS-43: the Flux's counting may run now: as for the search (no proxy, no anonymous mode, the
     * VPN up), and something to ask (a public UDP tracker, or the DHT part when [dht] is on).
     */
    fun searchCountAllowedNow(dht: Boolean): Boolean =
        searchCountAllowed() && (dht || searchTrackers().any { it.startsWith("udp://", ignoreCase = true) })

    /** RS-43: [hash] is one of the user's private torrents (its sources are never counted from the Flux). */
    fun isPrivateTorrent(hash: String): Boolean = isPrivate(hash.lowercase())

    /** RS-26, RS-27: the sources of search results may be counted from here, now. */
    internal fun searchCountAllowed(): Boolean = session.isRunning && countRouteAllowed(settings) && vpnState() != VpnGuard.State.DOWN

    /** The public trackers a search result's sources are asked to, best first (the bench uses them too). */
    internal fun searchTrackers(): List<String> = publicTrackers.select(networkFor(emptyList()), familyChoice())

    /** Bench only (RS-10): distinct peer addresses a full DHT get_peers lookup returns for [hash]. */
    internal fun dhtPeerCount(hash: String, seconds: Int = 30): Int = runCatching {
        if (!session.isRunning) 0 else session.dhtGetPeers(Sha1Hash.parseHex(hash), seconds).map { it.address().toString() }.toSet().size
    }.getOrDefault(0)

    @Volatile private var scrapeResponseHeld: Any? = null

    /** Hashes waiting for a scrape: the ones a search shows go first (RS-11 order otherwise). */
    private val scrapeQueue = PopularQueue(500)

    /**
     * Asks for the swarm of index entries soon: the ones a search shows ([fromSearch]) before the
     * newly indexed ones. An entry scraped less than 6 h ago is left as it is.
     */
    fun scrapeSoon(hashes: List<String>, fromSearch: Boolean = true) {
        if (!settings.dhtScrape || !settings.dht) return
        val now = System.currentTimeMillis()
        // RS-114: a v2 hash alone is never scraped (the DHT is asked by v1 hashes)
        hashes.map { it.lowercase() }.filter { h -> h.length == 40 && dhtIndex.get(h)?.let { now - (it.scraped ?: 0L) > SCRAPE_FRESH_MS } ?: false }.forEach { h ->
            if (!scrapeQueue.offer(h, if (fromSearch) SEARCH_PRIORITY else 0) && fromSearch) scrapeQueue.bump(h, SEARCH_PRIORITY)
        }
    }

    /** RS-69: the « last seen » of the torrents sampled again, at most once a minute. */
    private fun flushSeenAgain(now: Long = System.currentTimeMillis()) {
        if (now - seenAgainFlushed < SEEN_AGAIN_EVERY_MS || seenAgain.isEmpty()) return
        seenAgainFlushed = now
        val batch = seenAgain.toList().also { seenAgain.removeAll(it.toSet()) }
        funnel.seenAgain.addAndGet(dhtIndex.touch(batch, now).toLong())
    }

    @Volatile private var seenAgainFlushed = 0L

    /**
     * RS-69: the slow round. While the scrape queue is nearly empty, the swarms of the index are read
     * again: the popular torrents (10 sources or more) once their reading is 6 h old, then every
     * entry once its reading is a week old. Wi-Fi only (never on mobile data), one scrape every 10 s
     * at most (the background pace of [startScraper]).
     */
    internal fun rescrapeRound(now: Long = System.currentTimeMillis()): Int {
        if (!settings.dhtScrape || !settings.dht || runCatching { onMetered() }.getOrDefault(true)) return 0
        if (scrapeQueue.size >= RESCRAPE_LOW_WATER) return 0
        val popular = dhtIndex.stalest(RESCRAPE_BATCH, now - SCRAPE_FRESH_MS, RESCRAPE_POPULAR_SOURCES)
        val old = if (popular.size < RESCRAPE_BATCH) dhtIndex.stalest(RESCRAPE_BATCH - popular.size, now - RESCRAPE_ALL_MS) else emptyList()
        val n = (popular + old).distinct().count { scrapeQueue.offer(it, 0) }
        funnel.rescraped.addAndGet(n.toLong())
        return n
    }

    /**
     * RS-104: the torrents the enrichment of imported lists may ask each day (0: off), set by the
     * app from its setting; read at each round.
     */
    @Volatile var enrichPerDay: Int = 0

    private val enrichBudget by lazy { fr.lillite.partage.core.index.EnrichBudget(File(dataDir, ENRICH_STATE)) }

    private val enrichment by lazy {
        Enrichment(
            dhtIndex, enrichBudget, trackers = ::searchTrackers,
            // nothing at all beside a proxy or a chosen interface (the DHT search of a name and the
            // UDP scrape would leave from the phone's own address); never with the VPN down
            route = { countRouteAllowed(settings) && vpnState() != VpnGuard.State.DOWN && settings.dht },
            namesOn = { settings.dhtIndexer },
            queueName = ::queueImportedName, isPrivate = { isPrivate(it) },
        )
    }

    /** RS-104: what the enrichment did (today and since its start) and what still waits. */
    fun enrichStatus(): EnrichStatus {
        val s = enrichBudget.read()
        val (waiting, asked) = dhtIndex.enrichmentCounts()
        return EnrichStatus(s.asked, enrichPerDay, waiting, asked, s.askedTotal, s.names, s.sourced)
    }

    /** RS-104: one round, on Wi-Fi only, while the session and the DHT run. */
    internal fun enrichRound(): Enrichment.Round? {
        if (enrichPerDay <= 0 || !session.isRunning || !settings.dht) return null
        if (runCatching { onMetered() }.getOrDefault(true) || vpnState() == VpnGuard.State.DOWN) return null
        return enrichment.round(enrichPerDay)
    }

    /** RS-104: an imported torrent known by its name only, into the metadata queue while it has room (never the crawler's tenth). */
    internal fun queueImportedName(h: String): Enrichment.Queued = when {
        !settings.dhtIndexer || dhtIndex.known(h) -> Enrichment.Queued.NO

        metaQueue.bump(h, ENRICH_SCORE) -> Enrichment.Queued.YES

        !queueHasRoom() -> Enrichment.Queued.FULL

        triedHashes.testAndAdd(h) -> Enrichment.Queued.NO

        !metaQueue.offer(h, ENRICH_SCORE) -> Enrichment.Queued.FULL

        else -> Enrichment.Queued.YES.also { funnel.queued.incrementAndGet() }
    }

    private fun startScraper() {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(RESCRAPE_EVERY_MS)
                if (session.isRunning) runCatching { rescrapeRound() }
            }
        }
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(ENRICH_EVERY_MS)
                runCatching { enrichRound() }.onFailure { Journal.debug(TAG) { "Enrichissement : ${it.javaClass.simpleName}" } }
            }
        }
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val h = scrapeQueue.receive() ?: return@launch
                if (!settings.dhtScrape || !settings.dht || !session.isRunning) continue
                val fromSearch = scrapeQueue.lastScore >= SEARCH_PRIORITY
                // Unknown (nobody answered): nothing recorded, so a later search asks again.
                runCatching { dhtScrape(h) }.getOrNull()?.let { dhtIndex.setSwarm(h, it.seeds, it.peers) }
                // A scrape costs as much as a DHT search: one every 2 s for what a search shows,
                // one every 10 s for the newly indexed torrents.
                delay(if (fromSearch) SCRAPE_SPACING_MS else SCRAPE_BACKGROUND_SPACING_MS)
            }
        }
    }

    private fun bootstrapCrawl() {
        val now = System.currentTimeMillis()
        // Routing table and routers at most every 30 s (no DNS lookup each second while the queue is empty).
        if (now - liveNodesAskedAt <= 30_000) return
        liveNodesAskedAt = now
        synchronized(sessionLock) { if (session.isRunning) runCatching { session.postDhtStats() } }
        val targets = bootstrapTargets(_bootstrapPlan.value.start.ifEmpty { BtSettings.DHT_ROUTERS }, hasGlobalIpv6()) { h ->
            runCatching { java.net.InetAddress.getAllByName(h).toList() }.getOrDefault(emptyList())
        }
        synchronized(crawlNodes) { targets.forEach { crawlNodes.add(it) } }
    }

    /** RS-14: whether an interface holds a global IPv6 address (2000::/3). */
    internal fun hasGlobalIpv6(): Boolean = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.any { it is java.net.Inet6Address && (it.address[0].toInt() and 0xE0) == 0x20 }
    }.getOrDefault(false)

    private fun loadTorrent(data: ByteArray): add_torrent_params {
        require(data.size <= 10 * 1024 * 1024 && data.firstOrNull() == 'd'.code.toByte()) { "Ce n'est pas un fichier .torrent" }
        val ec = error_code()
        val atp = add_torrent_params.load_torrent_buffer(Vectors.bytes2byte_vector(data), ec)
        if (ec.value() != 0) error("Fichier .torrent invalide : " + ec.message())
        return atp
    }

    private fun addParams(atp: add_torrent_params, opts0: AddOptions = AddOptions(), torrentBytes: ByteArray? = null): AddResult {
        // LC-2, LC-3, LC-4, LC-5, LC-9: rules, category folder, incomplete folder, exclusions and suffix
        val (opts, finalPath, suffix) = organizeAdd(atp, opts0)
        trialFirst(atp, opts)
        // taken before the add: the history keeps the torrent's own trackers, not the ones we add
        val hash = atp.info_hashes.get_best().to_hex()
        val entry = runCatching { historyEntry(hash, atp, opts) }.getOrNull()
        // written before the add, so that its first alerts already see it (LC-11); kept as it was for a duplicate
        return synchronized(addLock) { addLocked(atp, opts, hash, entry, finalPath, suffix, torrentBytes) }
            .also { if (opts.trial && it.duplicate) trials -= idsOf(atp) }
    }

    /** OPT-20: the torrents a speed trial added in this run, told apart from the user's own ([isTrial]). */
    private val trials = ConcurrentHashMap.newKeySet<String>()

    /** Whether [id] is (or was a moment ago) a speed trial: it is no work of the user's, nothing is to wait for it nor to follow its end. */
    fun isTrial(id: String): Boolean = id in trials

    private fun trialFiles(atp: add_torrent_params, opts: AddOptions): List<String> =
        if (opts.trial) filesOf(atp, opts.savePath.orEmpty()).values.map { it.first } else emptyList()

    /** A torrent under trial is about to go with its files: adding it for good waits for that, or it would go too. */
    private fun trialFirst(atp: add_torrent_params, opts: AddOptions) {
        val ids = idsOf(atp)
        if (opts.trial) {
            trials += ids
            return
        }
        val listed = synchronized(sessionLock) { isListed(ids) }
        check(!listed || ids.none { meta[it].trialFiles.isNotEmpty() }) { Texts.get("bt.trial.running") }
        trials -= ids
    }

    /**
     * OPT-20: a speed trial the app was stopped in the middle of goes with its files: it is no download of
     * the user's. Its mark only goes once its files have: a card taken out is cleaned when it is back.
     */
    private fun clearCutTrials() = meta.idsWhere { it.trialFiles.isNotEmpty() }.forEach { id ->
        runCatching {
            val files = meta[id].trialFiles.map(::File)
            val folder = files.first().parentFile ?: return@forEach
            val ids = savedTorrent(File(resumeDir, "$id.resume"))?.ids.orEmpty() + id
            synchronized(resumeLock) { resumeWriter.forget(ids) }
            anonymous.forget(id)
            if (!StorageReach.reachable(folder)) return@forEach
            StoppedRemoval.delete(folder, files + ids.map { File(folder, ".$it.parts") })
            folder.delete() // refused unless empty
            if (files.none { it.exists() }) forgetTorrent(id)
            Journal.i(TAG, "Essai de vitesse interrompu : retiré")
        }.onFailure { Journal.w(TAG, "Essai de vitesse interrompu : non retiré", it) }
    }

    /** Two adds of the same torrent at once (watched folder and the user): one after the other. */
    private val addLock = Any()

    @Suppress("LongParameterList") // the parts of the add computed by addParams
    private fun addLocked(atp: add_torrent_params, opts: AddOptions, hash: String, entry: BtHistoryEntry?, finalPath: String, suffix: Boolean, torrentBytes: ByteArray?): AddResult {
        val isNew = synchronized(sessionLock) { !isListed(idsOf(atp)) }
        val previous = meta.peek(hash)
        // LC-8: a torrent added to be downloaded gets its end action, even if it completes before any refresh
        if (isNew && !opts.skipHashCheck && !opts.inPlace) sawIncomplete += hash
        if (isNew) meta.update(hash) {
            TorrentMeta(
                category = opts.category, tags = opts.tags, addedAt = System.currentTimeMillis(),
                firstLast = opts.firstLast, ratioTarget = opts.ratioTarget, seedMinutes = opts.seedMinutes,
                finalPath = finalPath, stopCondition = opts.stopCondition ?: settings.organize.stopCondition,
                endAction = if (opts.inPlace) EndAction.NOTHING else opts.endAction, partSuffix = suffix, inPlace = opts.inPlace, downloadedHere = opts.origin.ours,
                trialFiles = trialFiles(atp, opts),
                heldForPatterns = atp.flags.and_(TorrentFlags.DEFAULT_DONT_DOWNLOAD).non_zero(),
                heldGiven = opts.filePriorities?.size ?: 0,
            )
        }
        if (torrentBytes != null) rememberHttpSeeds(hash, torrentBytes)
        val result = runCatching { addParamsRaw(atp, opts) }
            .onFailure { if (isNew) meta.restore(hash, previous) }
            .getOrThrow()
        return result.also { r ->
            if (isNew && r.duplicate) meta.restore(hash, previous)
            if (!r.duplicate) {
                moving -= r.id
                roomFor(atp, opts, finalPath)
                copyTorrentTo(settings.organize.copyTorrentOnAdd.takeUnless { opts.trial }.orEmpty(), r.id, torrentBytes)
            }
            noteAdd(r.id, atp, opts, entry, torrentBytes)
        }
    }

    /** A torrent of the list, even one that waits for its storage; not a copy there for its file list only. */
    private fun isListed(ids: Set<String>): Boolean = handleOf(ids)?.let { !isTemporary(it) } == true || ids.any { away.containsKey(it) }

    /** The add noted in the history; never a torrent added in place (LF-16: added again from there, it would download into another's files). */
    private fun noteAdd(id: String, atp: add_torrent_params, opts: AddOptions, entry: BtHistoryEntry?, torrentBytes: ByteArray?) {
        if (opts.inPlace || opts.trial) return
        runCatching { history.recordAdd(entry?.copy(id = id) ?: historyEntry(id, atp, opts), torrentBytes) }
            .onFailure { Journal.w(TAG, "Historique : ajout de $id non noté : ${it.message}") }
    }

    /** A real download of the user's (not a metadata fetch, nor files of someone else's added in place). */
    private fun ownsItsFiles(id: String): Boolean = id !in fetching && !meta[id].inPlace

    /** RS-46: the BEP 17 seeds of the .torrent, that libtorrent 2 no longer reads. */
    private fun rememberHttpSeeds(hash: String, torrentBytes: ByteArray) {
        // the .torrent of a torrent already there (added as a magnet first) gives its seeds too
        if (meta[hash].httpSeeds.isNotEmpty()) return
        val seeds = Bep17Seeds.httpSeedsOf(torrentBytes)
        if (seeds.isNotEmpty()) meta.update(hash) { it.copy(httpSeeds = seeds) }
    }

    /** What the history keeps of a torrent being added: its own trackers and web seeds, as given. */
    private fun historyEntry(id: String, atp: add_torrent_params, opts: AddOptions, at: Long = 0): BtHistoryEntry {
        val ti = atp.ti_ptr()
        val hashes = atp.info_hashes
        val seeds = atp.url_seeds
        return BtHistoryEntry(
            id = id,
            v1Hash = if (hashes.has_v1()) hashes.getV1().to_hex() else null,
            v2Hash = if (hashes.has_v2()) hashes.getV2().to_hex() else null,
            name = ti?.name()?.takeIf { it.isNotBlank() } ?: atp.name.orEmpty(),
            size = ti?.total_size() ?: 0,
            files = ti?.num_files() ?: 0,
            trackers = trackerUrls(atp),
            webSeeds = (0 until seeds.size).map { seeds.get(it) },
            isPrivate = isPrivate(atp),
            origin = opts.origin,
            originDetail = opts.originDetail,
            savePath = atp.save_path.orEmpty(),
            addedAt = at,
            lastAddedAt = at,
            metadataAt = if (ti != null) (at.takeIf { it > 0 } ?: System.currentTimeMillis()) else 0,
        )
    }

    /** A magnet's file list arrived: the history gets its name, size and a copy of the .torrent. */
    private fun rememberMetadata(h: TorrentHandle) {
        runCatching {
            val id = idOf(h)
            val ti = h.torrentFile() ?: return
            // the .torrent itself is kept from the resume data, written right after this alert
            history.recordMetadata(id, ti.name(), ti.totalSize(), ti.numFiles(), isPrivate(h), null)
            runCatching { tellIfNoRoom(ti, h.savePath(), h.filePriorities().map { FilePriority.of(it.swig().toInt()) }, meta[id].finalPath) }
            if (isPrivate(h)) history.markPrivate(id)
        }.onFailure { Journal.w(TAG, "Historique : liste des fichiers non notée : ${it.message}") }
    }

    /**
     * Adds a torrent of the history again: from its kept .torrent when there is one (works even
     * if nobody has its metadata any more), otherwise from its full magnet (on this phone only).
     */
    suspend fun addFromHistory(id: String): AddResult = withContext(Dispatchers.IO) {
        val e = history[id] ?: error("Absent de l'historique")
        val opts = AddOptions(savePath = e.savePath.ifBlank { null }?.takeIf { File(it).isDirectory }, origin = TorrentOrigin.HISTORY)
        val bytes = history.torrentFile(e.id)
        if (bytes != null) addTorrentBytesEx(bytes, opts) else addMagnet(TorrentHistory.fullMagnet(e), opts)
    }

    fun setCategory(id: String, category: String) = meta.update(id) { it.copy(category = category.trim()) }

    /** LE-21: the category and tags as saved now, before the next refresh of [torrents] carries them. */
    fun labelsOf(id: String): Pair<String, Set<String>> = meta[id].let { it.category to it.tags }

    /** LE-20: shows the torrent under [name] everywhere; blank = its own name again. Files are not renamed. */
    fun setDisplayName(id: String, name: String) = meta.update(id) { it.copy(displayName = name.trim()) }

    /** LE-20: the app's own comment for a torrent (the .torrent's stays as it is); blank = the torrent's own again. */
    fun setComment(id: String, comment: String) = meta.update(id) { it.copy(comment = comment.trim()) }

    fun userComment(id: String): String = meta[id].comment
    fun setTags(id: String, tags: Set<String>) = meta.update(id) { it.copy(tags = tags.map { t -> t.trim() }.filter { t -> t.isNotEmpty() }.toSet()) }

    private fun addParamsRaw(atp: add_torrent_params, opts: AddOptions): AddResult {
        atp.save_path = opts.savePath ?: downloadDir.absolutePath
        var flags = atp.flags.or_(TorrentFlags.AUTO_MANAGED).or_(TorrentFlags.APPLY_IP_FILTER)
            .and_(TorrentFlags.PAUSED.inv())
        if (!settings.pex) flags = flags.or_(TorrentFlags.DISABLE_PEX)
        // Private torrent (flag, or a known private tracker even without it): its tracker only.
        // A magnet's trackers are harvested once its file list shows it is not private.
        // LH-14: an anonymous torrent's trackers are never harvested (tested and used from our address)
        val hops = hopsFor(atp, opts)
        if (isPrivate(atp)) flags = flags.or_(PRIVATE_FLAGS)
        else if (hops > 0) Unit
        else if (atp.ti_ptr() == null) trackerUrls(atp).takeIf { it.isNotEmpty() }?.let { pendingHarvest[atp.info_hashes.get_best().to_hex()] = it }
        else harvest(trackerUrls(atp))
        // A paused auto-managed torrent would be restarted by the queue: paused means out of the queue.
        if (opts.startPaused) flags = flags.or_(TorrentFlags.PAUSED).and_(TorrentFlags.AUTO_MANAGED.inv())
        if (opts.sequential) flags = flags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        if (opts.skipHashCheck) flags = flags.or_(TorrentFlags.SEED_MODE)
        if (opts.superSeeding) flags = flags.or_(TorrentFlags.SUPER_SEEDING)
        // LF-16: a torrent added in place never downloads a byte: not during its check, nor after
        // and not managed by the queue: libtorrent lets an auto-managed torrent out of upload mode after a while
        if (opts.inPlace) flags = flags.or_(TorrentFlags.UPLOAD_MODE).and_(TorrentFlags.AUTO_MANAGED.inv())
        atp.flags = flags
        opts.filePriorities?.let { list ->
            atp.set_file_priorities(Vectors.bytes2byte_vector(ByteArray(list.size) { list[it].value.toByte() }))
        }
        // LB-2, LB-3: the name and layout chosen at the add, applied before any byte is written
        if (opts.renames.isNotEmpty()) {
            val m = atp.get_renamed_files()
            opts.renames.forEach { (i, path) -> BtRename.safePath(path)?.let { m.put(i, it) } }
            atp.set_renamed_files(m)
        }
        if (opts.downloadLimit > 0) atp.download_limit = opts.downloadLimit
        if (opts.uploadLimit > 0) atp.upload_limit = opts.uploadLimit
        // LF-16: files already there are never sized again for a torrent added in place
        if (settings.preallocate && !opts.inPlace && !opts.trial) atp.storage_mode = org.libtorrent4j.swig.storage_mode_t.storage_mode_allocate
        atp.max_connections = opts.maxConnections?.takeIf { it > 0 } ?: settings.connectionsPerTorrent
        atp.max_uploads = opts.maxUploads?.takeIf { it > 0 } ?: settings.uploadSlotsPerTorrent
        // v1 hash, or the truncated v2 hash for v2-only torrents: libtorrent's own torrent id.
        val hash = atp.info_hashes.get_best().to_hex()
        return synchronized(sessionLock) {
            check(session.isRunning) { "BitTorrent n'est pas démarré" }
            val ids = idsOf(atp)
            // its file list may be being read (index, Flux, add screen): that copy gives way to the real one
            dropTemporary(ids)
            // its card is out: it is in the list already, and waits for it
            ids.firstOrNull { away.containsKey(it) }?.let { return@synchronized AddResult(it, duplicate = true) }
            val existing = handleOf(ids)
            // LH-14: already anonymous (even waiting for its tunnels): never added again, least of all in the clear
            if (existing == null && ids.any { anonymous.isAnonymous(it) }) return@synchronized AddResult(hash, duplicate = true)
            if (existing != null) {
                if (isPrivate(atp)) { markPrivate(existing); stripOurTrackers(existing) }
                mergeTrackers(existing, atp)
                AddResult(if (handle(hash) != null) hash else idOf(existing), duplicate = true)
            } else if (hops > 0) {
                // LH-14: a private tracker sees the exit's address, never ours: refused rather than half anonymous
                require(!isPrivate(atp)) { "Un torrent privé ne passe pas par les tunnels anonymes" }
                // web seeds would be fetched over HTTP beside the tunnels (which carry one request at a time)
                atp.url_seeds.clear()
                if (opts.topOfQueue) topOfQueue += hash
                anonymous.mark(hash, hops.coerceIn(AnonymousSessions.HOPS))
                if (!anonymous.add(hash, atp, anonymous.hopsOf(hash), settings, anonymousTunnels)) {
                    Journal.i(TAG, "Torrent anonyme $hash en attente de ses tunnels")
                    // a restart before the tunnels are ready finds it again (restoreTorrents reads resume/)
                    keepWaiting(hash, atp)
                }
                AddResult(hash, duplicate = false)
            } else {
                if (opts.topOfQueue) topOfQueue += hash
                if (!opts.skipHashCheck && !opts.startPaused) runCatching { addRemembered(atp) }
                session.swig().async_add_torrent(atp)
                if (!opts.startPaused) startSoon()
                AddResult(hash, duplicate = false)
            }
        }
    }

    private val topOfQueue = ConcurrentHashMap.newKeySet<String>()
    /** Trackers of magnets waiting for their file list (private or not), by id. */
    private val pendingHarvest = ConcurrentHashMap<String, List<String>>()

    /** A torrent added twice keeps one copy; the new trackers and web seeds are added to it. */
    private fun mergeTrackers(h: TorrentHandle, atp: add_torrent_params) {
        if (isPrivate(h)) return
        if (h.torrentFile() != null) harvest(trackerUrls(atp))
        val known = h.trackers().map { it.url() }.toSet()
        val trackers = atp.trackers
        for (i in 0 until trackers.size) {
            val url = trackers.get(i)
            if (url !in known && Trackers.valid(url)) h.addTracker(AnnounceEntry(url))
        }
        val seeds = atp.url_seeds
        for (i in 0 until seeds.size) h.swig().add_url_seed(seeds.get(i))
    }

    // ---- Lot 3a: organisation (LC-1 to LC-22) ----

    /** What [organizeAdd] decided: the options to add with, the final folder (empty = no move) and the « .!pp » suffix. */
    private data class Organized(val opts: AddOptions, val finalPath: String, val suffix: Boolean)

    /**
     * Rules (LC-9), category folder (LC-3), incomplete folder (LC-2), exclusions (LC-4) and the
     * « .!pp » suffix (LC-5), applied before any byte is written. Files already on disk keep their
     * place: no incomplete folder and no suffix then, so nothing is downloaded twice.
     */
    @Suppress("CyclomaticComplexMethod") // each step only applies when its setting is on
    private fun organizeAdd(atp: add_torrent_params, given: AddOptions): Organized {
        // LF-16 (cross-seed) and LF-1 to LF-3 (import): the files are where they are, nothing may move them
        if (given.inPlace || given.keepPlace) return Organized(given, "", false)
        val cfg = settings.organize
        val ti = atp.ti_ptr()
        val name = ti?.name()?.takeIf { it.isNotBlank() } ?: atp.name.orEmpty()
        var o = BtRule.apply(cfg.rules, given, trackerUrls(atp), name).first
        // LD-6: the settings of the torrent's tracker, where nothing else chose
        TrackerRule.first(settings.automation.trackerRules, trackerUrls(atp).mapNotNull { TrackerRule.hostOf(it) })?.let { o = it.applyTo(o) }
        val final = o.savePath ?: CategoryFolders.folderFor(o.category, cfg.categoryFolders) ?: downloadDir.absolutePath
        val paths = ti?.let { t -> val fs = t.layout(); (0 until fs.num_files()).map { fs.file_path(it) } }.orEmpty()
        val onDisk = paths.any { File(final, it).exists() } || o.skipHashCheck
        val incomplete = cfg.incompleteFolder.takeIf { it.isNotBlank() && !onDisk && File(it).absolutePath != File(final).absolutePath }
        o = o.copy(savePath = incomplete ?: final)
        if (ti != null && cfg.excludePatterns.isNotEmpty()) {
            val current = o.filePriorities ?: List(paths.size) { FilePriority.NORMAL }
            o = o.copy(filePriorities = ExcludePatterns.apply(paths, current, cfg.excludePatterns))
        }
        // LC-4: a magnet downloads nothing until its file list has been checked against the
        // patterns (on a fast link the excluded files were fetched before the metadata alert)
        // (the flag is only read at the add: TorrentMeta.heldForPatterns remembers it, restart included)
        if (ti == null && cfg.excludePatterns.any { it.isNotBlank() }) atp.flags = atp.flags.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
        val suffix = cfg.partSuffix && !onDisk
        if (ti != null && suffix) {
            val pad = ti.layout().let { fs -> (0 until fs.num_files()).filter { fs.pad_file_at(it) }.toSet() }
            o = o.copy(renames = paths.indices.filter { it !in pad }.associateWith { PartSuffix.add(o.renames[it] ?: paths[it]) })
        }
        return Organized(o, if (incomplete != null) final else "", suffix)
    }

    /** LC-4, LC-5, LC-11: a magnet's file list arrived: exclusions, suffix and « stop at metadata ». */
    private fun organizeMetadata(h: TorrentHandle) {
        val id = idOf(h)
        val m = meta[id]
        val fs = h.torrentFile()?.files() ?: return
        val paths = (0 until fs.numFiles()).map { fs.filePath(it) }
        val release = organizeExclusions(h, id, fs, paths)
        if (m.partSuffix) paths.forEachIndexed { i, p -> if (!fs.padFileAt(i) && !p.endsWith(PartSuffix.SUFFIX)) suffixRename(h, i, PartSuffix.add(p)) }
        // a held magnet starts once its « .!pp » names are in place: its files then complete
        // under the suffixed name, and lose it at their completion (LC-5)
        if (release != null) {
            if (m.partSuffix && !pendingRenames[id].isNullOrEmpty()) afterRenames[id] = release else applyRelease(h, id, release)
        }
        if (m.stopCondition == StopCondition.METADATA) stopNow(h, id, "Arrêt demandé à la réception des métadonnées")
        // LC-6: a magnet's .torrent exists now (from its info dictionary)
        val dir = settings.organize.copyTorrentOnAdd
        if (dir.isNotBlank()) Thread({ Thread.sleep(3_000); copyTorrentTo(dir, id, null) }, "copie-torrent").start()
    }

    /**
     * LC-4: the exclusion patterns on a magnet's files. Returns the priorities to give it (which also
     * end a « download nothing » hold), or null when nothing changes.
     */
    private fun organizeExclusions(h: TorrentHandle, id: String, fs: org.libtorrent4j.FileStorage, paths: List<String>): List<FilePriority>? {
        val patterns = settings.organize.excludePatterns
        // held at the add: also looked for under its id before the metadata (hybrid renamed to v2)
        val ids = heldIds(h, id)
        val held = ids.any { meta[it].heldForPatterns }
        if (patterns.isEmpty() && !held) return null
        val before = h.filePriorities().map { FilePriority.of(it.swig().toInt()) }
        val current = if (held) heldBase(fs, before, ids.maxOf { meta[it].heldGiven }) else before
        val next = ExcludePatterns.apply(paths, current, patterns)
        val excluded = next.count { it == FilePriority.SKIP } - current.count { it == FilePriority.SKIP }
        if (excluded > 0) torrentLog.add(id, "Fichiers exclus par motif : $excluded")
        return next.takeIf { held || it != before }
    }

    /** LC-4: held magnets waiting for their suffix renames before they start: their priorities. */
    private val afterRenames = ConcurrentHashMap<String, List<FilePriority>>()

    private fun applyRelease(h: TorrentHandle, id: String, next: List<FilePriority>) {
        if (!h.isValid) return
        h.prioritizeFiles(next.map { org.libtorrent4j.Priority.fromSwig(it.value) }.toTypedArray())
        // the file priorities reset the piece priorities: first and last pieces again (LB-4)
        applyFirstLast(h)
        clearHeld(heldIds(h, id))
        runCatching { h.torrentFile()?.let { tellIfNoRoom(it, h.savePath(), next, meta[id].finalPath) } }
        // the resume data written at the metadata still had the hold's zero priorities
        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        // all its wanted pieces may already be there (files on disk): libtorrent then stays
        // « finished » without a new alert, and the one of the hold was set aside
        finishSeen -= id
        Thread({
            Thread.sleep(3_000)
            withHandle(id) { t ->
                if (id !in finishSeen && !isTemporary(t) && t.status().isFinished) {
                    finishSeen += id
                    endedByRelease += id
                    organizeFinished(t, id, id in sawIncomplete && !meta[id].endDone)
                }
            }
        }, "fin-apres-retenue").start()
    }

    /** Torrents whose finished alert was handled (LC-4: a released magnet already complete gets its end once). */
    private val finishSeen = ConcurrentHashMap.newKeySet<String>()
    private val endedByRelease = ConcurrentHashMap.newKeySet<String>()

    /** LC-4: a held magnet restored with its file list (stopped before its hold ended): it is released now. */
    private fun resumeHeld(h: TorrentHandle) {
        val id = idOf(h)
        runCatching {
            val fs = h.torrentFile()?.files() ?: return@runCatching
            val next = organizeExclusions(h, id, fs, (0 until fs.numFiles()).map { fs.filePath(it) })
            if (next != null) applyRelease(h, id, next) else clearHeld(heldIds(h, id))
        }.onFailure { releaseHeld(h) }
    }

    private fun isHeld(h: TorrentHandle, id: String): Boolean =
        afterRenames.containsKey(id) || heldIds(h, id).any { meta[it].heldForPatterns }

    private fun heldIds(h: TorrentHandle, id: String): List<String> =
        (listOf(id) + runCatching { idsBeforeMetadata(h) }.getOrDefault(emptySet())).distinct()

    /** What a held magnet's files would have had: the add window's choice for the first [given], normal for the others. */
    private fun heldBase(fs: org.libtorrent4j.FileStorage, before: List<FilePriority>, given: Int): List<FilePriority> =
        (0 until fs.numFiles()).map { i ->
            when {
                fs.padFileAt(i) -> FilePriority.SKIP
                i < given -> before.getOrElse(i) { FilePriority.NORMAL }
                else -> FilePriority.NORMAL
            }
        }

    private fun clearHeld(ids: List<String>) =
        ids.forEach { k -> if (meta[k].heldForPatterns) meta.update(k) { it.copy(heldForPatterns = false, heldGiven = 0) } }

    /** DG-58: writes [e] down; when the torrent left meanwhile, thrown again instead: there is nothing more to do for it. */
    private fun warnUnlessGone(what: String, e: Throwable) {
        if (isGoneTorrent(e)) throw e
        Journal.w(TAG, "$what : ${e.message}")
    }

    /** A magnet's info dictionary arrived. */
    private fun onMetadata(h: TorrentHandle) {
        // the copy read for its file list, just replaced by the real one: what was chosen for that one stays for it
        if (!h.inSession()) return
        // LC-4 first and on its own: a magnet held for its exclusions must never stay held
        if (!isTemporary(h)) {
            runCatching { followNewId(h) }.onFailure { warnUnlessGone("Nouvel identifiant non suivi", it) }
            runCatching { organizeMetadata(h) }.onFailure { e ->
                warnUnlessGone("Organisation à la réception des métadonnées", e)
                releaseHeld(h)
            }
        }
        keepPrivateTrackersOnly(h)
        // LH-14: a magnet that turns out private never goes on behind the tunnels (its tracker would see the exit)
        if (anonymous.isAnonymous(idOf(h)) && isPrivate(h)) {
            runCatching { h.unsetFlags(TorrentFlags.AUTO_MANAGED)
                h.pause() }
            errors[idOf(h)] = "Torrent privé : jamais par les tunnels anonymes. Retirez-le puis ajoutez-le sans l'option « Anonyme »."
            Journal.w(TAG, "Torrent anonyme ${idOf(h)} privé d'après ses métadonnées : mis en pause")
        }
        if (!isTemporary(h)) {
            runCatching { addMirrorSeeds(h) }.onFailure { warnUnlessGone("Miroirs web", it) }
            applyFirstLast(h)
            rememberMetadata(h)
            indexOwnLater(h)
        }
    }

    /**
     * RS-29: a public archive's torrent added as a magnet gets the archive's web seeds (BEP 19):
     * the Internet Archive's at once, Academic Torrents' read from its own .torrent (through the
     * BitTorrent proxy when one is set). Never for a private torrent.
     */
    private fun addMirrorSeeds(h: TorrentHandle) {
        // never for a private torrent, nor one kept on I2P (a clearnet request would show it)
        if (isPrivate(h) || h.flags.and_(TorrentFlags.I2P_TORRENT).non_zero() || anonymous.isAnonymous(idOf(h))) return
        val ti = h.torrentFile() ?: return
        val trackers = h.trackers().map { it.url() }
        val have = h.urlSeeds().toList()
        val id = idOf(h)
        WebMirrors.seedsFor(trackers, ti.name(), have, ti.numFiles()).forEach {
            h.swig().add_url_seed(it)
            mirrorSeedsAdded.getOrPut(id) { ConcurrentHashMap.newKeySet() } += it
        }
        val hashes = h.swig().info_hashes()
        // Academic Torrents knows its torrents by their v1 hash
        if (!WebMirrors.isAcademic(trackers) || have.any { it.startsWith("http") } || !hashes.has_v1()) return
        val hex = hashes.getV1().to_hex()
        scope.launch(Dispatchers.IO) {
            val seeds = runCatching { academicSeeds(hex) }.onFailure { Journal.w(TAG, "Academic Torrents : ${it.message}") }.getOrNull().orEmpty()
            if (seeds.isEmpty()) return@launch
            withHandle(id) { hh ->
                // marked I2P meanwhile: nothing added
                if (hh.flags.and_(TorrentFlags.I2P_TORRENT).non_zero()) return@withHandle
                seeds.forEach { hh.swig().add_url_seed(it) }
                mirrorSeedsAdded.getOrPut(id) { ConcurrentHashMap.newKeySet() } += seeds
            }
            Journal.i(TAG, "Academic Torrents : ${seeds.size} miroir(s) web ajouté(s)")
        }
    }

    /** RS-29: the archive web seeds the app added, by torrent (taken back if the torrent is later kept on I2P). */
    private val mirrorSeedsAdded = ConcurrentHashMap<String, MutableSet<String>>()

    /** RS-29: the url-list of Academic Torrents' own .torrent of [hex], through the BitTorrent proxy (none: nothing asked). */
    private fun academicSeeds(hex: String): List<String> {
        val proxy = settings.sideProxy() ?: return emptyList()
        val body = FullScrape.httpGet(WebMirrors.academicTorrentUrl(hex), proxy).body ?: return emptyList()
        // a .torrent is small: read at most 16 Mio
        return WebMirrors.urlListOf(body.use { s -> s.readUpTo(16 * 1024 * 1024) })
    }

    /** LC-4, last resort: a held magnet whose organizing failed downloads all its files rather than none. */
    private fun releaseHeld(h: TorrentHandle) {
        val ids = heldIds(h, idOf(h))
        if (ids.none { meta[it].heldForPatterns }) return
        runCatching {
            val fs = h.torrentFile()?.files() ?: return@runCatching
            val before = h.filePriorities().map { FilePriority.of(it.swig().toInt()) }
            h.prioritizeFiles(heldBase(fs, before, ids.maxOf { meta[it].heldGiven }).map { org.libtorrent4j.Priority.fromSwig(it.value) }.toTypedArray())
        }
        clearHeld(ids)
    }

    /** LC-11: the torrent stops by itself, once. */
    private fun stopNow(h: TorrentHandle, id: String, why: String) {
        h.unsetFlags(TorrentFlags.AUTO_MANAGED); h.pause()
        meta.update(id) { it.copy(stopCondition = StopCondition.NONE) }
        torrentLog.add(id, why)
    }

    /** LC-5: a file is complete: it gets its own name back. */
    private fun onFileCompleted(h: TorrentHandle, index: Int) {
        if (!meta[idOf(h)].partSuffix) return
        val path = h.torrentFile()?.files()?.let { namesOf(h, it).path(index) } ?: return
        if (path.endsWith(PartSuffix.SUFFIX)) suffixRename(h, index, PartSuffix.remove(path))
    }

    /** LC-5: a file is complete, renamed, or could not be renamed. */
    private fun onFileAlert(alert: Alert<*>) {
        when (alert) {
            is org.libtorrent4j.alerts.FileCompletedAlert -> if (alert.handle().isValid) onFileCompleted(alert.handle(), alert.index())
            is org.libtorrent4j.alerts.FileRenamedAlert -> if (alert.handle().isValid) onFileRenamed(alert.handle(), alert.index(), alert.newName())
            is org.libtorrent4j.alerts.FileRenameFailedAlert -> if (alert.handle().isValid) renameDone(alert.handle(), idOf(alert.handle()), alert.getIndex(), null)
            else -> Unit
        }
    }

    /**
     * The names of the files as they are on disk. libtorrent 2.1 keeps the renames (« .!pp », LB-2,
     * LB-16, LC-15) apart from the torrent's own file list: torrentFile().files() still gives the
     * names of the .torrent. Built from both, as torrent_handle::get_renamed_files() advises.
     */
    private class Names(private val fs: org.libtorrent4j.FileStorage, private val renamed: org.libtorrent4j.swig.renamed_files) {
        fun path(i: Int): String = renamed.file_path(fs.swig(), i)
        fun path(i: Int, savePath: String): String = renamed.file_path(fs.swig(), i, savePath)
    }

    private fun namesOf(h: TorrentHandle, fs: org.libtorrent4j.FileStorage) = Names(fs, h.swig().get_renamed_files())

    /** LC-5: suffix renames sent to libtorrent and not answered yet, per torrent: file index to the name asked. */
    private val pendingRenames = ConcurrentHashMap<String, MutableMap<Int, String>>()

    /** LC-5: a rename of the suffix; libtorrent applies it later, on its disk thread. */
    private fun suffixRename(h: TorrentHandle, index: Int, name: String) {
        if (!h.isValid) return
        val id = idOf(h)
        pendingRenames.computeIfAbsent(id) { ConcurrentHashMap() }[index] = name
        runCatching { h.renameFile(index, name) }.onFailure { renameDone(h, id, index, name) }
    }

    /** Only the answer to one of our suffix renames clears it (other renames of the file are not ours). */
    private fun renameDone(h: TorrentHandle, id: String, index: Int, name: String?) {
        val left = pendingRenames[id] ?: return
        if (name == null) left.remove(index) else left.remove(index, name)
        if (left.isEmpty()) {
            pendingRenames.remove(id, left)
            // LC-4: the held magnet waited for these renames: it starts now
            // (the handle of the alert: no session lock taken from the alert thread)
            afterRenames.remove(id)?.let { next -> applyRelease(h, id, next) }
        }
    }

    /**
     * LC-5: a rename is done. A small torrent can finish before the « .!pp » rename sent at its
     * metadata is applied: the name only changes then, after the removal of the suffixes had found
     * nothing to remove. A file that is complete (or a torrent without suffix any more) gets its name back.
     */
    private fun onFileRenamed(h: TorrentHandle, index: Int, newName: String) {
        val id = idOf(h)
        renameDone(h, id, index, newName)
        if (!newName.endsWith(PartSuffix.SUFFIX)) return
        // whole checked pieces only: a file is complete when its last piece passed the hash check
        val done = h.fileProgress(TorrentHandle.PIECE_GRANULARITY).getOrElse(index) { 0L }
        val complete = done >= (h.torrentFile()?.files()?.fileSize(index) ?: Long.MAX_VALUE)
        if (complete || !meta[id].partSuffix) suffixRename(h, index, PartSuffix.remove(newName))
    }

    /** LC-5: every complete file loses its suffix (also those completed before a restart). */
    private fun dropSuffixes(h: TorrentHandle) {
        val fs = h.torrentFile()?.files() ?: return
        val done = h.fileProgress()
        val names = namesOf(h, fs)
        for (i in 0 until fs.numFiles()) {
            val p = names.path(i)
            if (p.endsWith(PartSuffix.SUFFIX) && i < done.size && done[i] >= fs.fileSize(i)) suffixRename(h, i, PartSuffix.remove(p))
        }
    }

    /** Torrents whose end (pipeline + end action) waits for their move to the final folder. */
    private val endAfterMove = ConcurrentHashMap<String, Boolean>()

    /** Torrents seen downloading in this run (LC-8: only those get an end action). */
    private val sawIncomplete = ConcurrentHashMap.newKeySet<String>()

    /**
     * LC-2, LC-5, LC-6, LC-8: a download is complete: suffixes dropped, .torrent copied, files
     * moved to their final folder, then the finished-file processing and the end action.
     * [first] is false when the torrent had already finished before (restart, recheck): only
     * the pending move is done then.
     */
    private fun organizeFinished(h: TorrentHandle, id: String, first: Boolean) {
        ending += id
        if (meta[id].partSuffix) dropSuffixes(h)
        if (first) copyTorrentTo(settings.organize.copyTorrentOnFinish, id, null)
        val final = meta[id].finalPath
        if (final.isNotBlank() && File(final).absolutePath != File(h.savePath()).absolutePath) {
            endAfterMove[id] = first
            // another move is under way: the end comes after it, and the final folder is kept
            if (id in moving) return
            // LC-2: files of the same names already there: nothing is moved, nothing of theirs can be deleted
            if (!startMove(h, id, final)) {
                endAfterMove.remove(id)
                // no room now: asked again at the next start, as for a move that failed
                if (!lacksRoom.remove(id)) meta.update(id) { it.copy(finalPath = "") }
                endOf(id, first, noDelete = true)
                return
            }
            torrentLog.add(id, "Déplacement vers le dossier final : $final")
            return
        }
        endOf(id, first)
    }

    /** A hybrid magnet added by its v1 hash is known by its v2 id once its file list is in: its choices follow it. */
    private fun followNewId(h: TorrentHandle) {
        val id = idOf(h)
        idsBeforeMetadata(h).filter { it != id }.forEach { old ->
            meta.rename(old, id)
            peerFinds.rename(old, id)
            // LH-14: the list of anonymous torrents follows, or a restart would add it in the clear
            anonymous.rename(old, id)
            if (sawIncomplete.remove(old)) sawIncomplete += id
        }
    }

    /** Whether a file of the torrent already exists in [folder] (a move there would not replace it). */
    private fun collides(h: TorrentHandle, folder: String): Boolean {
        val fs = h.torrentFile()?.files() ?: return false
        // the « .!pp » renames may still be pending: the plain name is the one that would collide
        val names = namesOf(h, fs)
        return (0 until fs.numFiles()).any { i -> !fs.padFileAt(i) && names.path(i).let { File(folder, it).exists() || File(folder, PartSuffix.remove(it)).exists() } }
    }

    private val _moveRefused = MutableSharedFlow<MoveRefused>(extraBufferCapacity = 16)

    /** Moves that would have taken the place of other files. */
    val moveRefused: SharedFlow<MoveRefused> = _moveRefused.asSharedFlow()

    private fun sameFolder(a: String, b: String) = runCatching { File(a).canonicalPath == File(b).canonicalPath }.getOrDefault(a == b)

    /** Torrents whose files are on their way to another folder. */
    private val moving = ConcurrentHashMap.newKeySet<String>()

    /** The only way files leave for [folder]. False when nothing moves. */
    private fun startMove(h: TorrentHandle, id: String, folder: String): Boolean {
        if (!moving.add(id)) {
            torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.move.already"))
            return false
        }
        removeCutCopies(h, id)
        if (!mayMoveTo(h, id, folder)) {
            moving -= id
            return false
        }
        File(folder).mkdirs()
        noteMoving(id, folder)
        h.moveStorage(folder, org.libtorrent4j.MoveFlags.DONT_REPLACE)
        return true
    }

    /** Written before the move: none of its names was there, see [mayMoveTo]. */
    internal fun noteMoving(id: String, folder: String, since: Long = System.currentTimeMillis()) =
        meta.update(id) { it.copy(movingTo = folder, movingSince = since) }

    /**
     * A move to another storage copies; cut short (storage full, card out, app killed), it leaves copies there
     * that would refuse the next one. Only a file made since that move began goes, with nothing in it that its
     * original, complete, does not have here, and that no other torrent uses.
     */
    private fun removeCutCopies(h: TorrentHandle, id: String) {
        val m = meta[id]
        if (m.movingTo.isBlank()) return
        val here = h.savePath()
        val fs = h.torrentFile()?.files()
        if (fs != null && !sameFolder(here, m.movingTo)) {
            val names = namesOf(h, fs)
            val done = h.fileProgress()
            val copies = (0 until fs.numFiles()).filter { i -> !fs.padFileAt(i) && !File(names.path(i)).isAbsolute && done.getOrElse(i) { 0 } >= fs.fileSize(i) }
                .associate { i -> File(m.movingTo, names.path(i)).absoluteFile to File(here, names.path(i)) }.filterKeys { it.isFile }
            val others = if (copies.isEmpty()) emptySet() else pathsOfOthers(h)
            copies.forEach { (copy, original) -> if (others != null && copy.path !in others && StorageReach.isCutCopy(copy, original, m.movingSince)) copy.delete() }
            // a file not complete here yet: looked at again at the next move
            if ((0 until fs.numFiles()).any { i -> !fs.padFileAt(i) && File(m.movingTo, names.path(i)).isFile }) return
        }
        meta.update(id) { it.copy(movingTo = "", movingSince = 0) }
    }

    /**
     * What every other torrent uses on disk, those not back in the session included; null when one cannot be read.
     * Without [sessionLock], unlike [filesInUse]: the thread of the alerts comes here, and [stop] holds that lock.
     */
    private fun pathsOfOthers(h: TorrentHandle): Set<String>? = runCatching {
        val own = idsBeforeMetadata(h)
        val known = HashSet(own)
        val used = HashMap<String, Boolean>()
        (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid }.forEach { o ->
            val ids = idsBeforeMetadata(o)
            known += ids
            if (ids.none { it in own }) used.addAll(pathsOf(o), false)
        }
        resumeDir.listFiles { f -> f.name.endsWith(".resume") && f.name.removeSuffix(".resume") !in known }.orEmpty().forEach { addResume(it, used) }
        used.keys
    }.onFailure { Journal.w(TAG, "Fichiers des autres torrents illisibles : copies partielles gardées", it) }.getOrNull()

    /** Before every move to [folder]: never over files already there (PN-34), never a file its storage cannot hold (BU-78). */
    private fun mayMoveTo(h: TorrentHandle, id: String, folder: String): Boolean {
        if (collides(h, folder)) {
            torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.move.exists", folder), error = true)
            _moveRefused.tryEmit(MoveRefused(h.name, folder))
            return false
        }
        val fs = h.torrentFile()?.files() ?: return true
        val chosen = h.filePriorities().map { FilePriority.of(it.swig().toInt()) }
        // a file already sent elsewhere by itself does not move
        val names = namesOf(h, fs)
        return !refusedAsTooLarge(id, fs, wantedOf(fs, chosen).filter { !File(names.path(it)).isAbsolute }, folder) && fitsIn(h, id, folder)
    }

    private fun refusedAsTooLarge(id: String, fs: org.libtorrent4j.FileStorage, files: List<Int>, folder: String): Boolean {
        val e = tooLargeFor(fs, files, folder) ?: return false
        torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.move.tooLarge", folder, e.file), error = true)
        _moveRefused.tryEmit(MoveRefused(e.file, folder, e))
        return true
    }

    /** Torrents whose last move was refused for lack of room. */
    private val lacksRoom = ConcurrentHashMap.newKeySet<String>()

    /** Replaced in the tests. */
    @Volatile internal var sameStorage: (File, File) -> Boolean? = StorageReach::sameStorage

    /** To another storage the files are copied: not begun when they cannot fit, it would fill that storage for nothing. */
    private fun fitsIn(h: TorrentHandle, id: String, folder: String): Boolean {
        lacksRoom -= id
        if (sameStorage(File(h.savePath()), File(folder)) != false) return true
        val fs = h.torrentFile()?.files() ?: return true
        val names = namesOf(h, fs)
        val done = h.fileProgress()
        // a file put elsewhere on its own (LC-15) does not move with the others
        val bytes = (0 until fs.numFiles()).filter { !fs.padFileAt(it) && !File(names.path(it)).isAbsolute }.sumOf { done.getOrElse(it) { 0L } }
        val free = freeSpace(folder)
        if (bytes <= free) return true
        lacksRoom += id
        torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.move.noRoom", folder, fr.lillite.partage.core.Format.size(bytes), fr.lillite.partage.core.Format.size(free)), error = true)
        _moveRefused.tryEmit(MoveRefused(h.name, folder, missing = bytes - free))
        return false
    }

    /** LC-2: the move failed (storage full, no right): the files stay, the end goes on from there. */
    private fun onStorageMoveFailed(h: TorrentHandle, why: String) {
        val id = idOf(h)
        torrentLog.add(id, "Déplacement impossible : $why", error = true)
        moving -= id
        removeCutCopies(h, id)
        endAfterMove.remove(id)?.let { endOf(id, it, noDelete = true) }
    }

    /** LC-2: the move to the final folder is done. */
    private fun onStorageMoved(h: TorrentHandle) {
        val id = idOf(h)
        if (meta[id].finalPath.isNotBlank() && File(meta[id].finalPath).absolutePath == File(h.savePath()).absolutePath) {
            meta.update(id) { it.copy(finalPath = "") }
        }
        moving -= id
        meta.update(id) { it.copy(movedTo = h.savePath(), movingTo = "", movingSince = 0) }
        endAfterMove.remove(id)?.let { endOf(id, it) }
    }

    /** The finished-file processing (lot F) as before, then the end action (LC-8) on a first completion, off the alert thread. */
    private fun endOf(id: String, first: Boolean, noDelete: Boolean = false) {
        ending += id
        Thread({
            try {
                // LC-5: the suffixes are dropped first, so that the finished-file processing sees the real names
                if (meta[id].partSuffix) waitSuffixesGone(id)
                // the processing (lot F) ends before the end action, which may remove the torrent
                val mayDelete = runCatching { onTorrentFinished?.invoke(id) ?: true }.onFailure { Journal.w(TAG, "Fin du torrent $id", it) }.getOrDefault(false)
                val action = (meta[id].endAction ?: settings.organize.finishAction).let { if ((noDelete || !mayDelete) && it == EndAction.REMOVE_FILES) EndAction.REMOVE else it }
                if (first) runCatching { endAction(id, action, "téléchargement terminé", justFinished = true) }
                    .onFailure { Journal.w(TAG, "Action de fin de $id", it) }
            } finally {
                if (first) meta.update(id) { it.copy(endDone = true) }
                ending -= id
            }
        }, "fin-torrent").start()
    }

    /** LC-10: torrents whose end (move, processing, end action) is under way. */
    private val ending = ConcurrentHashMap.newKeySet<String>()

    /** LC-10: the end of [id] is over: its end action ran (or it has none to run) and nothing is under way. */
    fun endSettled(id: String): Boolean = id !in ending && meta[id].endDone

    /** LC-5: up to 30 s for the renames of the suffix to be done. */
    private fun waitSuffixesGone(id: String) {
        repeat(60) {
            val left = withHandle(id) { h ->
                val done = h.fileProgress()
                h.torrentFile()?.files()?.let { fs -> val names = namesOf(h, fs); (0 until fs.numFiles()).any { names.path(it).endsWith(PartSuffix.SUFFIX) && done.getOrElse(it) { 0 } >= fs.fileSize(it) } }
            } ?: false
            // a rename still under way may add or drop a suffix: its answer is awaited too
            val pending = !pendingRenames[id].isNullOrEmpty()
            if (!left && !pending) return
            // nothing under way but a complete file kept its suffix (its completion was seen before
            // the « .!pp » rename was applied): the removal is asked again
            if (left && !pending) withHandle(id) { h -> dropSuffixes(h) }
            Thread.sleep(500)
        }
    }

    /** LC-8, LC-20: runs an end action on a torrent. */
    internal fun endAction(id: String, action: EndAction, why: String, justFinished: Boolean = false) {
        when (action) {
            EndAction.NOTHING -> return
            EndAction.PAUSE -> pause(id)
            EndAction.REMOVE -> remove(id, false)
            EndAction.REMOVE_FILES -> {
                // libtorrent counts what came once a second: a torrent just finished is asked again (on its own thread)
                var ours = allReceivedHere(id)
                repeat(if (justFinished) 5 else 0) {
                    if (!ours) {
                        Thread.sleep(500)
                        ours = allReceivedHere(id)
                    }
                }
                if (!ours) Journal.i(TAG, "Fichiers de $id gardés : certains étaient peut-être déjà là avant")
                remove(id, ours)
            }
            EndAction.SUPER_SEED -> setSuperSeeding(id, true)
        }
        Journal.i(TAG, "Action « ${action.label} » sur $id ($why)")
        if (action != EndAction.REMOVE && action != EndAction.REMOVE_FILES) torrentLog.add(id, "${action.label} : $why")
    }

    /** LC-6: a copy of the torrent's .torrent in [dir], named after the torrent. */
    private fun copyTorrentTo(dir: String, id: String, bytes: ByteArray?) {
        if (dir.isBlank()) return
        runCatching {
            val data = bytes ?: exportTorrent(id) ?: return
            val name = BtRename.clean(names[id] ?: runCatching { TorrentInfo(data).name() }.getOrDefault(id)).ifBlank { id }
            File(dir).mkdirs()
            File(dir, "$name.torrent").writeBytesAtomically(data)
        }.onFailure { Journal.w(TAG, "Copie du .torrent de $id non écrite : ${it.message}") }
    }

    /** LC-3: the torrent's category changes; its files follow to that category's folder when asked. */
    fun setCategoryAndMove(id: String, category: String) {
        val changed = meta[id].category != category.trim()
        setCategory(id, category)
        if (!changed) return
        val cfg = settings.organize
        if (!cfg.moveOnCategoryChange) return
        val folder = CategoryFolders.folderFor(category.trim(), cfg.categoryFolders) ?: return
        if (meta[id].finalPath.isNotBlank()) { meta.update(id) { it.copy(finalPath = folder) }; return }
        withHandle(id) { h ->
            if (sameFolder(h.savePath(), folder) || keepsFiles(id)) return@withHandle
            startMove(h, id, folder)
        }
    }

    /** LC-15: one file of the torrent moves to another folder (absolute path), the others stay. */
    fun moveFile(id: String, index: Int, folder: String): Boolean = if (keepsFiles(id)) false else withHandle(id) { h ->
        val fs = h.torrentFile()?.files() ?: return@withHandle false
        if (index !in 0 until fs.numFiles()) return@withHandle false
        val to = File(folder, File(namesOf(h, fs).path(index)).name)
        // a rename would take the place of a file already there
        if (to.exists() || File(PartSuffix.remove(to.path)).exists() || refusedAsTooLarge(id, fs, listOf(index), folder)) return@withHandle false
        File(folder).mkdirs()
        h.renameFile(index, to.absolutePath)
        torrentLog.add(id, "Fichier ${index + 1} déplacé vers $folder")
        true
    } ?: false

    /** LC-15: the data is already elsewhere: the torrent points there and checks it, nothing is moved. */
    fun relocate(id: String, folder: String) {
        if (keepsFiles(id)) return
        withHandle(id) { h ->
            // data found elsewhere has its plain names (LC-5)
            if (meta[id].partSuffix) {
                h.torrentFile()?.files()?.let { fs ->
                    val names = namesOf(h, fs)
                    for (i in 0 until fs.numFiles()) names.path(i).takeIf { it.endsWith(PartSuffix.SUFFIX) }?.let { suffixRename(h, i, PartSuffix.remove(it)) }
                }
                meta.update(id) { it.copy(partSuffix = false) }
            }
            if (meta[id].finalPath.isNotBlank()) meta.update(id) { it.copy(finalPath = "") }
            h.moveStorage(folder, org.libtorrent4j.MoveFlags.RESET_SAVE_PATH)
            lookAgainAtFiles(id)
            checkAgain(id, h)
            torrentLog.add(id, "Données cherchées dans $folder, vérification lancée")
        }
    }

    /** LC-19: files downloaded one after the other in [order] (file indexes). */
    fun setFileOrder(id: String, order: List<Int>) {
        withHandle(id) { h ->
            val current = h.filePriorities().map { it.swig().toInt() }
            h.prioritizeFiles(FileOrder.levels(current, order).map { org.libtorrent4j.Priority.fromSwig(it) }.toTypedArray())
            torrentLog.add(id, "Ordre de téléchargement des fichiers choisi")
        }
    }

    // ---- Detail screen ----

    /** Files, peers, trackers and the pieces map of one torrent; null if it is gone. */
    fun detail(id: String): BtDetail? = synchronized(sessionLock) {
        if (!session.isRunning) return null
        val h = handle(id) ?: return null
        val st = h.status(TorrentHandle.QUERY_PIECES.or_(TorrentHandle.QUERY_DISTRIBUTED_COPIES).or_(TorrentHandle.QUERY_LAST_SEEN_COMPLETE))
        val ti = h.torrentFile()
        val hashes = h.swig().info_hashes()
        val nPieces = ti?.numPieces() ?: 0
        val cells = minOf(BtDetail.MAP_CELLS, nPieces)
        val map = FloatArray(cells)
        val avail = IntArray(cells) { Int.MAX_VALUE }
        // read once: the pieces map and the files' availability (LB-28) both use it
        val availability = runCatching { h.pieceAvailability() }.getOrDefault(IntArray(0))
        if (cells > 0) {
            val have = st.pieces()
            val counts = IntArray(cells)
            for (p in 0 until nPieces) {
                val c = (p.toLong() * cells / nPieces).toInt()
                counts[c]++
                if (p < have.size() && have.getBit(p)) map[c] += 1f
                if (p < availability.size) avail[c] = minOf(avail[c], availability[p])
            }
            for (c in 0 until cells) {
                map[c] = if (counts[c] == 0) 0f else map[c] / counts[c]
                if (avail[c] == Int.MAX_VALUE) avail[c] = 0
            }
        }
        val files = if (ti != null) {
            val fs = ti.files()
            // the names as renamed (LB-2, LB-16, LC-5), not those of the torrent
            val names = namesOf(h, fs)
            val progress = runCatching { h.fileProgress(TorrentHandle.PIECE_GRANULARITY) }.getOrDefault(LongArray(0))
            val prios = runCatching { h.filePriorities() }.getOrDefault(emptyArray())
            // LB-28: copies of each file, the lowest over its pieces
            val have = st.pieces()
            val spans = (0 until fs.numFiles()).map { FileSpan(fs.fileOffset(it), fs.fileSize(it), fs.padFileAt(it)) }
            val fileAvail = runCatching {
                BtFileTree.fileAvailability(spans, fs.pieceLength(), availability) { p -> p < have.size() && have.getBit(p) }
            }.getOrDefault(FloatArray(0))
            (0 until fs.numFiles()).filter { !fs.padFileAt(it) }.map { i ->
                FileRow(
                    // a file moved elsewhere (LC-15, absolute path) keeps its place in the tree
                    i, names.path(i).takeUnless { File(it).isAbsolute } ?: fs.filePath(i), fs.fileSize(i), progress.getOrElse(i) { 0L },
                    prios.getOrNull(i)?.let { FilePriority.of(it.swig().toInt()) } ?: FilePriority.NORMAL,
                    fileAvail.getOrElse(i) { -1f },
                )
            }
        } else emptyList()
        val peers = runCatching { h.peerInfo() }.getOrDefault(emptyList()).map { p ->
            val src = p.source().toInt() and 0xff
            noteFind(idOf(h), p)
            PeerRow(
                address = p.ip(),
                client = p.client().ifBlank { "?" },
                flags = PeerFlags.of(p.flags(), src),
                source = PeerFlags.source(src),
                connection = when (p.connectionType()) {
                    org.libtorrent4j.PeerInfo.ConnectionType.WEB_SEED, org.libtorrent4j.PeerInfo.ConnectionType.HTTP_SEED -> PeerFlags.WEB_SEED
                    else -> PeerFlags.transport(p.flags())
                },
                encryption = when (p.connectionType()) {
                    org.libtorrent4j.PeerInfo.ConnectionType.WEB_SEED, org.libtorrent4j.PeerInfo.ConnectionType.HTTP_SEED -> ""
                    else -> PeerFlags.encryption(p.flags())
                },
                progress = p.progress(),
                downRate = p.downSpeed(),
                upRate = p.upSpeed(),
                downloaded = p.totalDownload(),
                uploaded = p.totalUpload(),
            )
        }.sortedByDescending { it.downRate + it.upRate }
        val now = System.currentTimeMillis() / 1000
        val udpI2p = i2pDht.trackers.status(id)
        val ours = publicTrackers.addedTo(id)
        val trackers = runCatching { h.trackers() }.getOrDefault(emptyList()).map { t ->
            // libtorrent cannot reach udp://name.i2p trackers: our client announces to them
            udpI2p[t.url()]?.let { u ->
                return@map TrackerRow(
                    url = t.url(), tier = t.tier(), working = u.working, updating = u.updating,
                    message = u.message.ifBlank { if (u.working) "I2P : ${u.peers} pair(s), ${u.seeders} source(s) complète(s), ${u.leechers} en téléchargement" else "" },
                    fails = u.fails, nextAnnounceIn = u.nextAnnounceIn, addedByApp = t.url() in ours,
                )
            }
            // Only the slots of the hash versions this torrent has: an unused slot reads as
            // "due since forever" and would hide the real wait.
            val ihs = t.endpoints().flatMap { e ->
                listOfNotNull(
                    if (hashes.has_v1()) runCatching { e.infohashV1() }.getOrNull() else null,
                    if (hashes.has_v2()) runCatching { e.infohashV2() }.getOrNull() else null,
                )
            }
            // next_announce is on libtorrent's clock: the binding gives the time left directly.
            // One entry per listen interface: one still announcing reads as "now", so it only
            // counts when every interface is.
            // An interface that never reached the tracker (an IPv6 one for an IPv4-only tracker,
            // say) fails on its own with libtorrent's short back-off: the wait and the failures
            // shown are those of the interfaces the tracker answered, when there is one.
            val heard = ihs.filter {
                runCatching { it.message().isNotBlank() || it.swig().getStart_sent() || it.swig().getScrape_complete() >= 0 || it.swig().getScrape_incomplete() >= 0 }.getOrDefault(false)
            }
            val basis = heard.ifEmpty { ihs }
            val next = basis.filterNot { it.updating() }.mapNotNull { runCatching { it.swig().get_next_announce_in() }.getOrNull() }.minOrNull()
                ?: if (ihs.isNotEmpty()) 0L else null
            TrackerRow(
                url = t.url(),
                tier = t.tier(),
                working = ihs.any { it.isWorking },
                updating = ihs.any { it.updating() },
                message = ihs.map { it.message() }.firstOrNull { it.isNotBlank() }.orEmpty(),
                fails = basis.maxOfOrNull { it.fails().toInt() } ?: 0,
                nextAnnounceIn = next?.let { (it / 1000).coerceAtLeast(0) },
                addedByApp = t.url() in ours,
            ).let { row ->
                val c = runCatching { countsOf(t) }.getOrNull()
                row.copy(
                    complete = c?.complete ?: -1, incomplete = c?.incomplete ?: -1, downloaded = c?.downloaded ?: -1,
                    lastReplyAt = lastReplies[id + "|" + t.url()] ?: 0L,
                )
            }
        }
        val seeds = runCatching { h.swig().get_url_seeds() }.getOrNull()?.let { v -> (0 until v.size).map { v.get(it) } }.orEmpty()
        BtDetail(
            id = id,
            v1Hash = if (hashes.has_v1()) hashes.getV1().to_hex() else null,
            v2Hash = if (hashes.has_v2()) hashes.getV2().to_hex() else null,
            pieceLength = ti?.pieceLength() ?: 0,
            pieces = nPieces,
            piecesHave = st.pieces().count(),
            pieceMap = map,
            availabilityMap = avail,
            distributedCopies = st.distributedCopies(),
            connectCandidates = st.connectCandidates(),
            lastSeenComplete = st.lastSeenComplete(),
            files = files,
            peers = peers,
            trackers = trackers,
            webSeeds = seeds,
            magnet = runCatching { h.makeMagnetUri() }.getOrNull(),
            magnetShort = runCatching { shortMagnet(h, id) }.getOrNull(),
            restingTrackers = publicTrackers.rest.restingCount(id),
            brake = runCatching { brakeOf(id, h, st) }.getOrNull(),
        )
    }

    /** OPT-18: what holds this download back now (diagnostic); null when there is no speed to explain. */
    fun brake(id: String): SpeedBrake? = withHandle(id) { h -> runCatching { brakeOf(id, h, h.status()) }.getOrNull() }

    /** Bytes of data [id] received since it was started, null when it is not running (OPT-20). */
    internal fun receivedBy(id: String): Long? = withHandle(id) { it.status().totalPayloadDownload() }

    /** The download cap the processor limiter lays over the user's limits, in bytes/s, 0 = none (told by the app). */
    @Volatile var processorCap: () -> Long = { 0 }

    /** Lines about the speed for the report: numbers and causes only, no name. */
    fun speedReport(): List<String> = buildList {
        val c = insights.counters.value
        fun n(key: String) = c[key] ?: 0L
        synchronized(sessionLock) { add("Appels de pairs : $boxGuard, rythme ${boxPace ?: "des réglages"}") }
        add("Réception BitTorrent : ${n("peer.num_peers_down_unchoked")} pairs acceptent, ${n("peer.num_peers_down_requests")} avec des demandes en cours, " +
            "${n("peer.num_peers_down_disk")} attendent le stockage, ${n("disk.queued_write_bytes") / 1024} Kio à écrire")
        add("Données jetées : ${n("net.recv_redundant_bytes") / 1024} Kio reçus en double, ${n("net.recv_failed_bytes") / 1024} Kio abîmés")
        _torrents.value.filter { it.progress < 1f }.mapNotNull { t -> brake(t.id) }.groupingBy { it.french }.eachCount()
            .forEach { (why, count) -> add("Ce qui freine ($count) : $why") }
    }

    private fun brakeOf(id: String, h: TorrentHandle, st: org.libtorrent4j.TorrentStatus): SpeedBrake? {
        val c = insights.counters.value
        val peers = h.peerInfo()
        // the flags of peer_info: 1 = it has what we want, 8 = it refuses for now
        val useful = peers.filter { it.flags() and 1 != 0 }
        val tunnels = anonymous.isAnonymous(id)
        return SpeedBrake.of(
            SpeedBrake.Facts(
                state = stateOf(st, id),
                downRate = _torrents.value.firstOrNull { it.id == id }?.downRate ?: st.downloadPayloadRate().toLong(),
                activeSeconds = st.activeDuration(),
                queued = st.flags().let { it.and_(TorrentFlags.PAUSED).non_zero() && it.and_(TorrentFlags.AUTO_MANAGED).non_zero() },
                limits = downloadLimitsOn(id, h, st.downloadRate().toLong(), utpRate(peers)),
                // the box, the storage counters and the peers of the anonymous sessions are not these
                tunnels = tunnels,
                boxSaturated = boxSaturated && !tunnels,
                waitingForDisk = if (tunnels) 0 else (c["peer.num_peers_down_disk"] ?: 0).toInt(),
                senders = (c["peer.num_peers_down_requests"] ?: 0).toInt(),
                hot = !runCatching { thermalOk() }.getOrDefault(true),
                lineFull = autoUpload.holding,
                connected = st.numPeers(),
                useful = useful.size,
                // more than the chatter of the protocol
                sending = useful.count { it.flags() and 8 == 0 && it.downSpeed() > 1024 },
            ),
        )
    }

    private fun utpRate(peers: List<org.libtorrent4j.PeerInfo>): Long = peers.filter { it.flags() and UTP_PEER != 0 }.sumOf { it.downSpeed().toLong() }

    /** Every download limit that applies to a torrent, with the setting it comes from. */
    private fun downloadLimitsOn(id: String, h: TorrentHandle, rate: Long, utpRate: Long): List<SpeedBrake.Limit> = buildList {
        val own = ownLimits[id]?.first ?: h.downloadLimit
        add(SpeedBrake.Limit(SpeedBrake.Cause.TORRENT_LIMIT, own.toLong(), rate))
        if (id in shared) add(SpeedBrake.Limit(SpeedBrake.Cause.GROUP_LIMIT, h.downloadLimit.toLong(), rate))
        // the anonymous sessions and the clear one have an equal share of the general limits each
        val sessions = anonymousSessionsSeen + 1
        val all = if (anonymous.isAnonymous(id)) anonymous.rates().first / maxOf(1, anonymousSessionsSeen) else session.downloadRate()
        val utp = settings.automation.utpDownloadLimit.toLong()
        // one limit for the µTP peers of every torrent: read from all of them, and only when it is set
        if (utp > 0 && utpRate * 2 >= rate) {
            var together = 0L
            forEachHandle { together += utpRate(it.peerInfo()) }
            add(SpeedBrake.Limit(SpeedBrake.Cause.UTP_LIMIT, utp, together))
        }
        val alt = altNow()
        val general = (if (alt) settings.altDownloadLimit else settings.downloadLimit).toLong()
        val cause = when {
            general > 0 && general == runCatching { processorCap() }.getOrDefault(0) -> SpeedBrake.Cause.PROCESSOR
            alt -> SpeedBrake.Cause.ALT_LIMIT
            else -> SpeedBrake.Cause.GENERAL_LIMIT
        }
        add(SpeedBrake.Limit(cause, general, all * sessions))
        val automated = automationLimits(general.toInt(), 0).first.toLong()
        if (automated > 0 && automated != general) {
            val network = settings.automation.network.decide(phone, general.toInt(), 0).reason
            // 1 byte/s: « envoi seul » of the week grid, nothing comes in at all
            val held = if (automated == 1L) SpeedBrake.Limit(SpeedBrake.Cause.AUTOMATION_LIMIT, 1, 1, Texts.get("bt.btAutomation.envoiSeul")) else
                SpeedBrake.Limit(SpeedBrake.Cause.AUTOMATION_LIMIT, automated, all * sessions, network.ifBlank { Texts.get("bt.btAutomation.limitesReduites") })
            add(held)
        }
    }

    fun addTracker(id: String, url: String, tier: Int = 0): Boolean {
        if (!Trackers.valid(url)) return false
        return withHandle(id) { it.addTracker(AnnounceEntry(url).also { e -> e.tier(tier.toShort()) }) } != null
    }

    /** Takes one tracker off (patch 0006: the others keep their state); a public one is never added back. */
    fun removeTracker(id: String, url: String) {
        withHandle(id) { h ->
            h.removeTracker(url)
            publicTrackers.rest.forgetTracker(id, url)
            publicTrackers.userRemoved(id, url)
        }
    }

    fun editTracker(id: String, old: String, new: String): Boolean {
        if (!Trackers.valid(new)) return false
        return withHandle(id) { h ->
            h.replaceTrackers(h.trackers().map { if (it.url() == old) AnnounceEntry(new).also { e -> e.tier(it.tier().toShort()) } else it })
        } != null
    }

    fun addWebSeed(id: String, url: String) { if (url.startsWith("https://") || url.startsWith("http://")) withHandle(id) { it.swig().add_url_seed(url) } }
    fun removeWebSeed(id: String, url: String) { withHandle(id) { it.removeUrlSeed(url) } }

    // ---- Actions on one torrent ----

    fun queueUp(id: String) { withHandle(id) { it.swig().queue_position_up() } }
    fun queueDown(id: String) { withHandle(id) { it.swig().queue_position_down() } }
    fun queueTop(id: String) { withHandle(id) { it.swig().queue_position_top() } }
    fun queueBottom(id: String) { withHandle(id) { it.swig().queue_position_bottom() } }
    fun queuePosition(id: String): Int = withHandle(id) { it.swig().queue_position_ex() } ?: -1

    /** Starts now, outside the queue's limits. */
    fun forceStart(id: String) {
        synchronized(sessionLock) {
            onlyChecked -= id
            if (meta[id].paused) meta.update(id) { it.copy(paused = false) }
            if (startLater(id, AwayPause.FORCED)) return
            withHandle(id) {
                if (!clearError(id, it)) return
                it.unsetFlags(TorrentFlags.AUTO_MANAGED)
                it.unsetFlags(TorrentFlags.PAUSED)
                it.resume()
            }
        }
    }

    private fun onTorrentError(alert: TorrentErrorAlert) {
        val id = idOf(alert.handle())
        torrentErrors += id
        errors[id] = alert.error().message
        errorsSeen.incrementAndGet()
        Journal.w(TAG, "Erreur du torrent $id : ${alert.error().message} (${runCatching { alert.filename() }.getOrDefault("")})")
    }

    /** Errors received since the start of the app, a torrent's second one included. */
    internal val errorsSeen = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The user starts or checks the torrent again: an error of the past (full disk, card taken out, file
     * refused) is forgotten here and in libtorrent, which otherwise never touches the torrent again. A
     * cause still there gives a new error at once. False for an anonymous torrent found private (LH-14):
     * it must not start, and its error stays.
     */
    private fun clearError(id: String, h: TorrentHandle): Boolean {
        if (anonymous.isAnonymous(id) && isPrivate(h)) return false
        rebuiltNotes.remove(id)
        withoutFiles.remove(id)
        torrentErrors.remove(id)
        if (errors.remove(id) != null) h.swig().clear_error()
        return true
    }

    /** Who found each peer (BD-13). */
    val peerFinds = PeerFinds()

    /** Connects to a peer given by hand (address and port), or by a network the app asked itself ([origin]). */
    fun connectPeer(id: String, host: String, port: Int, origin: PeerOrigin = PeerOrigin.MANUAL) {
        val ec = org.libtorrent4j.swig.error_code()
        val a = org.libtorrent4j.swig.address.from_string(host, ec)
        require(ec.value() == 0) { "Adresse invalide : $host" }
        withHandle(id) {
            peerFinds.found(idOf(it), PeerFinds.address(a.to_string(), port), origin)
            it.swig().connect_peer(org.libtorrent4j.swig.tcp_endpoint(a, port))
        }
    }

    private val findsTurn = java.util.concurrent.atomic.AtomicInteger()

    /**
     * BD-13: notes who found the peers libtorrent is connected or connecting to, [FINDS_TORRENTS]
     * torrents with peers at a time, each in turn.
     */
    private fun watchPeerFinds() {
        peerFinds.keepOnly(_torrents.value.map { it.id }.toSet())
        val ids = _torrents.value.filter { it.peers > 0 }.map { it.id }
        if (ids.isEmpty()) return
        val from = findsTurn.getAndAdd(FINDS_TORRENTS)
        val turn = if (ids.size <= FINDS_TORRENTS) ids else List(FINDS_TORRENTS) { ids[Math.floorMod(from + it, ids.size)] }
        for (id in turn) lookAtPeers(id)
    }

    /** Reads the peers of torrent [id] now, for [peerFinds]. */
    fun lookAtPeers(id: String) {
        // not withHandle: a look is not a change asked by the user, nothing to save for it
        synchronized(sessionLock) {
            handle(id)?.let { h -> idOf(h).let { now -> h.peerInfo().forEach { noteFind(now, it) } } }
        }
    }

    private fun noteFind(id: String, p: org.libtorrent4j.PeerInfo) {
        val flags = p.flags()
        // libtorrent does not tell the destination of an I2P peer: only those the app gave are counted
        if (flags and PeerFlags.I2P != 0) return
        val open = flags and (PeerFlags.CONNECTING or PeerFlags.HANDSHAKE) == 0
        // by the direction of the connection: libtorrent marks « incoming » only a peer it did not know
        val calling = flags and (PeerFlags.OUTGOING or PeerFlags.RTC) == 0
        val port = p.ip().substringAfterLast(':').toIntOrNull() ?: return
        peerFinds.seen(id, PeerFinds.address(p.ip().substringAfter("://").substringBeforeLast(':'), port), PeerOrigin.of(p.source().toInt() and 0xff, flags), open, calling)
    }

    fun recheck(id: String) {
        withHandle(id) {
            // nothing received yet: whatever is found was put there by the user
            if (it.status().allTimeDownload() == 0L) lookAgainAtFiles(id)
            // later too, a file put there by the user may be found
            if (meta[id].startedEmpty == true) meta.update(id) { m -> m.copy(startedEmpty = false) }
            checkAgain(id, it)
        }
    }

    /** A full check; a torrent stopped by an error starts again for it, libtorrent never checks one it has paused. */
    private fun checkAgain(id: String, h: TorrentHandle) {
        // one made again after a damage waits for the user, who may only want it checked
        val stopped = errors.containsKey(id) && id !in rebuiltNotes
        // its files put back by the user are looked for, nothing is downloaded: libtorrent only checks one that runs
        val look = id in withoutFiles
        if (clearError(id, h) && (stopped || look)) {
            resume(id)
            if (look) onlyChecked += id
        }
        h.swig().force_recheck()
    }

    fun reannounce(id: String) {
        withHandle(id) {
            it.forceReannounce(0, -1, TorrentHandle.IGNORE_MIN_INTERVAL)
            if (settings.dht) it.forceDHTAnnounce()
            if (settings.lsd) it.forceLSDAnnounce()
        }
    }

    /** False when nothing moves: see [moveRefused]. */
    fun move(id: String, path: String): Boolean {
        if (keepsFiles(id)) return false
        return withHandle(id) { h ->
            // a move chosen by the user wins over the final folder of the lot 3a
            val done = sameFolder(h.savePath(), path) || startMove(h, id, path)
            if (done && meta[id].finalPath.isNotBlank()) meta.update(id) { it.copy(finalPath = "") }
            done
        } ?: false
    }

    /** False when nothing is renamed: another file has that name. */
    fun renameFile(id: String, index: Int, newPath: String): Boolean = if (keepsFiles(id)) false else withHandle(id) { h ->
        val fs = h.torrentFile()?.files() ?: return@withHandle false
        if (index !in 0 until fs.numFiles()) return@withHandle false
        val own = setOf(File(namesOf(h, fs).path(index, h.savePath())).absolutePath)
        if (nameTaken(h, id, newPath, own)) return@withHandle false
        h.renameFile(index, newPath)
        true
    } ?: false

    /**
     * PN-34: whether a file that is not one of [own] is already at [newPath] (from the torrent's folder): the
     * rename would take its place. Said in the torrent's log.
     */
    private fun nameTaken(h: TorrentHandle, id: String, newPath: String, own: Set<String>): Boolean {
        fun taken(path: String): Boolean {
            val to = (File(path).takeIf { it.isAbsolute } ?: File(h.savePath(), path)).absoluteFile
            // « a.mkv » to « A.mkv » on a storage that makes no difference: the same file
            return to.exists() && to.path !in own && own.none { it.equals(to.path, ignoreCase = true) && runCatching { java.nio.file.Files.isSameFile(File(it).toPath(), to.toPath()) }.getOrDefault(false) }
        }
        if (!taken(newPath) && !taken(PartSuffix.remove(newPath))) return false
        torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.rename.exists", PartSuffix.remove(newPath)), error = true)
        return true
    }

    /**
     * LF-12, LF-16: whether [id]'s files must stay as they are: they belong to someone else (added
     * in place), or another torrent of the list uses the same files (a cross-seed of this one).
     * Said once in the torrent's log when asked to move, rename or delete them.
     */
    fun keepsFiles(id: String): Boolean {
        val kept = meta[id].inPlace || synchronized(sessionLock) { filesShared(id) }
        if (kept) torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.inPlace.kept"))
        return kept
    }

    /** Whether another torrent of the list has a file at one of [id]'s paths (held under sessionLock). */
    private fun filesShared(id: String): Boolean {
        if (!session.isRunning) return false
        val paths = handle(id)?.let { pathsOf(it) } ?: return false
        if (paths.isEmpty()) return false
        var shared = false
        forEachHandle { o -> if (!shared && idOf(o) != id && pathsOf(o).any { it in paths }) shared = true }
        return shared
    }

    /** Where the files of [h] are on disk, renames included (pad files left out). */
    private fun pathsOf(h: TorrentHandle): Set<String> {
        val fs = h.torrentFile()?.files() ?: return emptySet()
        val names = namesOf(h, fs)
        val save = h.savePath()
        return (0 until fs.numFiles()).filterNot { fs.padFileAt(it) }.mapTo(HashSet()) { File(names.path(it, save)).absolutePath }
    }

    /**
     * The files [h] wrote and leaves on the disk, the biggest ones first ([BtHistoryEntry.MAX_LEFT] at most),
     * renames included. Not the unticked ones, nor those already there before the add: they are the user's.
     */
    private fun filesLeftBy(id: String, h: TorrentHandle): List<BtLeftFile> {
        val fs = h.torrentFile()?.files() ?: return emptyList()
        val since = (meta[id].addedAt.takeIf { it > 0 } ?: return emptyList()) - FILE_CLOCK_MS
        val wanted = h.filePriorities()
        val names = namesOf(h, fs)
        val save = h.savePath()
        val users = meta[id].alreadyThere.orEmpty()
        return (0 until fs.numFiles()).filter { !fs.padFileAt(it) && it !in users && wanted.getOrNull(it) != org.libtorrent4j.Priority.IGNORE }
            .sortedByDescending { fs.fileSize(it) }.take(BtHistoryEntry.MAX_LEFT)
            .map { File(names.path(it, save)).absoluteFile }.map { BtLeftFile(it.path, it.lastModified()) }.filter { it.modified >= since }
    }

    /**
     * « Mes fichiers »: what the finished torrents of the list downloaded here, wherever their folder is, started or
     * not. Never the user's own files: added in place, created from them, taken over from another client, or
     * older than the torrent. On a doubt, left out: a listed file can be deleted.
     */
    fun finishedFiles(): List<File> {
        val past = history.entries.value.associateBy { it.id.lowercase() }
        val seen = HashSet<String>()
        val out = LinkedHashSet<File>()
        (finishedInSession(past, seen) + finishedWhileStopped(past, seen)).forEach { (id, paths) ->
            val added = meta[id].addedAt
            val entry = past[id.lowercase()]
            val left = entry?.left.orEmpty().associateBy { it.path }
            // another size: another file, put there under the same name. Older than the add: only what the torrent had left before it
            if (added > 0) paths.filter { (path, size) ->
                val at = File(path).lastModified()
                File(path).let { it.isFile && it.length() == size } && (at >= added - FILE_CLOCK_MS || left[path]?.let { entry?.stillLeft(it, at) } == true)
            }.keys.mapTo(out, ::File)
        }
        return out.toList()
    }

    /** Each finished torrent of the session with its wanted files; [seen] gets the ids of all of them. */
    private fun finishedInSession(past: Map<String, BtHistoryEntry>, seen: MutableSet<String>): List<Pair<String, Map<String, Long>>> = synchronized(sessionLock) {
        if (!session.isRunning) return emptyList()
        (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid }.mapNotNull { h ->
            val id = idOf(h)
            seen += id.lowercase()
            if (!wroteItsFiles(id, past[id.lowercase()]) || isTemporary(h)) return@mapNotNull null
            val st = h.status()
            if (st.isFinished && (st.allTimeDownload() > 0 || past[id.lowercase()]?.left?.isNotEmpty() == true)) id to wantedPathsOf(h) else null
        }
    }

    /** The same for those not [seen]: BitTorrent stopped, or the torrent still being restored. Read from what is saved. */
    private fun finishedWhileStopped(past: Map<String, BtHistoryEntry>, seen: Set<String>): List<Pair<String, Map<String, Long>>> =
        resumeDir.listFiles { f -> f.name.endsWith(".resume") }.orEmpty().mapNotNull { f ->
            val id = f.name.removeSuffix(".resume")
            val entry = past[id.lowercase()]
            if (id.lowercase() in seen || !wroteItsFiles(id, entry)) return@mapNotNull null
            // finished since this add: the history also remembers the time before
            val m = meta[id]
            if (m.completedAt == 0L && (entry?.finishedAt ?: 0L) < maxOf(m.addedAt, 1L)) return@mapNotNull null
            savedTorrent(f)?.takeIf { it.downloaded > 0 || entry?.left?.isNotEmpty() == true }?.let { id to it.written(m) }
        }

    /**
     * Whether the app downloads the files of [id]: its own line says it, or the history ([past]) for a torrent added
     * before the 1.0.0. Written again after it was erased, the history does not know either: then no. Nor for a speed
     * trial, whose files go by themselves.
     */
    private fun wroteItsFiles(id: String, past: BtHistoryEntry?): Boolean = !meta[id].inPlace && meta[id].trialFiles.isEmpty() &&
        (meta[id].downloadedHere ?: (past != null && past.downloadedHere && past.origin != TorrentOrigin.UNKNOWN))

    /**
     * Once, when a new torrent was checked at [checked] and nothing of it was written yet: its files the user already
     * had. Not those the torrent itself had left there before it was added again.
     */
    private fun noteAlreadyThere(h: TorrentHandle, checked: Long) {
        val id = idOf(h)
        if (meta[id].downloadedHere != true || meta[id].alreadyThere != null) return
        val fs = h.torrentFile()?.files() ?: return
        val names = namesOf(h, fs)
        val save = h.savePath()
        val entry = history[id]
        val left = entry?.left.orEmpty().associateBy { it.path }
        val users = (0 until fs.numFiles()).filterTo(HashSet()) { i ->
            val f = File(names.path(i, save)).absoluteFile
            val at = f.lastModified()
            !fs.padFileAt(i) && at in 1L until checked && left[f.path]?.let { entry?.stillLeft(it, at) } != true
        }
        // read after the check: what came meanwhile counts as found, and the amount received decides instead
        val empty = users.isEmpty() && h.status().totalDone() == 0L
        meta.update(id) { it.copy(alreadyThere = users, startedEmpty = empty) }
    }

    /**
     * Whether every file of [id] came from the torrent, so that they may go without anyone asked. Not when it was taken
     * over from another client, nor when a file is older than the add; and, unless its first check found nothing, not
     * when it received less than its size (the rest was there). On a doubt, no.
     */
    private fun allReceivedHere(id: String): Boolean = withHandle(id) { h ->
        val fs = h.torrentFile()?.files() ?: return@withHandle false
        val m = meta[id]
        val st = h.status()
        val names = namesOf(h, fs)
        val save = h.savePath()
        m.addedAt > 0 && wroteItsFiles(id, history[id]) && m.alreadyThere.isNullOrEmpty() &&
            (m.startedEmpty == true || st.allTimeDownload() >= st.totalWanted()) &&
            (0 until fs.numFiles()).none { !fs.padFileAt(it) && File(names.path(it, save)).lastModified() in 1L until m.addedAt - FILE_CLOCK_MS }
    } ?: false

    /** Whether the torrents that use the file at [path] brought it themselves ([allReceivedHere]); false when none does. */
    fun receivedHere(path: String): Boolean = synchronized(sessionLock) {
        if (!session.isRunning) return false
        val names = setOf(path, runCatching { File(path).canonicalPath }.getOrDefault(path))
        val users = ArrayList<String>()
        forEachHandle { h -> if (pathsOf(h).any { it in names }) users += idOf(h) }
        users.isNotEmpty() && users.all(::allReceivedHere)
    }

    /** The files of [id] are not those it had: looked at again after the check that follows. */
    private fun lookAgainAtFiles(id: String) {
        if (wroteItsFiles(id, history[id])) meta.update(id) { it.copy(downloadedHere = true, alreadyThere = null, startedEmpty = null) }
    }

    /** The files of [h] the user wants and did not have before, with the size of each. */
    private fun wantedPathsOf(h: TorrentHandle): Map<String, Long> {
        val fs = h.torrentFile()?.files() ?: return emptyMap()
        val wanted = h.filePriorities()
        val names = namesOf(h, fs)
        val save = h.savePath()
        val users = meta[idOf(h)].alreadyThere.orEmpty()
        return (0 until fs.numFiles()).filter { !fs.padFileAt(it) && it !in users && wanted.getOrNull(it) != org.libtorrent4j.Priority.IGNORE }
            .associate { File(names.path(it, save)).absolutePath to fs.fileSize(it) }
    }

    /** The user deletes [path], one file of a torrent: [letGo], and what [takeBack] needs is kept with the torrent. */
    fun releaseFile(path: String) {
        synchronized(sessionLock) {
            if (!session.isRunning) return
            val before = HashMap<String, Pair<Int, Boolean>>()
            (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid }.forEach { h ->
                val id = idOf(h)
                val i = indexOf(h, path)
                val priority = h.filePriorities().getOrNull(i ?: return@forEach) ?: org.libtorrent4j.Priority.DEFAULT
                // a file already unticked is nothing to the torrent: it goes on, and never gets it back
                if (priority != org.libtorrent4j.Priority.IGNORE) before[id] = priority.swig().toInt() to (!meta[id].paused || meta[id].waitsFor.isNotEmpty())
            }
            if (before.isEmpty()) return
            val f = File(path)
            val (size, modified) = f.length() to f.lastModified()
            val waited = before.keys.associateWith { meta[it].waitsFor }
            letGo(setOf(path))
            before.forEach { (id, b) ->
                val waits = if (b.second) waited.getValue(id) + path else emptySet()
                meta.update(id) { it.copy(released = it.released + (path to ReleasedFile(b.first, size, modified)), waitsFor = waits) }
            }
        }
    }

    /** The file [path] is back from the trash: ticked as it was, and a torrent that waited only for it goes on. Stopped: at the next start ([takeBackSaved]). */
    fun takeBack(path: String) {
        synchronized(sessionLock) {
            if (!session.isRunning) return
            val again = ArrayList<String>()
            (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid }.forEach { h ->
                val id = idOf(h)
                val priority = meta[id].released[path]?.priority ?: return@forEach
                val i = indexOf(h, path) ?: return@forEach
                val priorities = h.filePriorities()
                if (i < priorities.size) priorities[i] = org.libtorrent4j.Priority.fromSwig(priority)
                h.prioritizeFiles(priorities)
                h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                if (back(id, setOf(path))) again += id
            }
            again.forEach { resume(it) }
        }
    }

    /** [paths] of [id] are back; true when it waited only for them. */
    private fun back(id: String, paths: Set<String>): Boolean {
        val m = meta[id]
        val waits = m.waitsFor - paths
        val goes = m.waitsFor.isNotEmpty() && waits.isEmpty()
        meta.update(id) { it.copy(released = m.released - paths, waitsFor = waits, paused = it.paused && !goes) }
        return goes
    }

    /** The same for a torrent about to be restored: files that came back while BitTorrent was stopped. */
    private fun takeBackSaved(id: String, atp: add_torrent_params) {
        // the same one: a file of the user's own put there since must never be written over
        val here = meta[id].released.filter { (path, r) -> File(path).let { it.isFile && it.length() == r.size && it.lastModified() == r.modified } }
        if (here.isEmpty()) return
        val fs = atp.ti_ptr()?.let { org.libtorrent4j.TorrentInfo(it).files() } ?: return
        val names = Names(fs, org.libtorrent4j.swig.renamed_files().apply { import_filenames_ex(fs.swig(), atp.get_renamed_files()) })
        val save = atp.save_path.orEmpty().ifEmpty { downloadDir.absolutePath }
        val old = Vectors.byte_vector2bytes(atp.get_file_priorities())
        val all = ByteArray(fs.numFiles()) { i -> (here[File(names.path(i, save)).absolutePath]?.priority ?: old.getOrElse(i) { 4 }.toInt()).toByte() }
        atp.set_file_priorities(Vectors.bytes2byte_vector(all))
        // [runAsBefore] starts it, or not, from what the user last chose
        if (back(id, here.keys)) atp.flags = atp.flags.and_(TorrentFlags.PAUSED.inv()).let { if (meta[id].inPlace) it else it.or_(TorrentFlags.AUTO_MANAGED) }
    }

    private fun indexOf(h: TorrentHandle, path: String): Int? {
        val fs = h.torrentFile()?.files() ?: return null
        val names = namesOf(h, fs)
        val save = h.savePath()
        return (0 until fs.numFiles()).firstOrNull { !fs.padFileAt(it) && File(names.path(it, save)).absolutePath == path }
    }

    /**
     * Every path a torrent of the list uses on disk, renames included, whether it is paused, waiting
     * for its tunnels or still being restored. Null when it cannot be told (BitTorrent stopped, a
     * torrent that cannot be read): nothing may then be called « unused ».
     */
    fun pathsInUse(): Set<String>? = filesInUse()?.keys

    /** [pathsInUse], each with whether a private torrent uses it ([isPrivate]; private wins when several do). */
    fun filesInUse(): Map<String, Boolean>? = synchronized(sessionLock) {
        if (!session.isRunning) return null
        runCatching {
            val known = HashSet<String>()
            val used = HashMap<String, Boolean>()
            (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid }.forEach { h ->
                val hashes = h.swig().info_hashes()
                known += hashes.get_best().to_hex()
                if (hashes.has_v1()) known += hashes.getV1().to_hex()
                used.addAll(pathsOf(h), isPrivate(h))
            }
            // on the disk but not in the session: still being restored, waiting for its tunnels, or refused
            resumeDir.listFiles { f -> f.name.endsWith(".resume") && f.name.removeSuffix(".resume") !in known }.orEmpty().forEach { addResume(it, used) }
            used
        }.onFailure { Journal.w(TAG, "Fichiers utilisés par les torrents illisibles", it) }.getOrNull()
    }

    /**
     * The same while BitTorrent is stopped, read from what is saved for its next start. Null when it runs
     * (see [filesInUse]) or when a file cannot be read.
     */
    fun filesSaved(): Map<String, Boolean>? = synchronized(sessionLock) {
        if (session.isRunning) return null
        runCatching {
            val used = HashMap<String, Boolean>()
            resumeDir.listFiles { f -> f.name.endsWith(".resume") }.orEmpty().forEach { addResume(it, used) }
            used
        }.onFailure { Journal.w(TAG, "Fichiers des torrents enregistrés illisibles", it) }.getOrNull()
    }

    /**
     * CF-91: the user wants the finished files [paths] gone though torrents use them. Those torrents are paused
     * and the files unticked: nothing is read from them any more (an error for the whole torrent) nor downloaded
     * again. False when a file belongs to no torrent that can be reached now: it must then stay.
     */
    fun letGo(paths: Set<String>): Boolean = synchronized(sessionLock) {
        if (!session.isRunning) return false
        val found = HashSet<String>()
        (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid }.forEach { h ->
            val fs = h.torrentFile()?.files() ?: return@forEach
            val names = namesOf(h, fs)
            val save = h.savePath()
            val mine = (0 until fs.numFiles()).filter { !fs.padFileAt(it) && File(names.path(it, save)).absolutePath in paths }
            if (mine.isEmpty()) return@forEach
            mine.forEach { found += File(names.path(it, save)).absolutePath }
            pause(idOf(h))
            val priorities = h.filePriorities()
            mine.forEach { if (it < priorities.size) priorities[it] = org.libtorrent4j.Priority.IGNORE }
            h.prioritizeFiles(priorities)
            h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        }
        found.containsAll(paths)
    }

    private fun MutableMap<String, Boolean>.addAll(paths: Set<String>, private: Boolean) = paths.forEach { this[it] = private || this[it] == true }

    /** The paths kept in the resume data [f] (none when libtorrent refuses it: the torrent will not come back). */
    private fun addResume(f: File, used: MutableMap<String, Boolean>) {
        val ec = error_code()
        val atp = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
        if (ec.value() != 0) return
        try {
            used.addAll(pathsOf(atp), isPrivate(atp))
        } finally {
            // the torrent's description is the memory of [atp], which nothing else names any more: not freed before this point
            java.lang.ref.Reference.reachabilityFence(atp)
        }
    }

    private fun pathsOf(atp: add_torrent_params): Set<String> {
        val save = File(atp.save_path?.ifEmpty { null } ?: downloadDir.absolutePath)
        val ti = atp.ti_ptr() ?: return setOfNotNull(atp.name?.ifBlank { null }?.let { File(save, it).absolutePath })
        val fs = org.libtorrent4j.TorrentInfo(ti).files()
        val renamed = atp.get_renamed_files()
        return (0 until fs.numFiles()).filterNot { fs.padFileAt(it) }.mapTo(HashSet()) { i ->
            val name = renamed[i] ?: fs.filePath(i)
            (File(name).takeIf { it.isAbsolute } ?: File(save, name)).absolutePath
        }
    }

    fun setFilePriorities(id: String, priorities: List<FilePriority>) {
        withHandle(id) {
            val before = it.filePriorities().map { p -> FilePriority.of(p.swig().toInt()) }
            it.prioritizeFiles(priorities.map { p -> org.libtorrent4j.Priority.fromSwig(p.value) }.toTypedArray())
            applyFirstLast(it)
            // BU-78: a file chosen only now may be too large for where it goes
            val fs = it.torrentFile()?.files() ?: return@withHandle
            val added = wantedOf(fs, priorities).filter { i -> before.getOrNull(i) == FilePriority.SKIP }
            listOf(it.savePath(), meta[id].finalPath).filter(String::isNotBlank).firstNotNullOfOrNull { f -> tooLargeFor(fs, added, f) }?.let(_tooLarge::tryEmit)
        }
    }

    /**
     * New priorities by file index, the others untouched: libtorrent answers the old ones for a moment
     * after a change, so a whole list read then written back would undo the change just before it.
     */
    fun setFilePriorities(id: String, wanted: Map<Int, FilePriority>) {
        withHandle(id) { h ->
            wanted.forEach { (i, p) -> h.filePriority(i, org.libtorrent4j.Priority.fromSwig(p.value)) }
            applyFirstLast(h)
        }
    }

    fun filePriorities(id: String): List<FilePriority> =
        withHandle(id) { h -> h.filePriorities().map { FilePriority.of(it.swig().toInt()) } } ?: emptyList()

    fun setLimits(id: String, download: Int, upload: Int, connections: Int? = null, uploads: Int? = null) {
        ownLimits[id] = download to upload
        if (id in shared) meta.update(id) { it.copy(ownDownload = download.coerceAtLeast(0), ownUpload = upload.coerceAtLeast(0)) }
        withHandle(id) { h ->
            h.setDownloadLimit(download)
            h.setUploadLimit(upload)
            connections?.let { h.swig().set_max_connections(it) }
            uploads?.let { h.swig().set_max_uploads(it) }
        }
    }

    fun setSuperSeeding(id: String, on: Boolean) {
        withHandle(id) { if (on) it.setFlags(TorrentFlags.SUPER_SEEDING) else it.unsetFlags(TorrentFlags.SUPER_SEEDING) }
    }

    /** The .torrent of a transfer whose metadata is known (from its saved resume data), for sharing or backup. */
    fun exportTorrent(id: String): ByteArray? = runCatching {
        File(torrentsDir, "$id.torrent").takeIf { it.isFile }?.let { return it.readBytes() }
        val f = File(resumeDir, "$id.resume").takeIf { it.isFile } ?: return null
        val ec = error_code()
        val atp = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
        if (ec.value() != 0) return null
        torrentFileOfOrThrow(atp)
    }.onFailure { lastExportError = it.message }.getOrNull()

    private fun torrentFileOfOrThrow(atp: add_torrent_params): ByteArray =
        runCatching { Vectors.byte_vector2bytes(libtorrent.write_torrent_file_buf_ex(atp)) }.getOrElse {
            // v2 piece layers may be missing until the torrent was fully checked once.
            Vectors.byte_vector2bytes(libtorrent.write_torrent_file(atp, libtorrent.getAllow_missing_piece_layer()).bencode())
        }

    /** The .torrent of a torrent whose file list is known, or null. */
    private fun torrentFileOf(atp: add_torrent_params): ByteArray? = runCatching { torrentFileOfOrThrow(atp) }.getOrNull()

    @Volatile var lastExportError: String? = null
        private set

    // Actions on one torrent hold sessionLock: a call racing with stop() would touch freed native memory.
    override fun pause(id: String) {
        synchronized(sessionLock) {
            onlyChecked -= id
            backAgain -= id
            meta.update(id) { it.copy(paused = true, awayPause = AwayPause.NONE, waitsFor = emptySet()) }
            if (pauseAway(id, true)) return
            handle(id)?.let {
                it.unsetFlags(TorrentFlags.AUTO_MANAGED)
                it.pause()
                it.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
            }
        }
    }

    override fun resume(id: String) {
        synchronized(sessionLock) {
            onlyChecked -= id
            if (meta[id].paused || meta[id].waitsFor.isNotEmpty()) meta.update(id) { it.copy(paused = false, waitsFor = emptySet()) }
            if (startLater(id, AwayPause.QUEUED)) return
            handle(id)?.takeIf { clearError(id, it) }?.let {
                // LF-12, LF-16: a torrent added in place stays out of the queue, so it never leaves upload mode
                if (!meta[id].inPlace) it.setFlags(TorrentFlags.AUTO_MANAGED)
                it.resume()
                if (!anonymous.isAnonymous(id) && !it.status().isFinished) startSoon()
                // known at once: a kill right after does not bring it back paused
                it.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
            }
        }
    }

    override fun remove(id: String, deleteFiles: Boolean) { synchronized(sessionLock) { removeLocked(id, deleteFiles); names.remove(id) } }

    private fun removeLocked(id: String, deleteFiles: Boolean) {
        if (!session.isRunning) return removeSaved(id, deleteFiles)
        if (id in anonymous.waiting()) {
            // LH-14: still waiting for its tunnels: nothing in a session, only the list and its files
            return removeSaved(id, deleteFiles)
        }
        if (removeAway(id)) return
        val h = handle(id) ?: return
        // LF-12, LF-16: files that are someone else's stay on disk, whatever was asked
        val kept = deleteFiles && (meta[id].inPlace || filesShared(id))
        if (kept) torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.inPlace.kept"))
        val wipe = deleteFiles && !kept
        Journal.i(TAG, "Suppression de $id" + if (wipe) " avec les fichiers" else "")
        if (!isTemporary(h)) noteRemoval(id, h, wipe)
        val ids = idsBeforeMetadata(h)
        (ids + id).forEach {
            moving -= it
            endAfterMove.remove(it)
        }
        synchronized(resumeLock) {
            removeFromSession(id, h, wipe)
            // the one written under a magnet's first id too, or the torrent would be back at the next start
            resumeWriter.forget(ids)
        }
        forgetTorrent(id)
    }

    /**
     * The torrent is in no session, but in the list: BitTorrent is stopped, or (LH-14) it waits for its
     * tunnels. It leaves for good. Without its
     * resume file it does not come back at the next start; its files go too when asked, except those
     * another torrent of the list uses.
     */
    private fun removeSaved(id: String, deleteFiles: Boolean) {
        val own = savedTorrent(File(resumeDir, "$id.resume"))
        val ids = own?.ids.orEmpty() + id
        val wipe = deleteFiles && own != null && !meta[id].inPlace && !sharedWhileStopped(own, ids) && !usedInSession(own)
        if (deleteFiles && !wipe) torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.inPlace.kept"))
        Journal.i(TAG, "Suppression de $id, hors session" + if (wipe) ", avec les fichiers" else "")
        noteSavedRemoval(id, own, wipe)
        synchronized(resumeLock) { resumeWriter.forget(ids) }
        if (wipe && own != null) StoppedRemoval.delete(own.folder, own.files.map(::File) + ids.map { File(own.folder, ".$it.parts") })
        anonymous.forget(id)
        forgetTorrent(id)
        _torrents.value = _torrents.value.filter { it.id != id }
        _transfers.value = _transfers.value.filter { it.id != id }
    }

    /** What [filesLeftBy] says, for a torrent in no session. */
    private fun leftBySaved(id: String, own: SavedTorrent): List<BtLeftFile> {
        val since = meta[id].addedAt
        if (since <= 0 || !wroteItsFiles(id, history[id])) return emptyList()
        return own.written(meta[id]).keys.map { BtLeftFile(it, File(it).lastModified()) }.filter { it.modified >= since - FILE_CLOCK_MS }.take(BtHistoryEntry.MAX_LEFT)
    }

    /** What a resume file says of its torrent: its ids, its folder and where its files are, renames included (pad files left out). */
    private class SavedTorrent(
        val date: Long, val ids: Set<String>, val folder: File, val files: Set<String>,
        /** Those the user wants, by number, each with its size; and the bytes received. */
        val wanted: Map<Int, Pair<String, Long>>, val downloaded: Long,
    ) {
        /** Those of [wanted] the user did not have before. */
        fun written(m: TorrentMeta): Map<String, Long> = wanted.filterKeys { it !in m.alreadyThere.orEmpty() }.values.toMap()
    }

    /** The last [savedTorrent] of each file: removing many torrents in a row reads each one once. */
    private val savedTorrents = ConcurrentHashMap<String, SavedTorrent>()

    /** Null when [f] is missing or cannot be read. */
    private fun savedTorrent(f: File): SavedTorrent? {
        val date = f.lastModified()
        savedTorrents[f.name]?.takeIf { it.date == date }?.let { return it }
        return runCatching {
            val ec = error_code()
            val atp = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
            // freed here and not before: the file list read below lives inside it
            try {
                if (ec.value() != 0) return null
                val folder = File(atp.save_path.orEmpty().ifEmpty { downloadDir.absolutePath })
                SavedTorrent(date, idsOf(atp), folder, filesOf(atp, folder.path).values.mapTo(HashSet()) { it.first }, filesOf(atp, folder.path, wanted = true), atp.total_downloaded).also { savedTorrents[f.name] = it }
            } finally {
                atp.delete()
            }
        }.getOrNull()
    }

    private fun filesOf(atp: add_torrent_params, save: String, wanted: Boolean = false): Map<Int, Pair<String, Long>> {
        val fs = atp.ti_ptr()?.let { org.libtorrent4j.TorrentInfo(it).files() } ?: return emptyMap()
        val names = Names(fs, org.libtorrent4j.swig.renamed_files().apply { import_filenames_ex(fs.swig(), atp.get_renamed_files()) })
        val chosen = if (wanted) Vectors.byte_vector2bytes(atp.get_file_priorities()) else ByteArray(0)
        return (0 until fs.numFiles()).filterNot { fs.padFileAt(it) || chosen.getOrElse(it) { 4 } == 0.toByte() }
            .associateWith { File(names.path(it, save)).absolutePath to fs.fileSize(it) }
    }

    /** Whether another saved torrent uses a file of [own] (known by [ids]); one that cannot be read is taken as such: nothing is deleted on a doubt. */
    private fun sharedWhileStopped(own: SavedTorrent, ids: Set<String>): Boolean {
        val mine = own.files.mapTo(HashSet()) { it.lowercase() }
        return resumeDir.listFiles { f -> f.name.endsWith(".resume") }.orEmpty().any { f ->
            val other = savedTorrent(f) ?: return@any true
            other.ids.none { it in ids } && other.files.any { it.lowercase() in mine }
        }
    }

    /** Whether a torrent of the session uses a file of [own], which is not in it: its resume file may not be written yet. */
    private fun usedInSession(own: SavedTorrent): Boolean {
        if (!session.isRunning) return false
        var used = false
        forEachHandle { o -> if (!used && pathsOf(o).any { it in own.files }) used = true }
        return used
    }

    /** What the engine kept about a torrent that has left the list. */
    private fun forgetTorrent(id: String) {
        peerFinds.forget(id)
        peerSpeeds.forget(id)
        File(torrentsDir, "$id.torrent").delete()
        meta.remove(id)
        // the pieces known to be on disk: added again later, the torrent starts from nothing
        flushState.remove(id)
        savedTorrents.remove("$id.resume")
        torrentLog.forget(id); fieldsCache.remove(id); torrentRates.keepOnly(_torrents.value.map { it.id }.toSet() - id); recentRate.keepOnly(_torrents.value.map { it.id }.toSet() - id)
        torrentErrors.remove(id); forced.remove(id); savedDone.remove(id); rebuiltNotes.remove(id); withoutFiles.remove(id); onlyChecked.remove(id); backAgain.remove(id)
        errors.remove(id); lastBoost.remove(id); boosted.remove(id); fallbackAdded.remove(id)
        publicTrackers.forget(id)
        if (heldForSpace.remove(id)) saveHeld()
        pendingHarvest.remove(id); pendingRenames.remove(id); afterRenames.remove(id); finishSeen.remove(id); endedByRelease.remove(id)
        // lot 3b: what the automation kept about this torrent
        healthCache.remove(id); ownLimits.remove(id); shared.remove(id); smartForced.remove(id)
        lastReplies.keys.removeIf { it.startsWith("$id|") }
    }

    /** [noteRemoval] for a torrent out of the session, known by what was saved ([own]). */
    private fun noteSavedRemoval(id: String, own: SavedTorrent?, wipe: Boolean) {
        if (meta[id].trialFiles.isNotEmpty()) return
        val left = if (own == null || wipe) emptyList() else leftBySaved(id, own)
        runCatching { history.recordRemoved(id, history.torrentFile(id) ?: exportTorrent(id), downloaded = own?.downloaded ?: -1, left = left) }
    }

    /** The history keeps its .torrent, its totals and, unless they go with it ([wipe]), the files it leaves. */
    private fun noteRemoval(id: String, h: TorrentHandle, wipe: Boolean) {
        // OPT-20: a trial of a torrent once downloaded for real changes nothing to its line
        if (meta[id].trialFiles.isNotEmpty()) return
        runCatching {
            val st = runCatching { h.status() }.getOrNull()
            val left = if (wipe || !wroteItsFiles(id, history[id])) emptyList() else runCatching { filesLeftBy(id, h) }.getOrDefault(emptyList())
            history.recordRemoved(id, history.torrentFile(id) ?: exportTorrent(id), st?.allTimeUpload() ?: -1, st?.allTimeDownload() ?: -1, left)
        }
    }

    /** Out of its session (the main one, or its anonymous one, LH-14), with its files only when [wipe]. */
    private fun removeFromSession(id: String, h: TorrentHandle, wipe: Boolean) {
        if (anonymous.isAnonymous(id)) {
            joinedSwarms.remove(id)?.let { (v1, _) -> hexBytes(v1)?.let { ih -> runCatching { anonymousTunnels?.leaveSwarm(ih) } } }
            anonymous.remove(id, h, wipe)
            anonymous.forget(id)
        } else if (wipe) {
            session.remove(h, session_handle.delete_files)
        } else {
            session.remove(h)
        }
    }

    /** Downloads the pieces in order, so a video can be played while it arrives. */
    fun setSequential(id: String, on: Boolean) {
        withHandle(id) { if (on) it.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) else it.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) }
    }

    fun magnetOf(id: String): String? = withHandle(id) { it.makeMagnetUri() }

    // ---- Torrent detail (lot 1b) ----

    /** Counters, options and the .torrent's own fields of one torrent (LB-11, LB-25, LB-27, LB-29). */
    fun advanced(id: String): TorrentAdvanced? {
        val info = torrentFields(id)
        return withHandle(id) { h -> advancedOf(id, h, info) }
    }

    private fun advancedOf(id: String, h: TorrentHandle, info: TorrentFields): TorrentAdvanced {
        val st = h.status().swig()
        val flags = h.flags
        val now = System.currentTimeMillis() / 1000
        fun since(t: Long) = if (t <= 0) -1L else (now - t).coerceAtLeast(0)
        return TorrentAdvanced(
            failedBytes = st.getTotal_failed_bytes(),
            redundantBytes = st.getTotal_redundant_bytes(),
            wastedBytes = st.getTotal_failed_bytes() + st.getTotal_redundant_bytes(),
            secondsSinceUpload = since(st.get_last_upload()),
            secondsSinceDownload = since(st.get_last_download()),
            connectCandidates = st.getConnect_candidates(),
            connections = st.getNum_connections(),
            connectionsLimit = st.getConnections_limit(),
            uploadsLimit = st.getUploads_limit(),
            // LD-8: while a share is set, the torrent's own limits are shown (and kept by the dialog)
            downloadLimit = ownOf(id)?.first ?: h.downloadLimit,
            uploadLimit = ownOf(id)?.second ?: h.uploadLimit,
            superSeeding = flags.and_(TorrentFlags.SUPER_SEEDING).non_zero(),
            firstLast = meta[id].firstLast ?: settings.firstLastPiecesFirst,
            sources = TorrentSourceFlags(
                dht = !flags.and_(TorrentFlags.DISABLE_DHT).non_zero(),
                pex = !flags.and_(TorrentFlags.DISABLE_PEX).non_zero(),
                lsd = !flags.and_(TorrentFlags.DISABLE_LSD).non_zero(),
                i2pOnly = flags.and_(TorrentFlags.I2P_TORRENT).non_zero(),
                isPrivate = isPrivate(h),
                dhtGeneral = settings.dht,
                i2pTrackersOnly = h.trackers().let { tr -> tr.isNotEmpty() && tr.all { NetBadge.host(it.url()).endsWith(".i2p") } },
            ),
            comment = info.comment,
            creator = info.creator,
            createdAt = info.createdAt,
            source = info.source,
        )
    }

    private val fieldsCache = ConcurrentHashMap<String, TorrentFields>()

    /**
     * Comment, creator, date and source of the .torrent (LB-11), read once from the file we keep,
     * outside the session lock. A magnet without its metadata yet is asked again later.
     */
    private fun torrentFields(id: String): TorrentFields = fieldsCache[id] ?: run {
        val file = File(torrentsDir, "$id.torrent")
        val bytes = if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null
        val f = bytes?.let { TorrentFields.of(it) } ?: return TorrentFields()
        fieldsCache[id] = f
        f
    }

    /** DHT, PEX and LSD for this torrent (LB-29); refused on a private torrent (LB-33). */
    fun setSources(id: String, dht: Boolean, pex: Boolean, lsd: Boolean): Boolean = withHandle(id) { h ->
        if (isPrivate(h)) return@withHandle false
        fun flag(on: Boolean, f: torrent_flags_t) { if (on) h.unsetFlags(f) else h.setFlags(f) }
        flag(dht, TorrentFlags.DISABLE_DHT); flag(pex, TorrentFlags.DISABLE_PEX); flag(lsd, TorrentFlags.DISABLE_LSD)
        torrentLog.add(id, "Sources : DHT ${if (dht) "oui" else "non"}, PEX ${if (pex) "oui" else "non"}, LSD ${if (lsd) "oui" else "non"}")
        true
    } ?: false

    enum class Source { DHT, PEX, LSD }

    /** One source of this torrent (LB-29), the others left as they are; refused on a private torrent (LB-33). */
    fun setSource(id: String, source: Source, on: Boolean): Boolean = withHandle(id) { h ->
        if (isPrivate(h)) return@withHandle false
        val f = when (source) {
            Source.DHT -> TorrentFlags.DISABLE_DHT
            Source.PEX -> TorrentFlags.DISABLE_PEX
            Source.LSD -> TorrentFlags.DISABLE_LSD
        }
        if (on) h.unsetFlags(f) else h.setFlags(f)
        torrentLog.add(id, "Source ${source.name} : ${if (on) "oui" else "non"}")
        true
    } ?: false

    /**
     * Marks this torrent as an I2P torrent (LB-27, libtorrent's i2p_torrent flag): it then finds
     * its peers on I2P only, or on I2P and the public network when the « mixte » setting is on.
     * A torrent whose trackers are all on I2P keeps the mark. Peers already connected stay.
     */
    fun setI2pOnly(id: String, on: Boolean): Boolean = withHandle(id) { h ->
        val was = h.flags.and_(TorrentFlags.I2P_TORRENT).non_zero()
        if (was == on) return@withHandle true
        val allI2p = h.trackers().let { tr -> tr.isNotEmpty() && tr.all { NetBadge.host(it.url()).endsWith(".i2p") } }
        if (!on && allI2p) return@withHandle false
        if (on) h.setFlags(TorrentFlags.I2P_TORRENT) else h.unsetFlags(TorrentFlags.I2P_TORRENT)
        // RS-29: the archive mirrors added by the app are clearnet: they go with the mark
        if (on) (mirrorSeedsAdded.remove(id).orEmpty()).forEach { h.removeUrlSeed(it) }
        // RS-28: no WebTorrent tracker on a torrent kept on I2P; back when the mark is taken off
        runCatching { if (on) dropWebTorrentTrackers(h) else addPublicTrackers(h) }
        torrentLog.add(id, if (on) "Marqué torrent I2P" else "Réseaux du réglage général")
        true
    } ?: false

    /** First and last pieces first for this torrent (LB-4); off puts the pieces back as the files ask. */
    fun setFirstLast(id: String, on: Boolean) {
        meta.update(id) { it.copy(firstLast = on) }
        withHandle(id) { h ->
            if (on) applyFirstLast(h) else h.prioritizeFiles(h.filePriorities())
        }
    }

    /** Ratio and sharing time of this torrent (LB-5); null = the general setting. */
    fun setShareLimits(id: String, ratio: Float?, minutes: Int?) {
        meta.update(id) { it.copy(ratioTarget = ratio?.takeIf { r -> r > 0f }, seedMinutes = minutes?.takeIf { m -> m > 0 }) }
    }

    /** This torrent's own ratio and sharing time, null = the general setting. */
    fun shareLimits(id: String): Pair<Float?, Int?> = meta[id].let { it.ratioTarget to it.seedMinutes }

    /** The ratio this torrent aims at: its own, else the general one, 0 = none. */
    fun ratioTarget(id: String): Float = meta[id].ratioTarget ?: settings.shareRatioLimit

    /**
     * A torrent with its own ratio or sharing time stops sharing once it reaches it, as the
     * general limits do in libtorrent (which has no per-torrent limit).
     */
    @Suppress("CyclomaticComplexMethod") // ratio, time and inactivity, own value or general setting, each checked
    private fun checkShareLimits() {
        val now = System.currentTimeMillis()
        val cfg = settings.organize
        val present = _torrents.value.map { it.id }.toSet()
        idleSince.keys.retainAll(present); lastUploaded.keys.retainAll(present); limitDone.retainAll(present)
        for (t in _torrents.value) {
            // LC-20: time without upload while sharing, counted by us (libtorrent's clock is not the wall clock)
            val sharing = t.state == fr.lillite.partage.core.TransferState.SEEDING
            val sent = lastUploaded.put(t.id, t.uploadedTotal)
            val uploading = t.upRate > 0 || sent == null || t.uploadedTotal > sent
            if (!sharing || uploading || !idleSince.containsKey(t.id)) idleSince[t.id] = now
            // a paused complete torrent shows FINISHED: only one that still shares is stopped, once
            if (!sharing) { limitDone.remove(t.id); continue }
            if (t.id in limitDone) continue
            val m = meta[t.id]
            // another action than a pause: the general limits are ours (libtorrent's are then off, see BtSettings)
            val custom = cfg.customLimitAction
            val own = m.ratioTarget != null || m.seedMinutes != null
            if (!own && !custom && cfg.inactiveSeedMinutes <= 0) continue
            val limits = ShareLimits.Limits(
                ratio = m.ratioTarget ?: settings.shareRatioLimit.takeIf { it > 0f && custom },
                seedMinutes = m.seedMinutes ?: settings.seedTimeLimitMinutes.takeIf { it > 0 && custom },
                inactiveMinutes = cfg.inactiveSeedMinutes.takeIf { it > 0 },
            )
            val why = ShareLimits.reached(limits, t.ratio, t.seedingSeconds, (now - (idleSince[t.id] ?: now)) / 1000) ?: continue
            val action = cfg.limitAction.takeIf { it != EndAction.NOTHING } ?: EndAction.PAUSE
            idleSince.remove(t.id)
            limitDone += t.id
            endAction(t.id, action, why)
        }
    }

    /** LC-20: when each torrent last uploaded, as seen by [checkShareLimits]. */
    private val idleSince = ConcurrentHashMap<String, Long>()

    /** LC-20: the upload total seen at the last check, and the torrents whose limit action ran while they still share. */
    private val lastUploaded = ConcurrentHashMap<String, Long>()
    private val limitDone = ConcurrentHashMap.newKeySet<String>()

    /** Renames a folder of the torrent (LB-16): every file below it. */
    fun renameFolder(id: String, folder: String, newName: String): Int = if (keepsFiles(id)) 0 else withHandle(id) { h ->
        val fs = h.torrentFile()?.files() ?: return@withHandle 0
        val names = namesOf(h, fs)
        val paths = (0 until fs.numFiles()).associateWith { names.path(it) }
        val changes = BtRename.folder(paths, folder, newName)
        val own = pathsOf(h)
        if (changes.any { (_, p) -> nameTaken(h, id, p, own) }) return@withHandle 0
        changes.forEach { (i, p) -> h.renameFile(i, p) }
        changes.size
    } ?: 0

    /** Applies a batch rename plan (LB-23); nothing when the plan has a problem. */
    fun renameMany(id: String, plan: BtRename.Plan): Int {
        if (plan.problem != null || keepsFiles(id)) return 0
        return withHandle(id) { h ->
            val own = pathsOf(h)
            val safe = plan.changes.mapNotNull { c -> BtRename.safePath(c.after)?.let { c.index to it } }
            if (safe.any { (_, p) -> nameTaken(h, id, p, own) }) return@withHandle 0
            safe.forEach { (i, p) -> h.renameFile(i, p) }
            plan.changes.size
        } ?: 0
    }

    /** Piece priorities (LB-21), libtorrent's 0..7. */
    fun piecePriorities(id: String): IntArray = withHandle(id) { h -> h.piecePriorities().map { it.swig().toInt() }.toIntArray() } ?: IntArray(0)

    /** Gives pieces [first]..[last] the priority [priority] (LB-21). */
    fun setPieceRange(id: String, first: Int, last: Int, priority: FilePriority) {
        withHandle(id) { h ->
            val prios = h.piecePriorities()
            if (prios.isEmpty()) return@withHandle
            val a = first.coerceIn(0, prios.size - 1); val b = last.coerceIn(a, prios.size - 1)
            for (p in a..b) prios[p] = org.libtorrent4j.Priority.fromSwig(priority.value)
            h.prioritizePieces(prios)
            torrentLog.add(id, "Pièces $a à $b : priorité ${priority.label.lowercase()}")
        }
    }

    /** Which pieces each peer has (LB-26), the 40 most advanced peers. */
    fun swarm(id: String, cells: Int = 80): List<SwarmView.Line> = withHandle(id) { h ->
        val v = org.libtorrent4j.swig.peer_info_vector()
        h.swig().get_peer_info(v)
        val list = ArrayList<Pair<PeerRow, BooleanArray>>()
        for (i in 0 until v.size) {
            val p = v.get(i)
            val bits = p.get_pieces()
            val have = BooleanArray(bits.size()) { bits.get_bit(it) }
            val info = org.libtorrent4j.PeerInfo(p)
            list += PeerRow(info.ip(), info.client().ifBlank { "?" }, "", "", "", "", info.progress(), 0, 0, 0, 0) to have
        }
        SwarmView.of(list, cells)
    } ?: emptyList()

    /** Super-seeding is only for a complete torrent (LB-10): refused otherwise. */
    fun setSuperSeedingChecked(id: String, on: Boolean): Boolean {
        val done = _torrents.value.firstOrNull { it.id == id }?.progress?.let { it >= 1f } ?: false
        if (on && !done) return false
        setSuperSeeding(id, on)
        torrentLog.add(id, if (on) "Super-seeding activé" else "Super-seeding désactivé")
        return true
    }

    /** Moves several torrents to one folder (LB-9); how many do. */
    fun moveMany(ids: Collection<String>, path: String): Int =
        ids.count { id -> move(id, path).also { if (it) torrentLog.add(id, "Déplacement demandé vers $path") } }

    // ---- BitTorrent tab (lot 1a) ----

    /** When the session last started (0 before): the banner waits 10 minutes before calling a port closed. */
    @Volatile var sessionStartedAt: Long = 0L
        private set

    /** [isAllPaused] under the session lock, so that it never reads a session being freed. */
    fun pausedNow(): Boolean = synchronized(sessionLock) { isAllPaused }

    /** Asks libtorrent for the DHT's routing table, lookups and live nodes (LA-12): answers arrive in [insights]. */
    fun requestDhtStats() = synchronized(sessionLock) {
        if (!session.isRunning) return@synchronized
        runCatching { session.postDhtStats() }
        insights.nodeIds.forEach { hex -> runCatching { session.swig().dht_live_nodes(Sha1Hash.parseHex(hex).swig()) } }
    }

    /** The port libtorrent listens on (0 when stopped). */
    fun listenPort(): Int = synchronized(sessionLock) { if (session.isRunning) runCatching { session.swig().listen_port() }.getOrDefault(0) else 0 }

    /**
     * LF-20 and LF-23: the BiglyBT chat room of torrent [id] (BuddyPluginUtils.getChatKey: « Download: »,
     * the info dictionary's own name as BiglyBT reads it, « name.utf-8 » else « name », never the name
     * cleaned for the file system, then the v1 info-hash in upper-case hex), or null: a private or I2P
     * torrent never has one, nor one without metadata yet or without a v1 hash (BiglyBT's key for those is not proven).
     */
    fun chatRoom(id: String): String? = synchronized(sessionLock) {
        val h = handle(id) ?: return null
        val ti = h.torrentFile() ?: return null
        val hashes = h.swig().info_hashes()
        if (!hashes.has_v1() || isPrivate(h) || h.flags.and_(TorrentFlags.I2P_TORRENT).non_zero()) return null
        val v1 = hexBytes(hashes.getV1().to_hex()) ?: return null
        val name = chatNames.getOrPut(id) { infoName(ti) ?: ti.name() }
        fr.lillite.partage.bittorrent.vuze.chat.VuzeChat.downloadRoom(name, v1)
    }

    /** The info dictionary's name read once per torrent (its info section is copied byte by byte). */
    private val chatNames = ConcurrentHashMap<String, String>()

    private fun infoName(ti: TorrentInfo): String? = runCatching {
        val span = ti.swig().get_info_section()
        val info = fr.lillite.partage.bittorrent.i2p.Bencode.decode(ByteArray(span.size().toInt()) { span.at(it.toLong()) }) as Map<*, *>
        ((info["name.utf-8"] ?: info["name"]) as? ByteArray)?.toString(Charsets.UTF_8)
    }.getOrNull()

    /**
     * LD-40: the torrents the Vuze DHT may look up and announce: running (not paused; a magnet still
     * fetching its metadata counts, as for libtorrent's own DHT; the DHT index's own fetches never),
     * with a v1 infohash, never private (LD-42), never an I2P torrent (its swarm stays on I2P), never
     * one whose DHT the user turned off.
     */
    fun vuzeTorrents(): List<fr.lillite.partage.bittorrent.vuze.VuzeTorrent> = synchronized(sessionLock) {
        if (!session.isRunning) return emptyList()
        val out = ArrayList<fr.lillite.partage.bittorrent.vuze.VuzeTorrent>()
        forEachHandle { h ->
            val flags = h.flags
            val hashes = h.swig().info_hashes()
            val off = flags.and_(TorrentFlags.PAUSED).non_zero() || flags.and_(TorrentFlags.I2P_TORRENT).non_zero() || flags.and_(TorrentFlags.DISABLE_DHT).non_zero()
            if (off || !hashes.has_v1() || isPrivate(h)) return@forEachHandle
            val v1 = hexBytes(hashes.getV1().to_hex()) ?: return@forEachHandle
            val state = h.status().state()
            out += fr.lillite.partage.bittorrent.vuze.VuzeTorrent(idOf(h), v1, state == TorrentStatus.State.SEEDING || state == TorrentStatus.State.FINISHED)
        }
        out
    }

    /** Whether the DHT runs right now. */
    fun dhtRunning(): Boolean = synchronized(sessionLock) { session.isRunning && runCatching { session.isDhtRunning }.getOrDefault(false) }

    /**
     * Every connected peer of every torrent (LA-5, BU-47), web seeds included, at most [max]:
     * read on demand while the « Pairs et envois » screen is open.
     */
    fun allPeers(max: Int = 5_000): List<GlobalPeer> = synchronized(sessionLock) {
        if (!session.isRunning) return emptyList()
        val names = _torrents.value.associate { it.id to (it.name to it.isPrivate) }
        val out = ArrayList<GlobalPeer>()
        forEachHandle { h ->
            if (out.size >= max) return@forEachHandle
            val id = idOf(h)
            val (name, private) = names[id] ?: (id to false)
            runCatching { h.peerInfo() }.getOrDefault(emptyList()).forEach { p ->
                if (out.size >= max) return@forEach
                val src = p.source().toInt() and 0xff
                val web = p.connectionType() == org.libtorrent4j.PeerInfo.ConnectionType.WEB_SEED || p.connectionType() == org.libtorrent4j.PeerInfo.ConnectionType.HTTP_SEED
                out += GlobalPeer(
                    torrentId = id, torrentName = name, privateTorrent = private,
                    address = p.ip(), client = p.client().ifBlank { "?" },
                    flags = PeerFlags.of(p.flags(), src), source = PeerFlags.source(src),
                    connection = if (web) PeerFlags.WEB_SEED else PeerFlags.transport(p.flags()),
                    encryption = if (web) "" else PeerFlags.encryption(p.flags()),
                    progress = p.progress(), downRate = p.downSpeed(), upRate = p.upSpeed(),
                    downloaded = p.totalDownload(), uploaded = p.totalUpload(),
                )
            }
        }
        out
    }

    /**
     * CX-56: the peers connected now that reached our port from the Internet by themselves (see
     * [BtInbound.kind]); [ours] are the phone's current addresses (a peer still connected on the
     * previous network's address proves nothing). The peers are read only when libtorrent counted a
     * new incoming connection since the last look, unless [force]; the reading stops once everything is proved.
     */
    fun inbound(ours: Set<java.net.InetAddress>, force: Boolean = false): BtInbound = synchronized(sessionLock) {
        val total = incomingTotal.get()
        val nothingNew = !force && total == incomingRead
        if (!session.isRunning || ours.isEmpty() || nothingNew) return BtInbound()
        incomingRead = total
        var found = BtInbound()
        forEachHandle { h ->
            if (found.all) return@forEachHandle
            val v = org.libtorrent4j.swig.peer_info_vector()
            h.swig().get_peer_info(v)
            for (i in 0 until v.size) {
                val p = v.get(i)
                val remote = runCatching { java.net.InetAddress.getByName(p.remote_endpoint().address().to_string()) }.getOrNull()
                val local = runCatching { java.net.InetAddress.getByName(p.local_endpoint().address().to_string()) }.getOrNull()
                BtInbound.kind(p.get_flags(), p.get_source().toInt() and 0xff, remote, local, ours)?.let { found += it }
                if (found.all) break
            }
        }
        found
    }

    /** CX-64: every peer connected now, counted by the way it came (diagnostic, read on demand). */
    fun peerOrigins(): BtOrigins = synchronized(sessionLock) {
        if (!session.isRunning) return BtOrigins()
        var out = BtOrigins()
        forEachHandle { h ->
            val v = org.libtorrent4j.swig.peer_info_vector()
            h.swig().get_peer_info(v)
            for (i in 0 until v.size) {
                val p = v.get(i)
                val remote = runCatching { java.net.InetAddress.getByName(p.remote_endpoint().address().to_string()) }.getOrNull()
                out += BtOrigins.of(p.get_flags(), p.get_source().toInt() and 0xff, remote)
            }
        }
        out
    }

    /** CX-56: libtorrent's count of incoming connections (peer.incoming_connections), and the count at the last look. */
    private val incomingTotal = java.util.concurrent.atomic.AtomicLong()

    // a session started again counts from 0: any other value than the last look reads the peers
    @Volatile private var incomingRead = -1L

    /** CX-56: the last reading was thrown away (network changed): the next [inbound] reads the peers again. */
    fun forgetInbound() {
        incomingRead = -1L
    }

    /**
     * Per tracker host: torrents that use it, how many announce fine and how many fail (LA-9).
     * Read on demand while the statistics screen is open.
     */
    fun trackerTallies(): Map<String, TrackerTally> = synchronized(sessionLock) {
        if (!session.isRunning) return emptyMap()
        val out = HashMap<String, TrackerTally>()
        forEachHandle { h ->
            // one torrent counts once per host, even with several addresses there (udp and http)
            runCatching { h.trackers() }.getOrDefault(emptyList()).groupBy { t -> runCatching { URI(t.url()).host }.getOrNull() }.forEach { (host, ts) ->
                if (host == null) return@forEach
                val eps = ts.flatMap { t -> runCatching { t.endpoints() }.getOrDefault(emptyList()) }
                val working = eps.any { e -> runCatching { e.infohashV1().isWorking || e.infohashV2().isWorking }.getOrDefault(false) }
                val failing = !working && eps.any { e -> runCatching { maxOf(e.infohashV1().fails().toInt(), e.infohashV2().fails().toInt()) > 0 }.getOrDefault(false) }
                val cur = out[host] ?: TrackerTally(host)
                out[host] = cur.copy(torrents = cur.torrents + 1, working = cur.working + if (working) 1 else 0, failing = cur.failing + if (failing) 1 else 0)
            }
        }
        out
    }

    /**
     * The pieces of one torrent squeezed into [cells] cells (share of each cell already here),
     * for the piece bar of a row (LA-15); null when the metadata is not known yet.
     */
    fun pieceStrip(id: String, cells: Int = 64): FloatArray? = withHandle(id) { h ->
        val n = runCatching { h.torrentFile()?.numPieces() }.getOrNull() ?: return@withHandle null
        if (n <= 0) return@withHandle null
        val have = runCatching { h.status(TorrentHandle.QUERY_PIECES).pieces() }.getOrNull() ?: return@withHandle null
        PieceStrip.squeeze(n, cells.coerceIn(1, n)) { p -> p < have.size() && have.getBit(p) }
    }

    /** LE-18: each piece, as qBittorrent's pieceStates gives it: 0 missing, 1 being downloaded, 2 done. */
    fun pieceStates(id: String): IntArray? = withHandle(id) { h ->
        val n = runCatching { h.torrentFile()?.numPieces() }.getOrNull() ?: return@withHandle null
        val have = runCatching { h.status(TorrentHandle.QUERY_PIECES).pieces() }.getOrNull() ?: return@withHandle null
        val out = IntArray(n) { p -> if (p < have.size() && have.getBit(p)) 2 else 0 }
        runCatching { h.downloadQueue }.getOrNull()?.forEach { q -> q.pieceIndex().takeIf { it in 0 until n && out[it] == 0 }?.let { out[it] = 1 } }
        out
    }

    /** LE-18: how many peers have each piece (torrents/pieceAvailability). */
    fun pieceAvailability(id: String): IntArray? = withHandle(id) { h -> runCatching { h.pieceAvailability() }.getOrNull() }

    /** LE-18: the SHA-1 of each piece (v1 torrents), as qBittorrent's pieceHashes gives them. */
    fun pieceHashes(id: String): List<String>? = withHandle(id) { h ->
        val ti = runCatching { h.torrentFile() }.getOrNull() ?: return@withHandle null
        (0 until ti.numPieces()).map { runCatching { ti.hashForPiece(it).toHex() }.getOrDefault("") }
    }

    /** Runs [f] on a torrent under sessionLock, so stop() cannot free the session in the middle. */
    private inline fun <T> withHandle(id: String, f: (TorrentHandle) -> T): T? = synchronized(sessionLock) {
        handle(id)?.let {
            touched[id] = System.currentTimeMillis()
            f(it)
        }
    }

    private fun handle(id: String): TorrentHandle? = if (!session.isRunning) null else runCatching { session.find(Sha1Hash.parseHex(id)) }.getOrNull()?.takeIf { it.isValid } ?: anonymous.find(id)

    /** RS-85: whether torrent [id] announces itself to the DHT, the local network and its trackers now. */
    internal fun announcing(id: String): Triple<Boolean, Boolean, Boolean>? = synchronized(sessionLock) {
        val st = handle(id)?.status() ?: return@synchronized null
        Triple(st.announcingToDht(), st.announcingToLsd(), st.announcingToTrackers())
    }

    private fun idOf(h: TorrentHandle): String = h.swig().info_hashes().get_best().to_hex()

    /** The temporary files a kill left while they were written, never one being written now. */
    private fun dropCutWrites() = listOf(dataDir, resumeDir, torrentsDir).forEach { dir ->
        val before = System.currentTimeMillis() - CUT_WRITE_MS
        dir.listFiles { f -> f.name.startsWith(TMP_PREFIX) && f.name.endsWith(TMP_SUFFIX) && f.lastModified() < before }?.forEach { it.delete() }
    }

    /** Second [n] of the run: what makes a kill, a full disk or a missing card cost nothing. */
    private fun keepSafe(n: Int) {
        if (n % 3 == 2) saveTouched()
        if (n % 10 == 3) followStorage()
        if (n % 30 == 12) saveProgress()
        if (n % 30 == 27) resumeWriter.retry()
    }

    private suspend fun tick() {
        var n = 0
        while (scope.isActive) {
            synchronized(sessionLock) {
                if (session.isRunning) {
                    runCatching { refresh(boost = n % 30 == 0) }.onFailure {
                        if (n % 60 == 0) Journal.e(TAG, "Actualisation impossible", it)
                        runCatching { publishStatus() }
                    }
                    runCatching { followStart() }
                    if (n % 2 == 0 || starting) runCatching { session.postSessionStats() }
                    runCatching { updateStats() }
                    if (n % 30 == 0 && altNow() != altActive) runCatching { session.applySettings(effectivePack()) }
                    if (n % 60 == 59) saveStats()
                    if (n > 0 && n % (settings.resumeSaveIntervalMinutes.coerceAtLeast(1) * 60) == 0) runCatching { saveAllResume() }
                    if (n % 30 == 5 || (n % 3 == 1 && spaceIsTight())) runCatching { checkFreeSpace() }
                    runCatching { keepSafe(n) }.onFailure { Journal.w(TAG, "Avancement non enregistré", it) }
                    if (n % 600 == 300 && !silent) saveSessionState()
                    // CX-17: the DHT table is saved as soon as it first holds enough nodes, not only after
                    // 5 then every 10 minutes: a kill in the first minutes no longer loses a fresh table.
                    // RS-38: time to 100 DHT nodes, read from the stats libtorrent already posts every 2 s
                    val hundred = _dhtHundredNodes.value
                    if (hundred.ms == 0L && runCatching { session.dhtNodes() }.getOrDefault(0) >= DHT_HUNDRED_NODES) {
                        val ms = (System.currentTimeMillis() - sessionStartedAt).coerceAtLeast(1)
                        _dhtHundredNodes.value = hundred.copy(ms = ms)
                        Journal.i(TAG, "$DHT_HUNDRED_NODES nœuds DHT atteints en $ms ms (table ${if (hundred.fromSaved) "enregistrée" else "neuve"})")
                    }
                    // RS-22: memory guard of the DHT store (libtorrent has no global cap)
                    if (n % 10 == 6) runCatching { dhtStorageWatch() }
                    if (!dhtSavedEarly && n % 5 == 2 && runCatching { session.dhtNodes() }.getOrDefault(0) >= dhtEarlySaveNodes) {
                        dhtSavedEarly = true
                        saveSessionState()
                        Journal.i(TAG, "Table DHT enregistrée tôt ($dhtEarlySaveNodes nœuds atteints)")
                        dhtEarlySaves++
                    }
                    if (n % 60 == 35) runCatching { checkOverDownloaders() }
                    if (n % 30 == 20) runCatching { recordPeerSpeeds() }
                    if (n % 600 == 320) runCatching { peerSpeeds.save() }
                    if (n % 2 == 1) runCatching { autoUploadStep() } else if (starting) runCatching { startStep() }
                    // FTP cannot go through the BitTorrent proxy: no FTP web seed while one is set
                    if (n % 5 == 2 && settings.sideProxy() == java.net.Proxy.NO_PROXY) runCatching { ftpSeeds.step() }
                    // RS-46: BEP 17 seeds, through the proxy when one is set (HTTP can)
                    if (n % 5 == 3) runCatching { bep17Seeds.step() }
                    // LH-14, LH-15: anonymous torrents go to their session once the tunnels are ready
                    runCatching { anonymous.refresh(settings, anonymousTunnels).forEach { Journal.i(TAG, "Torrent anonyme $it ajouté : ses tunnels sont prêts") } }
                    // a session started or stopped: the global rates are shared again
                    if (anonymous.runningCount() != anonymousSessionsSeen) runCatching { synchronized(sessionLock) { session.applySettings(effectivePack()) } }
                    runCatching { outsideStep() }.onFailure { Journal.w(TAG, "Port public sans la box", it) }
                    if (n % 10 == 4) runCatching { syncSwarms() }
                    if (n % 10 == 8) runCatching { watchPeerFinds() }
                    if (n % 60 == 50) runCatching { putBackRested() }
                    if (n % 10 == 7) runCatching { harvestExchanged() }
                    // IP-1/IP-3: the I2P catalogue
                    if (n % 30 == 13) runCatching { i2pCatalogueStep() }
                    if (n % 60 == 40) runCatching { checkShareLimits() }
                    if (n % 300 == 150) runCatching { _torrents.value.map { it.id }.toSet().let { torrentRates.keepOnly(it); recentRate.keepOnly(it) } }
                    // lot 3b
                    if (n % 5 == 3) runCatching { automationStep() }
                    if (n % 60 == 25) runCatching { automationMinute() }
                    if (n % 60 == 45) runCatching { checkLeechers() }
                    if (n % 600 == 420) runCatching { automationTenMinutes() }
                }
            }
            n++
            delay(1000)
        }
    }

    /** RS-92: how long the last [refresh] took, in microseconds (read by the active torrents bench). */
    @Volatile var refreshMicros: Long = 0L
        private set

    private fun refresh(boost: Boolean) {
        val began = System.nanoTime()
        try {
            refreshRows(boost)
        } finally {
            refreshMicros = (System.nanoTime() - began) / 1000
        }
    }

    /** Pauses seen in a refresh that [meta] does not know yet (under [sessionLock]). */
    private val pauseSeen = HashMap<String, Boolean>()

    private fun refreshRows(boost: Boolean) {
        val handles = (TorrentHandle.all(session.swig()) + anonymous.all()).filter { it.isValid && !isTemporary(it) }
        val detailed = ArrayList<BtTorrent>(handles.size)
        val list = handles.mapNotNull { h -> runCatching { row(h, boost, detailed) }.onFailure { Journal.w(TAG, "Lecture d'un torrent impossible", it) }.getOrNull() } +
            waitingRows(detailed) + awayRows(detailed)
        if (pauseSeen.isNotEmpty()) {
            val seen = HashMap(pauseSeen)
            pauseSeen.clear()
            meta.updateAll(seen.keys) { id, m -> m.copy(paused = seen.getValue(id)) }
        }
        _transfers.value = list
        _torrents.value = detailed
        detailed.forEach { torrentRates.sample(it.id, it.downRate, it.upRate) }
        publishStatus()
    }

    /**
     * The torrent's name. The cheap status call does not fill it in (libtorrent needs the
     * query_name flag): from the metadata once known, kept; before that, the magnet's name.
     */
    private val names = ConcurrentHashMap<String, String>()
    private fun nameOf(h: TorrentHandle, id: String): String {
        meta[id].displayName.takeIf { it.isNotBlank() }?.let { return it }
        names[id]?.let { return it }
        val fromMeta = runCatching { h.torrentFile()?.name() }.getOrNull()?.takeIf { it.isNotBlank() }
        if (fromMeta != null) { names[id] = fromMeta; return fromMeta }
        return runCatching { h.status(TorrentHandle.QUERY_NAME).name() }.getOrNull()?.takeIf { it.isNotBlank() } ?: id
    }

    /** LH-17: an anonymous torrent waiting for its tunnels stays in the list, queued, saying why. */
    private fun waitingRows(detailed: MutableList<BtTorrent>): List<TransferInfo> = anonymous.waitingParams().map { (id, atp) ->
        absentRow(id, atp, TransferState.QUEUED, 0, "En attente des tunnels anonymes (${anonymous.hopsOf(id)} relais)", detailed)
    }

    /** The line of a torrent that is not in a session yet, [why] saying what it waits for. */
    @Suppress("LongParameterList") // what the line shows
    private fun absentRow(id: String, atp: add_torrent_params, state: TransferState, bytes: Long, why: String, detailed: MutableList<BtTorrent>): TransferInfo {
        val ti = runCatching { atp.ti_ptr() }.getOrNull()
        val name = meta[id].displayName.ifBlank { ti?.name()?.takeIf { it.isNotBlank() } ?: atp.name?.takeIf { it.isNotBlank() } ?: id }
        val size = runCatching { ti?.total_size() }.getOrNull() ?: 0L
        val done = minOf(bytes, size)
        val m = meta[id]
        detailed += BtTorrent(
            id = id, name = name, state = state, progress = if (size > 0) done.toFloat() / size else 0f, totalWanted = size, wantedDone = done, totalSize = size,
            downRate = 0, upRate = 0, peers = 0, seeds = 0, totalPeersInSwarm = 0, totalSeedsInSwarm = 0,
            uploadedTotal = maxOf(0, atp.total_uploaded), downloadedTotal = maxOf(0, atp.total_downloaded),
            etaSeconds = null, queuePosition = -1, savePath = atp.save_path.orEmpty(), sequential = false, autoManaged = true,
            isPrivate = false, trackerHosts = emptyList(), category = m.category, tags = m.tags, addedAt = m.addedAt, completedAt = m.completedAt,
            activeSeconds = 0, seedingSeconds = 0, error = why, anonymousHops = anonymous.hopsOf(id),
        )
        return TransferInfo(id, NetworkId.BITTORRENT, name, state, size, done, 0, 0, 0, 0, null, why)
    }

    /** Keeps in [meta] whether [id] is paused; not what an error, a missing storage or a check after a damage does to it. */
    private fun seePause(id: String, s: TorrentStatus, m: TorrentMeta) {
        if (m.rebuilt || m.awayPause != AwayPause.NONE) return
        // the status itself first: the alert of an error may come later than what the error did to the torrent
        if (s.errorCode().isError || id in torrentErrors) return
        val f = s.flags()
        val queued = f.and_(TorrentFlags.AUTO_MANAGED).non_zero()
        val paused = f.and_(TorrentFlags.PAUSED).non_zero() && !queued
        if (queued) forced -= id else if (!paused) forced += id
        if (paused != m.paused) pauseSeen[id] = paused
    }

    /** What the line of a torrent says: its error, else what it waits for. */
    private fun noteOf(h: TorrentHandle, id: String, s: TorrentStatus): String? {
        // asked again: [s] may have been read just before the error came
        if (id in torrentErrors && !s.errorCode().isError && !h.status().errorCode().isError) {
            torrentErrors.remove(id)
            errors.remove(id)
        }
        return when {
            waitsForStorage(id) -> Texts.get("bt.storage.away")
            id in heldForSpace -> Texts.get("bt.storage.full")
            else -> errors[id]
        }
    }

    /** LC-8: a download seen running in this run; finishing again later re-arms its end action. */
    private fun seeDownloading(id: String, m: TorrentMeta) {
        sawIncomplete.add(id)
        if (m.endDone) meta.update(id) { it.copy(endDone = false) }
    }

    private fun row(h: TorrentHandle, boost: Boolean, detailed: MutableList<BtTorrent>): TransferInfo {
        // QUERY_SAVE_PATH: without it libtorrent leaves save_path empty (the « Dossier » of a torrent, the library)
        val s = h.status(TorrentHandle.QUERY_SAVE_PATH)
        val id = idOf(h)
        val (downRate, upRate) = recentRate.of(id, s)
        if (boost) boostIfStarving(id, h, s)
        val m = meta[id]
        val note = noteOf(h, id, s).also { seePause(id, s, m) }
        val state = stateOf(s, id)
        if (s.isFinished && m.completedAt == 0L && s.totalWanted() > 0) meta.update(id) { it.copy(completedAt = System.currentTimeMillis()) }
        if (!s.isFinished && state in WANTING) seeDownloading(id, m)
        detailed += BtTorrent(
            id = id,
            name = nameOf(h, id),
            state = state,
            progress = if (s.totalWanted() <= 0) 0f else (s.totalWantedDone().toFloat() / s.totalWanted()).coerceIn(0f, 1f),
            totalWanted = s.totalWanted(),
            wantedDone = s.totalWantedDone(),
            totalSize = s.total(),
            downRate = downRate,
            upRate = upRate,
            peers = s.numPeers(),
            seeds = s.numSeeds(),
            totalPeersInSwarm = s.listPeers(),
            totalSeedsInSwarm = s.listSeeds(),
            uploadedTotal = s.allTimeUpload(),
            downloadedTotal = s.allTimeDownload(),
            etaSeconds = downRate.takeIf { it > 0 }?.let { (s.totalWanted() - s.totalWantedDone()) / it },
            queuePosition = runCatching { h.swig().queue_position_ex() }.getOrDefault(-1),
            savePath = s.swig().getSave_path(),
            sequential = s.flags().and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero(),
            autoManaged = s.flags().and_(TorrentFlags.AUTO_MANAGED).non_zero(),
            isPrivate = privateFlagOrTracker(h),
            trackerHosts = trackerHosts(h),
            category = m.category,
            tags = m.tags,
            addedAt = m.addedAt,
            completedAt = m.completedAt,
            activeSeconds = s.activeDuration(),
            seedingSeconds = s.seedingDuration(),
            error = note,
            v1Hash = runCatching { h.swig().info_hashes().let { if (it.has_v1()) it.getV1().to_hex() else null } }.getOrNull(),
            anonymousHops = anonymous.hopsOf(id),
            secondPathAllowed = secondPathAllowed(h, s, id),
        )
        return TransferInfo(
            id = id,
            network = NetworkId.BITTORRENT,
            name = nameOf(h, id),
            state = stateOf(s, id),
            totalBytes = s.totalWanted(),
            doneBytes = s.totalWantedDone(),
            downRate = downRate,
            upRate = upRate,
            peers = s.numPeers(),
            seeds = s.numSeeds(),
            etaSeconds = downRate.takeIf { it > 0 }?.let { (s.totalWanted() - s.totalWantedDone()) / it },
            error = note,
        )
    }

    /** The profile the user chose, when the app lays another one over it (mobile data, unstable link). */
    @Volatile var chosenProfile: () -> BtProfile = { settings.profile }

    private fun publishStatus() {
        _status.value = EngineStatus(
            running = true,
            headline = "BitTorrent actif · ${session.dhtNodes()} nœuds DHT",
            details = listOf(
                "Réception " + Format.rate(_torrents.value.sumOf { it.downRate }) + " · envoi " + Format.rate(_torrents.value.sumOf { it.upRate }),
                if (session.isFirewalled) "Port entrant fermé : les pairs ne peuvent pas vous contacter directement" else "Port entrant ouvert",
                "Port $sessionPort · profil ${profileText(settings.profile, chosenProfile())} · chiffrement " + when (settings.encryption) {
                    Encryption.DISABLED -> "désactivé"
                    Encryption.PREFERRED -> "préféré"
                    Encryption.REQUIRED -> "obligatoire"
                },
            ),
        )
    }

    private val hostCache = ConcurrentHashMap<String, Pair<Long, List<String>>>()
    private val privateChecked = ConcurrentHashMap<String, Long>()

    /** [isPrivate] for the list, which refreshes every second: trackers read again every 30 s at most. */
    private fun privateFlagOrTracker(h: TorrentHandle): Boolean {
        val id = idOf(h)
        if (id in privateIds) return true
        val now = System.currentTimeMillis()
        if (now - (privateChecked[id] ?: 0L) < 30_000) return false
        privateChecked[id] = now
        return isPrivate(h)
    }

    /** Tracker host names, refreshed every 30 s (reading trackers every second is costly). */
    private fun trackerHosts(h: TorrentHandle): List<String> {
        val id = idOf(h)
        val now = System.currentTimeMillis()
        hostCache[id]?.let { (t, v) -> if (now - t < 30_000) return v }
        val v = runCatching { h.trackers().mapNotNull { runCatching { URI(it.url()).host }.getOrNull() }.distinct() }.getOrDefault(emptyList())
        hostCache[id] = now to v
        runCatching { healthCache[id] = healthOf(h) }
        return v
    }

    private fun stateOf(s: TorrentStatus, id: String): TransferState {
        if (waitsForStorage(id)) return TransferState.QUEUED
        if (errors.containsKey(id) && id !in rebuiltNotes) return TransferState.ERROR
        val paused = s.flags().and_(TorrentFlags.PAUSED).non_zero()
        val done = s.state() == TorrentStatus.State.FINISHED || s.state() == TorrentStatus.State.SEEDING
        if (paused) return if (done || s.isFinished) TransferState.FINISHED else TransferState.PAUSED
        return when (s.state()) {
            TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA -> TransferState.CHECKING
            TorrentStatus.State.DOWNLOADING_METADATA -> if (paused) TransferState.PAUSED else TransferState.METADATA
            TorrentStatus.State.DOWNLOADING -> when {
                paused -> TransferState.PAUSED
                s.downloadPayloadRate() == 0 && s.numPeers() == 0 -> TransferState.STALLED
                else -> TransferState.DOWNLOADING
            }
            TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING -> if (paused) TransferState.FINISHED else TransferState.SEEDING
            else -> TransferState.QUEUED
        }
    }

    /**
     * A torrent with few peers: announce again on the DHT, local discovery and every
     * tracker, and — for public torrents only — add well-known public trackers.
     * Respects a 5-minute pause between attempts so trackers do not ban us.
     */
    private fun boostIfStarving(id: String, h: TorrentHandle, s: TorrentStatus) {
        val downloading = s.state() == TorrentStatus.State.DOWNLOADING || s.state() == TorrentStatus.State.DOWNLOADING_METADATA
        if (!downloading || s.flags().and_(TorrentFlags.PAUSED).non_zero()) return
        if (s.numPeers() >= settings.boostBelowPeers) return
        val now = System.currentTimeMillis()
        if (now - (lastBoost[id] ?: 0) < settings.boostIntervalMinutes.coerceAtLeast(1) * 60_000L) return
        lastBoost[id] = now
        val ti = h.torrentFile()
        val isPrivate = isPrivate(h)
        if (!isPrivate) {
            // every tracker resting for this torrent comes back, and any public tracker it misses is added
            val back = publicTrackers.rest.wakeAll(id)
            if (back.isNotEmpty()) { putBack(h, back); Journal.d(TAG, "$id manque de pairs : ${back.size} tracker(s) au repos rappelé(s)") }
            if (boosted.add(id) || ti == null) addPublicTrackers(h, starving = true)
        }
        // DHT and local discovery: libtorrent itself skips private torrents.
        h.forceDHTAnnounce()
        h.forceLSDAnnounce()
        // Private trackers warn or ban clients that announce before the interval they set:
        // for them the announce is asked again, but at the moment the tracker allows.
        if (isPrivate) { h.forceReannounce(); return }
        // A tracker that answered with an error waits for the delay it asked for (BEP 31 « retry in »,
        // patch 0003) or for libtorrent's back-off: only the others are asked again right now.
        h.trackers().forEachIndexed { i, t ->
            val failing = runCatching { t.endpoints().any { e -> listOfNotNull(e.infohashV1(), e.infohashV2()).any { it.fails() > 0 } } }.getOrDefault(false)
            if (!failing) h.forceReannounce(0, i, TorrentHandle.IGNORE_MIN_INTERVAL)
        }
    }

    /**
     * The file list of a magnet has arrived. If the torrent turns out to be private, the public
     * trackers added while it was starving are removed: a private torrent only talks to its own
     * tracker (libtorrent already turns off DHT, PEX and local discovery for it).
     */
    private fun keepPrivateTrackersOnly(h: TorrentHandle) {
        val id = idOf(h)
        val ids = idsBeforeMetadata(h)
        if (!isPrivate(h)) {
            ids.forEach { fallbackAdded.remove(it); magnetSeeds.remove(it) }
            // public: the trackers of its magnet are harvested, the public ones added now
            ids.mapNotNull { pendingHarvest.remove(it) }.forEach { harvest(it) }
            if (!isTemporary(h) && id !in restoring) addPublicTrackers(h)
            return
        }
        ids.forEach { pendingHarvest.remove(it) }
        markPrivate(h)
        stripOurTrackers(h)
        // LC-22: the « as= » web seeds of its magnet go too
        ids.mapNotNull { magnetSeeds.remove(it) }.flatten().forEach { runCatching { h.swig().remove_url_seed(it) } }
    }

    /** LC-14: « as= » web seeds added from a magnet, by id, until its file list shows whether it is private. */
    private val magnetSeeds = ConcurrentHashMap<String, List<String>>()

    /**
     * The ids a torrent may have been known by: a magnet of a hybrid torrent is added under its v1
     * hash, and once its file list is in, libtorrent's id is its truncated v2 hash.
     */
    private fun idsBeforeMetadata(h: TorrentHandle): Set<String> {
        val hashes = h.swig().info_hashes()
        return setOfNotNull(idOf(h), if (hashes.has_v1()) hashes.getV1().to_hex() else null)
    }

    /** Takes off a torrent that turned out private every tracker the app added to it. */
    private fun stripOurTrackers(h: TorrentHandle) {
        val id = idOf(h)
        val ids = idsBeforeMetadata(h)
        val drop = ids.flatMap { fallbackAdded.remove(it).orEmpty() + publicTrackers.addedTo(it) }.toSet()
        ids.forEach { publicTrackers.forget(it) }
        if (drop.isEmpty()) return
        val present = h.trackers().map { it.url() }.filter { it in drop }
        present.forEach { h.removeTracker(it) }
        if (present.isNotEmpty()) Journal.i(TAG, "Torrent privé $id : ${present.size} tracker(s) public(s) ajouté(s) par l'appli retiré(s)")
    }

    // ---- Private torrents (maintainer's rule, 9 Dec. 2026) ----

    /** Torrents known to be private (flag or private tracker), by id: it never changes back. */
    private val privateIds = ConcurrentHashMap.newKeySet<String>()

    /**
     * A private torrent talks to its own tracker only (see [PrivateTrackers]): no tracker added
     * by the app, no DHT, PEX, local discovery, hole punching (patch 0005), WebTorrent, I2P DHT,
     * DHT index. Every feature that finds peers elsewhere asks this first.
     */
    internal fun isPrivate(h: TorrentHandle): Boolean {
        val id = idOf(h)
        if (id in privateIds) return true
        val priv = PrivateTrackers.isPrivate(h.torrentFile()?.isPrivate == true, h.trackers().map { it.url() })
        if (priv) privateIds += id
        return priv
    }

    /** For tests: the torrent has the private flags (no DHT, local discovery, PEX, hole punching). */
    internal fun hasPrivateFlags(id: String): Boolean = withHandle(id) { it.getFlags().and_(PRIVATE_FLAGS).eq(PRIVATE_FLAGS) } ?: false

    /** For tests: [isPrivate] by id. */
    internal fun isPrivate(id: String): Boolean = withHandle(id) { isPrivate(it) } ?: false

    /** Same rule on a torrent about to be added. */
    private fun isPrivate(atp: add_torrent_params): Boolean {
        // load_torrent_buffer and parse_magnet_uri put every tracker (announce-list, tr=) in atp.trackers.
        val flag = runCatching { atp.ti_ptr()?.priv() == true }.getOrDefault(false)
        return PrivateTrackers.isPrivate(flag, trackerUrls(atp))
    }

    /**
     * libtorrent turns DHT, PEX and local discovery off by itself for a flagged torrent only:
     * a torrent private by its tracker gets the same through its own flags (they also turn hole
     * punching off, patch 0005).
     */
    private fun markPrivate(h: TorrentHandle) {
        privateIds += idOf(h)
        if (!h.getFlags().and_(PRIVATE_FLAGS).eq(PRIVATE_FLAGS)) h.setFlags(PRIVATE_FLAGS, PRIVATE_FLAGS)
    }

    /**
     * A private torrent saved by an earlier version: its own flags, and none of the public
     * trackers the app may have added before it knew (they are never part of a private torrent).
     */
    private fun resumePrivate(atp: add_torrent_params) {
        atp.flags = atp.flags.or_(PRIVATE_FLAGS)
        val id = atp.info_hashes.get_best().to_hex()
        // what the app recorded adding, and the built-in lists of earlier versions
        val ours = publicTrackers.addedTo(id) + Trackers.builtIn + Trackers.builtInWebTorrent
        publicTrackers.forget(id)
        val all = trackerUrls(atp)
        if (all.none { it in ours }) return
        val tiers = atp.tracker_tiers.let { v -> (0 until v.size).map { v.get(it) } }
        val keep = all.indices.filter { all[it] !in ours }
        atp.trackers = org.libtorrent4j.swig.string_vector().apply { keep.forEach { add(all[it]) } }
        atp.tracker_tiers = org.libtorrent4j.swig.int_vector().apply { keep.forEach { add(tiers.getOrElse(it) { 0 }) } }
        Journal.i(TAG, "Torrent privé repris : ${all.size - keep.size} tracker(s) public(s) ajouté(s) par l'appli retiré(s)")
    }

    /** Public trackers the app added to a magnet before knowing whether it is private. */
    private fun rememberAdded(id: String, urls: List<String>) {
        fallbackAdded.merge(id, urls) { a, b -> (a + b).distinct() }
    }

    /** LH-14: the resume file of a torrent still waiting for its tunnels (no handle yet, so no alert). */
    private fun keepWaiting(id: String, atp: add_torrent_params) {
        runCatching {
            val f = File(resumeDir, "$id.resume")
            if (!f.isFile) f.writeBytesAtomically(org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(org.libtorrent4j.AddTorrentParams(atp)))
        }.onFailure { Journal.w(TAG, "Données de reprise du torrent anonyme $id non écrites", it) }
    }

    /** Held to write a resume file, and to remove a torrent with its own: a late answer never writes it again. */
    private val resumeLock = Any()

    /** The session is closing: nothing more is written (under [resumeLock]). */
    private var resumeClosed = false

    /**
     * The torrent of the list this resume data is for, or null. libtorrent answers later: the torrent
     * may be gone by then (removed by the user, or read for its file list only), and its handle with it.
     * Writing the answer all the same made it a download again at the next start.
     */
    private fun owned(params: add_torrent_params): TorrentHandle? {
        val h = handle(params.info_hashes.get_best().to_hex())?.takeIf { !isTemporary(it) } ?: return null
        // the answer for a file list read just before the same torrent was added for real
        val late = params.save_path == metadataDir.absolutePath && h.savePath() != params.save_path
        return h.takeIf { !late }
    }

    /** The writes themselves, out of the alerts' thread: a slow or full disk never holds libtorrent back. */
    private val resumeWriter = ResumeWriter(resumeDir, resumeLock, ::filesOfResume)

    /** The files on disk of the torrent of this resume data (its parts file too). */
    private fun filesOfResume(bytes: ByteArray): List<File> {
        val ec = error_code()
        val atp = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(bytes), ec)
        val fs = atp.takeIf { ec.value() == 0 }?.ti_ptr()?.let { TorrentInfo(it).files() } ?: return emptyList()
        val renamed = atp.get_renamed_files()
        val dir = atp.save_path
        return (0 until fs.numFiles()).map { i -> File(dir, if (renamed.containsKey(i)) renamed.getValue(i) else fs.filePath(i)) } +
            File(dir, "." + atp.info_hashes.get_best().to_hex() + ".parts")
    }

    private fun queueResume(alert: SaveResumeDataAlert) {
        runCatching {
            val bytes = org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(alert.params())
            val id = synchronized(resumeLock) {
                if (resumeClosed) return
                val h = owned(alert.params().swig()) ?: return
                val id = idOf(h)
                // a hybrid magnet was saved under its v1 id until its file list came
                resumeWriter.put(id, bytes, idsBeforeMetadata(h) - id, alert.params().swig().total_downloaded, sync = !closing)
                id
            }
            // the history keeps its own copy of the .torrent, once its file list is known
            if (history[id]?.hasTorrentFile == false) {
                val atp = alert.params().swig()
                if (atp.ti_ptr() != null) torrentFileOf(atp)?.let { history.keepTorrentFile(id, it) }
            }
        }.onFailure { Journal.w(TAG, "Données de reprise non préparées", it) }
    }

    /** Torrents something was asked of lately, and when: libtorrent applies some changes (files chosen) a little later. */
    private val touched = ConcurrentHashMap<String, Long>()

    /**
     * What the user changed (files chosen, order, limits…) is saved within seconds, not at the next
     * regular save: the app may be killed before. Only when libtorrent says something changed.
     */
    private fun saveTouched() {
        val now = System.currentTimeMillis()
        touched.toMap().forEach { (id, at) ->
            if (now - at > TOUCHED_MS) touched.remove(id, at)
            handle(id)?.takeIf { !isTemporary(it) && it.swig().need_save_resume_data(torrent_handle.if_config_changed) }
                ?.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        }
    }

    /** Bytes each torrent had at its last save by [saveProgress]. */
    private val savedDone = ConcurrentHashMap<String, Long>()

    /** A fast download is saved every [SAVE_EVERY_BYTES] too: a kill never costs more than that. */
    private fun saveProgress() {
        for (t in _torrents.value) {
            val before = savedDone.putIfAbsent(t.id, t.wantedDone) ?: continue
            if (t.wantedDone - before < SAVE_EVERY_BYTES) continue
            savedDone[t.id] = t.wantedDone
            handle(t.id)?.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        }
    }

    // ---- Storage that is away (a memory card out, or not mounted yet after a reboot) ----

    /** A torrent whose storage is away at the start: not given to libtorrent, which would find no file and forget its pieces. */
    private class Away(val file: File, val atp: add_torrent_params) {
        /** Restored by a safe start: it comes back paused like the others, unless the user started it since. */
        var safe = false
    }

    private val away = ConcurrentHashMap<String, Away>()

    /** Whether a download folder can be reached now (replaced by the tests). */
    @Volatile internal var reachable: (File) -> Boolean = StorageReach::reachable

    /** Started again since their storage came back: [AwayPause] is forgotten a little later, once that is in their resume data. */
    private val backAgain = ConcurrentHashMap.newKeySet<String>()

    /** Torrents seen running outside the queue: an error may take that away from their flags. */
    private val forced = ConcurrentHashMap.newKeySet<String>()

    /** Whether [id] is stopped for want of its storage. */
    private fun waitsForStorage(id: String) = meta[id].awayPause != AwayPause.NONE && id !in backAgain

    /** Under [sessionLock]: torrents stopped when their storage goes, started again when it is back. */
    private fun followStorage() {
        val settled = backAgain.toList()
        meta.updateAll(settled) { _, m -> m.copy(awayPause = AwayPause.NONE) }
        backAgain.removeAll(settled.toSet())
        val known = HashMap<String, Boolean>()
        fun isThere(path: String) = known.getOrPut(path) { runCatching { reachable(File(path)) }.getOrDefault(true) }
        away.forEach { (id, a) -> if (isThere(a.atp.save_path)) bringBack(id, a) }
        val gone = LinkedHashMap<TorrentHandle, Pair<String, AwayPause>>()
        for (t in _torrents.value) {
            val waits = waitsForStorage(t.id)
            if (!isFollowed(t, waits) || isThere(t.savePath) != waits) continue
            val h = handle(t.id) ?: continue
            if (waits) startAgain(h, t.id) else runningAs(h, t.id).let { if (it != AwayPause.NONE) gone[h] = t.id to it }
        }
        stopAway(gone)
    }

    /** A stopped torrent needs no storage, unless its return is what it waits for. */
    private fun isFollowed(t: BtTorrent, waits: Boolean) = !away.containsKey(t.id) && t.savePath.isNotBlank() && (waits || t.state !in STOPPED)

    /** The storage of a torrent never given to the session is back; it stays [away] while its file cannot be read. */
    private fun bringBack(id: String, a: Away) {
        val saved = usableResume(a.file) ?: return
        away.remove(id)
        Journal.i(TAG, "Stockage revenu : $id repris")
        // the user's last choice, even when its file could not be written (storage full)
        if (!meta[id].rebuilt) saved.second.flags = saved.second.flags.and_(RUN_FLAGS.inv()).or_(a.atp.flags.and_(RUN_FLAGS))
        if (restoreOne(saved, a.safe)) safeModePaused++
    }

    /** How a torrent runs; NONE when it is stopped by anyone but libtorrent on an error. */
    private fun runningAs(h: TorrentHandle, id: String): AwayPause {
        val f = h.flags
        val stopped = f.and_(TorrentFlags.PAUSED).non_zero() && (meta[id].paused || id !in torrentErrors)
        return when {
            f.and_(TorrentFlags.AUTO_MANAGED).non_zero() -> AwayPause.QUEUED
            stopped -> AwayPause.NONE
            // libtorrent takes a torrent out of the queue on some errors: only one seen running so was forced
            id in torrentErrors && id !in forced -> AwayPause.QUEUED
            else -> AwayPause.FORCED
        }
    }

    private fun stopAway(gone: Map<TorrentHandle, Pair<String, AwayPause>>) {
        val how = gone.values.toMap()
        // written first: a kill in between still starts them again when the storage is back
        meta.updateAll(how.keys) { id, m -> m.copy(awayPause = how.getValue(id)) }
        gone.forEach { (h, t) ->
            Journal.w(TAG, "Stockage absent pour ${t.first} : arrêté jusqu'à son retour")
            h.unsetFlags(TorrentFlags.AUTO_MANAGED)
            h.pause()
        }
    }

    private fun startAgain(h: TorrentHandle, id: String) {
        Journal.i(TAG, "Stockage revenu : $id repris")
        val m = meta[id]
        if (!clearError(id, h)) return
        if (!m.inPlace) {
            // a write refused by the missing card left it sending only
            if (id !in heldForSpace) h.unsetFlags(TorrentFlags.UPLOAD_MODE)
            if (!h.status().isFinished) recheckInPlace(h)
            if (m.awayPause == AwayPause.QUEUED) h.setFlags(TorrentFlags.AUTO_MANAGED)
        }
        h.resume()
        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        backAgain += id
    }

    /** Pulled out while it was being written, a card may lack the last pieces: checked, at the same place in the queue. */
    private fun recheckInPlace(h: TorrentHandle) {
        val place = h.swig().queue_position_ex()
        h.swig().force_recheck()
        if (place >= 0) h.swig().queue_position_set_ex(place)
    }

    /** A torrent whose storage is out starts [how] asked, but only once it is back. False when it waits for nothing. */
    private fun startLater(id: String, how: AwayPause): Boolean {
        val held = away[id]
        if (held == null && !waitsForStorage(id)) return false
        held?.safe = false
        meta.update(id) { it.copy(awayPause = how) }
        if (held != null) pauseAway(id, false)
        return true
    }

    /** The user's choice for a torrent still [away], kept in its resume file. False when it is not one. */
    private fun pauseAway(id: String, paused: Boolean): Boolean {
        val a = away[id] ?: return false
        a.atp.flags = if (paused) {
            a.atp.flags.or_(TorrentFlags.PAUSED).and_(TorrentFlags.AUTO_MANAGED.inv())
        } else {
            a.atp.flags.and_(TorrentFlags.PAUSED.inv()).let { if (meta[id].inPlace) it else it.or_(TorrentFlags.AUTO_MANAGED) }
        }
        runCatching { a.file.writeBytesAtomically(org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(org.libtorrent4j.AddTorrentParams(a.atp))) }
            .onFailure { Journal.w(TAG, "Choix non enregistré pour $id", it) }
        return true
    }

    /** Takes a torrent still [away] out of the list; its files, out of reach, stay on their card. */
    private fun removeAway(id: String): Boolean {
        val a = away.remove(id) ?: return false
        Journal.i(TAG, "Suppression de $id, stockage absent : ses fichiers restent dessus")
        runCatching { history.recordRemoved(id, history.torrentFile(id), a.atp.total_uploaded, a.atp.total_downloaded) }
        synchronized(resumeLock) { resumeWriter.forget(idsOf(a.atp)) }
        a.file.delete()
        anonymous.forget(id)
        forgetTorrent(id)
        return true
    }

    private fun awayRows(detailed: MutableList<BtTorrent>): List<TransferInfo> = away.map { (id, a) ->
        val paused = a.atp.flags.and_(TorrentFlags.PAUSED).non_zero() && !waitsForStorage(id)
        val done = runCatching { a.atp.ti_ptr()?.let { ti -> a.atp.get_have_pieces().count().toLong() * ti.piece_length() } }.getOrNull() ?: 0L
        absentRow(id, a.atp, if (paused) TransferState.PAUSED else TransferState.QUEUED, done, Texts.get("bt.storage.away"), detailed)
    }

    // ---- Damaged resume data ----

    /**
     * The resume data of [f] made again from the torrent's own .torrent (or its magnet), so that it
     * stays in the list; its files are then checked, and what they hold is found again. Null when
     * nothing is known of it.
     */
    private fun rebuilt(f: File): ResumeFile? = runCatching {
        val id = f.name.removeSuffix(".resume")
        val e = history[id]
        val m = meta[id]
        val bytes = File(torrentsDir, "$id.torrent").takeIf { it.isFile }?.readBytes() ?: history.torrentFile(id)
        val atp = when {
            bytes != null -> loadTorrent(bytes)
            e != null -> libtorrent.parse_magnet_uri(TorrentHistory.fullMagnet(e), error_code())
            else -> return null
        }
        if (id !in idsOf(atp)) return null
        placeRebuilt(atp, listOf(m.movedTo, e?.savePath.orEmpty(), m.finalPath, downloadDir.absolutePath).filter { it.isNotBlank() })
        val known = atp.ti_ptr() != null
        // without its file list, nothing tells which files were chosen: it waits for the user, like one that was paused
        val waits = !known && (m.paused || (e?.metadataAt ?: 0) > 0)
        atp.flags = rebuiltFlags(atp.flags, m, waits)
        if (e?.isPrivate == true) {
            atp.flags = atp.flags.or_(PRIVATE_FLAGS)
            privateIds += id
        }
        // as at the add: nothing beside the tunnels
        if (idsOf(atp).any { anonymous.isAnonymous(it) }) atp.url_seeds.clear()
        if (known) meta.update(id) { it.copy(rebuilt = true) } else if (waits) noteRebuilt(id)
        Journal.w(TAG, "Données de reprise de $id abîmées : refaites, fichiers à revérifier")
        // storage full: the damaged file stays, made again at the next start; the torrent is there all the same
        runCatching { f.writeBytesAtomically(org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(org.libtorrent4j.AddTorrentParams(atp))) }
            .onFailure { Journal.w(TAG, "Données de reprise de $id refaites, non écrites", it) }
        Triple(f, atp, error_code())
    }.onFailure { Journal.w(TAG, "Données de reprise abîmées, non refaites : ${f.name}", it) }.getOrNull()

    private fun rebuiltFlags(flags: torrent_flags_t, m: TorrentMeta, waits: Boolean): torrent_flags_t {
        val f = flags.or_(TorrentFlags.APPLY_IP_FILTER)
        val out = TorrentFlags.AUTO_MANAGED.inv()
        return when {
            m.inPlace -> f.or_(TorrentFlags.UPLOAD_MODE).and_(out).let { if (m.paused) it.or_(TorrentFlags.PAUSED) else it.and_(TorrentFlags.PAUSED.inv()) }
            waits -> f.or_(TorrentFlags.PAUSED).and_(out)
            else -> f.or_(TorrentFlags.AUTO_MANAGED).and_(TorrentFlags.PAUSED.inv())
        }
    }

    private fun noteRebuilt(id: String) {
        errors[id] = Texts.get("bt.resume.rebuilt")
        rebuiltNotes += id
    }

    /** Where the files of a torrent [rebuilt] are: the first of [folders] that holds one, under its name or with the suffix of an unfinished file. */
    private fun placeRebuilt(atp: add_torrent_params, folders: List<String>) {
        atp.save_path = folders.first()
        val fs = atp.ti_ptr()?.let { TorrentInfo(it).files() } ?: return
        val all = 0 until fs.numFiles()
        fun unfinished(dir: String, i: Int) = File(dir, fs.filePath(i) + PartSuffix.SUFFIX).isFile
        atp.save_path = folders.firstOrNull { d -> all.any { File(d, fs.filePath(it)).isFile || unfinished(d, it) } } ?: return
        val names = atp.get_renamed_files()
        all.filter { !File(atp.save_path, fs.filePath(it)).isFile && unfinished(atp.save_path, it) }.forEach { names.put(it, fs.filePath(it) + PartSuffix.SUFFIX) }
        atp.set_renamed_files(names)
    }

    /**
     * The files of a torrent [rebuilt] were checked: complete, it goes on sharing. Otherwise it waits
     * for the user: which files were chosen went with the damaged file. One that was paused stays so.
     */
    private fun rebuiltChecked(h: TorrentHandle, id: String) {
        val done = h.status().isFinished
        // said before it stops: its line never shows a pause without the reason
        if (!done) noteRebuilt(id)
        if (!done || meta[id].paused) stopNow(h, id, Texts.get("bt.resume.rebuilt"))
        meta.update(id) { it.copy(rebuilt = false) }
    }

    /** Torrents whose line tells of [rebuiltChecked] or [holdWithoutFiles], until the user starts them again. */
    private val rebuiltNotes = ConcurrentHashMap.newKeySet<String>()

    // ---- Room left ----

    private val _noRoom = MutableSharedFlow<NoRoom>(extraBufferCapacity = 16)

    /** Torrents larger than the room left, told when they are added (or their file list comes). */
    val noRoom: SharedFlow<NoRoom> = _noRoom.asSharedFlow()

    private val _tooLarge = MutableSharedFlow<TooLarge>(extraBufferCapacity = 16)

    /** BU-78: the largest file the storage chosen cannot hold, told at the same moments. */
    val tooLarge: SharedFlow<TooLarge> = _tooLarge.asSharedFlow()

    /** The largest file a folder holds, null without a limit (replaced by the tests). */
    @Volatile internal var largestFile: (File) -> Long? = fr.lillite.partage.core.files.FileLimit::of

    private fun roomFor(atp: add_torrent_params, opts: AddOptions, finalPath: String) {
        if (opts.inPlace || opts.skipHashCheck || opts.trial) return
        atp.ti_ptr()?.let { runCatching { tellIfNoRoom(TorrentInfo(it), atp.save_path, opts.filePriorities, finalPath) } }
    }

    /** The files to download; [chosen]: their priorities, null = all of them. */
    private fun wantedOf(fs: org.libtorrent4j.FileStorage, chosen: List<FilePriority>?) =
        (0 until fs.numFiles()).filter { !fs.padFileAt(it) && chosen?.getOrNull(it) != FilePriority.SKIP }

    /** The largest of [files], when the storage of [folder] cannot hold it. */
    private fun tooLargeFor(fs: org.libtorrent4j.FileStorage, files: List<Int>, folder: String): TooLarge? {
        val largest = files.maxByOrNull { fs.fileSize(it) } ?: return null
        val limit = largestFile(File(folder)) ?: return null
        return TooLarge(fs.fileName(largest), fs.fileSize(largest), limit).takeIf { it.bytes > limit }
    }

    /** [chosen]: the file priorities given at the add, null = all of them; [finalPath]: where the files go once complete, if elsewhere. */
    private fun tellIfNoRoom(ti: TorrentInfo, savePath: String, chosen: List<FilePriority>?, finalPath: String) {
        val fs = ti.files()
        val wanted = wantedOf(fs, chosen)
        listOf(savePath, finalPath).filter { it.isNotBlank() }.firstNotNullOfOrNull { tooLargeFor(fs, wanted, it) }?.let(_tooLarge::tryEmit)
        val size = wanted.sumOf { fs.fileSize(it) }
        if (!wouldOverfill(size, savePath)) return
        // what is already there (added again) takes no more room
        fun there(i: Int) = maxOf(File(savePath, fs.filePath(i)).length(), File(savePath, fs.filePath(i) + PartSuffix.SUFFIX).length())
        val missing = size - wanted.sumOf { minOf(there(it), fs.fileSize(it)) }
        if (wouldOverfill(missing, savePath)) _noRoom.tryEmit(NoRoom(ti.name(), missing, freeSpace(savePath)))
    }

    /** The download could fill the storage before the next regular look: looked at more often. */
    private fun spaceIsTight(): Boolean {
        if (!settings.checkFreeSpace) return false
        val min = settings.minFreeSpaceMiB.toLong() * 1024 * 1024
        return heldForSpace.isNotEmpty() || _torrents.value.filter { it.downRate > 0 }.groupBy { it.savePath }
            .any { (path, l) -> freeSpace(path) - l.sumOf { it.downRate } * SPACE_LOOK_SECONDS < min }
    }

    /** A margin before a held torrent goes on, or it would stop and start again without end. */
    private fun marginFor(id: String): Long = if (id in heldForSpace) SPACE_MARGIN else 0

    /**
     * Free space under the threshold: downloads switch to upload mode (libtorrent's own answer to
     * a full disk). They stop writing but keep their peers and keep seeding, so no source is lost.
     * They switch back by themselves once there is room again.
     */
    private fun checkFreeSpace() {
        val min = settings.minFreeSpaceMiB.toLong() * 1024 * 1024
        val free = HashMap<String, Long>()
        fun freeAt(path: String) = free.getOrPut(path) { freeSpace(path) }
        var low = false
        forEachHandle(anonymousToo = true) { h -> // local only: the anonymous torrents fill the disk too
            val id = idOf(h)
            // LF-12, LF-16: added in place = sending only, always (and never released by the space coming back)
            if (meta[id].inPlace) {
                if (!h.flags.and_(TorrentFlags.UPLOAD_MODE).non_zero()) h.setFlags(TorrentFlags.UPLOAD_MODE)
                if (h.flags.and_(TorrentFlags.AUTO_MANAGED).non_zero()) h.unsetFlags(TorrentFlags.AUTO_MANAGED)
                return@forEachHandle
            }
            val st = h.status()
            val downloading = !st.isFinished && !st.flags().and_(TorrentFlags.PAUSED).non_zero()
            val short = settings.checkFreeSpace && freeAt(h.savePath()) < min + marginFor(id)
            if (short && downloading && id !in heldForSpace) {
                heldForSpace += id
                saveHeld()
                h.setFlags(TorrentFlags.UPLOAD_MODE)
                Journal.w(TAG, "Espace libre sous ${settings.minFreeSpaceMiB} Mio : téléchargement de $id suspendu (le partage continue)")
            } else if (!short && id in heldForSpace) {
                heldForSpace -= id
                saveHeld()
                h.unsetFlags(TorrentFlags.UPLOAD_MODE)
                Journal.i(TAG, "Espace libre retrouvé : téléchargement de $id repris")
            }
            if (id in heldForSpace) low = true
        }
        _lowSpace.value = low
    }

    // ---- Public trackers (cahier des charges « trackers publics », 9 Dec. 2026) ----

    /**
     * Every 6 hours: a fresher catalogue if there is one, every public torrent completed with the
     * trackers it misses (one torrent every 2 s, so that a phone with hundreds of torrents does not
     * announce everywhere at once), then a test of the trackers harvested from torrents.
     */
    private suspend fun trackerLoop() {
        while (scope.isActive) {
            if (settings.addFallbackTrackers && settings.fallbackTrackersUrl.isNotBlank()) {
                personalTrackers = runCatching {
                    Trackers.load(File(dataDir, "trackers.txt"), settings.fallbackTrackersUrl, emptyList(), minimum = 1, proxy = settings.sideProxy())
                }.getOrDefault(personalTrackers)
            }
            if (settings.addFallbackTrackers || settings.addWebTorrentTrackers) runCatching { publicTrackers.refresh() }
            // torrents restored at start whose add has not been confirmed yet are waited for (1 min at most)
            var rounds = 0
            do {
                val ids = synchronized(sessionLock) {
                    if (!session.isRunning) emptyList() else TorrentHandle.all(session.swig()).filter { it.isValid }.map { idOf(it) }
                }
                for (id in ids) {
                    if (rounds > 0 && id !in restoring) continue
                    val added = synchronized(sessionLock) { handle(id)?.let { h -> if (!isTemporary(h)) runCatching { syncPublicTrackers(h) }.getOrDefault(0) else 0 } ?: 0 }
                    restoring -= id
                    if (added > 0) delay(2_000)
                }
                if (restoring.isNotEmpty()) delay(2_000)
            } while (restoring.isNotEmpty() && ++rounds < 30)
            restoring.clear()
            if (settings.harvestTrackers) runCatching { publicTrackers.testHarvested(max = 100) }
            // LD-5: after the catalogue of the day, the trackers it refuses leave the torrents
            synchronized(sessionLock) { if (session.isRunning) runCatching { pruneDeadTrackers() } }
            delay(6 * 3_600_000L)
        }
    }

    /**
     * RS-30: imports a public data set into the DHT index: a torrents-csv file, a CSV with a header
     * (a bitmagnet export, for instance), a magnetico database, each possibly gzipped. [scratch]
     * holds a database while it is read (SQLite needs a file), then is deleted. Returns the number
     * of torrents added; names of child abuse material are dropped as always.
     *
     * RS-94, RS-95: also lines of magnet links, .torrent files, JSON (bitmagnet, apibay), Academic
     * Torrents' RSS and PostgreSQL text dumps, through gzip, bzip2, xz, zip and tar layers, nested,
     * all told by their bytes. The text lists of an archive are read in one pass; its SQLite bases
     * wait in numbered scratch files beside [scratch] and are read after it. A private torrent never
     * enters the public index ([lastImport] counts them).
     */
    fun importDataSet(
        input: java.io.InputStream,
        scratch: File,
        onProgress: (Int) -> Unit = {},
        /** RS-97: the name of the list (shown and searchable); null for the app's own backup, read as before. */
        origin: String? = null,
        /** RS-99: names the file ([fr.lillite.partage.core.index.ImportResume.keyOf]): picked again after a cut, it resumes. */
        resumeKey: String? = null,
        /** RS-99: the room the import leaves free; by default 1 GB or 5 % of where the index lives. */
        space: fr.lillite.partage.core.index.ImportSpace? = defaultImportSpace(),
        /** RS-99: the import waits while the user's battery rule says so. */
        pause: ImportPause = ImportPause.NEVER,
    ): Int {
        // RS-99: only a list is watched by its room (a backup of the app is restored whole, as before)
        val watched = space?.takeIf { origin != null }
        val run = DataSetRun(scratch, watched)
        val pass = ImportPass(dhtIndex, File(dataDir, IMPORT_RESUME), resumeKey, watched, origin, onProgress, pause)
        try {
            return recorded(origin) {
                var added = pass.part(run.rows(input))
                run.requireSomethingRead(added)
                for (f in run.bases) added += pass.base(f) ?: break
                lastImport = pass.report(added, run.tally.privates, run.tally.unreadable, run.unknown)
                added
            }
        } finally {
            run.bases.forEach { it.delete() }
        }
    }

    /**
     * RS-113: the torrents another client keeps in [folder] (qBittorrent, Transmission, µTorrent,
     * Deluge, libtorrent) added to the catalogue under the list [origin], as any imported list:
     * shown, searchable, removed in one go; private ones counted and kept out. Nothing is downloaded.
     */
    fun catalogClientFolder(
        folder: fr.lillite.partage.bittorrent.importer.ImportFolder,
        origin: String,
        onProgress: (Int) -> Unit = {},
        space: fr.lillite.partage.core.index.ImportSpace? = defaultImportSpace(),
        /** Names the folder: chosen again after a cut (no room, a stop), the import resumes at its file. */
        resumeKey: String? = null,
        pause: ImportPause = ImportPause.NEVER,
    ): Int {
        val tally = fr.lillite.partage.core.index.DataSetFormats.Tally()
        val pass = ImportPass(dhtIndex, File(dataDir, IMPORT_RESUME), resumeKey, space, origin, onProgress, pause)
        return recorded(origin) {
            val added = pass.part(fr.lillite.partage.bittorrent.importer.ClientCatalog.rows(folder, System.currentTimeMillis(), tally))
            lastImport = pass.report(added, tally.privates, tally.unreadable, 0)
            added
        }
    }

    /** RS-111: where the imports of lists are told, newest first (on the phone only). */
    private val importHistory by lazy { fr.lillite.partage.core.index.ImportHistory(File(dataDir, IMPORT_HISTORY)) }

    /** RS-111: the imports of lists, newest first, with what each did or why it failed. */
    fun importHistory(): List<fr.lillite.partage.core.index.ImportHistory.Entry> = importHistory.read()

    /**
     * RS-111: a failed import of the list [origin], told in the history by the caller, which also
     * sees the failures before the engine reads anything (no room to copy, network refused…).
     */
    fun recordImportFailure(origin: String, at: Long, error: String) =
        importHistory.add(fr.lillite.partage.core.index.ImportHistory.Entry(at, origin, error = error))

    /** RS-111: an import of the list [origin] (none for the app's own backup) that ends, told in the history ([recordImportFailure] for one that fails). */
    private inline fun recorded(origin: String?, block: () -> Int): Int {
        val at = System.currentTimeMillis()
        val added = block()
        val r = lastImport
        if (origin != null && r != null) {
            importHistory.add(
                fr.lillite.partage.core.index.ImportHistory.Entry(
                    at, origin, r.added, r.privates, r.v2Only, r.unreadable, r.unknownFiles, r.stoppedForSpace, r.resumedAt,
                ),
            )
        }
        return added
    }

    /**
     * RS-99: imports a SQLite base read where it is, without a copy: [base] may be the file the
     * system lends (« /proc/self/fd/… »), only read. Fails if SQLite cannot read it there (a base
     * in WAL mode wants to write beside it): the caller then copies it, room checked.
     */
    fun importBaseInPlace(
        base: File,
        onProgress: (Int) -> Unit = {},
        origin: String? = null,
        resumeKey: String? = null,
        space: fr.lillite.partage.core.index.ImportSpace? = defaultImportSpace(),
        pause: ImportPause = ImportPause.NEVER,
    ): Int {
        val pass = ImportPass(dhtIndex, File(dataDir, IMPORT_RESUME), resumeKey, space?.takeIf { origin != null }, origin, onProgress, pause)
        return recorded(origin) {
            val added = pass.base(base) ?: 0
            lastImport = pass.report(added, privates = 0, unreadable = 0, unknownFiles = 0)
            added
        }
    }

    /** RS-99: rows of the list [origin] an earlier cut of the file [key] wrote already (0 for none). */
    fun importResumeAt(key: String?, origin: String?): Long =
        ImportPass(dhtIndex, File(dataDir, IMPORT_RESUME), key, null, origin, {}).skip

    /**
     * RS-99: [minFree] or [percent] % of the storage where the index lives, whichever is bigger,
     * left free by an import (1 GB and 5 % by default; the user sets both, RS-111).
     */
    fun defaultImportSpace(
        minFree: Long = fr.lillite.partage.core.index.ImportSpace.MIN_FREE,
        percent: Int = fr.lillite.partage.core.index.ImportSpace.PERCENT,
    ): fr.lillite.partage.core.index.ImportSpace =
        fr.lillite.partage.core.index.ImportSpace({ dataDir.usableSpace }, { dataDir.totalSpace }, minFree, percent)


    /** RS-94: the report of the last import of a data set; null before the first. */
    @Volatile var lastImport: DataSetReport? = null
        private set

    /**
     * RS-30: downloads the torrents-csv data set (only when the user asks) and imports it as it
     * arrives: nothing is stored but the index itself. Through the app's proxy; blocking.
     */
    fun importTorrentsCsv(
        scratch: File,
        onProgress: (Int) -> Unit = {},
        pause: ImportPause = ImportPause.NEVER,
        space: fr.lillite.partage.core.index.ImportSpace? = defaultImportSpace(),
    ): Int = importListUrl(TORRENTS_CSV_URL, TORRENTS_CSV_ORIGIN, scratch, onProgress, pause, space)

    /**
     * RS-30, RS-100: downloads the list at [url] (only when the user asks, on Wi-Fi, through the
     * app's proxy) and imports it as it arrives under the name [origin]: nothing is stored but
     * the index itself. Blocking.
     */
    fun importListUrl(
        url: String,
        origin: String,
        scratch: File,
        onProgress: (Int) -> Unit = {},
        pause: ImportPause = ImportPause.NEVER,
        space: fr.lillite.partage.core.index.ImportSpace? = defaultImportSpace(),
        /** RS-103: an update asks the server « only if it changed »: an unchanged list is not read again (0, [DataSetReport.unchanged]). */
        onlyIfChanged: Boolean = false,
    ): Int {
        if (runCatching { onMetered() }.getOrDefault(true)) error("En données mobiles : $origin pèse souvent plusieurs centaines de Mo, à télécharger en Wi-Fi")
        val proxy = settings.sideProxy() ?: error("Le proxy demande un identifiant : téléchargement impossible")
        val now = System.currentTimeMillis()
        val got = try {
            ListDownload(listUpdates) { NetGuard.open(it, proxy) }.fetch(url, origin, onlyIfChanged, now) { body, key ->
                // this import's own report (never another import's that ended meanwhile)
                val added = importDataSet(body, scratch, onProgress, origin = origin, resumeKey = key, pause = pause, space = space)
                added to lastImport
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // RS-103: looked at, even when it failed: an update never downloads it again before its time
            looked(url, now)
            throw e
        }
        if (got.unchanged) {
            lastImport = DataSetReport(0, 0, 0, 0, 0, unchanged = true)
            importHistory.add(fr.lillite.partage.core.index.ImportHistory.Entry(now, origin, unchanged = true))
            return 0
        }
        val (added, report) = got.value ?: (0 to null)
        // RS-103: the edition kept only once read to its end; one stopped short is only marked looked at
        if (report != null && !report.stoppedForSpace) got.edition?.let { listUpdates.put(url, it) } else looked(url, now)
        return added
    }

    /** RS-103: the list at [url] was looked at [now], its edition kept as it was. */
    private fun looked(url: String, now: Long) =
        listUpdates.put(url, (listUpdates.get(url) ?: fr.lillite.partage.core.index.ListUpdates.Mark()).copy(checked = now))

    /** RS-103: what is known of each list read by its address (ETag, date, last look). */
    val listUpdates by lazy { fr.lillite.partage.core.index.ListUpdates(File(dataDir, LIST_UPDATES)) }

    /** RS-101: where each Internet Archive collection's harvest stands. */
    private val archiveState by lazy { fr.lillite.partage.core.index.ArchiveState(File(dataDir, ARCHIVE_STATE)) }

    /**
     * RS-101: harvests the Internet Archive [collections] (on Wi-Fi only, looked at before each
     * call; one call a second at most; through the side proxy when one is set, never around it):
     * each page enters the index under the list « Internet Archive », with its pastilles and the
     * item's exact .torrent, within the room an import leaves ([space], looked at before each page).
     * [pause] waits while the user's battery rule holds and ends it as a cancel once stopped; the
     * harvest goes on at its page next time. A collection that fails is told and the next one goes
     * on; the first failure is thrown at the end. Returns the torrents added; told in the history.
     */
    fun harvestArchive(
        collections: List<String>,
        pause: ImportPause = ImportPause.NEVER,
        onProgress: (Int) -> Unit = {},
        space: fr.lillite.partage.core.index.ImportSpace? = defaultImportSpace(),
        get: ((String) -> String)? = null,
        metered: () -> Boolean = { runCatching { onMetered() }.getOrDefault(true) },
    ): Int {
        if (metered()) error(ArchivePass.WIFI)
        val read: (String) -> String = get ?: run {
            val proxy = settings.sideProxy() ?: error("Le proxy demande un identifiant : moisson impossible")
            val reader: (String) -> String = { url -> ArchiveFetch.read(url) { NetGuard.open(it, proxy) } }
            reader
        }
        return ArchivePass(dhtIndex, archiveState, importHistory).run(collections, read, pause, onProgress, space, metered)
    }

    /** RS-102: where the import of the user's own instance stands. */
    private val instanceState by lazy { fr.lillite.partage.core.index.InstanceState(File(dataDir, INSTANCE_STATE)) }

    /**
     * RS-102: imports the user's own instance (bitmagnet, magneticow), whole the first time, then
     * only what is new: page by page under its own list, on Wi-Fi only; directly on the user's own
     * network, else through the side proxy (never around it). [password] is never written here.
     */
    @Suppress("LongParameterList")
    fun harvestInstance(
        instance: fr.lillite.partage.core.index.InstanceHarvest.Instance,
        password: String,
        pause: ImportPause = ImportPause.NEVER,
        onProgress: (Int) -> Unit = {},
        space: fr.lillite.partage.core.index.ImportSpace? = defaultImportSpace(),
        call: ((String, String?) -> String)? = null,
        metered: () -> Boolean = { runCatching { onMetered() }.getOrDefault(true) },
    ): Int {
        val send: (String, String?) -> String = call ?: run {
            val proxy = InstanceFetch.route(instance, password) { settings.sideProxy() }
            val reader: (String, String?) -> String = { url, body -> InstanceFetch.read(url, body, instance.user, password) { NetGuard.open(it, proxy) } }
            reader
        }
        return InstanceFetch.pass(dhtIndex, importHistory, instanceState, instance, send, pause, onProgress, space, metered)
    }

    /** RS-102: the list [origin] removed, or its instance forgotten: its import starts again from the beginning. */
    fun forgetInstance(origin: String) = instanceState.forgetOrigin(origin)

    /** RS-101: the list « Internet Archive » removed: its harvest starts again from the beginning. */
    fun forgetArchiveHarvest() = archiveState.clear()

    /** RS-108: the .torrent file at [url] (a list sent by BitTorrent), at most 10 MB, through the app's proxy. Blocking. */
    fun fetchTorrentFile(url: String): ByteArray {
        val proxy = settings.sideProxy() ?: error("Le proxy demande un identifiant : téléchargement impossible")
        val c = NetGuard.open(java.net.URI(url).toURL(), proxy)
        c.connectTimeout = 30_000
        c.readTimeout = 60_000
        try {
            if (c.responseCode != HttpURLConnection.HTTP_OK) error("$url a répondu ${c.responseCode}")
            val bytes = c.inputStream.use { it.readUpTo(TORRENT_FILE_MAX + 1) }
            if (bytes.size > TORRENT_FILE_MAX) error("Fichier .torrent de plus de 10 Mo")
            return bytes
        } finally {
            c.disconnect()
        }
    }

    /** RS-57: where the full scrape state is kept (the bench shares one across its engines, so no tracker is asked twice). */
    @Volatile internal var fullScrapeDir: File = dataDir

    /** RS-57: what public trackers said about their full scrape (kept across restarts). */
    internal val fullScrape by lazy { FullScrape(fullScrapeDir) { url -> FullScrape.httpGet(url, settings.sideProxy() ?: error("proxy avec identifiant")) } }

    /**
     * RS-57: the full scrape, a few minutes after start (the app knows by then whether the link is
     * Wi-Fi or mobile data), then every 6 h; each tracker is asked once a day at most.
     */
    private suspend fun fullScrapeLoop() {
        delay(FULL_SCRAPE_FIRST_DELAY_MS)
        while (scope.isActive) {
            runCatching { fullScrapeRound() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            delay(6 * 3_600_000L)
        }
    }

    /**
     * RS-57: the full scrape of the catalogue's public HTTP trackers that are due (once a day each),
     * on Wi-Fi only, with the DHT index on. Only the curated catalogue (never a harvested address,
     * which could be a private tracker's). Their best torrents (most complete sources) wait in a
     * bounded backlog and enter the queue as it has room. [sink] sees each torrent (bench).
     */
    internal fun fullScrapeRound(maxTrackers: Int = FULL_SCRAPE_TRACKERS, sink: (FullScrape.Torrent) -> Unit = {}): Int {
        if (!settings.trackerFullScrape || !settings.dhtIndexer || !settings.dht) return 0
        if (runCatching { onMetered() }.getOrDefault(true) || settings.sideProxy() == null) return 0
        var kept = 0
        for (url in fullScrape.due(publicTrackers.catalog.usable.map { it.url }).take(maxTrackers)) {
            val outcome = fullScrape.run(url, keep = FULL_SCRAPE_KEEP, maxBytes = FULL_SCRAPE_MAX_BYTES) { torrents ->
                torrents.forEach { t ->
                    runCatching { sink(t) }
                    if (keepScraped(t)) kept++
                }
            }
            Journal.i(TAG, "Scrape complet ${java.net.URI(url).host} : $outcome")
        }
        drainScrapeBacklog()
        return kept
    }

    /** RS-57: torrents of the full scrape waiting for room in the queue, most complete sources first. */
    private val scrapeBacklog = java.util.PriorityQueue<FullScrape.Torrent>(compareByDescending { it.seeds })

    /** RS-57: into the backlog (bounded: past it, the least seeded go). */
    internal fun keepScraped(t: FullScrape.Torrent): Boolean = synchronized(scrapeBacklog) {
        if (scrapeBacklog.size >= SCRAPE_BACKLOG_MAX) return@synchronized false
        scrapeBacklog.add(t)
    }

    /** RS-57: moves backlog torrents into the queue while it is less than half full. */
    internal fun drainScrapeBacklog(): Int {
        var moved = 0
        while (metaQueue.size < META_QUEUE_MAX / 2) {
            val t = synchronized(scrapeBacklog) { scrapeBacklog.poll() } ?: break
            if (queueScraped(t)) moved++
        }
        return moved
    }

    /**
     * RS-57: one torrent of a full scrape: queued with a head start that grows with its complete
     * sources, only while the queue has room (it never pushes out a sampled torrent).
     */
    internal fun queueScraped(t: FullScrape.Torrent): Boolean {
        val h = t.hash
        val score = (31 - Integer.numberOfLeadingZeros(t.seeds.coerceAtLeast(1))).coerceIn(1, FULL_SCRAPE_SCORE_MAX)
        if (metaQueue.bump(h, score)) return false
        if (!queueHasRoom() || dhtIndex.known(h)) return false
        if (triedHashes.testAndAdd(h) || !metaQueue.offer(h, score)) return false
        funnel.fromFullScrape.incrementAndGet()
        funnel.queued.incrementAndGet()
        return true
    }

    /** RS-56/RS-57: torrents from outside the DHT never fill the last tenth of the queue (the crawler's). */
    private fun queueHasRoom() = metaQueue.size < META_QUEUE_MAX * 9 / 10

    fun publicTrackersStatus(): PublicTrackers.Status = publicTrackers.status()

    /** « Actualiser maintenant » : a new catalogue, then every public torrent completed at once. Blocking. */
    fun refreshPublicTrackers(): PublicTrackers.Status {
        publicTrackers.refresh(force = true)
        synchronized(sessionLock) { if (session.isRunning) forEachHandle { syncPublicTrackers(it) } }
        return publicTrackers.status()
    }

    /** Families of public trackers the settings allow. */
    private fun familyChoice(): FamilyChoice {
        val all = settings.addFallbackTrackers
        return FamilyChoice(
            udp = all,
            http = all && settings.publicTrackersHttp,
            https = all && settings.publicTrackersHttp,
            webTorrent = settings.addWebTorrentTrackers,
            i2p = all && settings.publicTrackersI2p,
            ipv6 = settings.publicTrackersIpv6,
            yggdrasil = all && settings.publicTrackersYggdrasil,
        )
    }

    @Volatile private var interfacesAt = 0L
    @Volatile private var interfaces = false to false

    /**
     * What this torrent can reach. A torrent of the I2P network stays on I2P unless mixed torrents
     * are allowed, and I2P trackers go to the other torrents only when they are (the same rule as
     * the I2P DHT). WebTorrent trackers only where [webTorrentAllowed] (RS-28).
     */
    private fun networkFor(
        trackerUrls: List<String>,
        privateTorrent: Boolean = false,
        i2pFlag: Boolean = false,
        anonymousTorrent: Boolean = false,
    ): NetworkContext {
        val now = System.currentTimeMillis()
        if (now - interfacesAt > 60_000) { interfaces = PublicTrackers.interfaces(); interfacesAt = now }
        val (v6, ygg) = interfaces
        val i2pRunning = settings.i2pBuiltIn || settings.proxyType == ProxyType.I2P
        val i2pTorrent = trackerUrls.any(::isI2pUrl)
        if (i2pTorrent && !settings.i2pMixed) return NetworkContext(ipv4 = false, ipv6 = false, i2p = i2pRunning, webTorrent = false, yggdrasil = false)
        return NetworkContext(
            ipv4 = true, ipv6 = v6, i2p = i2pRunning && (settings.i2pMixed || i2pTorrent),
            webTorrent = webTorrentAllowed(settings, privateTorrent, i2pFlag, trackerUrls, anonymousTorrent), yggdrasil = ygg,
        )
    }

    private fun i2pFlag(h: TorrentHandle) = h.flags.and_(TorrentFlags.I2P_TORRENT).non_zero()

    /**
     * Adds to a public torrent every public tracker it does not have yet, in one tier after its own
     * (every tier is announced to, [BtSettings.announceToAllTiers]). Never on a private torrent, and
     * never a tracker resting for this torrent. Recorded, so that only these are ever rested or
     * taken back.
     */
    /** The catalogue's trackers are added (public ones, or the WebTorrent ones). */
    private fun catalogueOn() = settings.addFallbackTrackers || (settings.webtorrent && settings.addWebTorrentTrackers)

    private fun addPublicTrackers(h: TorrentHandle, starving: Boolean = false): Int {
        val userList = settings.automation.userTrackers.filter { Trackers.valid(it) }
        // LD-4: the user's own list does not depend on the catalogue switches
        if (!catalogueOn() && userList.isEmpty()) return 0
        if (isPrivate(h)) return 0
        // A magnet does not say yet whether its torrent is private: the public trackers wait for
        // its file list, unless it finds too few peers to get it (taken back if it is private).
        if (h.torrentFile() == null && !starving) return 0
        val id = idOf(h)
        val existing = h.trackers()
        val urls = existing.map { it.url() }
        val have = urls.mapTo(HashSet()) { TrackerUrl.parse(it)?.key ?: it }
        val catalogue = if (!catalogueOn()) emptyList() else
            publicTrackers.select(networkFor(urls, i2pFlag = i2pFlag(h), anonymousTorrent = anonymous.isAnonymous(id)), familyChoice()) +
                (if (settings.addFallbackTrackers) personalTrackers else emptyList())
        val add = ArrayList<String>()
        val mine = ArrayList<String>()
        // the user's own trackers first (never rested nor pruned by the catalogue), then the catalogue
        for (u in userList + catalogue) {
            val key = TrackerUrl.parse(u)?.key ?: continue
            if (!have.add(key)) continue
            if (publicTrackers.isUserRemoved(id, u)) continue
            if (u in userList) { mine += u; continue }
            if (publicTrackers.rest.isResting(id, u)) continue
            add += u
        }
        if (add.isEmpty() && mine.isEmpty()) return 0
        val tier = ((existing.maxOfOrNull { it.tier() } ?: -1) + 1).coerceAtMost(Short.MAX_VALUE.toInt()).toShort()
        (mine + add).forEach { u -> h.addTracker(AnnounceEntry(u).also { it.tier(tier) }) }
        if (add.isNotEmpty()) publicTrackers.recordAdded(id, add)
        // A magnet does not say yet whether the torrent is private: remembered, to be taken back.
        if (h.torrentFile() == null) rememberAdded(id, mine + add)
        Journal.d(TAG, "$id : ${add.size} tracker(s) public(s) et ${mine.size} de la liste personnelle ajouté(s)")
        return add.size + mine.size
    }

    /**
     * RS-28: [addPublicTrackers], and the WebTorrent trackers the app added taken off a torrent
     * where they are no longer allowed ([webTorrentAllowed]: marked I2P, anonymous mode, behind a
     * proxy, WebTorrent turned off). Only the app's own: those the torrent brought stay. Returns how many changed.
     */
    private fun syncPublicTrackers(h: TorrentHandle): Int {
        val allowed = webTorrentAllowed(settings, isPrivate(h), i2pFlag(h), h.trackers().map { it.url() }, anonymous.isAnonymous(idOf(h)))
        return (if (allowed) 0 else dropWebTorrentTrackers(h)) + addPublicTrackers(h)
    }

    /** RS-28: the WebTorrent trackers the app added to this torrent taken off. Returns how many. */
    private fun dropWebTorrentTrackers(h: TorrentHandle): Int {
        val urls = h.trackers().map { it.url() }.toHashSet()
        val ours = publicTrackers.addedTo(idOf(h)).filter { isWebTorrentTracker(it) && it in urls }
        ours.forEach { h.removeTracker(it) }
        // no longer the app's: the same address added by hand later is the user's own
        if (ours.isNotEmpty()) publicTrackers.removedFrom(idOf(h), ours)
        if (ours.isNotEmpty()) Journal.d(TAG, "${idOf(h)} : ${ours.size} tracker(s) WebTorrent ajouté(s) par l'appli retiré(s)")
        return ours.size
    }

    /** Puts back trackers whose rest is over (or that the torrent needs now). */
    private fun putBack(h: TorrentHandle, urls: List<String>) {
        if (urls.isEmpty() || isPrivate(h)) return
        val have = h.trackers().map { it.url() }.toHashSet()
        val tier = ((h.trackers().maxOfOrNull { it.tier() } ?: 0)).toShort()
        // RS-28: a WebTorrent tracker that rested comes back only where it is still allowed
        val webTorrent = webTorrentAllowed(settings, false, i2pFlag(h), have.toList(), anonymous.isAnonymous(idOf(h)))
        urls.filter { it !in have && !publicTrackers.isUserRemoved(idOf(h), it) && (webTorrent || !isWebTorrentTracker(it)) }.forEach { u -> h.addTracker(AnnounceEntry(u).also { it.tier(tier) }) }
    }

    /** Once a minute: trackers whose 24 hours of rest are over come back. */
    private fun putBackRested() {
        forEachHandle { h ->
            val back = publicTrackers.rest.dueBack(idOf(h))
            if (back.isNotEmpty()) putBack(h, back)
        }
    }

    /**
     * A tracker answered. A public tracker the app added that, after 3 announces, still knows nobody
     * for this torrent rests 24 hours for it ([fr.lillite.partage.core.trackers.TrackerRest]): it is
     * taken off this torrent only (patch 0006: the others keep their state). Never one that knows the
     * torrent, never while the torrent lacks peers, never for a torrent we seed alone.
     */
    private fun onTrackerReply(a: TrackerReplyAlert) {
        val h = a.handle()
        if (!h.isValid) return
        val url = a.trackerUrl()
        val id = idOf(h)
        lastReplies[id + "|" + url] = System.currentTimeMillis()
        if (url !in publicTrackers.addedTo(id)) return
        publicTrackers.health.success(url)
        if (!settings.publicTrackersRest || isTemporary(h) || isPrivate(h)) return
        val peers = a.numPeers()
        if (peers > 0) { publicTrackers.rest.reply(id, url, 0, 0, peers, mayRest = false); return }
        // no peer given: what the tracker knows of the swarm (its counts include us)
        var seeds = -1
        var leechers = -1
        h.trackers().firstOrNull { it.url() == url }?.endpoints()?.forEach { e ->
            listOfNotNull(e.infohashV1(), e.infohashV2()).forEach { ih ->
                seeds = maxOf(seeds, ih.swig().getScrape_complete())
                leechers = maxOf(leechers, ih.swig().getScrape_incomplete())
            }
        }
        val s = h.status()
        if (s.isSeeding) seeds -= 1 else leechers -= 1
        val alone = s.isSeeding && maxOf(s.numComplete(), s.listSeeds()) <= 1
        val mayRest = !alone && s.numPeers() >= settings.boostBelowPeers
        if (publicTrackers.rest.reply(id, url, seeds.coerceAtLeast(0), leechers.coerceAtLeast(0), 0, mayRest)) {
            h.removeTracker(url)
            Journal.d(TAG, "$id : $url ne connaît personne, au repos 24 h pour ce torrent")
        }
    }

    private fun onTrackerError(a: TrackerErrorAlert) {
        val h = a.handle()
        if (!h.isValid) return
        val url = a.trackerUrl()
        // DG-67: libtorrent's own vain try at a udp://….i2p tracker, which the app announces to
        // itself: counted as a failure, ten of them put a working I2P tracker to rest for 6 hours
        if (isAppAnnouncedI2pTracker(url)) return
        val added = url in publicTrackers.addedTo(idOf(h)) || url in settings.automation.userTrackers
        // LD-7: only the torrent's own trackers say it was replaced (a public tracker the app
        // added answers « torrent not found » for any torrent it does not know)
        if (!added) runCatching { checkSuperseded(h, a.errorMessage()) }
        // DG-56: no route from here says nothing about the tracker
        val ours = url in publicTrackers.addedTo(idOf(h))
        if (ours && !isNoRouteToTracker(runCatching { a.message() }.getOrDefault(""))) publicTrackers.health.failure(url)
    }

    /** Trackers met in a public torrent or magnet, to test and then use (setting « récolte »). */
    private fun harvest(urls: List<String>) {
        if (!settings.harvestTrackers || urls.isEmpty()) return
        runCatching { publicTrackers.harvest(urls) }
    }

    /**
     * Magnets seen in search results and RSS feeds, added or not: their public trackers are
     * harvested (tested before use). A magnet of a private site is skipped whole.
     */
    fun harvestLinks(links: Collection<String>) {
        if (!settings.harvestTrackers) return
        for (l in links) {
            if (!l.startsWith("magnet:", ignoreCase = true)) continue
            val trs = l.substringAfter('?').split('&').filter { it.startsWith("tr=", ignoreCase = true) }
                .mapNotNull { runCatching { java.net.URLDecoder.decode(it.substring(3), "UTF-8") }.getOrNull() }
            if (trs.isEmpty() || PrivateTrackers.isPrivate(false, trs)) continue
            harvest(trs)
        }
    }

    /**
     * Trackers that peers told us about by tracker exchange (BEP 28, native patch 0007, public
     * torrents only): harvested, so tested before any use. Never added as they come: a peer
     * cannot make us announce to an address of its choosing.
     */
    private fun harvestExchanged() {
        // the queue is shared by the process: left alone when this engine does not harvest
        if (!settings.harvestTrackers) return
        val v = libtorrent.pop_tex_trackers_ex()
        val urls = (0 until v.size).map { v.get(it) }
        if (urls.isNotEmpty()) {
            Journal.d(TAG, "Échange de trackers (BEP 28) : ${urls.size} adresse(s) reçue(s)")
            harvest(urls)
        }
    }

    /** A public torrent created here carries every public tracker, one per tier, after its own. */
    private fun withPublicTrackers(req: CreateRequest): CreateRequest {
        if (!req.addPublicTrackers || !settings.publicTrackersOnCreate || !settings.addFallbackTrackers) return req
        val own = req.trackers.flatten()
        if (req.isPrivate || PrivateTrackers.isPrivate(false, own)) return req
        val have = own.mapTo(HashSet()) { TrackerUrl.parse(it)?.key ?: it }
        val extra = (publicTrackers.select(networkFor(own), familyChoice()) + personalTrackers + settings.automation.userTrackers.filter { Trackers.valid(it) })
            .filter { u -> TrackerUrl.parse(u)?.key?.let { have.add(it) } == true }
        if (extra.isEmpty()) return req
        return req.copy(trackers = req.trackers.filter { it.isNotEmpty() } + extra.map { listOf(it) })
    }

    /**
     * A short magnet: the torrent's own trackers and the 20 best public ones, for a link that stays
     * readable. [magnetOf] gives the complete one.
     */
    fun magnetShortOf(id: String): String? = withHandle(id) { h -> shortMagnet(h, id) }

    private fun shortMagnet(h: TorrentHandle, id: String): String {
        val full = h.makeMagnetUri()
        val ours = publicTrackers.addedTo(id)
        val urls = h.trackers().map { it.url() }
        // ours in the catalogue's order of quality, then those it does not rank (just answered,
        // resting, harvested): the 20 first are kept
        val ranked = publicTrackers.select(networkFor(urls, i2pFlag = i2pFlag(h), anonymousTorrent = anonymous.isAnonymous(id)), familyChoice())
            .filter { it in ours && it in urls }
        val best = (ranked + urls.filter { it in ours && it !in ranked }).take(20).toSet()
        val keep = urls.filter { it !in ours || it in best }.toSet()
        val q = full.substringAfter('?', "")
        val params = q.split('&').filter { p ->
            if (!p.startsWith("tr=")) true
            else runCatching { java.net.URLDecoder.decode(p.removePrefix("tr="), "UTF-8") }.getOrNull() in keep
        }
        return full.substringBefore('?') + "?" + params.joinToString("&")
    }

    /** Addresses banned for a while by [checkOverDownloaders], with the end of the ban. */
    private val tempBans = TemporaryBans()

    /**
     * CX-22: notes how fast each peer sends each public torrent that is still downloading (payload
     * only). A magnet whose file list is not in yet is skipped: it might still turn out private.
     */
    private fun recordPeerSpeeds() {
        forEachHandle { h ->
            if (h.torrentFile() == null || isPrivate(h) || runCatching { h.status().isFinished }.getOrDefault(true)) return@forEachHandle
            val id = idOf(h)
            val v = org.libtorrent4j.swig.peer_info_vector()
            h.swig().get_peer_info(v)
            for (i in 0 until v.size) {
                val p = v.get(i)
                if (org.libtorrent4j.PeerInfo(p).connectionType() != org.libtorrent4j.PeerInfo.ConnectionType.STANDARD_BITTORRENT) continue
                val speed = p.getPayload_down_speed().toLong()
                if (speed > 0) peerSpeeds.record(id, peerKey(p.remote_endpoint()), speed)
            }
        }
    }

    /** « 1.2.3.4:6881 » or « [2001:db8::1]:6881 »: the key of a peer in [peerSpeeds]. */
    private fun peerKey(e: org.libtorrent4j.swig.tcp_endpoint): String {
        val a = e.address()
        return (if (a.is_v4()) a.to_string() else "[" + a.to_string() + "]") + ":" + e.port()
    }

    /**
     * CX-23: a public torrent that is still downloading comes back (start, or added again): the
     * peers that were fastest for it last time go into its add parameters, so they are in its
     * peer list from the very first connection round (libtorrent connects up to
     * [BtSettings.torrentConnectBoost] peers at once), before any tracker or DHT answer. They are
     * labelled as what they are (resume data). Only the order changes: every other peer is still
     * tried, as before. Returns how many were added.
     */
    private fun addRemembered(atp: add_torrent_params): Int {
        if (isPrivate(atp)) return 0
        val id = atp.info_hashes.get_best().to_hex()
        val best = peerSpeeds.fastest(id, REMEMBERED_PEERS)
        if (best.isEmpty()) return 0
        // a view on the parameters' own list: what is added here goes to libtorrent
        val peers = atp.peers
        var added = 0
        for ((peer, _) in best) {
            val port = peer.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
            val ec = error_code()
            val a = org.libtorrent4j.swig.address.from_string(hostOf(peer), ec)
            if (ec.value() != 0) continue
            peers.add(org.libtorrent4j.swig.tcp_endpoint(a, port)); added++
        }
        if (added > 0) {
            rememberedConnects += added
            Journal.i(TAG, "$id : $added pair(s) rapide(s) de la dernière fois contacté(s) dès la 1re vague")
        }
        return added
    }

    /**
     * Careful anti-leech rule (PeerBanHelper's "excessive download"): a peer that has taken from us
     * more than 1.5 times the whole torrent while it still claims less than half of it is lying
     * about its progress or throwing the data away. It is banned for 3 hours. A peer that ever sent
     * us anything is never touched: it is a source, and losing a source costs more than an upload.
     */
    private fun checkOverDownloaders() {
        var changed = tempBans.dropEnded()
        if (settings.banOverDownloaders) forEachHandle { h ->
            val size = h.status().total()
            if (size <= 0) return@forEachHandle
            for (p in h.peerInfo()) {
                if (p.connectionType() != org.libtorrent4j.PeerInfo.ConnectionType.STANDARD_BITTORRENT) continue
                if (p.totalDownload() > 0) continue
                if (p.totalUpload() > size + size / 2 + 16L * 1024 * 1024 && p.progress() < 0.5f) {
                    val ip = hostOf(p.ip())
                    if (tempBans.add(ip, Texts.get("bt.temporaryBans.tropRecu", (p.progress() * 100).toInt()))) {
                        changed = true
                        Journal.i(TAG, "Pair $ip banni 3 h : ${p.totalUpload() / 1048576} Mio reçus de nous pour un torrent de ${size / 1048576} Mio, et il annonce ${(p.progress() * 100).toInt()} %")
                    }
                }
            }
        }
        if (changed) applyIpFilter()
    }

    /** Peers banned for a while by the anti-leech rule, with the end of their ban (ms). */
    fun temporaryBans(): List<TemporaryBan> = tempBans.list()

    /** LD-45: lets a peer back in before the end of its ban. */
    fun liftTemporaryBan(address: String) {
        if (tempBans.lift(address)) reapplyIpFilter()
    }

    // libtorrent4j writes endpoints as « tcp://1.2.3.4:6881 »: the scheme goes first
    private fun hostOf(endpoint: String): String = endpoint.removePrefix("tcp://").let { e ->
        when {
            e.startsWith("[") -> e.substringAfter('[').substringBefore(']')
            e.count { it == ':' } == 1 -> e.substringBefore(':')
            else -> e
        }
    }

    /** Bytes free where [savePath] (default: the download folder) is, for the warning before an add. */
    /**
     * Room left for downloads under a path. Set by the app on Android, where the system can also
     * free cached data (StorageManager.getAllocatableBytes); the plain file system answer here.
     */
    @Volatile var freeSpaceOf: (String) -> Long = { File(it).usableSpace }

    /** Free bytes where [savePath] is, or will be: a folder not made yet is measured at the nearest one above it. */
    fun freeSpace(savePath: String? = null): Long = runCatching {
        val dir = File(savePath ?: downloadDir.absolutePath).absoluteFile
        freeSpaceOf((generateSequence(dir) { it.parentFile }.firstOrNull { it.isDirectory } ?: dir).path)
    }.getOrDefault(Long.MAX_VALUE)

    /** True when [bytes] would leave less than the free-space threshold (always false when the check is off). */
    fun wouldOverfill(bytes: Long, savePath: String? = null): Boolean =
        settings.checkFreeSpace && freeSpace(savePath) - bytes < settings.minFreeSpaceMiB.toLong() * 1024 * 1024

    /**
     * Session state (DHT nodes and their ids, settings) written atomically, also while running:
     * after a crash or a kill by Android, the next start finds its DHT nodes at once.
     */
    private fun saveSessionState() {
        runCatching {
            val bytes = session.saveState() ?: return
            stateFile.writeBytesAtomically(bytes)
        }.onFailure { Journal.w(TAG, "État de session non enregistré", it) }
    }

    /** Test hooks: save now, and end the session the way a crash would (no resume data, no state). */
    internal fun saveResumeNow() = synchronized(sessionLock) { forEachHandle(anonymousToo = true) { it.saveResumeData(TorrentHandle.SAVE_INFO_DICT) } }
    // ---- I2P DHT (i2psnark, P-4) ----

    /** SAM bridge libtorrent uses for I2P, or null without I2P: another I2P app given as proxy first, else the built-in router. */
    fun samBridge(): Pair<String, Int>? = when {
        settings.proxyType == ProxyType.I2P -> settings.proxyHost to settings.proxyPort
        settings.i2pBuiltIn -> "127.0.0.1" to BtSettings.I2P_SAM_PORT
        else -> null
    }

    private fun syncI2pDht() {
        val sam = samBridge()
        // the UDP trackers over I2P need the same datagram sessions: prepared with I2P even
        // when the DHT is turned off
        i2pDht.dhtEnabled = settings.i2pDht
        if (sam != null) i2pDht.prepare(sam.first, sam.second) else i2pDht.stop()
    }

    val i2pDhtStatus: I2pDhtService.Status get() = i2pDht.status()

    /** What the I2P DHT sees of our torrents (never a private one). */
    internal val i2pDhtHost: I2pDhtService.Host = object : I2pDhtService.Host {
        override fun configure(queryPort: Int, forwardHost: String, queryForward: Int, replyForward: Int, id: String, trackerPort: Int, trackerForward: Int) =
            libtorrent.set_i2p_datagrams_ex(queryPort, forwardHost, queryForward, replyForward, id, trackerPort, trackerForward)

        override fun state(): Int = libtorrent.i2p_datagram_state_ex()
        override fun trackerState(): Int = libtorrent.i2p_tracker_datagram_state_ex()

        override fun udpTrackerTorrents(): List<I2pUdpTrackers.Torrent> = synchronized(sessionLock) {
            if (!session.isRunning) return emptyList()
            buildList {
                forEachHandle { h ->
                    val urls = h.trackers().map { it.url() }
                    if (urls.none { I2pUdpTracker.parseUrl(it) != null }) return@forEachHandle
                    val hashes = h.swig().info_hashes()
                    if (!hashes.has_v1()) return@forEachHandle // the protocol carries 20-byte info hashes
                    val st = h.status()
                    if (st.flags().and_(TorrentFlags.PAUSED).non_zero()) return@forEachHandle
                    add(I2pUdpTrackers.Torrent(
                        id = idOf(h), infoHash = Vectors.byte_vector2bytes(hashes.getV1().to_bytes()), urls = urls,
                        downloaded = st.allTimeDownload(), uploaded = st.allTimeUpload(),
                        left = (st.totalWanted() - st.totalWantedDone()).coerceAtLeast(0), seeding = st.isSeeding,
                    ))
                }
            }
        }

        override fun peerId(): ByteArray {
            val fp = synchronized(sessionLock) { runCatching { session.settings().peerFingerprint }.getOrNull() } ?: ByteArray(0)
            val id = ByteArray(20).also { java.security.SecureRandom().nextBytes(it) }
            fp.copyInto(id, 0, 0, minOf(fp.size, 8))
            return id
        }

        override fun addTrackerPeer(id: String, destinationHash: ByteArray) {
            synchronized(sessionLock) {
                val h = handle(id) ?: return
                peerFinds.found(id, i2pName(destinationHash), PeerOrigin.I2P_TRACKER)
                libtorrent.add_i2p_tracker_peer_ex(h.swig(), Vectors.bytes2byte_vector(destinationHash))
            }
        }
        override fun localDestination(): String = libtorrent.i2p_local_destination_ex()
        override fun popNodes(): ByteArray = Vectors.byte_vector2bytes(libtorrent.pop_i2p_dht_nodes_ex())

        override fun torrents(): List<Triple<String, ByteArray, Boolean>> = synchronized(sessionLock) {
            if (!session.isRunning) return emptyList()
            buildList {
                forEachHandle { h ->
                    if (isPrivate(h)) return@forEachHandle
                    val st = h.status()
                    if (st.flags().and_(TorrentFlags.PAUSED).non_zero()) return@forEachHandle
                    // without mixed mode only torrents of the I2P network
                    if (!settings.i2pMixed && h.trackers().none { ".i2p" in it.url() }) return@forEachHandle
                    // the I2P DHT (i2psnark) knows v1 hashes only; get_best() of a hybrid is its
                    // truncated v2 hash, which nobody there announces
                    val hashes = h.swig().info_hashes()
                    val ih = (if (hashes.has_v1()) hashes.getV1() else hashes.get_best()).to_bytes()
                    add(Triple(idOf(h), Vectors.byte_vector2bytes(ih), st.isSeeding))
                }
            }
        }

        override fun addPeer(id: String, destinationHash: ByteArray) {
            synchronized(sessionLock) {
                val h = handle(id)?.takeUnless { isPrivate(it) } ?: return
                peerFinds.found(id, i2pName(destinationHash), PeerOrigin.I2P_DHT)
                libtorrent.add_i2p_dht_peer_ex(h.swig(), Vectors.bytes2byte_vector(destinationHash))
            }
        }

        private fun i2pName(destinationHash: ByteArray) = destinationHash.joinToString("") { "%02x".format(it) }
    }
    internal val i2pDht = I2pDhtService(scope, dataDir, i2pDhtHost)

    // ---- I2P catalogue (IP-1, IP-3, IP-4) ----

    /** The HTTP proxy of the router libtorrent uses for I2P (port 4444 of the I2P app given as proxy, or of the built-in router). */
    internal fun i2pHttpProxy(): java.net.Proxy? = when {
        settings.proxyType == ProxyType.I2P && settings.proxyHost.isNotBlank() ->
            java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress(settings.proxyHost.trim(), BtSettings.I2P_HTTP_PROXY_PORT))

        settings.i2pBuiltIn -> java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", BtSettings.I2P_HTTP_PROXY_PORT))

        else -> null
    }

    /** IP-1/IP-3: the torrents that live on I2P, searchable as « Catalogue I2P » ([I2pCatalogue]). */
    val i2pCatalogue: I2pCatalogue by lazy {
        I2pCatalogue(File(dataDir, "i2p-catalogue"), open = { url ->
            FullScrape.httpGet(url, i2pHttpProxy() ?: throw java.io.IOException("I2P arrêté"), I2P_CATALOGUE_HTTP_TIMEOUT_MS)
        }).also { c -> i2pDht.onHeard = { ih -> if (settings.i2pCatalogue) c.heard(ih) } }
    }

    private val i2pScrapeBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val i2pReadBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * IP-1/IP-3: every 30 s while I2P runs (its datagram session is up): the full scrapes that are
     * due (Wi-Fi only; the first ones can take many minutes over I2P), and, apart from them, a few
     * file lists read from their I2P swarms. Never two scrape rounds, nor two read rounds, at once.
     */
    internal fun i2pCatalogueStep() {
        if (!settings.i2pCatalogue || samBridge() == null || !session.isRunning) return
        if (runCatching { i2pDhtHost.state() }.getOrDefault(0) != 1) return
        val metered = runCatching { onMetered() }.getOrDefault(true)
        if (metered && !settings.dhtIndexerOnMobile) return
        val c = i2pCatalogue
        if (!metered) i2pCatalogueRound(i2pScrapeBusy) {
            // stops between two trackers when the phone moves to mobile data, or I2P or the setting goes off
            c.scrapeRound(I2pCatalogue.TRACKERS + publicTrackers.catalog.usable.map { it.url }.filter { ".i2p" in it }) {
                // the router down or the network held: the trackers left wait, and none loses its day
                settings.i2pCatalogue && samBridge() != null && !runCatching { onMetered() }.getOrDefault(true) &&
                    runCatching { i2pDhtHost.state() }.getOrDefault(0) == 1 && fr.lillite.partage.core.net.NetGuard.why() == null
            }
        }
        // a round that read nothing waits longer before the next one (I2pCatalogue.roundDone)
        if (c.readsDue()) i2pCatalogueRound(i2pReadBusy) {
            coroutineScope {
                val hashes = c.next(I2P_CATALOGUE_READS)
                val read = hashes.map { h ->
                    async {
                        val p = runCatching { fetchMetadata(c.readMagnet(h), I2P_CATALOGUE_READ_S, i2pOnly = true) }.getOrNull()
                        c.result(h, p)
                        p != null
                    }
                }.awaitAll().count { it }
                c.roundDone(hashes.size, read)
            }
        }
    }

    private fun i2pCatalogueRound(busy: java.util.concurrent.atomic.AtomicBoolean, work: suspend () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                // a stop cancels the round: that is passed on, any other failure only logged
                runCatching { work() }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException || e is Error) throw e
                    Journal.e(TAG, "Catalogue I2P", e)
                }
            } finally {
                busy.set(false)
            }
        }
    }

    // ---- BEP 17 HTTP seeds (RS-46) ----

    internal val bep17Seeds = Bep17Seeds(scope, object : Bep17Seeds.Host {
        override fun seededTorrents(): List<Bep17Seeds.Target> = synchronized(sessionLock) {
            if (!session.isRunning) return emptyList()
            buildList {
                forEachHandle { h ->
                    val urls = meta[idOf(h)].httpSeeds
                    // a torrent kept on I2P never asks a clearnet seed
                    if (urls.isEmpty() || h.flags.and_(TorrentFlags.I2P_TORRENT).non_zero()) return@forEachHandle
                    val st = h.status()
                    if (st.state() != TorrentStatus.State.DOWNLOADING || st.flags().and_(TorrentFlags.PAUSED).non_zero()) return@forEachHandle
                    val ti = h.torrentFile() ?: return@forEachHandle
                    val hashes = h.swig().info_hashes()
                    if (!hashes.has_v1() || ti.pieceLength() > Bep17Seeds.MAX_PIECE) return@forEachHandle
                    val v1 = hexBytes(hashes.getV1().to_hex()) ?: return@forEachHandle
                    add(Bep17Seeds.Target(idOf(h), v1, urls, ti.pieceLength(), ti.totalSize()))
                }
            }
        }

        override fun piecesToFetch(id: String): List<Int> = ftpSeedsHost.piecesToFetch(id)

        override fun deliver(id: String, piece: Int, data: ByteArray) = ftpSeedsHost.deliver(id, piece, data)

        override fun proxy(): java.net.Proxy? = settings.sideProxy()
    })

    // ---- FTP web seeds (BEP 19, P-2) ----

    internal val ftpSeeds by lazy { FtpSeeds(scope, ftpSeedsHost) }

    private val ftpSeedsHost: FtpSeeds.Host = object : FtpSeeds.Host {
        override fun ftpTorrents(): List<FtpSeeds.Layout> = synchronized(sessionLock) {
            if (!session.isRunning) return emptyList()
            buildList {
                forEachHandle { h ->
                    val urls = h.urlSeeds().filter { it.startsWith("ftp://", ignoreCase = true) }.distinct()
                    if (urls.isEmpty()) return@forEachHandle
                    val st = h.status()
                    if (st.state() != TorrentStatus.State.DOWNLOADING || st.flags().and_(TorrentFlags.PAUSED).non_zero()) return@forEachHandle
                    val ti = h.torrentFile() ?: return@forEachHandle
                    val fs = ti.files()
                    add(FtpSeeds.Layout(
                        id = idOf(h), urls = urls, name = ti.name(), multiFile = (0 until fs.numFiles()).any { fs.filePath(it).contains("/") },
                        files = (0 until fs.numFiles()).map { FtpSeeds.FileEntry(fs.filePath(it), fs.fileOffset(it), fs.fileSize(it), fs.padFileAt(it)) },
                        pieceLength = fs.pieceLength(), totalSize = fs.totalSize(),
                    ))
                }
            }
        }

        override fun piecesToFetch(id: String): List<Int> = synchronized(sessionLock) {
            val h = handle(id) ?: return emptyList()
            val prios = h.piecePriorities()
            val busy = runCatching { h.downloadQueue.map { it.pieceIndex() }.toSet() }.getOrDefault(emptySet())
            prios.indices.filter { prios[it] != org.libtorrent4j.Priority.IGNORE && it !in busy && !h.havePiece(it) }
                // most wanted first; among equals from the end, where peers (rarest first or in
                // order from the start) are least likely to be
                .sortedWith(compareByDescending<Int> { prios[it].swig() }.thenByDescending { it })
        }

        override fun deliver(id: String, piece: Int, data: ByteArray) {
            synchronized(sessionLock) { handle(id)?.addPiece(piece, data) }
        }
    }

    internal fun havePieces(id: String): BooleanArray? = synchronized(sessionLock) {
        handle(id)?.let { h -> val n = h.torrentFile()?.numPieces() ?: return null; BooleanArray(n) { h.havePiece(it) } }
    }
    internal fun rawState(id: String): String? = synchronized(sessionLock) { handle(id)?.status()?.state()?.name }
    internal fun runs(id: String): Boolean = synchronized(sessionLock) { handle(id)?.let { !it.flags.and_(TorrentFlags.PAUSED).non_zero() } ?: false }
    internal fun saveStateNow() = synchronized(sessionLock) { saveSessionState() }
    internal fun abandonLikeACrash() = synchronized(sessionLock) {
        ticker?.cancel(); ticker = null
        synchronized(alertLock) { closing = true }
        session.removeListener(listener)
        runCatching { anonymous.stop() }
        session.stop()
        forgetMoves()
        closing = false
        _status.value = EngineStatus(false, "BitTorrent arrêté")
    }

    /** PN-34: the session is stopped: the answers to its moves will not come. */
    private fun forgetMoves() {
        moving.clear()
        endAfterMove.clear()
    }

    /** PN-22: writes everything now, the session going on; waits for libtorrent's answers at most [waitMs]. True when all came. */
    fun saveNow(waitMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + waitMs
        val ids = synchronized(sessionLock) {
            if (!session.isRunning || silent) return true
            val asked = ArrayList<String>()
            forEachHandle(anonymousToo = true) { h ->
                if (h.needSaveResumeData()) {
                    asked += idOf(h).also { awaitingResume += it }
                    h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                }
            }
            asked
        }
        while (ids.any { it in awaitingResume } && System.currentTimeMillis() < deadline) Thread.sleep(20)
        resumeWriter.await(deadline)
        synchronized(sessionLock) {
            if (!session.isRunning || silent) return true
            saveStats()
            saveSessionState()
        }
        return ids.none { it in awaitingResume }
    }

    private fun saveAllResume() {
        forEachHandle(anonymousToo = true) { if (it.needSaveResumeData()) it.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
    }

    /**
     * Set by the app when the previous run crashed: the next start restores every torrent paused
     * (taken out of the queue), so one that brings the app down cannot do it again at each launch.
     * Used once, then cleared.
     */
    @Volatile var startPaused = false

    /** Torrents put on hold by the last safe start (see [startPaused]). */
    @Volatile var safeModePaused = 0
        private set

    private fun restoreTorrents() {
        clearCutTrials()
        val files = resumeDir.listFiles { f -> f.name.endsWith(".resume") } ?: emptyArray()
        val safe = startPaused
        startPaused = false
        Journal.i(TAG, "Reprise de ${files.size} torrent(s)" + if (safe) " en pause (l'appli s'est fermée brutalement la dernière fois)" else "")
        var held = 0
        // CX-16: every file is read first, then the active downloads go to the session before the
        // shares, so with hundreds of seeds the torrent being downloaded gets its peers first.
        val (good, bad) = files.mapNotNull { readResume(it) }.partition { it.third.value() == 0 }
        val read = good + bad.mapNotNull { rebuildOrSetAside(it) }
        val ordered = withoutStaleCopies(read).sortedBy { (_, atp, _) -> if (isActiveDownload(atp)) 0 else 1 }
        lastRestoreOrder = ordered.map { it.second.info_hashes.get_best().to_hex() }
        ordered.forEach { r -> silenceIfHeld(); if (runCatching { restoreOne(r, safe) }.onFailure { Journal.w(TAG, "Reprise impossible : ${Journal.hidden(r.first.name)}", it) }.getOrDefault(false)) held++ }
        safeModePaused = held
        if (held > 0) Journal.w(TAG, "Démarrage de secours : $held torrent(s) laissé(s) en pause")
    }

    /** A resume file and what it holds, null when it cannot be opened (left as it is, read again at the next start). */
    private fun readResume(f: File): ResumeFile? = runCatching {
        // one file that cannot be read never keeps the others from coming back
        val ec = error_code()
        Triple(f, libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec), ec)
    }.onFailure { Journal.w(TAG, "Données de reprise illisibles : ${f.name} (${it.message})") }.getOrNull()

    /** What [f] holds, made again when it is damaged; null when nothing can be had of it now. */
    private fun usableResume(f: File): ResumeFile? = readResume(f)?.let { if (it.third.value() == 0) it else rebuildOrSetAside(it) }

    /** A copy of the damaged file is kept beside it; the file itself goes there when nothing is known of its torrent. */
    private fun rebuildOrSetAside(r: ResumeFile): ResumeFile? {
        val (f, _, ec) = r
        Journal.w(TAG, "Données de reprise illisibles : ${f.name} (${ec.message()})")
        val aside = File(f.path + ".bad")
        runCatching { aside.writeBytesAtomically(f.readBytes()) }
        return rebuilt(f).also { if (it == null) f.renameTo(aside) }
    }

    /** Gives a saved torrent back to its session. True when it was left paused by a [safe] start. */
    private fun restoreOne(r: ResumeFile, safe: Boolean): Boolean {
        val (f, atp) = r
        val id = atp.info_hashes.get_best().to_hex()
        if (atp.save_path.isNullOrEmpty()) atp.save_path = downloadDir.absolutePath
        moving -= id
        backfillHistory(atp)
        if (!runCatching { reachable(File(atp.save_path)) }.getOrDefault(true)) {
            Journal.w(TAG, "Stockage absent pour $id : gardé tel quel jusqu'à son retour")
            away[id] = Away(f, atp).also { it.safe = safe }
            return false
        }
        if (isPrivate(atp)) resumePrivate(atp) else restoring += id
        holdAgain(atp)
        dropTemporary(idsOf(atp))
        runCatching { takeBackSaved(id, atp) }.onFailure { Journal.w(TAG, "Fichiers revenus de la corbeille", it) }
        runAsBefore(id, atp)
        holdWithoutFiles(id, atp)
        val held = safe && !atp.flags.and_(TorrentFlags.PAUSED).non_zero()
        if (held) atp.flags = atp.flags.or_(TorrentFlags.PAUSED).and_(TorrentFlags.AUTO_MANAGED.inv())
        resumeWriter.known(id, atp.total_downloaded)
        if (restoreAnonymous(atp)) return held
        if (isActiveDownload(atp)) runCatching { addRemembered(atp) }
        session.swig().async_add_torrent(atp)
        return held
    }

    /**
     * PN-17: a complete torrent whose files are gone (a new phone, files deleted) waits for the user:
     * started, it would download everything again by itself.
     */
    private fun holdWithoutFiles(id: String, atp: add_torrent_params) {
        if (runCatching { !MovedTorrents.wanted(atp) || !MovedTorrents.complete(atp) || MovedTorrents.anyFile(atp) }.getOrDefault(true)) return
        Journal.w(TAG, "Fichiers absents pour $id, déjà terminé : en pause")
        atp.flags = atp.flags.or_(TorrentFlags.PAUSED).and_(TorrentFlags.AUTO_MANAGED.inv())
        errors[id] = Texts.get("bt.files.gone")
        rebuiltNotes += id
        withoutFiles += id
    }

    /** Torrents [holdWithoutFiles] stopped, until they are started or checked. */
    private val withoutFiles = ConcurrentHashMap.newKeySet<String>()

    /** Checked at the user's request, then stopped again whatever was found. */
    private val onlyChecked = ConcurrentHashMap.newKeySet<String>()

    /** The torrents this phone has, by the name of their saved state (PN-16): their progress here is newer than a backup's. */
    fun ownTorrents(): Set<String> = resumeDir.list().orEmpty().filter { it.endsWith(".resume") }.map { it.removeSuffix(".resume") }.toSet()

    /** Files of the torrents in progress, from their resume data: the engine is stopped (moving to another phone). */
    fun savedUnfinishedFiles(): List<MovedTorrents.Unfinished> = MovedTorrents.unfinished(resumeDir)

    /** PN-26: files of the complete torrents still shared (not stopped by the user), from their resume data. */
    fun savedFinishedFiles(): List<MovedTorrents.Unfinished> = MovedTorrents.finished(resumeDir) { !meta[it].paused }

    /** What [meta] knows of a stop goes before the resume data: a kill, or a full storage, may have kept the last of it from being written. */
    private fun runAsBefore(id: String, atp: add_torrent_params) {
        val m = meta[id]
        val stopped = atp.flags.or_(TorrentFlags.PAUSED).and_(TorrentFlags.AUTO_MANAGED.inv())
        val running = atp.flags.and_(RUN_FLAGS.inv())
        when {
            // one made again is checked first, then stopped (rebuiltChecked)
            m.paused && !m.rebuilt -> atp.flags = stopped
            m.awayPause == AwayPause.NONE -> return
            m.awayPause == AwayPause.QUEUED && !m.inPlace -> atp.flags = running.or_(TorrentFlags.AUTO_MANAGED)
            else -> atp.flags = running
        }
        // forgotten once its resume data says so too
        if (m.awayPause != AwayPause.NONE) backAgain += id
    }

    /**
     * Earlier versions could leave two files for one torrent: one under a null id (its handle was gone),
     * or a hybrid magnet's under its v1 id. The most complete one is kept under the torrent's own name, the
     * others are set aside (renamed, never deleted). No torrent leaves the list for it.
     */
    private fun withoutStaleCopies(read: List<ResumeFile>): List<ResumeFile> {
        fun named(r: ResumeFile) = File(resumeDir, r.second.info_hashes.get_best().to_hex() + ".resume")
        val best = read.sortedWith(
            compareBy({ it.second.save_path == metadataDir.absolutePath }, { it.second.ti_ptr() == null }, { it.first.name != named(it).name }),
        )
        val seen = HashSet<String>()
        val (kept, copies) = best.partition { r -> idsOf(r.second).let { ids -> ids.none { it in seen }.also { seen += ids } } }
        copies.forEach { r ->
            val aside = r.first.renameTo(File(r.first.path + ".double"))
            Journal.i(TAG, "Données de reprise en double, " + (if (aside) "mises de côté : " else "ignorées : ") + r.first.name)
        }
        return kept.map { r -> named(r).let { f -> if (r.first != f && !f.exists() && r.first.renameTo(f)) r.copy(first = f) else r } }
    }

    /** LH-14: an anonymous torrent goes back to its own session, behind the tunnels (it waits for them, never in the clear). */
    private fun restoreAnonymous(atp: add_torrent_params): Boolean {
        val id = atp.info_hashes.get_best().to_hex()
        // its v1 id too: a hybrid magnet was listed under it before its file list came
        val v1 = if (atp.info_hashes.has_v1()) atp.info_hashes.getV1().to_hex() else id
        if (!anonymous.isAnonymous(id) && anonymous.isAnonymous(v1)) anonymous.rename(v1, id)
        if (!anonymous.isAnonymous(id)) return false
        restoring -= id
        anonymous.add(id, atp, anonymous.hopsOf(id), settings, anonymousTunnels)
        return true
    }

    /** Order in which the last start gave the torrents to libtorrent (test hook, CX-16). */
    @Volatile internal var lastRestoreOrder: List<String> = emptyList()
        private set

    /** A torrent that is downloading: not paused, not in seed mode, and missing pieces (or its file list). */
    private fun isActiveDownload(atp: add_torrent_params): Boolean = runCatching {
        if (atp.flags.and_(TorrentFlags.PAUSED).non_zero()) return false
        if (atp.flags.and_(TorrentFlags.SEED_MODE).non_zero()) return false
        val ti = atp.ti_ptr() ?: return true
        val have = atp.get_have_pieces()
        val pieces = ti.num_pieces()
        !(have.size() >= pieces && have.count() >= pieces)
    }.getOrDefault(false)

    /** LC-4: the « download nothing » hold of a magnet is not in its resume data: it is set again. */
    private fun holdAgain(atp: add_torrent_params) {
        if (atp.ti_ptr() == null && meta[atp.info_hashes.get_best().to_hex()].heldForPatterns) {
            atp.flags = atp.flags.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
        }
    }

    /** A torrent added before the history existed gets its line, dated from its own add. */
    private fun backfillHistory(atp: add_torrent_params) {
        runCatching {
            val id = atp.info_hashes.get_best().to_hex()
            if (history[id] != null) return
            val at = meta[id].addedAt.takeIf { it > 0 } ?: 1L
            history.recordAdd(historyEntry(id, atp, AddOptions(origin = if (meta[id].downloadedHere == false) TorrentOrigin.IMPORT else TorrentOrigin.UNKNOWN), at))
        }
    }

    /**
     * Fetches a .torrent over HTTP(S) with strict limits: no redirects to other schemes, 10 MiB max.
     * LD-33: [headers] (a feed's cookies) are sent to the host of [url] only, never after a
     * redirect to another host.
     */
    fun fetchTorrent(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        var target = URI(url)
        val host = target.host.orEmpty()
        repeat(5) {
            require(target.scheme == "https" || target.scheme == "http") { "Adresse non prise en charge" }
            // LD-41: an I2P address (or a redirection to one) only through the I2P router (the search's client), never from here
            val authority = target.rawAuthority.orEmpty().substringAfterLast('@').substringBefore(':')
            require(!fr.lillite.partage.core.LocalHosts.isI2pHost(target.host) && !fr.lillite.partage.core.LocalHosts.isI2pHost(authority)) {
                "Adresse I2P : passe par le routeur I2P de la recherche, jamais par une connexion directe"
            }
            fr.lillite.partage.core.LocalHosts.requireSecure(target)
            val c = NetGuard.open(target.toURL())
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "PartageP2P")
            if (target.host.equals(host, ignoreCase = true)) headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            try {
                when (c.responseCode) {
                    in 300..399 -> {
                        val loc = c.getHeaderField("Location") ?: error("Redirection sans adresse")
                        if (loc.startsWith("magnet:")) error("Ce lien mène à un magnet : ajoutez-le directement")
                        target = target.resolve(loc)
                        return@repeat
                    }
                    200 -> {
                        val data = c.inputStream.use { it.readUpTo(10 * 1024 * 1024 + 1) }
                        require(data.size <= 10 * 1024 * 1024) { "Fichier .torrent trop gros" }
                        require(data.isNotEmpty() && data[0] == 'd'.code.toByte()) { "Ce n'est pas un fichier .torrent" }
                        return data
                    }
                    else -> error("Le serveur a répondu HTTP ${c.responseCode}")
                }
            } finally {
                c.disconnect()
            }
        }
        error("Trop de redirections")
    }

    // ---- Lot 5b : torrents mutables BEP 46 (LF-10, LF-11) ----

    @Volatile private var mutableStarted = false

    /** LF-10: the links followed; LF-11: [MutableFeeds] for the sources (RS-24). */
    val mutables: MutableTorrents by lazy { MutableTorrents(File(dataDir, "mutable.json"), mutableHost) }

    private val mutableHost = object : MutableHost {
        override fun read(link: MutableLink): MutableRead? = readMutable(link)

        override suspend fun add(infoHash: String, name: String, savePath: String?): String {
            val dn = if (name.isBlank()) "" else "&dn=" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            val id = addMagnet("magnet:?xt=urn:btih:$infoHash$dn", AddOptions(savePath = savePath, origin = TorrentOrigin.MUTABLE)).id
            announceUntilFiles(id)
            return id
        }

        override fun removeKeepingFiles(id: String) = remove(id, deleteFiles = false)

        override fun savePathOf(id: String): String? = withHandle(id) { it.savePath() }

        override fun inList(id: String): Boolean = withHandle(id) { true } ?: false

        override fun hasFiles(id: String): Boolean = withHandle(id) { it.status().hasMetadata() } ?: false

        override fun currentId(id: String): String? = withHandle(id) { idOf(it) }

        override fun running(): Boolean = session.isRunning

        override suspend fun keep(link: MutableLink, item: SignedItem): KeepResult? = keeper.keep(link, item)
    }

    /** LF-27: puts the items of the links followed again, through libtorrent's own DHT socket. */
    internal val keeper = MutableKeeper(
        get = { n, target, seq -> sendKeep(n, "get", seq) { it.set("target", Vectors.bytes2byte_vector(target)) } },
        put = { n, token, link, item, seq ->
            sendKeep(n, "put", seq) { a ->
                a.set("k", Vectors.bytes2byte_vector(link.publicKey))
                if (link.salt.isNotEmpty()) a.set("salt", Vectors.bytes2byte_vector(link.salt))
                a.set("seq", item.seq)
                a.set("sig", Vectors.bytes2byte_vector(item.signature))
                a.set("token", Vectors.bytes2byte_vector(token))
                a.set("v", org.libtorrent4j.Entry.bdecode(item.value).swig())
            }
        },
        startNodes = ::keepStart,
    )

    /** LF-27: our routing table was asked for at this time, the index and the source counts switched off or not. */
    @Volatile private var keepTableAt = 0L

    /** The nodes of each family we know closest to [target]: IPv4 and IPv6 are two DHTs. */
    private fun keepStart(target: ByteArray): List<DhtNode> {
        keepTableAt = System.currentTimeMillis()
        scrapeStart(target)
        val (v6, v4) = synchronized(liveTable) { liveTable.values.toList() }.partition { it.isV6 }
        return ScrapeLookup.closest(v4, target, SCRAPE_START_NODES) + ScrapeLookup.closest(v6, target, SCRAPE_START_NODES)
    }

    private fun sendKeep(node: DhtNode, q: String, seq: Long, args: (org.libtorrent4j.swig.entry) -> Unit): Boolean = synchronized(sessionLock) {
        if (!session.isRunning || !settings.dht) return false
        val e = org.libtorrent4j.swig.entry()
        e.set("q", q)
        val a = org.libtorrent4j.swig.entry(org.libtorrent4j.swig.entry.data_type.dictionary_t)
        args(a)
        e.set("a", a)
        session.swig().dht_direct_request(org.libtorrent4j.UdpEndpoint(node.host, node.port).swig(), e, seq)
        true
    }

    private fun onDirectAnswer(a: org.libtorrent4j.alerts.DhtDirectResponseAlert) = when {
        scraper.owns(a.userdata()) -> onScrapeAnswer(a)
        keeper.owns(a.userdata()) -> onKeepAnswer(a)
        else -> onPingAnswer(a)
    }

    private fun onKeepAnswer(a: org.libtorrent4j.alerts.DhtDirectResponseAlert) {
        val seq = a.userdata()
        val response = a.response()
        val answer = readKeepAnswer(response.swig())
        // the nodes read above point into this object's memory: kept reachable until they are copied
        scrapeResponseHeld = response
        keeper.onAnswer(seq, answer)
    }

    /**
     * LF-10, LF-11: a version just published is often read before its publisher's DHT announce is
     * stored, and libtorrent asks the DHT again only at its next announce (10 minutes): the torrent
     * of a followed link asks again after 15 s, 30 s, 1, 2 and 4 minutes, until its files came.
     */
    private fun announceUntilFiles(id: String) {
        scope.launch(Dispatchers.IO) {
            var wait = MUTABLE_REANNOUNCE_FIRST_MS
            repeat(MUTABLE_REANNOUNCES) {
                delay(wait)
                wait *= 2
                val more = withHandle(id) { h -> (!h.status().hasMetadata()).also { if (it) h.forceDHTAnnounce() } } ?: false
                if (!more) return@launch
            }
        }
    }

    /** LF-10, LF-11: the links this phone publishes (their key is sealed by the app, given by [mutableSeed]). */
    val publications: MutablePublications by lazy { MutablePublications(File(dataDir, "mutable-publies.json")) }

    /**
     * LF-11: the 32-byte seed of this phone's publishing key, opened by the app; made only when
     * [create] (a first publication), null while none was made or when it can no longer be opened.
     */
    @Volatile var mutableSeed: ((create: Boolean) -> ByteArray?)? = null

    private fun seed(create: Boolean): ByteArray? = runCatching { mutableSeed?.invoke(create) }.getOrNull()

    private suspend fun mutableLoop() = kotlinx.coroutines.coroutineScope {
        // the long works (a cross-seed check, a folder hashed) run beside the loop, one at a time each,
        // so that links are always put again before the DHT forgets them
        var folderJob: kotlinx.coroutines.Job? = null
        var crossJob: kotlinx.coroutines.Job? = null
        var rootsJob: kotlinx.coroutines.Job? = null
        var stunJob: kotlinx.coroutines.Job? = null
        var keepJob: kotlinx.coroutines.Job? = null
        while (true) {
            if (session.isRunning && mutables.subscriptions.value.isNotEmpty()) {
                runCatching { mutables.checkDue(settings.mutableCheckMinutes) }
                runCatching { mutables.settle() }
            }
            keepJob = keepLinks(keepJob)
            if (session.isRunning) runCatching { republishDue() }
            if (session.isRunning) folderJob = aside(folderJob) { shareFoldersDue() }
            runCatching { mergeSwarmsDue() }
            // candidates already added are judged even once the setting is off
            if (session.isRunning) crossJob = aside(crossJob) { if (settings.crossSeed) crossSeedDue() else crossPendingJudge() }
            if (session.isRunning) runCatching { reviewsDue() }
            if (session.isRunning) rootsJob = aside(rootsJob) { runCatching { rootsDue() } }
            if (session.isRunning && settings.torrentDirectory) runCatching { directoryDue() }
            if (session.isRunning) stunJob = aside(stunJob) { stunDue() }
            kotlinx.coroutines.delay(MUTABLE_PACE_MS)
        }
    }

    private fun mergeSwarmsDue() {
        if (session.isRunning && settings.swarmMerge) mergeSwarmsOnce()
    }

    /** LF-27: the links followed put again when their hour came, beside the loop. */
    private fun kotlinx.coroutines.CoroutineScope.keepLinks(running: kotlinx.coroutines.Job?): kotlinx.coroutines.Job? =
        if (session.isRunning && settings.dht && settings.mutableKeepAlive) aside(running) { mutables.keepDue() } else running

    /** [work] started beside the loop unless [running] still runs; the job that runs it now. */
    private fun kotlinx.coroutines.CoroutineScope.aside(running: kotlinx.coroutines.Job?, work: suspend () -> Unit): kotlinx.coroutines.Job =
        running?.takeIf { it.isActive } ?: launch(Dispatchers.IO) { runCatching { work() }.onFailure { Journal.w(TAG, "Tâche de fond des torrents mutables : ${it.message}") } }

    /** LF-11: every link published is put again before the DHT forgets it (BEP 44: about two hours). */
    private fun republishDue() {
        val due = publications.due(MUTABLE_REPUBLISH_MS)
        if (due.isEmpty()) return
        val seed = seed(create = false)
        // no key that opens: said on the page, tried again 15 min later rather than every minute
        if (seed == null) due.forEach { publications.done(it.saltHex, fr.lillite.partage.core.i18n.Texts.get("bt.mutable.noKey")) }
        else for (p in due) putPublication(seed, p)
    }

    /** Puts [p] in the DHT; what went wrong, or an empty text. */
    private fun putPublication(seed: ByteArray, p: MutablePublication): String {
        val salt = Bep44.unhex(p.saltHex) ?: ByteArray(0)
        val r = runCatching { publishMutable(seed, salt, p.torrentId, p.name) }
        val problem = r.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }.orEmpty()
        publications.done(p.saltHex, problem, gone = r.exceptionOrNull() is MutableGone)
        return problem
    }

    /**
     * LF-11: publishes [torrentId] under this phone's key, as a new link or as [saltHex]'s new
     * version (its followers get it at their next reading). A torrent that can never be published
     * is refused here; the link is kept and given even when the DHT is not reached yet (put again
     * 15 min later): the second value says why it did not go out, empty when it did.
     */
    fun publish(torrentId: String, name: String, saltHex: String? = null): Pair<MutableLink, String> {
        publishable(torrentId)
        val seed = seed(create = true) ?: error(fr.lillite.partage.core.i18n.Texts.get("bt.mutable.noKey"))
        val pub = publications.put(name, torrentId, saltHex)
        val problem = putPublication(seed, pub)
        return MutableLink(mutablePublicKey(seed), Bep44.unhex(pub.saltHex) ?: ByteArray(0), pub.name) to problem
    }

    // ---- LF-15 : fusion d'essaims ----

    /** Pairs whose data libtorrent refused (a false match): never tried again until restart. */
    private val mergeBad: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * When each pair last gave pieces, and which, to tell a false match (none of them kept). Each
     * piece is noted before it is given: libtorrent may refuse it before the pass ends.
     */
    private val mergeGiven = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, MutableList<Int>>>()

    /** LF-15: the pairs one of whose last pieces libtorrent refused, until they are judged. */
    private val mergeFailedKeys: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * LF-15: a refused piece counts only against the pair that gave it and not judged yet (a
     * download's own bad pieces, or an older gift already settled, are not held against another source).
     */
    private fun mergeHashFailed(torrent: String, piece: Int) {
        mergeGiven.forEach { (k, v) -> if (k.startsWith("$torrent:") && piece in v.second) mergeFailedKeys += k }
    }

    /** LF-15: the notes of pairs whose torrents left or that are no longer chosen (nothing kept for ever). */
    private fun mergeForget(live: Set<String>) {
        mergeGiven.keys.removeIf { it !in live }
        mergeFailedKeys.removeIf { it !in live }
    }

    /** LF-15: the pairs found false and dropped (test hook and diagnostics). */
    internal fun mergeRefused(): Set<String> = mergeBad.toSet()

    /** LF-15: the files of the list as swarm merging sees them (pad files left out, renames followed). */
    internal fun mergeFiles(): List<MergeFile> = synchronized(sessionLock) {
        val out = ArrayList<MergeFile>()
        if (!session.isRunning) return@synchronized out
        forEachHandle { h ->
            val ti = h.torrentFile() ?: return@forEachHandle
            val st = h.status()
            val fs = ti.files()
            val names = namesOf(h, fs)
            // verified pieces only: a block given but not yet checked (or refused) never makes a source nor counts as done
            val progress = h.fileProgress(TorrentHandle.PIECE_GRANULARITY)
            val prios = h.filePriorities()
            val save = h.savePath()
            val take = mergeCanTake(h, st)
            for (i in 0 until fs.numFiles()) {
                if (fs.padFileAt(i)) continue
                val root = runCatching { fs.swig().root(i) }.getOrNull()?.takeUnless { it.is_all_zeros() }?.to_hex()
                out += MergeFile(
                    idOf(h), i, fs.fileOffset(i), fs.fileSize(i), fs.fileName(i), root, progress.getOrElse(i) { 0L },
                    File(names.path(i, save)).absolutePath, prios.getOrNull(i) != org.libtorrent4j.Priority.IGNORE, take,
                )
            }
        }
        out
    }

    /** Whether pieces may be given to [h] now: running, downloading, not held, not someone else's files. */
    private fun mergeCanTake(h: TorrentHandle, st: TorrentStatus): Boolean {
        val id = idOf(h)
        val f = st.flags()
        val busy = st.state() == TorrentStatus.State.CHECKING_FILES || st.state() == TorrentStatus.State.CHECKING_RESUME_DATA
        val held = f.and_(TorrentFlags.PAUSED).non_zero() || f.and_(TorrentFlags.UPLOAD_MODE).non_zero()
        return !busy && !held && id !in heldForSpace && !isTemporary(h) && !meta[id].inPlace
    }

    /**
     * LF-15: one pass of swarm merging: for every pair, the target pieces it misses that lie
     * wholly in the common file are read from the complete copy and given to libtorrent, which
     * checks each one against the target's hashes (a false match is refused and the pair dropped).
     * At most [budget] bytes a pass; the pieces given, counted. The files are read outside the
     * session's lock: only the gift of each piece holds it.
     */
    internal fun mergeSwarmsOnce(budget: Long = MERGE_BUDGET): Int {
        val s = settings
        var left = budget
        var given = 0
        val pairs = SwarmMerge.pairs(mergeFiles(), s.swarmMergeSameName, s.swarmMergeTolerance.toLong(), s.swarmMergeAllCopies, mergeBad)
        mergeForget(pairs.map(SwarmMerge::key).toSet())
        for (pair in pairs) {
            if (left <= 0) break
            val key = SwarmMerge.key(pair)
            // a source that cannot be read (moved, removed) is dropped, the others go on
            val n = runCatching { mergePair(pair, key, left) }
                .onFailure { e -> mergeBad += key
                    Journal.w(TAG, "Fusion d'essaims : $key abandonnée (${e.message})") }
                .getOrDefault(0 to 0L)
            given += n.first
            left -= n.second
        }
        return given
    }

    /** One pair: the pieces given and the bytes read. */
    private fun mergePair(pair: MergePair, key: String, budget: Long): Pair<Int, Long> {
        val t = pair.target
        val plan = withHandle(t.torrent) { h ->
            val ti = h.torrentFile() ?: return@withHandle null
            if (!mergeJudged(h, key, pair)) return@withHandle null
            val total = ti.totalSize()
            Triple(ti.pieceLength(), total, SwarmMerge.piecesIn(t, ti.pieceLength(), total).filter { !h.havePiece(it) })
        } ?: return 0 to 0L
        val (pieceLength, total, wanted) = plan
        val pieces = java.util.concurrent.CopyOnWriteArrayList<Int>()
        mergeGiven[key] = System.currentTimeMillis() to pieces
        mergeFailedKeys -= key
        var read = 0L
        java.io.RandomAccessFile(pair.source.path, "r").use { src ->
            for (p in wanted) {
                val len = SwarmMerge.pieceLength(p, pieceLength, total)
                if (read + len > budget) break
                val bytes = mergeBytes(src, p, pieceLength, total, t.offset) ?: continue
                read += bytes.size
                // noted first: libtorrent may refuse it before this loop ends
                pieces += p
                if (!mergeGive(t.torrent, p, bytes)) {
                    pieces.remove(p)
                    break
                }
            }
        }
        if (pieces.isEmpty()) mergeGiven.remove(key)
        return pieces.size to read
    }

    /** Gives piece [p] to [torrent]: it may have left, been paused or checked meanwhile, so asked again for each piece. */
    private fun mergeGive(torrent: String, p: Int, bytes: ByteArray): Boolean = withHandle(torrent) { h ->
        val ok = h.isValid && mergeCanTake(h, h.status())
        if (ok) h.addPiece(p, bytes)
        ok
    } == true

    /**
     * Whether [key] may give pieces now: not while its last pieces are being checked; dropped for
     * good as soon as one of them was refused (a true copy never is: same bytes, same hash), so a
     * false or half-false match is never read again.
     */
    private fun mergeJudged(h: TorrentHandle, key: String, pair: MergePair): Boolean {
        val before = mergeGiven[key] ?: return true
        val age = System.currentTimeMillis() - before.first
        // still hashing (a busy phone, a busy disk): waited for, up to two minutes
        // a piece libtorrent refused (hash failed) settles it at once; otherwise a missing piece may still be hashing
        val failed = key in mergeFailedKeys
        val missing = failed || before.second.any { !h.havePiece(it) }
        val waiting = !failed && (age < MERGE_SETTLE_MS || h.status().state() == TorrentStatus.State.CHECKING_FILES || (missing && age < MERGE_SETTLE_MAX_MS))
        if (waiting) return false
        val refused = missing
        mergeGiven.remove(key)
        mergeFailedKeys -= key
        if (refused) mergeBad += key
        // only a real refusal of its bytes condemns every copy of them, not a piece still missing after the wait
        if (failed) SwarmMerge.contentKey(pair)?.let { mergeBad += it }
        return !refused
    }

    /** Piece [p] of the target read from the source file, null when the file holds it not whole. */
    private fun mergeBytes(src: java.io.RandomAccessFile, p: Int, pieceLength: Int, total: Long, fileOffset: Long): ByteArray? {
        val len = SwarmMerge.pieceLength(p, pieceLength, total)
        val at = p.toLong() * pieceLength - fileOffset
        if (at < 0 || at + len > src.length()) return null
        return ByteArray(len).also {
            src.seek(at)
            src.readFully(it)
        }
    }

    // ---- LF-13: reviews, LF-14: directory of torrents ----

    /** The app's DHT Vuze when it runs (reviews are written and read there too). */
    @Volatile var vuzeService: (() -> fr.lillite.partage.bittorrent.vuze.VuzeService?)? = null

    /** The user's own unwanted words, on top of the built-in list (the eMule setting). */
    @Volatile var unwantedWords: () -> List<String> = { emptyList() }

    val myReviews: fr.lillite.partage.bittorrent.social.MyReviews by lazy { fr.lillite.partage.bittorrent.social.MyReviews(File(dataDir, "avis.json")) }

    val torrentFriends: fr.lillite.partage.bittorrent.social.TorrentFriends by lazy {
        fr.lillite.partage.bittorrent.social.TorrentFriends(File(dataDir, "amis-torrents.json"))
    }

    /** A key of its own for [purpose], drawn from the sealed seed: reviews and lists cannot be tied to the links published. */
    private fun keysFor(purpose: String, create: Boolean): org.libtorrent4j.Pair<ByteArray, ByteArray>? {
        val seed = seed(create) ?: return null
        val own = java.security.MessageDigest.getInstance("SHA-256").digest(seed + purpose.toByteArray(Charsets.US_ASCII))
        return org.libtorrent4j.Ed25519.createKeypair(own)
    }

    private fun texts() = fr.lillite.partage.core.i18n.Texts

    /**
     * Writes the user's review of [torrentId] (1 to 5 stars, a text cut to 400 characters): to the
     * DHT Vuze, where everyone's reviews of a torrent are found, and as a BEP 44 item under the
     * user's review key. Never for a private torrent nor one kept off the DHT. Returns the problem, or "".
     */
    suspend fun writeReview(torrentId: String, stars: Int, text: String): String = withContext(Dispatchers.IO) {
        val ih = publishable(torrentId)
        val keys = keysFor(REVIEW_PURPOSE, create = true) ?: error(texts().get("bt.mutable.noKey"))
        val record = fr.lillite.partage.bittorrent.social.ReviewCodec.encode(ih, stars, text, System.currentTimeMillis() / 1000, keys.first) {
            org.libtorrent4j.Ed25519.sign(it, keys.first, keys.second)
        }
        val mine = fr.lillite.partage.bittorrent.social.MyReview(Bep44.hex(ih), torrentId, Bep44.hex(record))
        val problem = putReview(keys, mine)
        myReviews.update { l -> l.filterNot { it.torrentKey == mine.torrentKey } + mine.copy(publishedAt = if (problem.isEmpty()) System.currentTimeMillis() else 0, problem = problem) }
        problem
    }

    /** Takes the user's review of [torrentId] off: it is no longer put again, the DHTs forget it within hours. */
    fun forgetReview(torrentId: String) = myReviews.update { l -> l.filterNot { it.torrentId == torrentId } }

    /** When each review last went to the DHT Vuze (its values live 8 h: put again every 4 h) and when one failed. */
    private val reviewVuzeAt = ConcurrentHashMap<String, Long>()
    private val reviewTriedAt = ConcurrentHashMap<String, Long>()

    /** Puts [r] in both DHTs (the DHT Vuze only when due, or [vuzeNow]); what went wrong, or "" when one of them took it. */
    private fun putReview(keys: org.libtorrent4j.Pair<ByteArray, ByteArray>, r: fr.lillite.partage.bittorrent.social.MyReview, vuzeNow: Boolean = true): String {
        val ih = Bep44.unhex(r.torrentKey) ?: return texts().get("bt.mutable.notInList")
        val record = Bep44.unhex(r.record) ?: return texts().get("bt.mutable.notInList")
        val now = System.currentTimeMillis()
        val vuzeDue = vuzeNow || now - (reviewVuzeAt[r.torrentKey] ?: 0L) >= REVIEW_VUZE_MS
        val vuze = if (!vuzeDue) 0 else runCatching { vuzeService?.invoke()?.putValue(fr.lillite.partage.bittorrent.social.ReviewCodec.dhtKey(ih), record) ?: 0 }.getOrDefault(0)
        if (vuze > 0) reviewVuzeAt[r.torrentKey] = now
        val bt = runCatching {
            synchronized(sessionLock) {
                check(session.isRunning && settings.dht && session.dhtNodes() > 0) { texts().get("bt.mutable.noDht") }
                session.dhtPutItem(keys.first, keys.second, org.libtorrent4j.Entry.bdecode(fr.lillite.partage.bittorrent.social.MiniBencode.encode(record)), fr.lillite.partage.bittorrent.social.ReviewCodec.target(ih))
            }
        }
        return if (vuze > 0 || bt.isSuccess) "" else bt.exceptionOrNull()?.message ?: texts().get("bt.mutable.noDht")
    }

    /** LF-13: the user's reviews put again every hour (BEP 44 items live about two hours, DHT Vuze values 8 h). */
    private fun reviewsDue() {
        val now = System.currentTimeMillis()
        val due = myReviews.list.value.filter { Due.passed(it.publishedAt, MUTABLE_REPUBLISH_MS, now) }
        if (due.isEmpty()) return
        val keys = keysFor(REVIEW_PURPOSE, create = false) ?: return
        for (r in due) {
            // a review that did not go out is tried again 15 min later, not every minute
            if (now - (reviewTriedAt[r.torrentKey] ?: 0L) < MUTABLE_RETRY_MS) continue
            // the torrent turned private or left the DHT since: nothing more goes out for it
            if (runCatching { publishable(r.torrentId) }.isFailure) continue
            val problem = putReview(keys, r, vuzeNow = false)
            if (problem.isEmpty()) reviewTriedAt.remove(r.torrentKey) else reviewTriedAt[r.torrentKey] = now
            myReviews.update { l -> l.map { if (it.torrentKey == r.torrentKey) it.copy(publishedAt = if (problem.isEmpty()) now else it.publishedAt, problem = problem) else it } }
        }
    }

    /**
     * LF-13: the reviews of [torrentId]: everyone's from the DHT Vuze, those of the members followed
     * (LF-14) from their BEP 44 items, and the user's own; signatures checked, one per author (the
     * latest), unwanted words left out. Never asked for a private torrent.
     */
    suspend fun readReviews(torrentId: String): List<fr.lillite.partage.bittorrent.social.TorrentReview> = withContext(Dispatchers.IO) {
        val ih = publishable(torrentId)
        val codec = fr.lillite.partage.bittorrent.social.ReviewCodec
        val verify = { sig: ByteArray, msg: ByteArray, pk: ByteArray -> org.libtorrent4j.Ed25519.verify(sig, msg, pk) }
        val records = ArrayList<ByteArray>()
        runCatching { vuzeService?.invoke()?.valuesOf(codec.dhtKey(ih)) }.getOrNull()?.let { records += it }
        // the review key a member gives with their list (LF-14): their reviews are read where they wrote them
        // all asked at once, one deadline: a page left meanwhile stops waiting
        val keys = torrentFriends.list.value.take(MAX_FRIENDS_READ)
            .mapNotNull { f -> Bep44.unhex(f.reviewKey)?.takeIf { it.size == Bep44.PUBLIC_KEY_SIZE } }.distinctBy { Bep44.hex(it) }
        if (keys.isNotEmpty()) {
            kotlinx.coroutines.runInterruptible { readMutableMany(keys.map { it to codec.target(ih) }, FRIEND_READ_S) }.forEach { got ->
                got?.first?.let { v -> runCatching { fr.lillite.partage.bittorrent.social.MiniBencode.decode(v) as? ByteArray }.getOrNull() }?.let { records += it }
            }
        }
        myReviews.of(Bep44.hex(ih))?.record?.let { Bep44.unhex(it) }?.let { records += it }
        val unwanted = unwantedWords()
        codec.keep(records.mapNotNull { codec.decode(ih, it, verify) }) { fr.lillite.partage.core.chat.SpamWords.unwanted(it, unwanted, links = true) }
    }

    @Volatile private var directoryKeyCache: String? = null

    /**
     * LF-14: the public key of the user's list (64 hex digits), for the profile of the Partage P2P
     * directory (PP-02, tag « PPdk »); kept once known, the sealed seed is not read again each time.
     */
    fun directoryKeyHex(create: Boolean): String? =
        directoryKeyCache ?: keysFor(DIRECTORY_PURPOSE, create)?.first?.let { Bep44.hex(it) }?.also { directoryKeyCache = it }

    /** LF-14: the text to share so that others follow the user's list; the key is drawn when needed. */
    fun directoryLink(create: Boolean = true): String? =
        keysFor(DIRECTORY_PURPOSE, create)?.first?.let { fr.lillite.partage.bittorrent.social.TorrentFriends.link(Bep44.hex(it)) }

    /** LF-14: the torrents of the list that may be shown to others: public, on the DHT, v1 hash. Never a private one. */
    fun listedTorrents(): List<fr.lillite.partage.bittorrent.social.ListedTorrent> = synchronized(sessionLock) {
        val out = ArrayList<fr.lillite.partage.bittorrent.social.ListedTorrent>()
        if (!session.isRunning) return@synchronized out
        forEachHandle { h ->
            val ti = h.torrentFile() ?: return@forEachHandle
            if (!dhtShareable(h)) return@forEachHandle
            val v1 = Vectors.byte_vector2bytes(h.swig().info_hashes().getV1().to_bytes())
            out += fr.lillite.partage.bittorrent.social.ListedTorrent(Bep44.hex(v1), ti.totalSize(), ti.name())
        }
        out.sortedBy { it.name.lowercase() }
    }

    /** LF-13, LF-14: the ids of the torrents that reviews and the list may name (the pages offer only those). */
    fun dhtShareableIds(): Set<String> = synchronized(sessionLock) {
        val out = HashSet<String>()
        if (session.isRunning) forEachHandle { h -> if (h.torrentFile() != null && dhtShareable(h)) out += idOf(h) }
        out
    }

    /** Public, on the public DHT, with a v1 hash: never a private, I2P or DHT-off torrent. */
    private fun dhtShareable(h: TorrentHandle): Boolean {
        val f = h.flags
        val offDht = f.and_(TorrentFlags.I2P_TORRENT).non_zero() || f.and_(TorrentFlags.DISABLE_DHT).non_zero()
        return !isPrivate(h) && !offDht && !isTemporary(h) && h.swig().info_hashes().has_v1()
    }

    /** The pages as last put and when every page was put: a change puts only its pages, 15 min apart at least. */
    @Volatile private var directoryPages: List<ByteArray> = emptyList()

    @Volatile private var directoryAllAt = 0L

    @Volatile private var directoryTriedAt = 0L

    /** LF-14: the user's list put again when it changed (15 min apart at least) or every hour, while the setting is on. */
    private fun directoryDue() {
        val now = System.currentTimeMillis()
        if (!Due.passed(directoryTriedAt, MUTABLE_RETRY_MS, now)) return
        val all = Due.passed(directoryAllAt, MUTABLE_REPUBLISH_MS, now)
        val pages = fr.lillite.partage.bittorrent.social.TorrentListCodec.pages(listedTorrents(), keysFor(REVIEW_PURPOSE, create = true)?.first)
        val changed = pages.size != directoryPages.size || pages.indices.any { !pages[it].contentEquals(directoryPages[it]) }
        if (!all && !changed) return
        directoryTriedAt = now
        if (putDirectoryPages(pages, if (all) null else directoryPages).isEmpty()) {
            directoryPages = pages
            if (all) directoryAllAt = now
        }
    }

    /** LF-14: every page of [list] put under the user's directory key now (the page's button); the problem, or "". */
    internal fun publishDirectory(list: List<fr.lillite.partage.bittorrent.social.ListedTorrent> = listedTorrents()): String {
        val pages = fr.lillite.partage.bittorrent.social.TorrentListCodec.pages(list, keysFor(REVIEW_PURPOSE, create = true)?.first)
        return putDirectoryPages(pages, null).also {
            if (it.isEmpty()) {
                directoryPages = pages
                directoryAllAt = System.currentTimeMillis()
            }
        }
    }

    /** Puts the [pages] that differ from [before] (all of them when null); the problem, or "". */
    private fun putDirectoryPages(pages: List<ByteArray>, before: List<ByteArray>?): String {
        val keys = keysFor(DIRECTORY_PURPOSE, create = true) ?: return texts().get("bt.mutable.noKey")
        return runCatching {
            synchronized(sessionLock) {
                check(session.isRunning) { texts().get("bt.mutable.stopped") }
                check(settings.dht) { texts().get("bt.mutable.dhtOff") }
                check(session.dhtNodes() > 0) { texts().get("bt.mutable.noDht") }
                pages.forEachIndexed { i, v ->
                    if (before?.getOrNull(i)?.contentEquals(v) == true) return@forEachIndexed
                    session.dhtPutItem(keys.first, keys.second, org.libtorrent4j.Entry.bdecode(v), fr.lillite.partage.bittorrent.social.TorrentListCodec.salt(i))
                }
            }
        }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }.orEmpty()
    }

    /**
     * LF-14: the public torrents of the member of [publicKeyHex], page after page; their review key
     * kept with them when followed. Null when the DHT gave no first page.
     */
    suspend fun readTorrentList(publicKeyHex: String): List<fr.lillite.partage.bittorrent.social.ListedTorrent>? = withContext(Dispatchers.IO) {
        val codec = fr.lillite.partage.bittorrent.social.TorrentListCodec
        val pk = Bep44.unhex(publicKeyHex)?.takeIf { it.size == Bep44.PUBLIC_KEY_SIZE } ?: return@withContext null
        val first = kotlinx.coroutines.runInterruptible { readMutableRaw(pk, codec.salt(0)) }?.first?.let(codec::read) ?: return@withContext null
        val out = ArrayList(first.torrents)
        // the other pages all asked at once, one deadline: a list that names pages it never put costs 20 s, not 20 s each
        if (first.pages > 1) {
            kotlinx.coroutines.runInterruptible { readMutableMany((1 until first.pages).map { pk to codec.salt(it) }) }
                .forEach { got -> got?.first?.let(codec::read)?.let { out += it.torrents } }
        }
        val unwanted = unwantedWords()
        out.removeAll { fr.lillite.partage.core.chat.SpamWords.unwanted(it.name, unwanted) }
        if (first.reviewKey.isNotEmpty()) {
            torrentFriends.update { l -> l.map { if (it.publicKey == publicKeyHex) it.copy(reviewKey = first.reviewKey) else it } }
        }
        out.distinctBy { it.infoHash }
    }

    // ---- LF-16: cross-seed ----

    /** A search result offered for cross-seed: its title, size, link (.torrent address or magnet) and source. */
    data class CrossSeedCandidate(val title: String, val size: Long, val link: String, val origin: String)

    /**
     * Asks the configured sources (Torznab, built-in search) for [query]; set by the app. Null: no
     * source, nothing searched.
     */
    @Volatile var crossSeedFinder: (suspend (query: String, privateOnly: Boolean) -> List<CrossSeedCandidate>)? = null

    /** Candidates found and finished torrents already searched (« cross-seed.json »). */
    val crossSeeds: CrossSeedStore by lazy { CrossSeedStore(dataDir) }

    /** Checks of candidates being judged, by id: completed by the « torrent checked » alert. */
    private val crossChecks = ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Unit>>()

    /** Proposals being added now (the page and the automatic mode never add one twice at once). */
    private val crossAdding: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** When the last automatic search went out, and when a search failed for a torrent (tried again an hour later). */
    @Volatile private var crossLastSearch = 0L
    private val crossFailedAt = ConcurrentHashMap<String, Long>()

    /**
     * One automatic step: candidates whose check ended late are judged, then the finished torrent
     * searched longest ago (never, or over a week ago) is searched, at most one every 5 minutes so
     * that no indexer is asked in bursts.
     */
    private suspend fun crossSeedDue() {
        crossPendingJudge()
        val now = System.currentTimeMillis()
        if (now - crossLastSearch < CROSS_PACE_MS) return
        val ids = synchronized(sessionLock) {
            val out = ArrayList<String>()
            if (session.isRunning) forEachHandle { h -> if (crossSearchable(h)) out += idOf(h) }
            out
        }
        val id = ids.filter { crossDueAgain(it, now) }.minByOrNull { crossSeeds.searchedAt(it) } ?: return
        crossLastSearch = now
        crossSeedSearch(id)
    }

    /** A finished torrent of its own (not a cross-seed itself, nor a folder shared in place). */
    private fun crossSearchable(h: TorrentHandle): Boolean = h.torrentFile() != null && h.status().isFinished && !isTemporary(h) && !meta[idOf(h)].inPlace

    private fun crossDueAgain(id: String, now: Long): Boolean =
        now - crossSeeds.searchedAt(id) >= CROSS_RESEARCH_MS && now - (crossFailedAt[id] ?: 0L) >= CROSS_RETRY_MS

    /**
     * Searches the sources for torrents with the same files as [ownedId]; each match is added (automatic
     * mode) or proposed. For a private torrent only the Torznab indexers are asked, and only private
     * candidates are kept: its files never reach a public swarm. Returns how many matches were found.
     */
    suspend fun crossSeedSearch(ownedId: String): Int {
        val finder = crossSeedFinder ?: return 0
        val owned = crossOwned(ownedId) ?: return 0
        val found = crossFind(ownedId) { finder(CrossSeed.query(owned.name), owned.private) } ?: return 0
        crossFailedAt.remove(ownedId)
        crossSeeds.searched(ownedId)
        return found.filter { CrossSeed.sizeFits(it.size, owned.total) || CrossSeed.sizeFits(it.size, owned.padded) }.distinctBy { it.link }.take(CROSS_MAX_CANDIDATES)
            .count { crossTry(ownedId, owned.private, it) }
    }

    /** What [ask] finds for [id]; null when it failed (noted, asked again later) or the torrent left the list. */
    private suspend fun crossFind(id: String, ask: suspend () -> List<CrossSeedCandidate>): List<CrossSeedCandidate>? = try {
        whileThere(id, ask)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
        crossFailedAt[id] = System.currentTimeMillis()
        null
    }

    /** DG-59: [work], given up (null) as soon as torrent [id] leaves the list: no site is asked for nothing. */
    private suspend fun <T : Any> whileThere(id: String, work: suspend () -> T): T? = kotlinx.coroutines.supervisorScope {
        val gone = java.util.concurrent.atomic.AtomicBoolean()
        val search = async { work() }
        val watch = launch {
            while (synchronized(sessionLock) { handle(id) } != null) delay(CROSS_WATCH_MS)
            gone.set(true)
            search.cancel()
        }
        try {
            search.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (!gone.get()) throw e
            Journal.i(TAG, "Cross-seed : recherche arrêtée, le torrent n'est plus actif (retiré, ou BitTorrent arrêté)")
            null
        } finally {
            watch.cancel()
        }
    }

    /** Fetches candidate [c]; a new one whose files all match is proposed, and added in automatic mode. */
    private suspend fun crossTry(ownedId: String, ownedPrivate: Boolean, c: CrossSeedCandidate): Boolean {
        val bytes = runCatching { crossFetch(c.link) }.getOrNull() ?: return false
        val info = runCatching { TorrentInfo(bytes) }.getOrNull() ?: return false
        val id = info.swig().info_hashes().get_best().to_hex()
        val known = id == ownedId || crossSeeds.known(id) || withHandle(id) { true } == true
        // LF-23: the data of a private torrent is only ever shared again on a private tracker
        val refused = known || (ownedPrivate && !info.isPrivate)
        if (refused || crossRenames(ownedId, bytes) == null) return false
        crossSeeds.put(CrossSeedProposal(id, ownedId, c.title, c.origin, c.size), bytes)
        if (settings.crossSeedAuto) crossSeedAdd(id)
        return true
    }

    /**
     * Adds proposal [id] for seeding only: its files are pointed at those of the finished torrent,
     * libtorrent checks every piece, and the torrent stays only when all of them are there; otherwise
     * it leaves the list, its files untouched. Nothing is ever downloaded. Runs to its end even when
     * the page that asked is left.
     */
    suspend fun crossSeedAdd(id: String): CrossSeedState = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        val p = crossSeeds.proposals.value.firstOrNull { it.id == id } ?: return@withContext CrossSeedState.IGNORED
        if (!crossAdding.add(id)) return@withContext p.state
        try {
            val bytes = crossSeeds.torrent(id) ?: return@withContext p.state
            crossAddChecked(p, bytes).also { crossSeeds.state(id, it) }
        } finally {
            crossAdding.remove(id)
        }
    }

    /** The add itself, its check awaited, then judged by [crossJudge]; still checking after the time given: judged later. */
    private suspend fun crossAddChecked(p: CrossSeedProposal, bytes: ByteArray): CrossSeedState {
        val renames = crossRenames(p.ownedId, bytes)
        val save = withHandle(p.ownedId) { it.savePath() }
        if (renames == null || save == null) return CrossSeedState.INCOMPLETE
        val wait = kotlinx.coroutines.CompletableDeferred<Unit>()
        crossChecks[p.id] = wait
        try {
            val opts = AddOptions(
                savePath = save, renames = renames, inPlace = true, stopCondition = StopCondition.CHECKED,
                origin = TorrentOrigin.CROSS_SEED, originDetail = p.origin,
            )
            val r = addTorrentBytesEx(bytes, opts)
            // the user's own torrent added meanwhile: theirs, never judged nor removed here
            if (r.duplicate && !meta[r.id].inPlace) return CrossSeedState.IGNORED
            // an earlier add not judged yet: waited for only while it is still checked; the engine
            // stopping ends the wait at once (judged at the next start)
            if (!r.duplicate || crossChecking(r.id)) {
                kotlinx.coroutines.withTimeoutOrNull(crossCheckMs(p.size)) { while (session.isRunning && !wait.isCompleted) kotlinx.coroutines.delay(CROSS_POLL_MS) }
            }
            if (!session.isRunning || withHandle(r.id) { true } != true || crossChecking(r.id)) return CrossSeedState.PROPOSED
            return crossJudge(r.id)
        } finally {
            crossChecks.remove(p.id)
        }
    }

    private fun crossChecking(id: String): Boolean = withHandle(id) { h ->
        val st = h.status().state()
        st == TorrentStatus.State.CHECKING_FILES || st == TorrentStatus.State.CHECKING_RESUME_DATA
    } == true

    /** Candidates in the list whose check ended after the time they were given: judged now. */
    private fun crossPendingJudge() {
        for (p in crossSeeds.proposals.value) {
            if (p.state != CrossSeedState.PROPOSED || p.id in crossAdding) continue
            val inList = withHandle(p.id) { meta[p.id].inPlace } == true
            if (inList && !crossChecking(p.id)) crossSeeds.state(p.id, crossJudge(p.id))
        }
    }

    /** After the check: complete, it seeds; anything missing, it leaves the list (files kept). */
    private fun crossJudge(id: String): CrossSeedState {
        // no handle: BitTorrent was stopped meanwhile, judged at the next start
        val done = withHandle(id) { h -> h.status().let { it.totalWanted() > 0 && it.totalWantedDone() == it.totalWanted() } }
            ?: return CrossSeedState.PROPOSED
        if (done) {
            resume(id)
            torrentLog.add(id, fr.lillite.partage.core.i18n.Texts.get("bt.crossSeed.added"))
            return CrossSeedState.ADDED
        }
        remove(id, deleteFiles = false)
        return CrossSeedState.INCOMPLETE
    }

    /** The page's « search now »: every finished torrent of its own, one after the other. Returns the matches found. */
    suspend fun crossSeedSearchAll(): Int {
        val ids = synchronized(sessionLock) {
            val out = ArrayList<String>()
            if (session.isRunning) forEachHandle { h -> if (crossSearchable(h)) out += idOf(h) }
            out
        }
        return ids.sumOf { crossSeedSearch(it) }
    }

    /** Ignores proposal [id]: it is not proposed again. */
    fun crossSeedIgnore(id: String) = crossSeeds.state(id, CrossSeedState.IGNORED)

    /** [total]: the files' own size; [padded]: with a v2 or hybrid torrent's pad files (some indexers give that one). */
    private class CrossOwned(val name: String, val total: Long, val files: List<SeedEntry?>, val paths: List<String>, val private: Boolean, val padded: Long)

    /** [ownedId]'s files when they are all there (a cross-seed never fills a gap), where they are now (renames followed). */
    private fun crossOwned(ownedId: String): CrossOwned? = withHandle(ownedId) { h ->
        val ti = h.torrentFile() ?: return@withHandle null
        val fs = ti.files()
        val names = namesOf(h, fs)
        val progress = h.fileProgress()
        val paths = (0 until fs.numFiles()).map { names.path(it) }
        val entries = (0 until fs.numFiles()).map { i ->
            if (fs.padFileAt(i)) null else SeedEntry(paths[i], fs.fileSize(i)).takeIf { progress.getOrElse(i) { 0L } >= fs.fileSize(i) }
        }
        // the size an indexer gives is the files' own: the pad files of a v2 or hybrid torrent are left out
        val content = (0 until fs.numFiles()).filterNot { fs.padFileAt(it) }.sumOf { fs.fileSize(it) }
        CrossOwned(ti.name(), content, entries, paths, isPrivate(h), ti.totalSize())
    }

    /** The renames that put each file of [bytes] on its partner of [ownedId], or null when one has none. */
    internal fun crossRenames(ownedId: String, bytes: ByteArray): Map<Int, String>? {
        val owned = crossOwned(ownedId) ?: return null
        val fs = TorrentInfo(bytes).files()
        val cand = (0 until fs.numFiles()).map { i -> if (fs.padFileAt(i)) null else SeedEntry(fs.filePath(i), fs.fileSize(i)) }
        val m = CrossSeed.match(owned.files, cand) ?: return null
        return m.entries.filter { (i, j) -> cand[i]!!.path != owned.paths[j] }.associate { (i, j) -> i to owned.paths[j] }
    }

    /** The candidate's .torrent: downloaded from its address, or its metadata asked of peers for a magnet. */
    private suspend fun crossFetch(link: String): ByteArray? = when {
        link.startsWith("magnet:", ignoreCase = true) -> fetchMetadata(link, CROSS_METADATA_S)?.torrentBytes

        link.startsWith("http://", ignoreCase = true) || link.startsWith("https://", ignoreCase = true) ->
            withContext(Dispatchers.IO) { fetchTorrent(link) }

        else -> null
    }

    /** LF-12: the folders shared as mutable torrents. */
    val folders: MutableFolders by lazy { MutableFolders(File(dataDir, "mutable-dossiers.json")) }

    /**
     * LF-12: shares [dir] as a mutable torrent: a torrent made from it now (shared from where its
     * files are), published under this phone's key; every later change of the folder becomes a new
     * version of the same link. The link, and why it is not in the DHT yet (empty when it is).
     */
    suspend fun shareFolder(dir: File, name: String): Pair<MutableLink, String> {
        val t = fr.lillite.partage.core.i18n.Texts
        require(dir.isDirectory) { t.get("bt.mutable.folderGone") }
        require(folders.list.value.none { File(it.path).absolutePath == dir.absolutePath }) { t.get("bt.mutable.folderTwice") }
        val files = MutableFolders.walk(dir)
        require(files.isNotEmpty()) { t.get("bt.mutable.folderEmpty") }
        require(files.size <= MutableFolders.MAX_FILES) { t.get("bt.mutable.folderTooMany") }
        // files still being written are never put in a version (LF-12): the user tries again a minute later
        require(files.none { System.currentTimeMillis() - it.lastModified() < MutableFolders.STABLE_MS }) { t.get("bt.mutable.folderWriting") }
        val st = MutableFolders.stateOf(dir, files)
        val id = preview(createTorrent(CreateRequest(dir), seed = true, inPlace = true)).id
        val shown = name.ifBlank { dir.name }
        val r = publish(id, shown)
        val salt = publications.list.value.last { it.torrentId == id }.saltHex
        folders.add(MutableFolder(salt, dir.path, shown, published = st, checkedAt = System.currentTimeMillis()))
        return r
    }

    /** LF-12, test hook: every shared folder looked at now (twice, as a change must be seen twice unchanged). */
    internal suspend fun shareFoldersNow() = repeat(2) {
        folders.list.value.forEach { folders.poke(it.path) }
        shareFoldersDue()
    }

    /** LF-12: every shared folder due is looked at; a changed and stable one gets its new version. */
    private suspend fun shareFoldersDue() {
        for (f in folders.due()) {
            val look = folders.look(f)
            // the old version stops sending as soon as the folder changes: what it would send is no longer there
            val current = publications.list.value.firstOrNull { it.saltHex == f.saltHex }?.torrentId
            if (current != null) folderVersionFollows(current, look)
            if (look is FolderLook.Changed) {
                runCatching { newFolderVersion(f, look.state) }
                    .onFailure { e -> folders.update(f.saltHex) { it.copy(problem = e.message ?: e.javaClass.simpleName) } }
            }
        }
    }

    /** The published version of a folder pauses while the folder changes, and sends again when the change is undone. */
    private fun folderVersionFollows(id: String, look: FolderLook) {
        val changing = look == FolderLook.Settling || look is FolderLook.Changed || look is FolderLook.Unusable
        // one the user paused stays theirs: never sent again from here
        val running = synchronized(sessionLock) { handle(id)?.status()?.flags()?.and_(TorrentFlags.PAUSED)?.non_zero() == false }
        if (changing && running && folderPaused.add(id)) pause(id)
        if (look == FolderLook.Same && folderPaused.remove(id)) resume(id)
    }

    /** Versions paused here because their folder changed: sent again when the change is undone (never one the user paused). */
    private val folderPaused: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** LF-12: a new torrent from the folder, published under the same link; the old one leaves the list, the files stay. */
    private suspend fun newFolderVersion(f: MutableFolder, st: String) {
        val old = publications.list.value.firstOrNull { it.saltHex == f.saltHex }?.torrentId
        val id = preview(createTorrent(CreateRequest(File(f.path)), seed = true, inPlace = true)).id
        publish(id, f.name, f.saltHex)
        folders.published(f.saltHex, st)
        if (old != null && !old.equals(id, ignoreCase = true)) {
            remove(old, deleteFiles = false)
            folderPaused.remove(old)
        }
    }

    /** LF-11: the link of a publication, shown and shared without putting anything in the DHT. */
    fun publicationLink(p: MutablePublication): MutableLink? {
        val seed = seed(create = false) ?: return null
        return MutableLink(mutablePublicKey(seed), Bep44.unhex(p.saltHex) ?: ByteArray(0), p.name)
    }

    /**
     * LF-10: the BEP 44 item of [link] from the DHT, waited for at most [timeoutS] s. Every answer
     * has its size and its ed25519 signature checked here again; the highest sequence number is
     * kept until libtorrent says the lookup is over (« authoritative »), so that a late node never
     * wins. Null when nothing valid came. Two readings of the same link at once may end together
     * (libtorrent tells the end of either to both): the sequence numbers it gives only grow, so the
     * earlier end only loses a later answer, read again at the next pass.
     */
    fun readMutable(link: MutableLink, timeoutS: Int = MUTABLE_TIMEOUT_S): MutableRead? =
        readSigned(listOf(link.publicKey to link.salt), timeoutS).first()?.let { i -> MutableValue.infoHash(i.value)?.let { MutableRead(Bep44.hex(it), i.seq, i) } }

    /**
     * The BEP 44 item of [publicKey] and [salt] with the highest sequence number heard until an
     * authoritative answer or [timeoutS]: its bencoded value and sequence, size and signature checked.
     */
    internal fun readMutableRaw(publicKey: ByteArray, salt: ByteArray, timeoutS: Int = MUTABLE_TIMEOUT_S): Pair<ByteArray, Long>? =
        readMutableMany(listOf(publicKey to salt), timeoutS).first()

    /**
     * Several BEP 44 items asked at once, with one deadline for all: each the same as
     * [readMutableRaw] gives, in the order of [items]. Ends as soon as every lookup is over.
     */
    internal fun readMutableMany(items: List<Pair<ByteArray, ByteArray>>, timeoutS: Int = MUTABLE_TIMEOUT_S): List<Pair<ByteArray, Long>?> =
        readSigned(items, timeoutS).map { i -> i?.let { it.value to it.seq } }

    /** [readMutableMany] with the signatures, for the items put again (LF-27). */
    private fun readSigned(items: List<Pair<ByteArray, ByteArray>>, timeoutS: Int): List<SignedItem?> {
        val best = Array<java.util.concurrent.atomic.AtomicReference<SignedItem?>>(items.size) { java.util.concurrent.atomic.AtomicReference(null) }
        val ended = BooleanArray(items.size)
        val over = java.util.concurrent.CountDownLatch(items.size)
        val listener = object : AlertListener {
            override fun types() = intArrayOf(AlertType.DHT_MUTABLE_ITEM.swig())

            override fun alert(alert: Alert<*>) {
                val a = alert as? org.libtorrent4j.alerts.DhtMutableItemAlert ?: return
                val i = items.indexOfFirst { (pk, salt) -> a.key().contentEquals(pk) && a.salt().contentEquals(salt) }
                if (i < 0) return
                val (pk, salt) = items[i]
                val read = runCatching { verifiedRaw(a.item().bencode(), a.signature(), a.seq(), pk, salt) }.getOrNull()
                if (read != null) best[i].accumulateAndGet(read) { old, new -> if (old == null || (new != null && new.seq > old.seq)) new else old }
                if (a.swig().authoritative) synchronized(ended) { if (!ended[i]) { ended[i] = true
                    over.countDown() } }
            }
        }
        synchronized(sessionLock) {
            if (!session.isRunning) return items.map { null }
            session.addListener(listener)
            val sh = org.libtorrent4j.SessionHandle(session.swig())
            for ((pk, salt) in items) runCatching { sh.dhtGetItem(pk, salt) }
        }
        try {
            over.await(timeoutS.toLong(), java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            session.removeListener(listener)
        }
        return best.map { it.get() }
    }

    /** The item when its size and its ed25519 signature are right (BEP 44). */
    private fun verifiedRaw(value: ByteArray, sig: ByteArray?, seq: Long, publicKey: ByteArray, salt: ByteArray): SignedItem? {
        val ok = value.size <= Bep44.MAX_VALUE && sig?.size == Bep44.SIGNATURE_SIZE &&
            runCatching { org.libtorrent4j.Ed25519.verify(sig, Bep44.signedBuffer(value, seq, salt), publicKey) }.getOrDefault(false)
        return if (ok && sig != null) SignedItem(value, seq, sig) else null
    }

    /** LF-11: a publication whose torrent left the list: nothing is put until it is pointed elsewhere. */
    class MutableGone(message: String) : IllegalStateException(message)

    /**
     * LF-11, LF-23: the v1 info-hash of [id] (BEP 46 points at it), refused for a torrent that
     * must never reach the public DHT: private, I2P, its DHT turned off by the user, its list of
     * files not known yet (a magnet's privacy is only known with it), or v2 only.
     */
    private fun publishable(id: String): ByteArray {
        val t = fr.lillite.partage.core.i18n.Texts
        // stopped is not « left the list »: the publication is kept and tried again
        check(session.isRunning) { t.get("bt.mutable.stopped") }
        val why = withHandle(id) { h ->
            val flags = h.flags
            when {
                !h.status().hasMetadata() -> t.get("bt.mutable.noFiles")
                isPrivate(h) -> t.get("bt.mutable.private")
                flags.and_(TorrentFlags.I2P_TORRENT).non_zero() || flags.and_(TorrentFlags.DISABLE_DHT).non_zero() -> t.get("bt.mutable.noDhtTorrent")
                !h.swig().info_hashes().has_v1() -> t.get("bt.mutable.v2only")
                else -> ""
            }
        } ?: throw MutableGone(t.get("bt.mutable.notInList"))
        require(why.isEmpty()) { why }
        return withHandle(id) { h -> h.swig().info_hashes().getV1().to_bytes() }?.let { Vectors.byte_vector2bytes(it) } ?: throw MutableGone(t.get("bt.mutable.notInList"))
    }

    /**
     * LF-11: [id] published under the key of [seed] (32 bytes, kept sealed by the app) and [salt].
     * The sequence number is never below the time in seconds (libtorrent4j binding), so that a
     * link the DHT forgot never goes back below what its followers know.
     */
    fun publishMutable(seed: ByteArray, salt: ByteArray, id: String, name: String = ""): MutableLink {
        require(seed.size == org.libtorrent4j.Ed25519.SEED_SIZE)
        val ih = publishable(id)
        val keys = org.libtorrent4j.Ed25519.createKeypair(seed)
        val value = org.libtorrent4j.Entry.bdecode(MutableValue.encode(ih))
        synchronized(sessionLock) {
            check(session.isRunning) { fr.lillite.partage.core.i18n.Texts.get("bt.mutable.stopped") }
            check(settings.dht) { fr.lillite.partage.core.i18n.Texts.get("bt.mutable.dhtOff") }
            check(session.dhtNodes() > 0) { fr.lillite.partage.core.i18n.Texts.get("bt.mutable.noDht") }
            session.dhtPutItem(keys.first, keys.second, value, salt)
            // its followers look for its peers as soon as they read the new version: announced now, not at the next round
            withHandle(id) { it.forceDHTAnnounce() }
        }
        return MutableLink(keys.first, salt, name)
    }

    /** The public key of [seed], for the link shown before anything is published. */
    fun mutablePublicKey(seed: ByteArray): ByteArray = org.libtorrent4j.Ed25519.createKeypair(seed).first

    /** LF-10: the link is followed, but the DHT has not answered yet: it is read again by itself. */
    class MutableWaiting : IllegalStateException(fr.lillite.partage.core.i18n.Texts.get("bt.mutable.waiting"))

    // ---- Lot 5a : import et export de la liste (LF-1 à LF-5) ----

    private val exportWaitMs = 30_000L
    private val exportPollMs = 50L

    /**
     * LF-1 to LF-4: adds a torrent kept by another client, its files at [savePath]. With libtorrent
     * resume data (qBittorrent) and without [recheck], the pieces it had are taken over; otherwise
     * the files are checked. A torrent already in the list is never replaced.
     */
    suspend fun importTorrent(t: ImportedTorrent, savePath: String, recheck: Boolean): AddResult = withContext(Dispatchers.IO) {
        check(session.isRunning) { "BitTorrent n'est pas démarré" }
        val atp = importParams(t, recheck)
        val hash = atp.info_hashes.get_best().to_hex()
        if (synchronized(sessionLock) { handle(hash) } != null) return@withContext AddResult(hash, duplicate = true)
        val layout = atp.ti_ptr().layout()
        val count = layout.num_files()
        val pads = (0 until count).filter { layout.pad_file_at(it) }.toSet()
        val opts = AddOptions(
            savePath = savePath,
            filePriorities = ImportLayout.priorities(t.filePriorities, count, pads),
            startPaused = t.paused,
            sequential = t.sequential,
            downloadLimit = t.downloadLimit,
            uploadLimit = t.uploadLimit,
            category = t.category,
            tags = t.tags,
            origin = TorrentOrigin.IMPORT,
            originDetail = t.client.name.lowercase(),
            renames = ImportLayout.renames(t.rootName, (0 until count).map { layout.file_path(it) }, pads),
            firstLast = t.firstLast,
            ratioTarget = t.ratioLimit,
            seedMinutes = t.seedMinutes,
            keepPlace = true,
        )
        val r = addParams(atp, opts, t.torrentBytes)
        if (!r.duplicate) {
            keepTorrent(r.id, t.torrentBytes)
            meta.update(r.id) {
                it.copy(
                    displayName = t.name.trim(),
                    comment = t.comment.trim(),
                    addedAt = if (t.addedAt > 0) t.addedAt * 1000 else it.addedAt,
                    completedAt = if (t.doneAt > 0) t.doneAt * 1000 else it.completedAt,
                )
            }
            Journal.i(TAG, "Torrent importé de ${t.client.name.lowercase()} : ${r.id}")
        }
        r
    }

    private fun importParams(t: ImportedTorrent, recheck: Boolean): add_torrent_params {
        val fromTorrent = loadTorrent(t.torrentBytes)
        val resume = t.libtorrentResume ?: return fromTorrent.also { importTotals(it, t) }
        val ec = error_code()
        val atp = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(resume), ec)
        if (ec.value() != 0) error(fr.lillite.partage.core.i18n.Texts.get("bt.import.badResume", ec.message()))
        val ti = fromTorrent.ti_ptr()
        val mine = atp.info_hashes
        val theirs = ti.info_hashes()
        // the resume data must be this torrent's (qBittorrent checks the same)
        val v1Differs = mine.has_v1() && mine.getV1().to_hex() != theirs.getV1().to_hex()
        val v2Differs = mine.has_v2() && mine.getV2().to_hex() != theirs.getV2().to_hex()
        if (v1Differs || v2Differs) error(fr.lillite.partage.core.i18n.Texts.get("bt.import.otherResume"))
        atp.set_ti(ti)
        // « revérifier »: the renamed files and priorities stay, the pieces it had are checked again
        if (recheck) {
            atp.set_have_pieces(org.libtorrent4j.swig.bitfield())
            atp.set_verified_pieces(org.libtorrent4j.swig.bitfield())
            atp.set_unfinished_pieces(org.libtorrent4j.swig.int_bitfield_map())
            // a torrent added with « skip hash check » would still trust every piece
            atp.flags = atp.flags.and_(TorrentFlags.SEED_MODE.inv())
        }
        val trackers = fromTorrent.trackers
        if (atp.trackers.size == 0) for (i in 0 until trackers.size) atp.trackers.add(trackers.get(i))
        if (!isPrivate(atp)) t.extraTrackers.filter { Trackers.valid(it) }.forEach { atp.trackers.add(it) }
        return atp
    }

    /** Totals and dates of a client whose resume data libtorrent cannot read (Transmission, µTorrent). */
    private fun importTotals(atp: add_torrent_params, t: ImportedTorrent) {
        if (t.uploaded > 0) atp.total_uploaded = t.uploaded
        if (t.downloaded > 0) atp.total_downloaded = t.downloaded
        if (t.seedingSeconds > 0) atp.seeding_time = t.seedingSeconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (t.activeSeconds > 0) atp.active_time = t.activeSeconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (t.addedAt > 0) atp.added_time = t.addedAt
        if (t.doneAt > 0) atp.completed_time = t.doneAt
        if (!isPrivate(atp)) t.extraTrackers.filter { Trackers.valid(it) }.forEach { atp.trackers.add(it) }
    }

    /**
     * LF-5: one torrent in qBittorrent's « BT_backup » form (« <id>.torrent », « <id>.fastresume »),
     * or null when it has no metadata yet or its resume data is not written.
     */
    fun exportForQbittorrent(id: String): Pair<ByteArray, ByteArray>? {
        val torrent = exportTorrent(id) ?: return null
        val resume = File(resumeDir, "$id.resume").takeIf { it.isFile }?.readBytes() ?: return null
        val m = meta[id]
        val (stopped, path) = withHandle(id) { h ->
            val f = h.status().flags()
            (f.and_(TorrentFlags.PAUSED).non_zero() && !f.and_(TorrentFlags.AUTO_MANAGED).non_zero()) to h.savePath()
        }?.takeIf { it.second.isNotBlank() } ?: return null // without its folder qBittorrent would turn on its automatic mode
        val labels = QbtBackup.Labels(
            name = m.displayName, comment = m.comment, category = m.category, tags = m.tags,
            // written, so that qBittorrent keeps the files where they are (an empty one turns on its automatic mode)
            savePath = path,
            ratioLimit = m.ratioTarget, seedMinutes = m.seedMinutes, firstLast = m.firstLast == true,
            finished = m.completedAt > 0, stopped = stopped,
        )
        return torrent to QbtBackup.fastresume(resume, labels)
    }

    /** LF-5: what [exportAllForQbittorrent] wrote, and the torrents it could not (no metadata yet, no resume data). */
    class QbtExport(val files: Map<String, ByteArray>, val exported: Int, val skipped: List<String>)

    /**
     * LF-5: every torrent of the list as a « BT_backup » folder (file name to bytes), queue order
     * kept. Fresh resume data is asked of every torrent first, and waited for (at most [waitMs]).
     */
    fun exportAllForQbittorrent(waitMs: Long = exportWaitMs): QbtExport {
        val ids = synchronized(sessionLock) {
            val list = ArrayList<Pair<Int, String>>()
            forEachHandle { h ->
                val id = idOf(h)
                list += h.swig().queue_position_ex() to id
                if (h.status().hasMetadata()) {
                    awaitingResume += id
                    h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                }
            }
            list.sortedWith(compareBy({ if (it.first < 0) Int.MAX_VALUE else it.first }, { it.second })).map { it.second }
        }
        val deadline = System.currentTimeMillis() + waitMs
        // a torrent removed meanwhile never answers: only those still in the list are waited for
        while (ids.any { it in awaitingResume && synchronized(sessionLock) { handle(it) } != null } && System.currentTimeMillis() < deadline) Thread.sleep(exportPollMs)
        val out = linkedMapOf<String, ByteArray>()
        val done = ArrayList<String>()
        val skipped = ArrayList<String>()
        ids.forEach { id ->
            val pair = exportForQbittorrent(id)
            if (pair == null) {
                skipped += id
                return@forEach
            }
            out["$id.torrent"] = pair.first
            out["$id.fastresume"] = pair.second
            done += id
        }
        out["queue"] = QbtBackup.queueFile(done)
        return QbtExport(out, done.size, skipped)
    }

    /**
     * LF-6: the trackers of a torrent of the list replaced by [tiers] (its identity does not change).
     * False when it is not in the list.
     */
    fun replaceTrackers(id: String, tiers: List<List<String>>): Boolean = withHandle(id) { h ->
        val entries = tiers.flatMapIndexed { tier, urls ->
            urls.map { it.trim() }.filter { Trackers.valid(it) }.distinct().map { AnnounceEntry(it).also { e -> e.tier(tier.coerceAtMost(Short.MAX_VALUE.toInt()).toShort()) } }
        }
        h.replaceTrackers(entries)
        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        entries.groupBy { it.tier().toInt() }.toSortedMap().values.map { l -> l.map { it.url() } }
    }?.let { kept ->
        // the kept .torrent too (out of the lock), so that the editor and « Enregistrer le .torrent » show the new ones
        File(torrentsDir, "$id.torrent").takeIf { it.isFile }?.let { f ->
            runCatching {
                val bytes = f.readBytes()
                f.writeBytesAtomically(fr.lillite.partage.core.TorrentEditor.apply(bytes, fr.lillite.partage.core.TorrentEditor.read(bytes).copy(tiers = kept)).bytes)
            }
        }
        true
    } ?: false

    /** LF-8: torrents like [id] in the list, the history and the DHT index, the surest first; local only, at once. */
    fun similarTo(id: String, max: Int = 100): List<SimilarTorrents.Match> {
        val c = similarCandidates(id) ?: return emptyList()
        return SimilarTorrents.find(c.me, c.all, max)
    }

    /**
     * LF-17: [similarTo] plus the torrents other users said, in the DHT Vuze, hold one of the
     * biggest files of [id]; the lookups run side by side, [ROOTS_LOOKUP_MS] at most in all.
     */
    suspend fun similarWithRoots(id: String, max: Int = 100): List<SimilarTorrents.Match> = withContext(Dispatchers.IO) {
        val c = similarCandidates(id) ?: return@withContext emptyList()
        SimilarTorrents.find(c.me, c.all + rootsSeen(id, c), max)
    }

    /** What the « Semblables » compare [me] with, and the hashes that may never go to a DHT. */
    private class SimilarCandidates(val me: SimilarTorrents.Facts, val all: List<SimilarTorrents.Facts>, val closed: Set<String>)

    private fun similarCandidates(id: String): SimilarCandidates? {
        // native calls under the lock (stop() cannot race them), the file lists copied out of it
        val (me, list) = synchronized(sessionLock) {
            val mine = handle(id)?.let { factsOf(it, SIMILAR_LIST) } ?: return null
            val l = ArrayList<SimilarTorrents.Facts>()
            forEachHandle { h -> runCatching { factsOf(h, SIMILAR_LIST) }.getOrNull()?.let(l::add) }
            mine to l
        }
        val known = list.mapTo(HashSet()) { it.id }
        val past = history.entries.value.filter { it.id !in known }.map {
            SimilarTorrents.Facts(it.id, it.name, it.v1Hash, it.v2Hash, size = it.size, where = SIMILAR_HISTORY)
        }
        val words = SimilarTorrents.normalName(me.name).split(' ').filter { it.length >= 3 }.take(4).joinToString(" ")
        val dht = if (words.isBlank()) emptyList() else runCatching { dhtIndex.search(fr.lillite.partage.core.index.IndexQuery(words), limit = 200) }.getOrDefault(emptyList())
            .map { SimilarTorrents.Facts(it.hash, it.name, v1Hash = it.hash.takeIf { h -> h.length == 40 }, size = it.size, where = SIMILAR_DHT) }
        return SimilarCandidates(me, list + past + dht, closedHashes())
    }

    /**
     * LF-17, LF-23: the hashes (lower case) never asked for in a DHT: torrents of the list that may
     * not go out (private, I2P, no DHT), and every torrent of the history no longer in the list, whose
     * flags are no longer known.
     */
    private fun closedHashes(): Set<String> {
        val out = HashSet<String>()
        // every name of a torrent of the list: its id, v1 and v2 hashes (a hybrid magnet changes id
        // once its files are known, its first history line keeps the v1 one)
        val inList = HashSet<String>()
        synchronized(sessionLock) {
            forEachHandle { h ->
                if (!h.isValid) return@forEachHandle
                val ih = h.swig().info_hashes()
                val names = listOfNotNull(idOf(h), ih.takeIf { it.has_v1() }?.getV1()?.to_hex(), ih.takeIf { it.has_v2() }?.getV2()?.to_hex()).map { it.lowercase() }
                inList += names
                // closed unless known to go out: a throw, or files not known yet (privacy unknown), keeps it closed
                if (runCatching { !(mayGoOut(h) && h.status().hasMetadata()) }.getOrDefault(true)) out += names
            }
        }
        history.entries.value
            .filter { e -> listOfNotNull(e.id, e.v1Hash, e.v2Hash).none { it.lowercase() in inList } }
            .forEach { e -> listOfNotNull(e.v1Hash, e.v2Hash, e.id).forEach { out += it.lowercase() } }
        return out
    }

    /** The torrent may be named in a DHT: not private, not I2P, DHT allowed ([publishable] without its other checks). */
    private fun mayGoOut(h: TorrentHandle): Boolean {
        val flags = h.flags
        return !isPrivate(h) && !flags.and_(TorrentFlags.I2P_TORRENT).non_zero() && !flags.and_(TorrentFlags.DISABLE_DHT).non_zero()
    }

    /** LF-17: lookups made in the DHT Vuze for the « Semblables », counted for the tests (LF-23). */
    internal val similarLookups = java.util.concurrent.atomic.AtomicInteger()

    /**
     * LF-17: the torrents other users said, in the DHT Vuze, hold one of the biggest files of [id]
     * (by its BEP 52 root). Never asked for a torrent that may not go out (private, I2P, no DHT);
     * at most [ROOT_VALUES_KEPT] values per root, names cleaned and filtered like the reviews.
     */
    private suspend fun rootsSeen(id: String, c: SimilarCandidates): List<SimilarTorrents.Facts> {
        val vuze = vuzeService?.invoke() ?: return emptyList()
        if (c.me.fileRoots.isEmpty() || runCatching { publishable(id) }.isFailure) return emptyList()
        val codec = fr.lillite.partage.bittorrent.social.FileRootCodec
        val unwanted = unwantedWords()
        return kotlinx.coroutines.coroutineScope {
            bigRoots(id).map { root ->
                async {
                    val key = codec.dhtKey(Bep44.unhex(root) ?: return@async emptyList())
                    similarLookups.incrementAndGet()
                    // each lookup has its own limit: one slow root never throws away the others' answers
                    val values = kotlinx.coroutines.withTimeoutOrNull(ROOTS_LOOKUP_MS) { kotlinx.coroutines.runInterruptible { vuze.valuesOf(key) } }.orEmpty()
                    values.asSequence()
                        .mapNotNull { codec.decode(it) }
                        .map { it.copy(name = cleanName(it.name)) }
                        .filter { it.v1Hash !in c.closed && it.name.isNotBlank() && !fr.lillite.partage.core.chat.SpamWords.unwanted(it.name, unwanted, links = true) }
                        .take(ROOT_VALUES_KEPT)
                        .map { SimilarTorrents.Facts(it.v1Hash, it.name, v1Hash = it.v1Hash, size = it.size, fileRoots = setOf(root), where = SIMILAR_VUZE, claimed = true) }
                        .toList()
                }
            }.awaitAll().flatten()
        }
    }

    /** A name said by someone else, without control nor direction characters (they could turn the line around). */
    internal fun cleanName(s: String): String = s.filter { ch ->
        val t = Character.getType(ch)
        t != Character.CONTROL.toInt() && t != Character.FORMAT.toInt() &&
            t != Character.LINE_SEPARATOR.toInt() && t != Character.PARAGRAPH_SEPARATOR.toInt()
    }.trim()

    /** LF-17: the BEP 52 roots (hex) of the biggest real files of [id], at most FileRootCodec.MAX_FILES. */
    private fun bigRoots(id: String): List<String> = withHandle(id) { h ->
        if (!h.isValid || !h.swig().info_hashes().has_v2()) return@withHandle emptyList()
        val ti = h.torrentFile() ?: return@withHandle emptyList()
        val fs = ti.files()
        val raw = fs.swig()
        (0 until fs.numFiles())
            .filter { !fs.padFileAt(it) && fs.fileSize(it) >= SimilarTorrents.MIN_FILE }
            .sortedByDescending { fs.fileSize(it) }
            .mapNotNull { i -> raw.root(i).takeIf { !it.is_all_zeros() }?.to_hex() }
            .distinct().take(fr.lillite.partage.bittorrent.social.FileRootCodec.MAX_FILES)
    } ?: emptyList()

    /** LF-17: per root (hex), when it was last said and with which value, or last tried in vain. */
    private class RootSaid(val at: Long, val value: ByteArray, val ok: Boolean)

    private val rootsSaid = ConcurrentHashMap<String, RootSaid>()

    /** LF-17, for the tests: per root, whether a node of the DHT Vuze took it the last time. */
    internal fun rootsTaken(): Map<String, Boolean> = rootsSaid.mapValues { it.value.ok }

    /**
     * LF-17: the biggest files of the public hybrid torrents of the list said in the DHT Vuze, so that
     * the « Semblables » of other users find them. Only torrents that may go out (the rule of the
     * reviews: never private, I2P or without DHT). A root is said when it is new or its value changed,
     * again every 4 h like the reviews (values live 8 h there); a try that reached no node is made
     * again 15 min later ([force] for the tests: at once).
     */
    internal fun rootsDue(force: Boolean = false) {
        val vuze = vuzeService?.invoke() ?: return
        val now = System.currentTimeMillis()
        val ids = synchronized(sessionLock) { HashSet<String>().also { l -> forEachHandle { h -> if (h.isValid) l += idOf(h) } } }
        val values = rootValues(ids)
        rootsSaid.keys.retainAll(values.keys)
        val codec = fr.lillite.partage.bittorrent.social.FileRootCodec
        for ((root, v) in values) {
            val last = rootsSaid[root]
            val due = last == null || !last.value.contentEquals(v) ||
                now - last.at >= (if (last.ok) REVIEW_VUZE_MS else MUTABLE_RETRY_MS)
            if (!due && !force) continue
            val took = runCatching { vuze.putValue(codec.dhtKey(Bep44.unhex(root)!!), v) }.getOrDefault(0)
            rootsSaid[root] = RootSaid(now, v, took > 0)
        }
    }

    /**
     * LF-17: the value to say under each root (hex). The DHT Vuze keeps one value per sender and
     * key: when two torrents of the list hold the same file, the biggest torrent is said.
     */
    internal fun rootValues(ids: Set<String>): Map<String, ByteArray> {
        val best = HashMap<String, Pair<Long, ByteArray>>()
        for (id in ids) {
            val ih = runCatching { publishable(id) }.getOrNull() ?: continue
            val about = withHandle(id) { h -> (h.torrentFile()?.name() ?: nameOf(h, id)) to (h.torrentFile()?.totalSize() ?: 0L) } ?: continue
            val value by lazy { fr.lillite.partage.bittorrent.social.FileRootCodec.encode(ih, about.second, about.first) }
            for (root in bigRoots(id)) {
                if ((best[root]?.first ?: -1L) < about.second) best[root] = about.second to value
            }
        }
        return best.mapValues { it.value.second }
    }

    /**
     * LF-17: the stars of the LF-13 reviews of each of [matches] (at most [max], the first ones),
     * read in the DHT Vuze side by side. Nothing is asked when [targetId] itself may not go out
     * (reading would show interest in it), nor for a history line, a torrent of the list that may
     * not go out, or any hash known to be one of those.
     */
    suspend fun similarReviews(targetId: String, matches: List<SimilarTorrents.Match>, max: Int = 20): List<SimilarTorrents.Match> = withContext(Dispatchers.IO) {
        val vuze = vuzeService?.invoke() ?: return@withContext matches
        val closed = closedHashes()
        // the starting torrent itself must be one that may go out: reading would show interest in it
        val target = synchronized(sessionLock) { handle(targetId)?.let { h -> listOfNotNull(idOf(h), h.swig().info_hashes().takeIf { it.has_v1() }?.getV1()?.to_hex()) } }
        if (target == null || target.any { it.lowercase() in closed }) return@withContext matches
        val asked = matches.asSequence().filter { m ->
            val h = m.facts.v1Hash?.lowercase()
            h != null && h.length == 40 && h !in closed && m.facts.where != SIMILAR_HISTORY &&
                (m.facts.where != SIMILAR_LIST || runCatching { publishable(m.facts.id) }.isSuccess)
        }.take(max).toList()
        val codec = fr.lillite.partage.bittorrent.social.ReviewCodec
        val verify = { sig: ByteArray, msg: ByteArray, pk: ByteArray -> org.libtorrent4j.Ed25519.verify(sig, msg, pk) }
        val unwanted = unwantedWords()
        val stars = kotlinx.coroutines.coroutineScope {
            asked.map { m ->
                async {
                    val hex = m.facts.v1Hash!!.lowercase()
                    val ih = Bep44.unhex(hex) ?: return@async hex to emptyList<Int>()
                    similarLookups.incrementAndGet()
                    // each lookup has its own limit: one slow torrent never throws away the others' stars
                    val records = kotlinx.coroutines.withTimeoutOrNull(ROOTS_LOOKUP_MS) { kotlinx.coroutines.runInterruptible { vuze.valuesOf(codec.dhtKey(ih)) } }.orEmpty()
                    val kept = codec.keep(records.mapNotNull { codec.decode(ih, it, verify) }) { fr.lillite.partage.core.chat.SpamWords.unwanted(it, unwanted, links = true) }
                    hex to kept.map { it.stars }
                }
            }.awaitAll().toMap()
        }
        SimilarTorrents.withReviews(matches, stars)
    }

    private fun factsOf(h: TorrentHandle, where: String): SimilarTorrents.Facts? {
        if (!h.isValid) return null
        val id = idOf(h)
        val hashes = h.swig().info_hashes()
        val ti = h.torrentFile()
        val files = ArrayList<Pair<String, Long>>()
        val roots = HashSet<String>()
        if (ti != null) {
            val fs = ti.files()
            val raw = fs.swig()
            for (i in 0 until fs.numFiles()) {
                if (fs.padFileAt(i)) continue
                files += fs.filePath(i) to fs.fileSize(i)
                if (hashes.has_v2()) raw.root(i).takeIf { !it.is_all_zeros() }?.let { roots += it.to_hex() }
            }
        }
        return SimilarTorrents.Facts(
            id = id,
            name = ti?.name()?.takeIf { it.isNotBlank() } ?: nameOf(h, id),
            v1Hash = if (hashes.has_v1()) hashes.getV1().to_hex() else null,
            v2Hash = if (hashes.has_v2()) hashes.getV2().to_hex() else null,
            files = files,
            fileRoots = roots,
            size = ti?.totalSize() ?: 0,
            where = where,
        )
    }

    // ---- Lot 3b : trackers, débits, planification, sécurité (LD-1 à LD-38) ----

    /** LD-14 to LD-18: the state of the phone, given by the app at each change. */
    @Volatile private var phone = NetworkLimits.Now(wifi = true, mobile = false, roaming = false, charging = true, inCall = false)

    /** LD-30: interfaces up now (names and addresses), given by the app; null = not known yet. */
    @Volatile private var interfacesUp: Set<String>? = null

    /** The automation paused the session (only then does it resume it). */
    @Volatile private var autoPaused = false

    private val _automation = MutableStateFlow(AutomationState())

    /** What the automation does now: limits and why, pause, VPN, forwarded port, block lists. */
    val automation: StateFlow<AutomationState> = _automation

    /** LD-14 to LD-18: the app tells the phone state (network, roaming, charger, call, quota). */
    fun setPhoneState(now: NetworkLimits.Now) {
        if (now == phone) return
        phone = now
        scope.launch { synchronized(sessionLock) { if (session.isRunning) automationStep() } }
    }

    /** LD-30: the app tells which interfaces are up (names, and their addresses). */
    fun setInterfaces(up: Set<String>) {
        followVpn()
        if (up == interfacesUp) return
        interfacesUp = up
        scope.launch { synchronized(sessionLock) { if (session.isRunning) automationStep() } }
    }

    /** The general limits once the automation is applied (bytes/s, 0 = none; 1 = nothing moves). */
    private fun automationLimits(down: Int, up: Int): Pair<Int, Int> {
        val a = settings.automation
        val d = a.network.decide(phone, down, up)
        var dl = d.download
        var ul = d.upload
        when (a.grid.now(java.time.LocalDateTime.now())) {
            GridAction.REDUCED -> {
                dl = RateShare.combine(dl.toLong(), a.grid.reducedDownload.toLong()).toInt()
                ul = RateShare.combine(ul.toLong(), a.grid.reducedUpload.toLong()).toInt()
            }
            GridAction.UPLOAD_ONLY -> dl = 1
            GridAction.DOWNLOAD_ONLY -> ul = 1
            else -> Unit
        }
        if (d.noUpload) ul = 1
        return dl to ul
    }

    /** Why everything must be paused now (empty = nothing). */
    private fun pauseReasons(): List<String> {
        val a = settings.automation
        val out = ArrayList<String>()
        val d = a.network.decide(phone, 0, 0)
        if (d.pause) out += d.reason
        if (a.grid.now(java.time.LocalDateTime.now()) == GridAction.PAUSE) out += "Planificateur de la semaine"
        if (vpnState() == VpnGuard.State.DOWN) out += "Interface réseau choisie absente (VPN coupé ?)"
        return out
    }

    private fun vpnState(): VpnGuard.State {
        val up = interfacesUp ?: return VpnGuard.State.OFF
        return VpnGuard.state(settings.automation.vpnKillSwitch, settings.networkInterface, up)
    }

    private var lastAutoLimits: Pair<Int, Int>? = null

    /** Every 5 s and at each change: pause, limits, shares of each torrent. Under [sessionLock]. */
    private fun automationStep() {
        if (silent) return
        val reasons = pauseReasons()
        if (reasons.isNotEmpty() && !session.isPaused) {
            // VP-4: the chosen interface is gone: a quiet pause
            val quiet = vpnState() == VpnGuard.State.DOWN
            if (quiet) session.applySettings(SettingsPack().setInteger(settings_pack.int_types.stop_tracker_timeout.swigValue(), 0))
            session.pause()
            if (quiet) session.applySettings(SettingsPack().setInteger(settings_pack.int_types.stop_tracker_timeout.swigValue(), settings.stopTrackerTimeout.coerceIn(0, 60)))
            anonymous.pause()
            autoPaused = true
            Journal.i(TAG, "Tout en pause : ${reasons.joinToString(", ")}")
        } else if (reasons.isEmpty() && autoPaused) {
            autoPaused = false
            if (session.isPaused) session.resume()
            anonymous.resume()
            Journal.i(TAG, "Reprise : plus de raison de pause automatique")
        }
        val limits = automationLimits(0, 0)
        if (limits != lastAutoLimits) {
            lastAutoLimits = limits
            session.applySettings(effectivePack())
        }
        runCatching { shareRates() }
        val reason = settings.automation.network.decide(phone, 0, 0).reason
        _automation.update { it.copy(
            reason = reason, grid = settings.automation.grid.now(java.time.LocalDateTime.now()),
            vpn = vpnState(), pausedBy = reasons,
        ) }
    }

    /** The limit each torrent chose for itself (LD-8: kept apart from the shares). */
    private val ownLimits = ConcurrentHashMap<String, Pair<Int, Int>>()

    /** Torrents whose limits the shares set, to give them back their own when shares stop. */
    private val shared = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * LD-8 to LD-10: per-torrent limits from priorities (against the general limit) and from the
     * groups (against each group's limit). Nothing is touched while every torrent is « Normale »
     * and no group exists.
     */
    private fun shareRates() {
        val a = settings.automation
        val list = _torrents.value
        val anyPriority = list.any { meta[it.id].priority != BandwidthPriority.NORMAL }
        if (!anyPriority && a.rateGroups.isEmpty()) {
            // after a restart, limits saved while shares were set are given back once
            if (shared.isNotEmpty() || !ownChecked) applyShares(emptyMap(), emptyMap())
            ownChecked = true
            return
        }
        val (down, upl) = shares(list, anyPriority)
        applyShares(down, upl)
    }

    /** LD-8 to LD-10: the limit of each torrent from the priorities and the groups (download, upload). */
    private fun shares(list: List<BtTorrent>, anyPriority: Boolean): Pair<Map<String, Long>, Map<String, Long>> {
        val (gDown, gUp) = automationLimits(settings.downloadLimit, settings.uploadLimit)
        val active = list.filter { it.state == TransferState.DOWNLOADING || it.state == TransferState.SEEDING || it.state == TransferState.STALLED }
        fun demands(sel: List<BtTorrent>, up: Boolean) = sel.map { t ->
            RateShare.Demand(t.id, meta[t.id].priority.weight, if (up) t.upRate else t.downRate)
        }
        val down = HashMap<String, Long>()
        val upl = HashMap<String, Long>()
        if (anyPriority) {
            RateShare.share(gDown.toLong(), demands(active, false)).forEach { (k, v) -> down[k] = v }
            RateShare.share(gUp.toLong(), demands(active, true)).forEach { (k, v) -> upl[k] = v }
        }
        for (g in settings.automation.rateGroups) {
            val members = active.filter { g.contains(it.id, it.category, it.tags) }
            RateShare.share(g.downloadLimit.toLong(), demands(members, false)).forEach { (k, v) -> down[k] = RateShare.combine(down[k] ?: 0, v) }
            RateShare.share(g.uploadLimit.toLong(), demands(members, true)).forEach { (k, v) -> upl[k] = RateShare.combine(upl[k] ?: 0, v) }
        }
        return down to upl
    }

    /** Sets the shares; a torrent without one gets its own limits back. */
    private fun applyShares(down: Map<String, Long>, upl: Map<String, Long>) {
        forEachHandle { h ->
            val id = idOf(h)
            // own limits kept in the meta: after a restart the handle holds the last share, not them
            val own = ownLimits.getOrPut(id) {
                meta[id].takeIf { it.ownDownload >= 0 }?.let { it.ownDownload to it.ownUpload } ?: (h.getDownloadLimit() to h.getUploadLimit())
            }
            if (id !in down && id !in upl) {
                if (shared.remove(id) || meta[id].ownDownload >= 0) {
                    h.setDownloadLimit(own.first); h.setUploadLimit(own.second)
                    meta.update(id) { it.copy(ownDownload = -1, ownUpload = -1) }
                }
                return@forEachHandle
            }
            // -1 (no limit in libtorrent) is kept as 0, the same « no limit », so that -1 still means « not saved »
            if (shared.add(id)) meta.update(id) { it.copy(ownDownload = own.first.coerceAtLeast(0), ownUpload = own.second.coerceAtLeast(0)) }
            h.setDownloadLimit(RateShare.combine(own.first.toLong(), down[id] ?: 0).toInt())
            h.setUploadLimit(RateShare.combine(own.second.toLong(), upl[id] ?: 0).toInt())
        }
    }

    @Volatile private var ownChecked = false

    /** LD-8: the own limits of [id] while a share is set on it, null = no share. */
    private fun ownOf(id: String): Pair<Int, Int>? = if (id in shared) ownLimits[id] else null

    /** LD-8: the share of the bandwidth of [id]. */
    fun setPriority(id: String, p: BandwidthPriority) {
        meta.update(id) { it.copy(priority = p) }
        scope.launch { synchronized(sessionLock) { if (session.isRunning) runCatching { shareRates() } } }
    }

    // LD-1, LD-2: tracker health and counts

    private val healthCache = ConcurrentHashMap<String, TrackerHealth>()

    /** Time of the last answer of each tracker (url to ms), for the trackers tab. */
    private val lastReplies = ConcurrentHashMap<String, Long>()

    /** LD-1: how the trackers of each torrent are doing (read every 30 s with the hosts). */
    fun trackerHealth(): Map<String, TrackerHealth> = healthCache.toMap()

    private fun healthOf(h: TorrentHandle): TrackerHealth = TrackerHealth.of(
        h.trackers().map { t ->
            val ihs = t.endpoints().flatMap { e -> listOfNotNull(runCatching { e.infohashV1() }.getOrNull(), runCatching { e.infohashV2() }.getOrNull()) }
            TrackerRow(
                url = t.url(), tier = t.tier(), working = ihs.any { it.isWorking }, updating = ihs.any { it.updating() },
                message = ihs.map { it.message() }.firstOrNull { it.isNotBlank() }.orEmpty(),
                fails = ihs.maxOfOrNull { it.fails().toInt() } ?: 0, nextAnnounceIn = null,
            )
        },
    )

    /** LD-2: the counts of one tracker of a torrent from the slots of its endpoints. */
    private fun countsOf(t: org.libtorrent4j.AnnounceEntry): TrackerCounts? = TrackerCounts.of(
        t.endpoints().flatMap { e -> listOfNotNull(runCatching { e.infohashV1() }.getOrNull(), runCatching { e.infohashV2() }.getOrNull()) }
            .map { TrackerCounts(it.swig().getScrape_complete(), it.swig().getScrape_incomplete(), it.swig().getScrape_downloaded()) },
    )

    /** LD-2: asks every tracker of [id] for its counts now (BEP 48 scrape). */
    fun scrape(id: String) { withHandle(id) { it.swig().scrape_tracker() } }

    /**
     * LD-3: replaces [from] (a whole address, or a host) by [to] in every torrent. A private torrent
     * is changed only when [from] is one of its own addresses (passkey or address change of its
     * tracker). [dryRun]: only counts. Returns the number of torrents changed (or that would be).
     */
    fun replaceTracker(from: String, to: String, dryRun: Boolean = false): Int = synchronized(sessionLock) {
        if (!session.isRunning) return 0
        var n = 0
        forEachHandle { h ->
            val entries = h.trackers()
            val urls = entries.map { it.url() }
            if (!TrackerReplace.mayTouch(isPrivate(h), urls, from)) return@forEachHandle
            val next = TrackerReplace.apply(urls, from, to) ?: return@forEachHandle
            n++
            if (dryRun) return@forEachHandle
            val tiers = entries.associate { it.url() to it.tier() }
            val v = org.libtorrent4j.swig.announce_entry_vector()
            next.forEachIndexed { i, u ->
                val old = urls.getOrNull(i)
                v.add(AnnounceEntry(u).also { it.tier((tiers[u] ?: tiers[old] ?: 0).toShort()) }.swig())
            }
            h.swig().replace_trackers(v)
            h.forceReannounce()
            torrentLog.add(idOf(h), "Tracker remplacé : ${Journal.redact(from)} → ${Journal.redact(to)}")
        }
        if (!dryRun && n > 0) Journal.i(TAG, "Tracker remplacé dans $n torrent(s)")
        n
    }

    /** LD-5: the trackers the app added that the catalogue now refuses are taken off (never the torrent's own). */
    private fun pruneDeadTrackers() {
        if (!settings.automation.pruneDeadTrackers) return
        forEachHandle { h ->
            if (isPrivate(h)) return@forEachHandle
            val id = idOf(h)
            val current = h.trackers().map { it.url() }
            val added = publicTrackers.addedTo(id)
            // the torrent's own: every tracker the app did not add
            val own = current.filter { it !in added }
            val dead = TrackerPrune.dead(added.intersect(current.toSet()), own) { url -> publicTrackers.isRefused(url) }
            for (u in dead) {
                h.removeTracker(u)
                torrentLog.add(id, "Tracker mort retiré (refusé par le catalogue du jour) : ${Journal.redact(u)}")
            }
            if (dead.isNotEmpty()) publicTrackers.removedFrom(id, dead)
        }
    }

    /** LD-7: a tracker message says the torrent is replaced. */
    private fun checkSuperseded(h: TorrentHandle, message: String) {
        if (!settings.automation.supersededWarnings || message.isBlank() || !Superseded.byTracker(message)) return
        val id = idOf(h)
        if (meta[id].superseded.isNotEmpty()) return
        markSuperseded(id, "Le tracker dit : ${Journal.redact(message).take(200)}")
    }

    /** LD-7: [id] seems replaced by a newer version ([why]: tracker message or feed item). */
    fun markSuperseded(id: String, why: String) {
        meta.update(id) { it.copy(superseded = why) }
        torrentLog.add(id, "Remplacé par une nouvelle version ? $why")
        Journal.i(TAG, "$id : peut-être remplacé par une nouvelle version")
        onSuperseded(id, why)
    }

    /** LD-7: [markSuperseded] once only (a feed is read again every few minutes). */
    fun markSupersededOnce(id: String, why: String) {
        if (meta[id].superseded.isEmpty() && _torrents.value.any { it.id == id }) markSuperseded(id, why)
    }

    /** LD-7: the warning is put away (the user checked). */
    fun clearSuperseded(id: String) = meta.update(id) { it.copy(superseded = "") }

    /** LD-7: why [id] seems replaced, empty = it does not. */
    fun supersededOf(id: String): String = meta[id].superseded

    /** LD-8: the share of the bandwidth of [id]. */
    fun priorityOf(id: String): BandwidthPriority = meta[id].priority

    /** LD-7: the app shows a notification. */
    @Volatile var onSuperseded: (String, String) -> Unit = { _, _ -> }

    // LD-11: µTP limits

    @Volatile private var utpClass = -1

    /** LD-11: a peer class of its own for µTP connections, with its limits (global limits still apply). */
    private fun applyUtpClass() = runCatching {
        val a = settings.automation
        if (utpClass < 0 && (a.utpDownloadLimit > 0 || a.utpUploadLimit > 0)) {
            utpClass = session.swig().create_peer_class_ex("µTP")
            val tf = session.swig().get_peer_class_type_filter()
            tf.add_ex(org.libtorrent4j.swig.peer_class_type_filter.socket_type_t.utp_socket, utpClass)
            tf.add_ex(org.libtorrent4j.swig.peer_class_type_filter.socket_type_t.ssl_utp_socket, utpClass)
            session.swig().set_peer_class_type_filter(tf)
        }
        if (utpClass < 0) return@runCatching
        val info = session.swig().get_peer_class_ex(utpClass)
        info.upload_limit = a.utpUploadLimit
        info.download_limit = a.utpDownloadLimit
        info.label = "µTP"
        session.swig().set_peer_class_ex(utpClass, info)
    }

    /** LD-11, for the tests: the limits of the µTP class (download, upload), null = no class. */
    internal fun utpClassLimits(): Pair<Int, Int>? = synchronized(sessionLock) {
        if (utpClass < 0 || !session.isRunning) return null
        val info = session.swig().get_peer_class_ex(utpClass)
        info.download_limit to info.upload_limit
    }

    /** LD-8, for the tests: the limits set on the handle of [id] now (download, upload). */
    internal fun handleLimits(id: String): Pair<Int, Int>? = withHandle(id) { it.getDownloadLimit() to it.getUploadLimit() }

    /** LD-14, for the tests: what the session applies now (download limit, upload limit, unchoke slots). */
    internal fun sessionRateLimits(): Triple<Int, Int, Int> = synchronized(sessionLock) {
        val p = session.swig().get_settings()
        val t = org.libtorrent4j.swig.settings_pack.int_types.download_rate_limit
        Triple(
            p.get_int(t.swigValue()),
            p.get_int(org.libtorrent4j.swig.settings_pack.int_types.upload_rate_limit.swigValue()),
            p.get_int(org.libtorrent4j.swig.settings_pack.int_types.unchoke_slots_limit.swigValue()),
        )
    }

    // LD-20 to LD-23: automation of the torrents

    private var stallWatch = StallWatch(0)

    /** LD-21: rare seeds taken out of the queue (auto-management) to keep sharing them. */
    private val smartForced = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Once a minute: stalled downloads, rare seeds. */
    private fun automationMinute() {
        val a = settings.automation
        val list = _torrents.value
        if (a.stallMinutes > 0) {
            if (stallWatch.minutesSet != a.stallMinutes) stallWatch = StallWatch(a.stallMinutes)
            val now = System.currentTimeMillis()
            for (t in list) {
                when (stallWatch.look(t, now)) {
                    StallWatch.Act.REANNOUNCE -> withHandle(t.id) { h ->
                        h.forceReannounce(); h.forceDHTAnnounce(); torrentLog.add(t.id, "Aucun pair depuis ${a.stallMinutes} min : nouvelle annonce")
                    }

                    StallWatch.Act.RESTART -> withHandle(t.id) { h ->
                        h.pause(); h.resume(); torrentLog.add(t.id, "Toujours aucun pair : pause et reprise")
                    }

                    StallWatch.Act.NOTHING -> Unit
                }
            }
            stallWatch.forget(list.map { it.id }.toSet())
        }
        smartSeed(list)
        runCatching { recheckCountryBase() }
    }

    /**
     * LD-21: libtorrent already ranks seeds by rarity in its queue; on top of that, up to three
     * seeds that nobody else seeds while peers wait are kept active even when the queue is full.
     */
    private fun smartSeed(list: List<BtTorrent>) {
        // after a restart, the seeds taken out of the queue before are known again
        if (!smartLoaded) { smartForced += meta.idsWhere { it.smartForced }; smartLoaded = true }
        val want = if (!settings.automation.smartSeeding || !settings.queueing) emptySet() else
            SmartSeeding.order(list.filter { it.totalSeedsInSwarm <= 1 && it.totalPeersInSwarm > 0 && !it.isPrivate }).take(3).toSet()
        for (id in smartForced.toList() - want) {
            smartForced.remove(id)
            meta.update(id) { it.copy(smartForced = false) }
            withHandle(id) { h ->
                // a torrent the user paused meanwhile stays paused, outside the queue
                if (!h.status().flags().and_(TorrentFlags.PAUSED).non_zero()) h.setFlags(TorrentFlags.AUTO_MANAGED)
            }
        }
        for (id in want - smartForced) {
            val t = list.firstOrNull { it.id == id } ?: continue
            if (!t.autoManaged || t.state == TransferState.FINISHED) continue
            withHandle(id) { h ->
                h.unsetFlags(TorrentFlags.AUTO_MANAGED); h.resume(); smartForced += id
                meta.update(id) { it.copy(smartForced = true) }
                torrentLog.add(id, "Partage intelligent : seule source de cet essaim, gardé actif")
            }
        }
    }

    @Volatile private var smartLoaded = false

    /** Every 10 minutes: removal by ratio, age or space (LD-20), recheck (LD-23). */
    private fun automationTenMinutes() {
        val a = settings.automation
        val now = System.currentTimeMillis()
        for ((t, why) in a.autoRemove.pick(_torrents.value, now, freeSpace()) { allReceivedHere(it.id) }) {
            if (t.id in ending || t.id in moving) continue // its files are being copied
            Journal.i(TAG, "Retrait automatique de ${t.id} : $why")
            removeLocked(t.id, a.autoRemove.withFiles)
        }
        val checking = _torrents.value.any { it.state == TransferState.CHECKING }
        val complete = _torrents.value.filter { it.progress >= 1f }.map { it.id }
        RecheckPlan.next(complete, complete.associateWith { meta[it].lastRecheck }, a.recheckDays, now, phone.charging, checking)?.let { id ->
            meta.update(id) { it.copy(lastRecheck = now) }
            withHandle(id) { it.swig().force_recheck() }
            torrentLog.add(id, "Revérification périodique (tous les ${a.recheckDays} j)")
        }
    }

    /** LD-20: what the automatic removal would take now, for the preview. */
    fun autoRemovePreview(rule: AutoRemove): List<Pair<String, String>> =
        rule.copy(enabled = true).pick(_torrents.value, System.currentTimeMillis(), freeSpace()) { allReceivedHere(it.id) }.map { (t, why) -> t.name to why }

    // LD-26 to LD-29: peers and addresses kept out

    private val peerSeen = ConcurrentHashMap<String, LeechRule.Seen>()

    /** LD-26, LD-27: peers that only take, and clients banned by name: 3 hours off. */
    private fun checkLeechers() {
        val a = settings.automation
        val rules = ClientBans.compile(a.clientBans)
        if (!a.leechBan && rules.isEmpty()) { peerSeen.clear(); return }
        val seenNow = HashSet<String>()
        var changed = false
        forEachHandle { h ->
            val size = h.status().total()
            for (p in h.peerInfo()) {
                if (p.connectionType() != org.libtorrent4j.PeerInfo.ConnectionType.STANDARD_BITTORRENT) continue
                val ip = hostOf(p.ip())
                // one entry per endpoint: several peers behind one address are judged apart
                val key = idOf(h) + "|" + p.ip()
                seenNow += key
                val cur = LeechRule.Seen(p.client().orEmpty(), p.progress(), p.totalDownload(), p.totalUpload())
                val why = when {
                    ClientBans.banned(cur.client, rules) && cur.gaveUs == 0L -> Texts.get("bt.temporaryBans.listePersonnelle")
                    a.leechBan -> LeechRule.judge(cur, peerSeen[key], size)?.label
                    else -> null
                }
                peerSeen[key] = cur
                if (why != null && tempBans.add(ip, why)) {
                    changed = true
                    Journal.i(TAG, "Pair $ip banni 3 h : $why (${cur.client})")
                }
            }
        }
        peerSeen.keys.retainAll(seenNow)
        if (changed) applyIpFilter()
    }

    /** LD-28: address ranges of countries, given by the app (its GeoIP base); null = no base. */
    @Volatile var countryRanges: ((Set<String>) -> List<IpRange>)? = null

    /** LD-28: every country code of the app's GeoIP base. */
    @Volatile var knownCountries: () -> Set<String> = { emptySet() }

    @Volatile private var countryBlocked: List<IpRange> = emptyList()

    @Volatile private var blocklist: List<IpRange> = emptyList()

    private val blocklistFile get() = File(dataDir, "listes-blocage.p2p")

    /** LD-28, LD-29: ranges added to the IP filter on top of the existing ones. */
    private fun automationRanges(): List<IpRange> {
        val cf = settings.automation.countryFilter
        // the ranges of countries are worked out again only when the filter or the GeoIP base changes
        val known = if (cf.mode == CountryFilter.Mode.OFF) emptySet() else knownCountries()
        val key = Triple(cf, known.size, countryRanges != null)
        if (key != countryKey) {
            countryBlocked = if (cf.mode == CountryFilter.Mode.OFF) emptyList() else countryRanges?.invoke(cf.blocked(known)).orEmpty()
            countryKey = key
        }
        if (blocklist.isEmpty() && blocklistFile.isFile && settings.automation.blocklistUrls.isNotEmpty()) {
            blocklist = runCatching { IpFilterParser.parse(blocklistFile.readText()) }.getOrDefault(emptyList())
        }
        val lists = if (settings.automation.blocklistUrls.isEmpty()) emptyList() else blocklist
        _automation.update { it.copy(blocklistRanges = lists.size, countryRanges = countryBlocked.size) }
        return countryBlocked + lists
    }

    @Volatile private var blocklistsAt = 0L

    /** No automatic try before then: a site that answered without a list is left alone for a while. */
    @Volatile private var blocklistsNotBefore = 0L

    @Volatile private var countryKey: Triple<CountryFilter, Int, Boolean>? = null

    /** LD-28: the GeoIP base came (or changed) after the filter was set: the filter is applied again. */
    private fun recheckCountryBase() {
        val cf = settings.automation.countryFilter
        if (cf.mode == CountryFilter.Mode.OFF) return
        val k = countryKey ?: return
        if (k.second != knownCountries().size || k.third != (countryRanges != null)) applyIpFilter()
    }

    /** LD-29: downloads every block list, merges them, keeps the result (in the tracker loop, off the session lock). */
    private fun refreshBlocklists(force: Boolean = false) {
        val asked = settings.automation.blocklistUrls
        val urls = asked.filter { it.startsWith("https://") }
        if (urls.isEmpty()) return
        val every = settings.automation.blocklistRefreshHours.coerceIn(1, 24 * 30) * 3_600_000L
        val now = System.currentTimeMillis()
        val fresh = blocklistFile.isFile && now - blocklistsAt < every
        if (!force && (fresh || now < blocklistsNotBefore)) return
        val failures = ArrayList<Throwable>()
        val got = urls.mapNotNull { u ->
            // a page that is no list (quota reached, sign-in asked) counts as a failure, not as an empty list
            runCatching { IpFilterParser.parse(downloadList(u)).also { require(it.isNotEmpty()) { "aucune adresse" } } }
                .onSuccess { Journal.i(TAG, "Liste de blocage : ${it.size} plages") }
                .onFailure {
                    failures += it
                    Journal.w(TAG, "Liste de blocage illisible : ${it.message}")
                }.getOrNull()
        }
        synchronized(sessionLock) {
            // the addresses were changed meanwhile: these lists are no longer the user's, the next round fetches the new ones
            if (asked != settings.automation.blocklistUrls) return
            blocklistsNotBefore = now + Blocklists.pauseAfter(failures, some = got.isNotEmpty(), every)
            if (got.isEmpty()) return
            val merged = Blocklists.refreshed(blocklist, got, complete = failures.isEmpty())
            blocklist = merged
            if (failures.isEmpty()) blocklistsAt = now
            runCatching { blocklistFile.writeTextAtomically(merged.joinToString("\n") { "${it.first.hostAddress} - ${it.last.hostAddress}" }) }
        }
        reapplyIpFilter()
    }

    /** LD-29: downloads every block list now. */
    suspend fun refreshBlocklistsNow() = withContext(Dispatchers.IO) { refreshBlocklists(force = true) }

    /** One block list, HTTPS, gzip accepted, 64 MiB at most, through the BitTorrent proxy when one is set. */
    private fun downloadList(url: String): String {
        val proxy = settings.sideProxy() ?: error("proxy avec identifiant : liste non téléchargée")
        val c = NetGuard.open(URI(url).toURL(), proxy)
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "PartageP2P")
        try {
            require(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            val raw = c.inputStream.use { it.readUpTo(64 * 1024 * 1024 + 1) }
            require(raw.size <= 64 * 1024 * 1024) { "liste trop grosse" }
            val gz = raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()
            return (if (gz) java.util.zip.GZIPInputStream(raw.inputStream()).use { it.readUpTo(256 * 1024 * 1024) } else raw).toString(Charsets.UTF_8)
        } finally { c.disconnect() }
    }

    // LD-31: port forwarded by the VPN

    @Volatile private var natPmpRenewAt = 0L

    /** LD-31: the forwarding was turned off: back to the port of the settings. */
    private fun vpnPortOff() {
        if (_automation.value.forwardedPort <= 0) return
        _automation.update { it.copy(forwardedPort = 0, forwardError = "") }
        synchronized(sessionLock) {
            // the « 0 » setting: our kept port again, never the VPN's (ticket #257)
            val back = if (settings.listenPort != 0) settings.listenPort else if (portIsOurs()) startPort() else sessionPort
            if (session.isRunning && sessionPort != back) {
                sessionPort = back
                session.applySettings(effectivePack())
            }
        }
    }

    /** LD-31: NAT-PMP to the VPN gateway, or the port typed for another VPN; the session listens on it. */
    private fun vpnPort() {
        val a = settings.automation
        val port = when {
            a.vpnForwardedPort in 1..65535 -> a.vpnForwardedPort
            a.vpnNatPmp && a.vpnGateway.isNotBlank() -> {
                if (System.currentTimeMillis() < natPmpRenewAt) return
                val tcp = NatPmp.map(a.vpnGateway, udp = false, internal = 1, external = 0, lifetime = 60)
                val udp = NatPmp.map(a.vpnGateway, udp = true, internal = 1, external = 0, lifetime = 60)
                val m = tcp.getOrNull()
                if (m == null) {
                    _automation.update { it.copy(forwardError = tcp.exceptionOrNull()?.message.orEmpty()) }
                    natPmpRenewAt = System.currentTimeMillis() + 30_000
                    return
                }
                natPmpRenewAt = System.currentTimeMillis() + NatPmp.renewIn(m.lifetime) * 1000L
                val u = udp.getOrNull()
                if (u == null) Journal.w(TAG, "NAT-PMP : port UDP refusé par la passerelle")
                else if (u.external != m.external) Journal.w(TAG, "NAT-PMP : ports TCP ${m.external} et UDP ${u.external} différents ; µTP et DHT n'entrent pas par ce port")
                m.external
            }
            else -> { vpnPortOff(); return }
        }
        _automation.update { it.copy(forwardedPort = port, forwardError = "") }
        synchronized(sessionLock) {
            if (!session.isRunning || port == sessionPort) return
            sessionPort = port
            session.applySettings(effectivePack())
            Journal.i(TAG, "Port ouvert par le VPN : $port, la session écoute dessus")
        }
    }

    @Volatile private var automationStarted = false

    /** LD-29, LD-31: block lists and the VPN port, off the session lock (network requests). */
    private suspend fun automationLoop() {
        var n = 0
        while (scope.isActive) {
            if (session.isRunning) {
                runCatching { vpnPort() }
                if (n % 60 == 10) runCatching { refreshBlocklists() }
            }
            n++
            delay(5_000)
        }
    }
}

private const val TAG = "BitTorrent"

/** Some storages date a file to 2 s. */
private const val FILE_CLOCK_MS = 2_000L

/** RS-43: libtorrent's reading of a Flux entry's metadata gives up after this many seconds. */
private const val FEED_METADATA_S = 20

/** RS-26: a DHT scrape for a search result gives up sooner than one for the index (the page waits). */
private const val SEARCH_DHT_SCRAPE_MS = 6_000L

/** RS-26, RS-27: our own UDP scrape leaves straight from the phone: never with a proxy, a chosen interface or anonymous mode. */
internal fun countRouteAllowed(s: BtSettings): Boolean =
    s.proxyType == ProxyType.NONE && s.networkInterface.isBlank() && !s.anonymousMode

/** LC-8: states of a torrent that still wants data. */
private val STOPPED = setOf(TransferState.PAUSED, TransferState.FINISHED)
private val WANTING = setOf(
    fr.lillite.partage.core.TransferState.DOWNLOADING, fr.lillite.partage.core.TransferState.STALLED,
    fr.lillite.partage.core.TransferState.QUEUED, fr.lillite.partage.core.TransferState.METADATA,
)

/** BD-13: torrents whose peers are looked at in one pass (every 10 s). */
private const val FINDS_TORRENTS = 30

/** LC-14: the largest .torrent taken from a magnet's « xs= » link. */
private const val EXACT_SOURCE_MAX = 10 * 1024 * 1024

/** LF-10: how often the loop looks for links due, and how long a DHT reading may take. */
private const val MUTABLE_PACE_MS = 60_000L
private const val MUTABLE_TIMEOUT_S = 20
private const val MUTABLE_REPUBLISH_MS = 60 * 60_000L

/** Time before a put that did not go out (review, list) is tried again. */
private const val MUTABLE_RETRY_MS = 15 * 60_000L

/** LF-17: the DHT Vuze lookups of the « Semblables » (roots, then stars) take this long at most. */
private const val ROOTS_LOOKUP_MS = 20_000L

/** LF-17: values kept per file root read in the DHT Vuze (anyone may write there). */
private const val ROOT_VALUES_KEPT = 20

/** LF-15: bytes read for swarm merging at most a pass (one pass a minute). */
private const val MERGE_BUDGET = 64L shl 20

/** LF-15: the longest a piece given may stay unchecked before the pair is judged false. */
private const val MERGE_SETTLE_MAX_MS = 2 * 60_000L

/** LF-15: time libtorrent is given to check the pieces of a pair before they are judged. */
private const val MERGE_SETTLE_MS = 10_000L

/** LF-13, LF-14: the purposes the user's keys are drawn for (each its own key). */
private const val REVIEW_PURPOSE = "partage-avis"
private const val DIRECTORY_PURPOSE = "partage-torrents"

/** LF-13: a review is put again in the DHT Vuze every 4 h (values kept 8 h there). */
private const val REVIEW_VUZE_MS = 4 * 3_600_000L

/** LF-13: members followed whose reviews are read at most, and the time each gets. */
private const val MAX_FRIENDS_READ = 20
private const val FRIEND_READ_S = 10

/** LF-16: candidates fetched at most per finished torrent searched. */
private const val CROSS_MAX_CANDIDATES = 10

/** LF-16: seconds a magnet candidate gets to find its metadata. */
private const val CROSS_METADATA_S = 60

/** LF-16: how often a candidate's check is looked at while it is awaited. */
private const val CROSS_POLL_MS = 500L

/** LF-16: one automatic search at most every 5 minutes, each finished torrent searched again after a week, an hour after a failure. */
private const val CROSS_PACE_MS = 5 * 60_000L
private const val CROSS_RESEARCH_MS = 7 * 24 * 3_600_000L
private const val CROSS_RETRY_MS = 3_600_000L

/** DG-59: how often a cross-seed search looks whether its torrent is still in the list. */
private const val CROSS_WATCH_MS = 1_000L

/** DG-58: libtorrent's error for a torrent that left the session while its alert was handled: nothing left to do for it. */
internal fun isGoneTorrent(e: Throwable): Boolean = "invalid torrent handle" in e.message.orEmpty()

/** LF-16: time a candidate's check gets: a minute, plus 20 MB/s of data. */
private fun crossCheckMs(size: Long): Long = 60_000L + size / 20_000L


/** Flags of a private torrent: no DHT, local discovery or PEX (and no hole punching, patch 0005). */
private val PRIVATE_FLAGS = TorrentFlags.DISABLE_DHT.or_(TorrentFlags.DISABLE_LSD).or_(TorrentFlags.DISABLE_PEX)

/** libtorrent's peer_info::utp_socket. */
private const val UTP_PEER = 1 shl 17

/** Whether a torrent runs, and in or out of the queue. */
private val RUN_FLAGS = TorrentFlags.PAUSED.or_(TorrentFlags.AUTO_MANAGED)

/** libtorrent's built-in peer classes (session_handle.hpp). */
private const val GLOBAL_PEER_CLASS = 0
private const val LOCAL_PEER_CLASS = 2

/** Local networks that libtorrent leaves out of the speed limits by default. */
private val LOCAL_RANGES = listOf(
    "10.0.0.0" to "10.255.255.255", "172.16.0.0" to "172.31.255.255", "192.168.0.0" to "192.168.255.255",
    "169.254.0.0" to "169.254.255.255", "127.0.0.0" to "127.255.255.255",
    "fc00::" to "fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff", "fe80::" to "febf:ffff:ffff:ffff:ffff:ffff:ffff:ffff", "::1" to "::1",
)

/**
 * RS-14: where the crawler starts: every address of each bootstrap host ("host:port" or
 * "[v6]:port"), IPv6 ones only when the phone has a global IPv6 address.
 */
internal fun bootstrapTargets(hosts: List<String>, v6: Boolean, resolve: (String) -> List<java.net.InetAddress>): List<Pair<String, Int>> =
    hosts.flatMap { hp ->
        val port = hp.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return@flatMap emptyList()
        val host = hp.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
        resolve(host).filter { v6 || it !is java.net.Inet6Address }.map { it.hostAddress.substringBefore('%') to port }
    }.distinct()

/**
 * Whether a DHT direct response holds an answer. A timed-out request gives a default node (type
 * none): dict_size() on it reads a null token table in native code and kills the process (SIGSEGV,
 * seen on the real DHT by the RS bench), so the type is checked first.
 */
internal fun isAnswer(n: org.libtorrent4j.swig.bdecode_node): Boolean =
    n.type() == org.libtorrent4j.swig.bdecode_node.type_t.dict_t && n.dict_size() > 0

/** Range « 0 = au hasard » draws from (dynamic ports, RFC 6335), CX-11. */
internal const val RANDOM_PORT_FIRST = 49152
internal const val RANDOM_PORT_LAST = 65535

/** errno « Address already in use » on Linux and Android. */
private const val EADDRINUSE = 98

/** Peers remembered as fast that are contacted first when a torrent comes back (CX-23). */
internal const val REMEMBERED_PEERS = 10

/** Nodes in the DHT table at which it is saved early, once per start (CX-17). */
internal const val DHT_EARLY_SAVE_NODES = 50

/** RS-38: routing table size whose time from the start is measured ([TorrentEngine.dhtHundredNodes]). */
const val DHT_HUNDRED_NODES = 100

/** BEP 51 samples asked per second by the DHT crawler, normally and on the charger (RS-13). */
internal const val CRAWL_RATE = 4
internal const val CRAWL_RATE_BOOSTED = 10

/** Metadata fetches (BEP 9) of the index at once, normally and on the charger (RS-9). */
internal const val META_WORKERS = 2
internal const val META_WORKERS_BOOSTED = 8

/** RS-51/RS-52: highest pace at full power (app on screen, or Wi-Fi on the charger). */
internal const val META_WORKERS_MAX = 64

/** Torrents waiting for their metadata (the most seen kept when full, RS-11). */
internal const val META_QUEUE_MAX = 5000

/** Nodes already asked, not taken again from other nodes' lists (about 33 min at 50 requests per second). */
private const val CRAWL_ASKED_MAX = 100_000
internal const val CRAWL_RATE_MAX = 50

/** RS-50: peers asked at once for one torrent's metadata, and at most per torrent. */
private const val FAST_PARALLEL = 3
private const val FAST_PEERS_TRIED = 9

/** RS-50: full DHT peer searches at once (about 20 questions each), so the crawler keeps its DHT share. */
private const val FULL_SEARCHES_MAX = 12

/** RS-80: hashes remembered as seen outside the DHT. */
private const val ELSEWHERE_MAX = 20_000

/** RS-57: trackers asked for their full scrape per round (every 6 h), torrents kept from each, bytes read at most. */
private const val FULL_SCRAPE_TRACKERS = 10

/** IP-1/IP-3: file lists of the I2P catalogue read at once each round, and how long each may take (I2P is slow to connect). */
private const val I2P_CATALOGUE_READS = 4
private const val I2P_CATALOGUE_READ_S = 120

/** A full scrape through I2P: the first answer can take a minute while the tunnels to the tracker are built. */
private const val I2P_CATALOGUE_HTTP_TIMEOUT_MS = 120_000
private const val FULL_SCRAPE_KEEP = 20_000
private const val FULL_SCRAPE_MAX_BYTES = 64L * 1024 * 1024
private const val FULL_SCRAPE_SCORE_MAX = 10
private const val SCRAPE_BACKLOG_MAX = 100_000
private const val FULL_SCRAPE_FIRST_DELAY_MS = 5 * 60_000L

/** RS-97: the name torrents-csv's torrents remember. */
const val TORRENTS_CSV_ORIGIN = "torrents-csv"

/** RS-99: where an import cut short starts again (in the engine's data folder). */
internal const val IMPORT_RESUME = "import-reprise.txt"

/** RS-111: the history of the imports of lists (in the engine's data folder). */
internal const val IMPORT_HISTORY = "import-historique.jsonl"

/** RS-103: what is known of the lists read by their address (in the engine's data folder). */
internal const val LIST_UPDATES = "listes-editions.json"

/** RS-101: where each Internet Archive collection's harvest stands (in the engine's data folder). */
internal const val ARCHIVE_STATE = "internet-archive-moisson.json"

/** RS-102: where the import of the user's own instance stands (in the engine's data folder). */
internal const val INSTANCE_STATE = "instance-import.json"

/** RS-104: the daily cap of the enrichment and what it brought. */
internal const val ENRICH_STATE = "enrichissement.json"

/** RS-104: a round every 5 minutes (20 000 a day: 27 rounds of 740). */
private const val ENRICH_EVERY_MS = 5 * 60_000L

/** RS-104: an imported name waits with the torrents sampled once (0), behind the popular ones of the full scrape. */
private const val ENRICH_SCORE = 0

/** RS-104: what the enrichment of imported torrents did. */
data class EnrichStatus(
    val askedToday: Int,
    val perDay: Int,
    val waiting: Int,
    val askedRecently: Int,
    val askedTotal: Long,
    val names: Long,
    val sourced: Long,
)

/** RS-108: the biggest .torrent file of a list fetched by its address. */
private const val TORRENT_FILE_MAX = 10 shl 20

/** RS-30: the torrents-csv data set (semicolon-separated, one torrent per line with at least one seeder). */
internal const val TORRENTS_CSV_URL = "https://codeberg.org/heretic/torrents-csv-data/raw/branch/main/torrents.csv"

/** Alerts too frequent for the debug log (DHT traffic of other nodes, cache flushes). */
private fun isNoisyAlert(a: Alert<*>): Boolean =
    a is org.libtorrent4j.alerts.DhtSampleInfohashesAlert || a is org.libtorrent4j.alerts.DhtGetPeersAlert ||
        a is org.libtorrent4j.alerts.DhtAnnounceAlert || a is org.libtorrent4j.alerts.DhtLiveNodesAlert ||
        a is org.libtorrent4j.alerts.CacheFlushedAlert || a is org.libtorrent4j.alerts.DhtDirectResponseAlert ||
        a is org.libtorrent4j.alerts.SessionStatsAlert || a is org.libtorrent4j.alerts.AlertsDroppedAlert

/** What a get_peers answer with scrape=1 holds: closer nodes and the BEP 33 filters (null if absent). */
internal class ScrapeAnswer(
    val nodes: List<DhtNode>,
    val seeds: ByteArray?,
    val peers: ByteArray?,
    /** RS-50: peers of a plain get_peers ("values"). */
    val values: List<Pair<String, Int>> = emptyList(),
    /** RS-58: the torrent's name as the node keeps it ("n"), if any. */
    val name: String? = null,
)

/**
 * RS-10: reads a DHT message answering a scrape, or null for a timeout (empty node) or an error.
 * Binary strings go through bdecode_string_bytes_ex: a Java String would break them.
 */
internal fun readScrapeAnswer(msg: org.libtorrent4j.swig.bdecode_node): ScrapeAnswer? {
    // A timeout comes back as an empty answer (never read a node without checking its type).
    if (!isAnswer(msg)) return null
    val r = msg.dict_find_dict_ex("r")
    if (r.type() != org.libtorrent4j.swig.bdecode_node.type_t.dict_t) return null
    fun bytes(key: String): ByteArray = Vectors.byte_vector2bytes(libtorrent.bdecode_string_bytes_ex(r.dict_find_string_ex(key)))
    val nodes = parseCompactNodes(bytes("nodes"), v6 = false) + parseCompactNodes(bytes("nodes6"), v6 = true)
    val list = r.dict_find_list_ex("values")
    val values = if (list.type() != org.libtorrent4j.swig.bdecode_node.type_t.list_t) emptyList() else {
        (0 until minOf(list.list_size(), 200)).map { Vectors.byte_vector2bytes(libtorrent.bdecode_string_bytes_ex(list.list_at(it))) }
    }
    val name = bytes("n").takeIf { it.isNotEmpty() && it.size <= 300 }?.toString(Charsets.UTF_8)
    return ScrapeAnswer(
        nodes,
        bytes("BFsd").takeIf { it.size == Bep33.BYTES },
        bytes("BFpe").takeIf { it.size == Bep33.BYTES },
        parseCompactPeers(values),
        name,
    )
}

/** LF-27: what a node answered to our « get » or « put »; null for a silent one (an empty answer). */
internal fun readKeepAnswer(msg: org.libtorrent4j.swig.bdecode_node): KeepAnswer? {
    if (!isAnswer(msg)) return null
    val r = msg.dict_find_dict_ex("r")
    // an error (« e »: old token, older version…) has no « r »
    if (r.type() != org.libtorrent4j.swig.bdecode_node.type_t.dict_t) return KeepAnswer(refused = true)
    fun bytes(key: String): ByteArray = Vectors.byte_vector2bytes(libtorrent.bdecode_string_bytes_ex(r.dict_find_string_ex(key)))
    return KeepAnswer(
        nodes = parseCompactNodes(bytes("nodes"), v6 = false) + parseCompactNodes(bytes("nodes6"), v6 = true),
        token = bytes("token").takeIf { it.isNotEmpty() },
        seq = r.dict_find_int_value_ex("seq", -1).takeIf { it >= 0 },
    )
}

/** RS-10: routing-table nodes kept for the scrapes, refresh of that copy, starting nodes of one scrape. */
private const val LIVE_TABLE_MAX = 3000
private const val LIVE_TABLE_REFRESH_MS = 5 * 60_000L
private const val SCRAPE_START_NODES = 16

/** LF-27: how long after a keeping round asked for our routing table its answer is read. */
private const val KEEP_TABLE_MS = 15_000L

/** RS-10: a swarm read less than 6 h ago is kept; scrapes at least 2 s apart; search results first. */
internal const val SCRAPE_FRESH_MS = 6 * 3_600_000L

/** RS-69: the slow round of rescrapes (see [TorrentEngine.rescrapeRound]). */
private const val RESCRAPE_EVERY_MS = 60_000L
private const val RESCRAPE_BATCH = 6
private const val RESCRAPE_LOW_WATER = 6
private const val RESCRAPE_POPULAR_SOURCES = 10
private const val RESCRAPE_ALL_MS = 7 * 86_400_000L

/** RS-69: torrents sampled again, waiting for their « last seen » to be written (bounded). */
private const val SEEN_AGAIN_MAX = 50_000
private const val SEEN_AGAIN_EVERY_MS = 60_000L
private const val SCRAPE_SPACING_MS = 2_000L
private const val SCRAPE_BACKGROUND_SPACING_MS = 10_000L
private const val SEARCH_PRIORITY = 1000

// LF-10, LF-11: the torrent of a followed link asks the DHT again after 15 s, then twice as long, five times at most
private const val MUTABLE_REANNOUNCE_FIRST_MS = 15_000L
private const val MUTABLE_REANNOUNCES = 5

/** Room to find again above the threshold before the downloads held for space go on. */
private const val SPACE_MARGIN = 256L * 1024 * 1024

/** The regular look at the free space comes every 30 s: tight when it could run out before. */
private const val SPACE_LOOK_SECONDS = 60

/** How long a change asked for is looked for, to be saved. */
private const val TOUCHED_MS = 10_000L

/** Older than that, a temporary file is what a kill left. */
private const val CUT_WRITE_MS = 3_600_000L

/** Time a torrent just added takes to appear in the list, at most. */
private const val LISTED_MS = 3_000L

/** OPT-21: how long a download that starts is followed every second. */
private const val START_MS = 60_000L

/** What a kill may cost a download at most, on top of the 30 s between two looks. */
private const val SAVE_EVERY_BYTES = 32L * 1024 * 1024

/** A resume file, what it holds, and the error met while reading it. */
private typealias ResumeFile = Triple<File, add_torrent_params, error_code>
