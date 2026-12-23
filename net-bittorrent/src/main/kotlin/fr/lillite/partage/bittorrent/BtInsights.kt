package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.libtorrent4j.AlertListener
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.DhtLiveNodesAlert
import org.libtorrent4j.alerts.DhtStatsAlert
import org.libtorrent4j.alerts.FileErrorAlert
import org.libtorrent4j.alerts.ListenFailedAlert
import org.libtorrent4j.alerts.ListenSucceededAlert
import org.libtorrent4j.alerts.PortmapAlert
import org.libtorrent4j.alerts.PortmapErrorAlert
import org.libtorrent4j.alerts.SessionStatsAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.swig.libtorrent

/**
 * What the BitTorrent tab shows about the engine itself (lot 1a): every libtorrent session
 * counter (LA-7, LA-8), the DHT's routing table and lookups (LA-12), the listen sockets and
 * the router's port opening (LA-2, LA-3), and the torrent errors worth a notification (LA-4).
 * It only reads alerts: nothing here changes the session or what the peers see.
 */
class BtInsights : AlertListener {
    /** One listen socket libtorrent opened (or failed to open). */
    data class Listen(val address: String, val port: Int, val type: String, val ok: Boolean, val error: String = "")

    /** The router's answer to a port opening: UPnP or NAT-PMP (PCP), TCP or UDP. */
    data class Mapping(val transport: String, val protocol: String, val externalPort: Int, val error: String = "", val at: Long = System.currentTimeMillis()) {
        val ok: Boolean get() = error.isEmpty() && externalPort > 0
    }

    /** One bucket of the DHT routing table: nodes in it, and nodes waiting to replace them. */
    data class Bucket(val nodes: Int, val replacements: Int, val lastActiveSeconds: Int)

    /** One DHT lookup under way. */
    data class Lookup(val type: String, val target: String, val outstanding: Int, val responses: Int, val timeouts: Int, val nodesLeft: Int, val branch: Int)

    /** The DHT of one listen socket (IPv4 or IPv6). */
    data class DhtNode(
        val endpoint: String,
        val nodeId: String,
        val buckets: List<Bucket>,
        val lookups: List<Lookup>,
        val liveNodes: List<String> = emptyList(),
        val at: Long = System.currentTimeMillis(),
    ) {
        val nodes: Int get() = buckets.sumOf { it.nodes }
        val replacements: Int get() = buckets.sumOf { it.replacements }
        val isV6: Boolean get() = endpoint.startsWith("[")
    }

    /** Events the app turns into notifications (LA-4). */
    sealed class Event {
        abstract val torrentId: String
        data class TorrentError(override val torrentId: String, val message: String, val file: String = "") : Event()
    }

    private val _counters = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Every session counter by its libtorrent name (« peer.num_peers_connected »…), refreshed every 2 s. */
    val counters: StateFlow<Map<String, Long>> = _counters.asStateFlow()

    private val _listens = MutableStateFlow<Map<String, Listen>>(emptyMap())
    val listens: StateFlow<Map<String, Listen>> = _listens.asStateFlow()

    private val _mappings = MutableStateFlow<Map<String, Mapping>>(emptyMap())

    /** Last answer per transport and protocol (« UPnP TCP »…). */
    val mappings: StateFlow<Map<String, Mapping>> = _mappings.asStateFlow()

    private val _dht = MutableStateFlow<Map<String, DhtNode>>(emptyMap())

    /** One entry per DHT (IPv4, IPv6), after each [TorrentEngine.requestDhtStats]. */
    val dht: StateFlow<Map<String, DhtNode>> = _dht.asStateFlow()

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 64)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    /** Our DHT node ids, as hex: the alert's own sha1_hash dies with the alert, so only a copy is kept. */
    @Volatile internal var nodeIds: List<String> = emptyList()
        private set

    /** Names of every libtorrent counter and where its value sits in a session_stats alert. */
    private val metrics: List<Pair<String, Int>> by lazy {
        runCatching {
            val v = libtorrent.session_stats_metrics()
            (0 until v.size).map { i -> v.get(i).let { m -> m.get_name() to m.getValue_index() } }
        }.getOrElse { Journal.w(TAG, "Liste des compteurs de libtorrent illisible", it); emptyList() }
    }

    override fun types(): IntArray = listOf(
        AlertType.SESSION_STATS, AlertType.DHT_STATS, AlertType.DHT_LIVE_NODES, AlertType.LISTEN_SUCCEEDED, AlertType.LISTEN_FAILED,
        AlertType.PORTMAP, AlertType.PORTMAP_ERROR, AlertType.TORRENT_ERROR, AlertType.FILE_ERROR,
    ).map { it.swig() }.toIntArray()

    override fun alert(alert: Alert<*>) {
        runCatching {
            when (alert) {
                is SessionStatsAlert -> _counters.value = metrics.associate { (n, i) -> n to runCatching { alert.value(i) }.getOrDefault(0L) }

                is DhtStatsAlert -> dhtStats(alert)

                is DhtLiveNodesAlert -> liveNodes(alert)

                is ListenSucceededAlert -> {
                    val type = alert.socketType().name
                    val addr = alert.address().toString()
                    _listens.value = _listens.value + ("$type $addr" to Listen(addr, alert.port(), type, ok = true))
                }

                is ListenFailedAlert -> {
                    if (isRouteListingRefused(runCatching { alert.message() }.getOrDefault(""))) return
                    val type = alert.socketType().name
                    val addr = runCatching { alert.address().toString() }.getOrDefault(alert.listenInterface())
                    _listens.value = _listens.value + ("$type $addr" to Listen(addr, alert.port(), type, ok = false, error = alert.error().message))
                }

                is PortmapAlert -> {
                    val key = transport(alert.mapTransport().name) + " " + alert.mapProtocol().name
                    _mappings.value = _mappings.value + (key to Mapping(transport(alert.mapTransport().name), alert.mapProtocol().name, alert.externalPort()))
                }

                is PortmapErrorAlert -> {
                    val t = transport(alert.mapTransport().name)
                    // the error says nothing of the protocol: it covers both until a success arrives
                    val keys = _mappings.value.keys.filter { it.startsWith("$t ") }.ifEmpty { listOf("$t TCP") }
                    _mappings.value = _mappings.value + keys.associateWith { Mapping(t, it.substringAfter(' '), 0, alert.error().message.ifBlank { Texts.get("bt.btInsights.refuse") }) }
                }

                is TorrentErrorAlert -> _events.tryEmit(Event.TorrentError(idOf(alert), alert.error().message, runCatching { alert.filename() }.getOrDefault("")))

                is FileErrorAlert -> _events.tryEmit(Event.TorrentError(idOf(alert), alert.error().message, runCatching { alert.filename() }.getOrDefault("")))

                else -> Unit
            }
        }.onFailure { Journal.w(TAG, "Lecture d'une alerte impossible", it) }
    }

    private fun text(u: org.libtorrent4j.UdpEndpoint): String {
        val a = u.address()
        return if (a.isV6) "[$a]:${u.port()}" else "$a:${u.port()}"
    }

    private fun transport(name: String) = if (name == "UPNP") "UPnP" else "NAT-PMP"

    private fun idOf(a: TorrentAlert<*>): String = runCatching { a.handle().swig().info_hashes().get_best().to_hex() }.getOrDefault("")

    private fun dhtStats(a: DhtStatsAlert) {
        val endpoint = runCatching { text(a.localEndpoint()) }.getOrDefault("?")
        val nid = runCatching { a.swig().getNid() }.getOrNull()
        val buckets = runCatching { a.routingTable().map { Bucket(it.numNodes(), it.numReplacements(), it.lastActive()) } }.getOrDefault(emptyList())
        val lookups = runCatching {
            a.activeRequests().map { l ->
                Lookup(l.type(), runCatching { l.swig().getTarget().to_hex().take(12) }.getOrDefault(""), l.outstandingRequests(), l.responses(), l.timeouts(), l.nodesLeft(), l.branchFactor())
            }
        }.getOrDefault(emptyList())
        val id = nid?.to_hex().orEmpty()
        val before = _dht.value[endpoint]
        _dht.value = _dht.value + (endpoint to DhtNode(endpoint, id, buckets, lookups, before?.takeIf { it.nodeId == id }?.liveNodes.orEmpty()))
        if (id.isNotEmpty()) nodeIds = (nodeIds.filter { it != id } + id).takeLast(4)
    }

    private fun liveNodes(a: DhtLiveNodesAlert) {
        val id = runCatching { a.nodeId().toHex() }.getOrDefault("")
        val nodes = runCatching { a.nodes().map { text(it.second) } }.getOrDefault(emptyList())
        val entry = _dht.value.entries.firstOrNull { it.value.nodeId == id } ?: return
        _dht.value = _dht.value + (entry.key to entry.value.copy(liveNodes = nodes.take(MAX_LIVE)))
    }

    /** The route changed: the listen sockets and port openings will be reported again. */
    fun forgetNetwork() { _listens.value = emptyMap(); _mappings.value = emptyMap() }

    /**
     * CX-39/47: the box's answers are forgotten when the ports are asked again (another box, or the
     * box restarted): an old « opened » no longer says the port is open, the next answer will.
     */
    fun forgetMappings() { _mappings.value = emptyMap() }

    companion object {
        private const val TAG = "BitTorrent"
        const val MAX_LIVE = 500
    }
}
