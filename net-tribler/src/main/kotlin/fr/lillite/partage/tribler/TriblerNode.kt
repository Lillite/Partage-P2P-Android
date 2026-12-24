package fr.lillite.partage.tribler

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.LiveSearch
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.tribler.tunnels.TunnelCommunity
import fr.lillite.partage.tribler.tunnels.TunnelTransport
import fr.lillite.partage.tribler.tunnels.TunnelTransports
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * LH-13: how the tunnels run. [flags] is what we announce (0 by default: neither relay nor exit for
 * others, LH-16); [descriptor] hands the gate's socket to the engine (see [TunnelTransports]).
 */
data class TunnelOptions(
    val flags: () -> Int = { 0 },
    val minCircuits: Int = 3,
    val maxCircuits: Int = 8,
    val descriptor: ((java.net.DatagramSocket) -> Int)? = null,
)

/** LH-1, LH-11: Tribler's network as a whole: one IPv8 node, its walker, Content Discovery. */
class TriblerNode(
    key: Ipv8PrivateKey,
    port: Int = 0,
    gate: Ipv8Gate = Ipv8Gate.Open,
    answerOthers: () -> Boolean = { true },
    version: String = "Partage P2P",
    storeCapacity: Int = TriblerStore.DEFAULT_CAPACITY,
    bootstrap: () -> List<java.net.InetSocketAddress> = { Bootstrap.resolve() },
    maxPeers: Int = 30,
    /** LH-13: the tunnel engine takes the socket and Tribler's tunnel community is walked; null: no tunnels. */
    private val tunnels: TunnelOptions? = null,
) : AutoCloseable {
    private val bootstrapOf = bootstrap
    private val keyOf = key
    val node = Ipv8Node(key, port, gate, tunnels?.let { TunnelTransports(it.descriptor) } ?: UdpTransport)
    val store = TriblerStore(storeCapacity)
    val discovery = ContentDiscovery(node, store, answerOthers, version, bootstrap, maxPeers)

    /** The tunnel community, once the engine runs. */
    @Volatile var tunnelCommunity: TunnelCommunity? = null
        private set

    /** The engine, when tunnels are on and it runs. */
    fun tunnelEngine(): TunnelTransport? = node.transport() as? TunnelTransport
    @Volatile private var timer: ScheduledExecutorService? = null

    /** What the status page shows (LH-11). */
    data class Status(
        val running: Boolean,
        val port: Int,
        val peers: Int,
        val known: Int,
        val received: Long,
        val sent: Long,
        val lastAsked: Int = 0,
        val lastAnswered: Int = 0,
    )

    fun status(): Status {
        val l = discovery.last
        return Status(timer != null, node.localPort, discovery.peerCount(), store.size(), node.received.get(), node.sent.get(), l?.peersAsked?.get() ?: 0, l?.peersAnswered?.get() ?: 0)
    }

    @Synchronized fun start() {
        if (timer != null) return
        node.start()
        node.add(discovery)
        val tc = tunnels?.let { startTunnels(it) }
        val t = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "tribler-walk").apply { isDaemon = true } }
        t.scheduleWithFixedDelay({ runCatching { discovery.step(); discovery.expire() } }, 0, WALK_MS, TimeUnit.MILLISECONDS)
        if (tc != null) t.scheduleWithFixedDelay({ runCatching { tc.step(); tc.tick() } }, WALK_MS / 2, WALK_MS, TimeUnit.MILLISECONDS)
        t.scheduleWithFixedDelay({ runCatching { discovery.gossipHealth() } }, HEALTH_MS, HEALTH_MS, TimeUnit.MILLISECONDS)
        timer = t
    }

    private fun startTunnels(o: TunnelOptions): TunnelCommunity {
        val engine = checkNotNull(tunnelEngine()) { "moteur des tunnels absent" }
        val tc = TunnelCommunity(node, ::tunnelEngine, o.flags, bootstrapOf)
        val started = engine.start(keyOf.bin, tc.prefix, o.minCircuits, o.maxCircuits, o.flags())
        if (!started) {
            node.close()
            error("communauté des tunnels non démarrée")
        }
        node.add(tc)
        tunnelCommunity = tc
        return tc
    }

    @Synchronized override fun close() {
        timer?.shutdownNow()
        timer = null
        tunnelCommunity?.let { node.remove(it) }
        tunnelCommunity = null
        node.remove(discovery)
        node.close()
    }

    companion object {
        const val WALK_MS = 500L
        const val HEALTH_MS = 5_000L
    }
}

/**
 * LH-3, LH-7: Tribler in the app's search, as a BitTorrent source. Waits for peers a little when
 * the node has just started, then gathers what comes back for [ANSWER_WAIT_MS]; each torrent once.
 */
class TriblerSearchSource(private val tribler: () -> TriblerNode?) : SearchSource {
    override val name = "Tribler"
    override val network = NetworkId.BITTORRENT
    override val liveEveryMillis: Long? get() = LiveSearch.HEAVY_MS

    override fun search(query: SearchQuery): Flow<SearchHit> = callbackFlow {
        val t = tribler()
        if (t == null || ContentDiscovery.ftsQuery(query.text) == null) {
            close()
            return@callbackFlow
        }
        val seen = ConcurrentHashMap.newKeySet<String>()
        val words = ContentDiscovery.ftsWords(query.text).map { TriblerStore.fold(it) }
        fun emit(e: TorrentMetadata) {
            val t2 = TriblerStore.fold(e.title)
            if (words.all { it in t2 } && seen.add(e.infohashHex)) trySend(hit(e))
        }
        val job = launch {
            // what we already know answers at once
            t.store.search(ContentDiscovery.ftsWords(query.text)).forEach(::emit)
            var waited = 0L
            while (t.discovery.peerCount() == 0 && waited < PEER_WAIT_MS) {
                delay(STEP_MS)
                waited += STEP_MS
            }
            // no peer at all (no network, kill switch): nothing to wait for
            if (t.discovery.peerCount() > 0) {
                t.discovery.search(query.text) { _, entries -> entries.forEach(::emit) }
                delay(ANSWER_WAIT_MS)
            }
            close()
        }
        awaitClose { job.cancel() }
    }.buffer(kotlinx.coroutines.channels.Channel.UNLIMITED) // hits come from the network thread: never dropped

    private fun hit(e: TorrentMetadata) = SearchHit(
        title = e.title,
        size = e.size,
        link = e.magnet(),
        network = NetworkId.BITTORRENT,
        origin = name,
        id = ContentId.BtInfoHash(e.infohashHex),
        sources = e.seeders + e.leechers,
        completeSources = e.seeders,
        published = e.torrentDate.takeIf { it > 0 }?.let { it * 1000 },
    )

    companion object {
        const val PEER_WAIT_MS = 8_000L
        const val ANSWER_WAIT_MS = 6_000L
        private const val STEP_MS = 250L
    }
}
