package fr.lillite.partage.bittorrent.i2p

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Datagrams through the I2P router, sent from our DHT query port. */
interface DatagramLink {
    /** Signed datagram (I2CP protocol 17), for queries. [dest]: base64 destination or "<b32>.b32.i2p". */
    fun sendRepliable(dest: String, toPort: Int, payload: ByteArray)

    /** Unsigned datagram (protocol 18), for replies and announces. */
    fun sendRaw(dest: String, toPort: Int, payload: ByteArray)
}

/** I2P addresses: base64 with I2P's alphabet, SHA-256 hashes, b32 names. */
object I2pAddr {
    fun decode64(s: String): ByteArray = Base64.getDecoder().decode(s.trim().replace('-', '+').replace('~', '/'))
    fun encode64(b: ByteArray): String = Base64.getEncoder().encodeToString(b).replace('+', '-').replace('/', '~')
    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    /** Hash of a base64 destination, null when it is not valid base64. */
    fun hashOf(dest: String): ByteArray? = runCatching { decode64(dest) }.getOrNull()?.takeIf { it.size >= 387 }?.let(::sha256)

    private const val B32 = "abcdefghijklmnopqrstuvwxyz234567"

    fun b32(hash: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0; var bits = 0
        for (x in hash) {
            buffer = (buffer shl 8) or (x.toInt() and 0xFF); bits += 8
            while (bits >= 5) { sb.append(B32[(buffer shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(B32[(buffer shl (5 - bits)) and 31])
        return "$sb.b32.i2p"
    }
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

/**
 * DHT of i2psnark (I2P's built-in BitTorrent client), the only DHT on I2P: Kademlia over I2P
 * datagrams, specified at i2p.net/en/docs/applications/bittorrent. Queries are signed datagrams
 * to the node's query port, replies and announces raw datagrams to query port + 1. A node is
 * 20-byte ID + 32-byte destination hash + query port; the ID starts with the first 6 bytes of
 * the hash, bytes 4-5 XOR the port, so the port of a querier is read back from its ID. Peers are
 * 32-byte destination hashes.
 *
 * Nodes come from BitTorrent peers ("i2p_dht" extension message) and from the replies.
 */
class I2pDht(
    private val link: DatagramLink,
    myDestination: String,
    val queryPort: Int,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    class Node(val nid: ByteArray, val hash: ByteArray, val port: Int) {
        @Volatile var dest: String? = null
        @Volatile var lastSeen = 0L
        @Volatile var fails = 0
        @Volatile var pingedAt = 0L
        val key: String get() = nid.hex()
        val address: String get() = dest ?: I2pAddr.b32(hash)

        fun compact(): ByteArray = nid + hash + byteArrayOf((port shr 8).toByte(), port.toByte())

        companion object {
            /** Checks that [nid] matches [hash] and [port] (secure node IDs). */
            fun valid(nid: ByteArray, hash: ByteArray, port: Int): Boolean =
                nid.size == 20 && hash.size == 32 && port in 1..65534 &&
                    (0..3).all { nid[it] == hash[it] } &&
                    ((nid[4].toInt() xor (port shr 8)) and 0xFF) == (hash[4].toInt() and 0xFF) &&
                    ((nid[5].toInt() xor port) and 0xFF) == (hash[5].toInt() and 0xFF)

            /** Port encoded in a secure node ID, or -1. */
            fun portOf(nid: ByteArray, hash: ByteArray): Int {
                if (nid.size != 20 || hash.size != 32 || (0..3).any { nid[it] != hash[it] }) return -1
                val p = (((nid[4].toInt() xor hash[4].toInt()) and 0xFF) shl 8) or ((nid[5].toInt() xor hash[5].toInt()) and 0xFF)
                return if (p in 1..65534) p else -1
            }

            fun parse(b: ByteArray, off: Int): Node? {
                if (off + LENGTH > b.size) return null
                val nid = b.copyOfRange(off, off + 20)
                val hash = b.copyOfRange(off + 20, off + 52)
                val port = ((b[off + 52].toInt() and 0xFF) shl 8) or (b[off + 53].toInt() and 0xFF)
                return if (valid(nid, hash, port)) Node(nid, hash, port) else null
            }

            const val LENGTH = 54
        }
    }

    data class LookupResult(val peers: List<ByteArray>, val announcedTo: Int = 0, val queried: Int = 0)

    data class Stats(val nodes: Int, val torrents: Int, val storedPeers: Int, val rxPackets: Long, val txPackets: Long, val bootstrapped: Boolean)

    val myHash: ByteArray = I2pAddr.hashOf(myDestination) ?: throw IllegalArgumentException("destination I2P invalide")
    val myNid: ByteArray = ByteArray(20).also { n ->
        random.nextBytes(n)
        System.arraycopy(myHash, 0, n, 0, 6)
        n[4] = (n[4].toInt() xor (queryPort shr 8)).toByte()
        n[5] = (n[5].toInt() xor queryPort).toByte()
    }

    private val nodes = ConcurrentHashMap<String, Node>()
    private val blacklist = ConcurrentHashMap<String, Long>()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val outTokens = ConcurrentHashMap<String, Pair<Node, Long>>()
    private val inTokens = ConcurrentHashMap<String, Pair<ByteArray, Long>>()
    /** Our own tracker: info hash -> peer hash -> (seed, expiry). */
    private val tracker = ConcurrentHashMap<String, ConcurrentHashMap<String, Pair<Boolean, Long>>>()

    /** IP-3: told each info-hash another node asks or announces to us (the I2P catalogue reads them). */
    @Volatile var onHeard: ((ByteArray) -> Unit)? = null

    private fun heard(ih: ByteArray) {
        onHeard?.let { f -> runCatching { f(ih) } }
    }
    private val rx = AtomicLong()
    private val tx = AtomicLong()

    private class Pending(val node: Node, val infoHash: ByteArray?, val reply: CompletableDeferred<Map<String, Any>?>, val sentAt: Long, val silence: Long)

    fun stats() = Stats(nodes.size, tracker.size, tracker.values.sumOf { it.size }, rx.get(), tx.get(), nodes.size >= K)

    fun knownNodes(): List<Node> = nodes.values.toList()

    // ---- Bootstrap and persistence

    /** A peer told us its DHT query port: ping it, it joins the table when it answers. */
    fun addNodeHint(hash: ByteArray, port: Int, dest: String? = null) {
        if (hash.size != 32 || port !in 1..65534 || hash.contentEquals(myHash)) return
        if (nodes.values.any { it.hash.contentEquals(hash) && it.port == port && clock() - it.lastSeen < 10 * MINUTE }) return
        val n = Node(ByteArray(20), hash, port).also { it.dest = dest }
        query(n, mapOf("q" to "ping", "a" to mapOf<String, Any>()), null)
    }

    /** Saved table: 54-byte compact entries. */
    fun export(): ByteArray = nodes.values.sortedByDescending { it.lastSeen }.take(MAX_NODES).fold(ByteArray(0)) { a, n -> a + n.compact() }

    fun import(b: ByteArray) {
        var off = 0
        while (off + Node.LENGTH <= b.size) {
            Node.parse(b, off)?.let { if (!it.hash.contentEquals(myHash)) heardAbout(it) }
            off += Node.LENGTH
        }
    }

    // ---- Lookups

    /** Peers of [infoHash] (20-byte BitTorrent info hash). With [announce], tells the closest nodes we have it too. */
    suspend fun getPeers(infoHash: ByteArray, announce: Boolean = false, seed: Boolean = false, noSeed: Boolean = false, maxWaitMs: Long = 90_000): LookupResult {
        require(infoHash.size == 20)
        val found = LinkedHashMap<String, ByteArray>()
        val responders = ArrayList<Node>()
        val queried = HashSet<String>()
        val shortlist = LinkedHashMap<String, Node>()
        closest(infoHash, K * 2).forEach { shortlist[it.key] = it }
        // our own store counts too
        tracker[infoHash.hex()]?.forEach { (k, v) -> if (!(noSeed && v.first)) found[k] = k.unhex() }
        val deadline = clock() + maxWaitMs
        while (clock() < deadline) {
            // the 2K closest known nodes are all asked: on a small, loosely connected DHT the
            // storers seen by the announcer and by us overlap there, not only in the K closest
            val next = shortlist.values.sortedWith(byDistance(infoHash)).take(2 * K).filter { it.key !in queried }.take(ALPHA)
            if (next.isEmpty()) break
            next.forEach { queried += it.key }
            val replies = coroutineScope {
                next.map { n ->
                    async {
                        val args = mutableMapOf<String, Any>("info_hash" to infoHash)
                        if (noSeed) args["noseed"] = 1
                        n to awaitReply(query(n, mapOf("q" to "get_peers", "a" to args), infoHash), deadline)
                    }
                }.awaitAll()
            }
            for ((n, r) in replies) {
                if (r == null) continue
                responders += n
                r.bytes("nodes")?.let { b -> parseNodes(b).forEach { if (it.key !in shortlist) shortlist[it.key] = it } }
                r.list("values")?.forEach { v -> (v as? ByteArray)?.takeIf { it.size == 32 }?.let { found[it.hex()] = it } }
            }
            if (found.size >= MAX_WANT) break
        }
        var announced = 0
        if (announce) {
            val targets = responders.filter { inTokens[it.key] != null }.sortedWith(byDistance(infoHash)).take(K)
            coroutineScope {
                targets.map { n ->
                    async {
                        val tok = inTokens[n.key]?.first ?: return@async false
                        val args = mapOf("info_hash" to infoHash, "port" to 6881, "token" to tok, "seed" to if (seed) 1 else 0)
                        awaitReply(query(n, mapOf("q" to "announce_peer", "a" to args), null, raw = true), clock() + QUERY_TIMEOUT) != null
                    }
                }.awaitAll().count { it }
            }.also { announced = it }
        }
        found.remove(myHash.hex())
        return LookupResult(found.values.toList(), announced, queried.size)
    }

    /** Walks towards our own ID (or [target]) to fill the table. */
    suspend fun explore(target: ByteArray = myNid, maxWaitMs: Long = 60_000) {
        val queried = HashSet<String>()
        val deadline = clock() + maxWaitMs
        while (clock() < deadline) {
            val next = closest(target, K * 2).filter { it.key !in queried }.take(ALPHA)
            if (next.isEmpty()) return
            next.forEach { queried += it.key }
            coroutineScope {
                next.map { n -> async { awaitReply(query(n, mapOf("q" to "find_node", "a" to mapOf("target" to target)), null), deadline) } }.awaitAll()
            }
        }
    }

    /** Expiry of old entries; call about once a minute. Returns the nodes to ping. */
    fun maintenance(): List<Node> {
        val now = clock()
        for ((t, p) in pending) {
            if (now - p.sentAt <= QUERY_TIMEOUT + MINUTE || !pending.remove(t, p)) continue
            p.reply.complete(null)
            // a ping nobody waits for: unanswered while others are heard, it counts against its node,
            // otherwise dead nodes stay for ever; when nothing comes in at all, our own tunnels are down
            val listening = p.silence < SILENT && lastHeard >= p.sentAt
            if (listening && (nodes[p.node.key]?.lastSeen ?: 0) < p.sentAt) timeout(p.node)
        }
        outTokens.entries.removeIf { now > it.value.second }
        inTokens.entries.removeIf { now > it.value.second }
        blacklist.entries.removeIf { now - it.value > 67 * MINUTE }
        tracker.values.forEach { m -> m.entries.removeIf { now > it.value.second } }
        tracker.entries.removeIf { it.value.isEmpty() }
        nodes.entries.removeIf { now - it.value.lastSeen > 2 * 60 * MINUTE && it.value.fails > 0 }
        return nodes.values.filter { now - it.lastSeen > 15 * MINUTE && now - it.pingedAt > QUERY_TIMEOUT + 2 * MINUTE }.sortedBy { it.lastSeen }.take(8).onEach {
            it.pingedAt = now
            query(it, mapOf("q" to "ping", "a" to mapOf<String, Any>()), null)
        }
    }

    // ---- Datagrams in

    /** When a datagram last came in. */
    @Volatile private var lastHeard = 0L

    /** Signed datagram on our query port: queries only. [fromPort] when the router tells it. */
    fun onRepliable(srcDest: String, fromPort: Int?, payload: ByteArray) {
        rx.incrementAndGet()
        lastHeard = clock()
        val m = decode(payload) ?: return
        if (m.str("y") != "q") return
        val hash = I2pAddr.hashOf(srcDest) ?: return
        if (hash.contentEquals(myHash)) return
        val args = m.dict("a") ?: return
        val nid = args.bytes("id") ?: return
        val port = Node.portOf(nid, hash)
        if (port < 0 || (fromPort != null && fromPort > 0 && fromPort != port)) return
        val node = heardFrom(Node(nid, hash, port).also { it.dest = srcDest })
        node.dest = srcDest
        onQuery(m, node, args)
    }

    /** Raw datagram on our reply port: replies, errors, announces. */
    fun onRaw(payload: ByteArray) {
        rx.incrementAndGet()
        lastHeard = clock()
        val m = decode(payload) ?: return
        val t = m.bytes("t") ?: return
        when (m.str("y")) {
            "r", "e" -> {
                val p = pending.remove(t.hex()) ?: return
                if (m.str("y") == "e") { heardFrom(p.node); p.reply.complete(emptyMap()); return }
                val r = m.dict("r") ?: return p.reply.complete(null).let { }
                val id = r.bytes("id")
                var node = p.node
                if (id != null && !id.contentEquals(node.nid)) {
                    // first contact (ping of a hint): the ID becomes known now
                    if (!Node.valid(id, node.hash, node.port)) { p.reply.complete(null); return }
                    node = Node(id, node.hash, node.port).also { it.dest = p.node.dest }
                }
                node = heardFrom(node)
                node.fails = 0
                // explore and lookups both learn the nodes of every reply
                if (p.infoHash == null) r.bytes("nodes")?.let { parseNodes(it) }
                if (p.infoHash != null) r.bytes("token")?.takeIf { it.size in 1..64 }?.let { inTokens[node.key] = it to clock() + 8 * MINUTE }
                p.reply.complete(r)
            }
            "q" -> {
                // only announces arrive unsigned: the sender is the node the token was given to
                if (m.str("q") != "announce_peer") return
                val args = m.dict("a") ?: return
                val tok = args.bytes("token") ?: return
                val node = outTokens[tok.hex()]?.first ?: return
                onAnnounce(m, node, args)
            }
        }
    }

    private fun onQuery(m: Map<String, Any>, node: Node, args: Map<String, Any>) {
        val t = m.bytes("t") ?: return
        if (t.size > 16) return
        when (m.str("q")) {
            "ping" -> reply(node, t, mapOf())
            "find_node" -> {
                val target = args.bytes("target")?.takeIf { it.size == 20 } ?: return
                val exact = nodes[target.hex()]?.takeIf { it.key != node.key }
                val list = if (exact != null) listOf(exact) else closest(target, K).filter { it.key != node.key }
                reply(node, t, mapOf("nodes" to list.fold(ByteArray(0)) { a, n -> a + n.compact() }))
            }
            "get_peers" -> {
                val ih = args.bytes("info_hash")?.takeIf { it.size == 20 } ?: return
                heard(ih)
                val noSeed = args.long("noseed") == 1L
                val tok = ByteArray(8).also(random::nextBytes)
                if (outTokens.size >= MAX_TOKENS) outTokens.entries.minByOrNull { it.value.second }?.let { outTokens.remove(it.key) }
                outTokens[tok.hex()] = node to clock() + 10 * MINUTE
                val peers = tracker[ih.hex()]?.filter { !(noSeed && it.value.first) }?.keys?.filter { it != node.hash.hex() }.orEmpty()
                    .shuffled().take(MAX_WANT).map { it.unhex() }
                if (peers.isEmpty()) {
                    val list = closest(ih, K).filter { it.key != node.key }
                    reply(node, t, mapOf("token" to tok, "nodes" to list.fold(ByteArray(0)) { a, n -> a + n.compact() }))
                } else reply(node, t, mapOf("token" to tok, "values" to peers))
            }
            "announce_peer" -> onAnnounce(m, node, args)
        }
    }

    private fun onAnnounce(m: Map<String, Any>, sender: Node, args: Map<String, Any>) {
        val t = m.bytes("t") ?: return
        val ih = args.bytes("info_hash")?.takeIf { it.size == 20 } ?: return
        val tok = args.bytes("token") ?: return
        val owner = outTokens[tok.hex()]?.first ?: return
        if (!owner.hash.contentEquals(sender.hash)) return
        heard(ih)
        val seed = args.long("seed") == 1L
        val peers = tracker.getOrPut(ih.hex()) {
            if (tracker.size >= MAX_TORRENTS) tracker.entries.minByOrNull { it.value.size }?.let { tracker.remove(it.key) }
            ConcurrentHashMap()
        }
        if (peers.size >= MAX_PEERS_PER_TORRENT && !peers.containsKey(owner.hash.hex())) peers.entries.minByOrNull { it.value.second }?.let { peers.remove(it.key) }
        peers[owner.hash.hex()] = seed to clock() + 3 * 60 * MINUTE
        reply(owner, t, mapOf())
    }

    // ---- Datagrams out

    private fun query(n: Node, body: Map<String, Any>, infoHash: ByteArray?, raw: Boolean = false): Pending? {
        if (n.hash.contentEquals(myHash) || blacklist.containsKey(n.hash.hex())) return null
        val t = ByteArray(8).also(random::nextBytes)
        @Suppress("UNCHECKED_CAST")
        val args = (body["a"] as Map<String, Any>) + ("id" to myNid)
        val msg = body + mapOf("y" to "q", "t" to t, "a" to args)
        val p = Pending(n, infoHash, CompletableDeferred(), clock(), clock() - lastHeard)
        pending[t.hex()] = p
        val payload = Bencode.encode(msg)
        runCatching {
            if (raw) link.sendRaw(n.address, n.port + 1, payload) else link.sendRepliable(n.address, n.port, payload)
            tx.incrementAndGet()
        }.onFailure { pending.remove(t.hex()); p.reply.complete(null) }
        return p
    }

    private suspend fun awaitReply(p: Pending?, deadline: Long): Map<String, Any>? {
        p ?: return null
        val wait = minOf(QUERY_TIMEOUT, deadline - clock()).coerceAtLeast(1)
        val r = withTimeoutOrNull(wait) { p.reply.await() }
        if (r == null) {
            pending.values.remove(p)
            timeout(p.node)
        }
        return r
    }

    private fun reply(n: Node, t: ByteArray, r: Map<String, Any>) {
        val msg = mapOf("y" to "r", "t" to t, "r" to r + ("id" to myNid))
        runCatching { link.sendRaw(n.address, n.port + 1, Bencode.encode(msg)); tx.incrementAndGet() }
    }

    // ---- Table

    private fun heardFrom(n: Node): Node {
        val old = nodes[n.key]
        val node = old ?: n.also { if (n.nid.any { it != 0.toByte() }) put(it) }
        if (old != null && old.dest == null) old.dest = n.dest
        node.lastSeen = clock()
        node.fails = 0
        blacklist.remove(node.hash.hex())
        return node
    }

    private fun heardAbout(n: Node): Node {
        if (blacklist.containsKey(n.hash.hex())) return n
        return nodes[n.key] ?: n.also { it.lastSeen = clock(); put(it) }
    }

    private fun put(n: Node) {
        if (n.hash.contentEquals(myHash)) return
        if (nodes.size >= MAX_NODES) nodes.values.minByOrNull { it.lastSeen - it.fails * 10 * MINUTE }?.let { nodes.remove(it.key) }
        nodes[n.key] = n
    }

    private fun timeout(n: Node) {
        val known = nodes[n.key] ?: return
        if (++known.fails >= 3) {
            nodes.remove(known.key)
            blacklist[known.hash.hex()] = clock()
        }
    }

    private fun parseNodes(b: ByteArray): List<Node> {
        val out = ArrayList<Node>()
        var off = 0
        while (off + Node.LENGTH <= b.size && out.size < 3 * K) {
            Node.parse(b, off)?.let { out += heardAbout(it) }
            off += Node.LENGTH
        }
        return out
    }

    fun closest(target: ByteArray, k: Int): List<Node> = nodes.values.sortedWith(byDistance(target)).take(k)

    private fun byDistance(target: ByteArray) = Comparator<Node> { a, b ->
        for (i in 0 until 20) {
            val x = (a.nid[i].toInt() xor target[i].toInt()) and 0xFF
            val y = (b.nid[i].toInt() xor target[i].toInt()) and 0xFF
            if (x != y) return@Comparator x - y
        }
        0
    }

    private fun decode(b: ByteArray): Map<String, Any>? = runCatching {
        @Suppress("UNCHECKED_CAST")
        Bencode.decode(b) as? Map<String, Any>
    }.getOrNull()

    private fun String.unhex(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    companion object {
        const val K = 8
        const val ALPHA = 3
        const val MINUTE = 60_000L
        const val QUERY_TIMEOUT = 75_000L

        /** Beyond this without a datagram our own tunnels are probably down: silence then proves nothing about a node. */
        private const val SILENT = 20 * 60_000L
        const val MAX_NODES = 2000
        const val MAX_WANT = 150
        const val MAX_TOKENS = 5000
        const val MAX_TORRENTS = 800
        const val MAX_PEERS_PER_TORRENT = 300
    }
}
