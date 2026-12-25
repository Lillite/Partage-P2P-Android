package fr.lillite.partage.bittorrent.vuze

import java.io.Closeable
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** A torrent the Vuze DHT may announce: public (never private, LD-42), with a v1 infohash, running. */
class VuzeTorrent(val id: String, val infohash: ByteArray, val seeding: Boolean)

/** One torrent's swarm as last read on the Vuze DHT (for the Trackers tab, like BU-157's sources). */
data class VuzeSwarm(val seeds: Int, val downloaders: Int, val at: Long)

/** What the screens show about the Vuze DHT. */
data class VuzeStatus(
    val running: Boolean,
    val contacts: Int,
    val stored: Int,
    val external: String?,
    val sent: Long,
    val received: Long,
    val peersFound: Long,
    val announced: Int,
)

/**
 * LD-40: the Vuze/BiglyBT DHT next to libtorrent's, as BiglyBT's DHTTrackerPlugin uses it: every
 * running public torrent is looked up (its peers given to [onPeers], for libtorrent to connect) and
 * announced (our TCP port, « C » when we only accept encrypted links, our UDP port). Paces follow
 * BiglyBT: 8 lookups and 5 writes at most at once, a downloading torrent looked up again after 2 min
 * then less and less often (60 min at most), a seeding one every 60 min, our value written again
 * every 8 h (DHTControl's republish) or when the torrent starts seeding.
 */
// the raw values of LF-13 (reviews) sit next to the peers: same nodes, same lifetime
@Suppress("TooManyFunctions")
class VuzeService(
    private val port: Int,
    /** One node per address: the wildcards 0.0.0.0 and ::, or the chosen interface's addresses. */
    private val binds: List<InetAddress>,
    private val torrents: () -> List<VuzeTorrent>,
    private val ourValue: () -> ByteArray?,
    private val onPeers: (torrentId: String, peers: List<VuzePeer>) -> Unit,
    private val seeds: () -> List<InetSocketAddress> = ::defaultSeeds,
    private val timing: Timing = Timing(),
    /** Ties each socket to the network chosen for BitTorrent (Android: Network.bindSocket on the VPN). */
    private val prepare: (DatagramSocket) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) : Closeable {
    /** Paces, shortened by the tests. */
    data class Timing(
        val tickMs: Long = 30_000,
        val joinRetryMs: Long = 5 * 60_000L,
        val refreshMs: Long = 15 * 60_000L,
        val getMinMs: Long = 2 * 60_000L,
        val getMaxMs: Long = 60 * 60_000L,
        val republishMs: Long = 8 * 60 * 60_000L,
    )

    private class Track(
        var nextGet: Long,
        var getInterval: Long,
        var putAt: Long = 0,
        var nextPutTry: Long = 0,
        var putFailures: Int = 0,
        var putSeeding: Boolean = false,
        @Volatile var busy: Boolean = false,
        @Volatile var swarm: VuzeSwarm? = null,
    )

    private val nodes = ArrayList<VuzeDht>()
    private val tracks = ConcurrentHashMap<String, Track>()
    private val peersFound = AtomicLong()
    private val gets = Semaphore(MAX_GETS)
    private val puts = Semaphore(MAX_PUTS)
    private var lastJoin = 0L
    private var lastRefresh = 0L
    private var ticker: ScheduledExecutorService? = null
    private var workers = Executors.newFixedThreadPool(MAX_GETS + MAX_PUTS) { r -> Thread(r, "dht-vuze-travail").apply { isDaemon = true } }

    @Volatile var running = false
        private set

    /**
     * Opens one UDP socket per address of [binds]: IPv4 on [port], IPv6 on [port] + 1 (a wildcard IPv6
     * socket is dual-stack and cannot share a port with the IPv4 one). An IPv6 one that fails is
     * skipped; without any socket the start fails.
     */
    @Synchronized fun start() {
        if (running) return
        for (a in binds) {
            val v6 = a is Inet6Address
            val p = portOf(v6)
            runCatching {
                DatagramSocket(InetSocketAddress(a, p)).also { s ->
                    runCatching { prepare(s) }.onFailure { e ->
                        s.close()
                        throw e
                    }
                }
            }
                .onSuccess { nodes += VuzeDht(VuzeNode(it, if (v6) VuzeWire.NETWORK_V6 else VuzeWire.NETWORK_V4, clock, log)) }
                .onFailure { e -> log("DHT Vuze : port UDP $p indisponible sur ${a.hostAddress} (${e.message})") }
        }
        if (nodes.isEmpty() || (binds.any { it !is Inet6Address } && nodes.none { it.udp.network == VuzeWire.NETWORK_V4 })) {
            nodes.forEach { it.udp.close() }
            nodes.clear()
            throw java.io.IOException("port UDP $port indisponible")
        }
        if (workers.isShutdown) workers = Executors.newFixedThreadPool(MAX_GETS + MAX_PUTS) { r -> Thread(r, "dht-vuze-travail").apply { isDaemon = true } }
        running = true
        ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "dht-vuze-horloge").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({ runCatching { tick() }.onFailure { e -> log("DHT Vuze : ${e.message}") } }, 0, timing.tickMs, TimeUnit.MILLISECONDS)
        }
        log("DHT Vuze démarrée sur le port UDP $port" + if (ipv6) " (IPv6 : ${port + 1})" else "")
    }

    /** The UDP port of the IPv4 node, or of the IPv6 one ([port] + 1). */
    fun portOf(v6: Boolean): Int = if (v6) port + 1 else port

    /** LF-13: [value] written under [userKey] by every node of ours; how many nodes of the DHT took it. */
    fun putValue(userKey: ByteArray, value: ByteArray): Int {
        val list = synchronized(this) { nodes.toList() }
        return list.sumOf { runCatching { it.announce(userKey, value, 0) }.getOrDefault(0) }
    }

    /**
     * LF-13: the values others wrote under [userKey], read by every node of ours. An interrupted
     * thread stops at once (InterruptedException), so that a caller's time limit holds (LF-17).
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    fun valuesOf(userKey: ByteArray): List<ByteArray> {
        val list = synchronized(this) { nodes.toList() }
        return list.flatMap { n ->
            if (Thread.interrupted()) throw InterruptedException()
            try {
                n.values(userKey)
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                // one node that fails (socket closed, IPv6 gone) leaves the others' answers
                emptyList()
            }
        }.distinctBy { it.toList() }
    }

    /** LF-18: the IPv4 node's DHT, where BiglyBT's chat rooms live (its main DHT), or null while stopped. */
    val mainDht: VuzeDht? get() = synchronized(this) { nodes.firstOrNull { it.udp.network == VuzeWire.NETWORK_V4 } }

    /** True while an IPv6 node runs. */
    val ipv6: Boolean get() = synchronized(this) { nodes.any { it.udp.network == VuzeWire.NETWORK_V6 } }

    @Synchronized override fun close() {
        if (!running) return
        running = false
        ticker?.shutdownNow()
        workers.shutdownNow()
        nodes.forEach { it.udp.close() }
        nodes.clear()
        tracks.clear()
        log("DHT Vuze arrêtée")
    }

    /** [torrentId]'s swarm as last read on the Vuze DHT, or null before its first lookup. */
    fun swarm(torrentId: String): VuzeSwarm? = tracks[torrentId]?.swarm

    fun status(): VuzeStatus = synchronized(this) {
        VuzeStatus(
            running,
            nodes.sumOf { it.node.table.size() },
            nodes.sumOf { it.node.store.size() },
            nodes.firstOrNull()?.udp?.external?.takeIf { !it.address.isAnyLocalAddress }?.let { "${it.address.hostAddress}:${it.port}" },
            nodes.sumOf { it.udp.sent.get() },
            nodes.sumOf { it.udp.received.get() },
            peersFound.get(),
            tracks.count { it.value.putAt > 0 },
        )
    }

    /** One beat: join or refresh the tables, then look up and announce what is due. */
    internal fun tick() {
        val dhts = synchronized(this) { if (!running) return else nodes.toList() }
        keepTables(dhts, clock())
        val now = clock()
        val wanted = torrents()
        tracks.keys.retainAll(wanted.map { it.id }.toSet())
        for (t in wanted) {
            val track = tracks.getOrPut(t.id) { Track(now, timing.getMinMs) }
            val put = now >= track.nextPutTry && (track.putAt == 0L || now - track.putAt >= timing.republishMs || (t.seeding && !track.putSeeding))
            if (!track.busy && (put || now >= track.nextGet)) {
                track.busy = true
                work { serve(dhts, t, track, put, now >= track.nextGet) }
            }
        }
    }

    /** Joins from the seeds while a table is empty (every [Timing.joinRetryMs]), else refreshes them. */
    private fun keepTables(dhts: List<VuzeDht>, now: Long) {
        if (dhts.any { it.node.table.size() == 0 } && now - lastJoin >= timing.joinRetryMs) {
            lastJoin = now
            lastRefresh = now
            val all = seeds()
            dhts.forEach { d -> work { d.join(all.filter { (it.address is Inet6Address) == (d.udp.network == VuzeWire.NETWORK_V6) }) } }
        } else if (now - lastRefresh >= timing.refreshMs) {
            lastRefresh = now
            dhts.forEach { d -> work { d.join(emptyList()) } }
        }
    }

    private fun serve(dhts: List<VuzeDht>, t: VuzeTorrent, track: Track, put: Boolean, get: Boolean) {
        try {
            if (get) lookUp(dhts, t, track)
            if (put) announce(dhts, t, track)
        } finally {
            track.busy = false
        }
    }

    private fun lookUp(dhts: List<VuzeDht>, t: VuzeTorrent, track: Track) {
        gets.acquire()
        val found = try {
            dhts.filter { it.node.table.size() > 0 }.flatMap { it.peers(t.infohash) }
        } finally {
            gets.release()
        }
        val others = found.distinctBy { it.address }
        track.swarm = VuzeSwarm(others.count { it.seed }, others.count { !it.seed }, clock())
        val peers = others.filter { !it.i2p }.take(NUM_WANT)
        peersFound.addAndGet(peers.size.toLong())
        if (peers.isNotEmpty()) onPeers(t.id, peers)
        // BiglyBT's pace: soon again while it gives nothing new, then less and less often
        track.getInterval = if (t.seeding) timing.getMaxMs else if (peers.isEmpty()) timing.getMinMs else (track.getInterval * 2).coerceAtMost(timing.getMaxMs)
        track.nextGet = clock() + track.getInterval
    }

    private fun announce(dhts: List<VuzeDht>, t: VuzeTorrent, track: Track) {
        val value = ourValue() ?: return
        puts.acquire()
        try {
            val flags = if (t.seeding) VuzePeers.SEEDING else VuzePeers.DOWNLOADING
            val took = dhts.filter { it.node.table.size() > 0 }.sumOf { it.announce(t.infohash, value, flags) }
            if (took > 0) {
                track.putAt = clock()
                track.putSeeding = t.seeding
                track.putFailures = 0
            } else {
                // nobody took it: tried again later and later (2 min, 4, 8… up to 60), never every tick
                track.putFailures++
                track.nextPutTry = clock() + (timing.getMinMs shl (track.putFailures - 1).coerceAtMost(MAX_BACKOFF_SHIFT)).coerceAtMost(timing.getMaxMs)
            }
        } finally {
            puts.release()
        }
    }

    private fun work(job: () -> Unit) {
        if (!workers.isShutdown) workers.execute { runCatching(job).onFailure { log("DHT Vuze : ${it.message}") } }
    }

    companion object {
        /** BiglyBT's DHTTrackerPlugin: MAX_ACTIVE_DHT_GETS, MAX_ACTIVE_DHT_PUTS, NUM_WANT. */
        const val MAX_GETS = 8
        const val MAX_PUTS = 5
        const val NUM_WANT = 30
        const val MAX_BACKOFF_SHIFT = 5

        /** BiglyBT's seeds (DHTPluginImpl.SEED_ADDRESS_V4/V6), resolved at each join. */
        fun defaultSeeds(): List<InetSocketAddress> = listOf(VuzeDht.SEED_V4, VuzeDht.SEED_V6).flatMap { host ->
            runCatching { InetAddress.getAllByName(host).map { InetSocketAddress(it, VuzeDht.SEED_PORT) } }.getOrDefault(emptyList())
        }
    }
}

/**
 * LD-40: the addresses the Vuze DHT listens on: the wildcards, or those of the [chosen] interface
 * (or address) set for BitTorrent, so that it never leaves beside a VPN; IPv4 if [v4], IPv6 if [v6].
 * Empty when the chosen interface is absent or down: the Vuze DHT then waits for it.
 */
fun vuzeBinds(chosen: String, v4: Boolean, v6: Boolean): List<InetAddress> {
    val name = chosen.trim().removePrefix("[").removeSuffix("]")
    val all = if (name.isEmpty()) {
        listOf(InetAddress.getByName("0.0.0.0"), InetAddress.getByName("::"))
    } else {
        val iface = runCatching { java.net.NetworkInterface.getByName(name) }.getOrNull()
        when {
            iface != null -> if (iface.isUp) iface.inetAddresses.toList().filter { !it.isLinkLocalAddress } else emptyList()
            name.contains(':') || name.all { it.isDigit() || it == '.' } -> runCatching { listOf(InetAddress.getByName(name)) }.getOrDefault(emptyList())
            else -> emptyList()
        }
    }
    return listOfNotNull(all.firstOrNull { it !is Inet6Address }.takeIf { v4 }, all.firstOrNull { it is Inet6Address }.takeIf { v6 })
}

/** The public DHT's nodes are always UDP ones. */
private val VuzeDht.udp: VuzeNode get() = node as VuzeNode
