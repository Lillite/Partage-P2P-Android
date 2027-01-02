package fr.lillite.partage.bittorrent

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Estimated swarm of a torrent read from the DHT (BEP 33): complete sources and downloaders. */
data class DhtSwarm(val seeds: Int, val peers: Int, val nodes: Int) {
    val total get() = seeds + peers
}

/**
 * BEP 33 bloom filters ("BFsd" seeds, "BFpe" downloaders): 256 bytes, 2 bits per address taken
 * from the SHA-1 of the address bytes, exactly like libtorrent's bloom_filter<256> (bloom_filter.cpp).
 */
object Bep33 {
    const val BYTES = 256
    private const val BITS = BYTES * 8

    /** Adds one address (used by the tests, and the same rule as the nodes that answer). */
    fun insert(bf: ByteArray, ip: InetAddress) {
        val k = MessageDigest.getInstance("SHA-1").digest(ip.address)
        for (i in intArrayOf(0, 2)) {
            val idx = ((k[i].toInt() and 0xff) or ((k[i + 1].toInt() and 0xff) shl 8)) % BITS
            bf[idx / 8] = (bf[idx / 8].toInt() or (1 shl (idx and 7))).toByte()
        }
    }

    /** Union of several filters (BEP 33: the answers of the closest nodes are merged with OR). */
    fun merge(filters: List<ByteArray>): ByteArray = ByteArray(BYTES).also { out ->
        filters.filter { it.size == BYTES }.forEach { f -> for (i in 0 until BYTES) out[i] = (out[i].toInt() or f[i].toInt()).toByte() }
    }

    /** Number of addresses a filter holds (BEP 33 formula, as libtorrent's bloom_filter::size). */
    fun estimate(bf: ByteArray): Int {
        if (bf.size != BYTES) return 0
        val zeros = bf.sumOf { 8 - Integer.bitCount(it.toInt() and 0xff) }
        // An empty filter is 0 (libtorrent's float formula gives 0.5 there).
        if (zeros >= BITS) return 0
        return Math.round(Math.log(zeros.coerceAtLeast(1) / BITS.toDouble()) / (2.0 * Math.log(1.0 - 1.0 / BITS))).toInt()
    }
}

/** A DHT node: its id (null while unknown, for a starting point) and its UDP address. */
data class DhtNode(val id: ByteArray?, val host: String, val port: Int) {
    val key get() = "$host:$port"
    val isV6 get() = ':' in host
    override fun equals(other: Any?) = other is DhtNode && other.key == key
    override fun hashCode() = key.hashCode()
}

/** Compact node info of a get_peers answer: "nodes" (26 bytes each) and "nodes6" (38 bytes each). */
fun parseCompactNodes(b: ByteArray, v6: Boolean): List<DhtNode> {
    val len = if (v6) 38 else 26
    val ipLen = len - 22
    return (0 until b.size / len).mapNotNull { i ->
        val o = i * len
        val port = ((b[o + len - 2].toInt() and 0xff) shl 8) or (b[o + len - 1].toInt() and 0xff)
        if (port == 0) return@mapNotNull null
        val ip = runCatching { InetAddress.getByAddress(b.copyOfRange(o + 20, o + 20 + ipLen)) }.getOrNull() ?: return@mapNotNull null
        DhtNode(b.copyOfRange(o, o + 20), ip.hostAddress.substringBefore('%'), port)
    }
}

/** Compact peer info of a get_peers answer ("values"): 6 bytes (IPv4) or 18 bytes (IPv6) each. */
fun parseCompactPeers(values: List<ByteArray>): List<Pair<String, Int>> = values.mapNotNull { b ->
    if (b.size != 6 && b.size != 18) return@mapNotNull null
    val port = ((b[b.size - 2].toInt() and 0xff) shl 8) or (b[b.size - 1].toInt() and 0xff)
    if (port == 0) return@mapNotNull null
    val ip = runCatching { InetAddress.getByAddress(b.copyOfRange(0, b.size - 2)) }.getOrNull() ?: return@mapNotNull null
    ip.hostAddress.substringBefore('%') to port
}

/**
 * One BEP 33 scrape: an iterative Kademlia lookup towards the info-hash with get_peers and
 * scrape=1. At most [alpha] questions in flight and [maxQueries] in all (a DHT search of
 * libtorrent asks about as many); the filters of the [k] closest nodes that answered are merged.
 * Pure state machine: the engine sends the questions and feeds the answers.
 */
class ScrapeLookup(
    private val target: ByteArray,
    private val k: Int = 8,
    private val alpha: Int = 3,
    private val maxQueries: Int = 32,
    /** RS-50: a peer search (scrape=0) stops as soon as this many peers are known. */
    private val enoughPeers: Int = Int.MAX_VALUE,
) {
    private class Answer(val node: DhtNode, val seeds: ByteArray?, val peers: ByteArray?)

    private val known = LinkedHashMap<String, DhtNode>()

    /** Distance of each known node, computed once. */
    private val distances = HashMap<String, String>()
    private val asked = HashSet<String>()
    private val inFlight = HashSet<String>()
    private val answers = ArrayList<Answer>()

    /** RS-50: peers given in "values" (peer search only), first seen first. */
    private val found = LinkedHashSet<Pair<String, Int>>()

    /** RS-58: the name a node keeps for the torrent ("n", given by libtorrent with get_peers). */
    var name: String? = null
        private set
    var queries = 0
        private set

    fun add(nodes: List<DhtNode>) {
        nodes.forEach { n ->
            if (known.size < 2000 && n.key !in known) {
                known[n.key] = n
                distances[n.key] = distanceKey(n, target)
            }
        }
    }

    /** The next node to ask, or null (none left, enough in flight, or budget spent). */
    fun next(): DhtNode? {
        if (inFlight.size >= alpha || queries >= maxQueries || finished()) return null
        val n = known.values.filter { it.key !in asked }.minWithOrNull(compareBy(::dist)) ?: return null
        asked += n.key
        inFlight += n.key
        queries++
        return n
    }

    fun onAnswer(
        node: DhtNode,
        nodes: List<DhtNode>,
        seeds: ByteArray?,
        peers: ByteArray?,
        values: List<Pair<String, Int>> = emptyList(),
        name: String? = null,
    ) {
        inFlight -= node.key
        answers += Answer(node, seeds, peers)
        values.forEach { if (found.size < MAX_PEERS) found += it }
        if (this.name == null && !name.isNullOrBlank()) this.name = name
        add(nodes)
    }

    /** RS-50: the peers found so far. */
    fun peersFound(): List<Pair<String, Int>> = found.toList()

    fun onTimeout(node: DhtNode) {
        inFlight -= node.key
    }

    /** True once the k closest known nodes have all been asked, or the budget is spent. */
    fun finished(): Boolean {
        if (found.size >= enoughPeers) return true
        if (inFlight.isNotEmpty()) return false
        if (queries >= maxQueries) return true
        val closest = known.values.sortedWith(compareBy(::dist)).take(k)
        return closest.all { it.key in asked }
    }

    /**
     * The merged estimate; a swarm of 0 (with nodes = 0) when nodes answered but none keeps peers
     * for the torrent; null when nobody answered (unknown, not zero).
     */
    fun result(): DhtSwarm? {
        if (answers.isEmpty()) return null
        val withFilters = answers.filter { it.seeds != null || it.peers != null }.sortedWith(compareBy { dist(it.node) }).take(k)
        if (withFilters.isEmpty()) return DhtSwarm(0, 0, 0)
        return DhtSwarm(
            seeds = Bep33.estimate(Bep33.merge(withFilters.mapNotNull { it.seeds })),
            peers = Bep33.estimate(Bep33.merge(withFilters.mapNotNull { it.peers })),
            nodes = withFilters.size,
        )
    }

    private fun dist(n: DhtNode) = distances[n.key] ?: distanceKey(n, target)

    companion object {
        private const val MAX_PEERS = 200
        private val HEX = "0123456789abcdef".toCharArray()

        /** XOR distance to the target as a sortable string; unknown ids go last. */
        fun distanceKey(n: DhtNode, target: ByteArray): String {
            val id = n.id ?: return "~"
            val out = CharArray(40)
            for (i in 0 until 20) {
                val x = (id[i].toInt() xor target[i].toInt()) and 0xff
                out[i * 2] = HEX[x shr 4]
                out[i * 2 + 1] = HEX[x and 15]
            }
            return String(out)
        }

        /** The [count] known nodes closest to [target] (where a lookup starts). */
        fun closest(nodes: List<DhtNode>, target: ByteArray, count: Int): List<DhtNode> =
            nodes.filter { it.id?.size == 20 }.sortedBy { distanceKey(it, target) }.take(count)
    }
}

/** Hex info-hash (40 characters) to its 20 bytes, or null. */
internal fun hexBytes(hex: String): ByteArray? =
    if (hex.length != 40) null else runCatching { ByteArray(20) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()

/**
 * RS-10: runs BEP 33 scrapes one at a time, and (RS-50) the index's peer searches, several at once. The engine gives the way to send one get_peers
 * question (scrape=1) and the starting nodes (our routing table), then feeds back each answer
 * or timeout by its request number. Libtorrent answers scrape requests but never sends them.
 */
class DhtScraper(
    private val send: (node: DhtNode, target: ByteArray, seq: Long) -> Boolean,
    private val startNodes: (target: ByteArray) -> List<DhtNode>,
    private val questionTimeoutMs: Long = 4_000,
    /** RS-50: sends a plain get_peers (scrape=0), for the peer searches of the index. */
    private val sendGetPeers: (node: DhtNode, target: ByteArray, seq: Long) -> Boolean = { _, _, _ -> false },
) {
    private class Pending(val lookup: ScrapeLookup, val node: DhtNode, val at: Long, val wake: Channel<Unit>)

    private val seq = AtomicLong(SEQ_BASE)
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val one = Mutex()

    /** Scrapes run and requests sent since start (diagnostics and bench). */
    val scrapes = AtomicLong()
    val questions = AtomicLong()

    /** RS-50: peer searches run for the index. */
    val peerSearches = AtomicLong()

    /** Whether a DHT answer belongs to a scrape (the other direct requests are pings). */
    fun owns(userdata: Long) = pending.containsKey(userdata)

    suspend fun scrape(hex: String, deadlineMs: Long = 12_000): DhtSwarm? {
        val target = hexBytes(hex.lowercase()) ?: return null
        return one.withLock {
            scrapes.incrementAndGet()
            val lookup = ScrapeLookup(target)
            run(lookup, target, deadlineMs, send)
            synchronized(lookup) { lookup.result() }
        }
    }

    /** RS-50 result: peers to ask for the metadata, and the name a node keeps (RS-58), if any. */
    class PeerSearch(val peers: List<Pair<String, Int>>, val name: String?, val answered: Boolean)

    /**
     * RS-50: a get_peers search (scrape=0) for the index's metadata fetch. Several run at once
     * (each worker has its own); it stops once [enough] peers are known.
     */
    suspend fun findPeers(hex: String, enough: Int = 16, deadlineMs: Long = 8_000): PeerSearch? {
        val target = hexBytes(hex.lowercase()) ?: return null
        peerSearches.incrementAndGet()
        val lookup = ScrapeLookup(target, enoughPeers = enough)
        run(lookup, target, deadlineMs, sendGetPeers)
        return synchronized(lookup) { PeerSearch(lookup.peersFound(), lookup.name, lookup.result() != null) }
    }

    /**
     * RS-50: one get_peers question to [node] only (the node whose BEP 51 sample named the torrent:
     * it keeps its peers). One DHT message instead of a whole search.
     */
    suspend fun askNode(hex: String, node: DhtNode, deadlineMs: Long = 4_000): PeerSearch? {
        val target = hexBytes(hex.lowercase()) ?: return null
        val lookup = ScrapeLookup(target, maxQueries = 1)
        run(lookup, target, deadlineMs, sendGetPeers, start = listOf(node))
        return synchronized(lookup) { PeerSearch(lookup.peersFound(), lookup.name, lookup.result() != null) }
    }

    private suspend fun run(
        lookup: ScrapeLookup,
        target: ByteArray,
        deadlineMs: Long,
        how: (DhtNode, ByteArray, Long) -> Boolean,
        start: List<DhtNode>? = null,
    ) {
        val wake = Channel<Unit>(Channel.UNLIMITED)
        val end = now() + deadlineMs
        // Right after start our routing table may not be known yet: wait for it a little.
        var from = start ?: startNodes(target)
        while (start == null && from.isEmpty() && now() < end - deadlineMs / 2) {
            delay(250)
            from = startNodes(target)
        }
        synchronized(lookup) { lookup.add(from) }
        try {
            while (now() < end && !step(lookup, target, wake, how)) withTimeoutOrNull(250) { wake.receive() }
        } finally {
            pending.entries.removeIf { it.value.lookup === lookup }
        }
    }

    /**
     * Sends what may be sent, expires late questions; true once the lookup is over. The questions
     * are chosen under the lookup's lock but sent outside it: sending takes the engine's session
     * lock, and the alert thread takes the lookup's lock while the engine may wait for it.
     */
    private fun step(lookup: ScrapeLookup, target: ByteArray, wake: Channel<Unit>, how: (DhtNode, ByteArray, Long) -> Boolean): Boolean {
        val t = now()
        pending.entries.filter { it.value.lookup === lookup && t - it.value.at > questionTimeoutMs }.forEach { e ->
            if (pending.remove(e.key) != null) synchronized(lookup) { lookup.onTimeout(e.value.node) }
        }
        val toAsk = synchronized(lookup) { generateSequence { lookup.next() }.toList() }
        for (n in toAsk) {
            val s = seq.getAndIncrement()
            pending[s] = Pending(lookup, n, t, wake)
            questions.incrementAndGet()
            if (!runCatching { how(n, target, s) }.getOrDefault(false) && pending.remove(s) != null) {
                synchronized(lookup) { lookup.onTimeout(n) }
            }
        }
        return synchronized(lookup) { lookup.finished() }
    }

    fun onAnswer(
        userdata: Long,
        nodes: List<DhtNode>,
        seeds: ByteArray?,
        peers: ByteArray?,
        values: List<Pair<String, Int>> = emptyList(),
        name: String? = null,
    ) {
        val p = pending.remove(userdata) ?: return
        synchronized(p.lookup) { p.lookup.onAnswer(p.node, nodes, seeds, peers, values, name) }
        p.wake.trySend(Unit)
    }

    fun onTimeout(userdata: Long) {
        val p = pending.remove(userdata) ?: return
        synchronized(p.lookup) { p.lookup.onTimeout(p.node) }
        p.wake.trySend(Unit)
    }

    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        /**
         * Request numbers of scrapes start here, far from the pings' (which count from 0). Below
         * 2^31: libtorrent carries the number as a pointer, 32 bits wide on armeabi-v7a.
         */
        const val SEQ_BASE = 1L shl 30
    }
}
