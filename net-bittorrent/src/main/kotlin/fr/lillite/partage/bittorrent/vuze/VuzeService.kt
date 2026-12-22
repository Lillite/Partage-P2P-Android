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
class VuzeService(
    private val port: Int,
    /** One node per address: the wildcards 0.0.0.0 and ::, or the chosen interface's addresses. */
    private val binds: List<InetAddress>,
    private val torrents: () -> List<VuzeTorrent>,
    private val ourValue: () -> ByteArray?,
    private val onPeers: (torrentId: String, peers: List<VuzePeer>) -> Unit,
    private val seeds: () -> List<InetSocketAddress> = ::defaultSeeds,
    private val timing: Timing = Timing(),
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

    /** Opens one UDP socket per address of [binds] on [port] (an IPv6 one that fails is skipped), then works every tick. */
    @Synchronized fun start() {
        if (running) return
        for (a in binds) {
            val network = if (a is Inet6Address) VuzeWire.NETWORK_V6 else VuzeWire.NETWORK_V4
            runCatching { DatagramSocket(InetSocketAddress(a, port)) }
                .onSuccess { nodes += VuzeDht(VuzeNode(it, network, clock, log)) }
                .onFailure { e ->
                    log("DHT Vuze : port UDP $port indisponible sur ${a.hostAddress} (${e.message})")
                    if (network == VuzeWire.NETWORK_V4) {
                        nodes.forEach { it.node.close() }
                        nodes.clear()
                        throw e
                    }
                }
        }
        if (workers.isShutdown) workers = Executors.newFixedThreadPool(MAX_GETS + MAX_PUTS) { r -> Thread(r, "dht-vuze-travail").apply { isDaemon = true } }
        running = true
        ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "dht-vuze-horloge").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({ runCatching { tick() }.onFailure { e -> log("DHT Vuze : ${e.message}") } }, 0, timing.tickMs, TimeUnit.MILLISECONDS)
        }
        log("DHT Vuze démarrée sur le port UDP $port")
    }

    @Synchronized override fun close() {
        if (!running) return
        running = false
        ticker?.shutdownNow()
        workers.shutdownNow()
        nodes.forEach { it.node.close() }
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
            nodes.firstOrNull()?.node?.external?.takeIf { !it.address.isAnyLocalAddress }?.let { "${it.address.hostAddress}:${it.port}" },
            nodes.sumOf { it.node.sent.get() },
            nodes.sumOf { it.node.received.get() },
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
            val put = track.putAt == 0L || now - track.putAt >= timing.republishMs || (t.seeding && !track.putSeeding)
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
            dhts.forEach { d -> work { d.join(all.filter { (it.address is Inet6Address) == (d.node.network == VuzeWire.NETWORK_V6) }) } }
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
        val mine = dhts.map { it.node.external }.toSet()
        val others = found.filter { it.address !in mine }.distinctBy { it.address }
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
