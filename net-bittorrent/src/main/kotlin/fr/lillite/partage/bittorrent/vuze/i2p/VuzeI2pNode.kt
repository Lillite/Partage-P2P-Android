package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.DatagramLink
import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.i2p.I2pDht
import fr.lillite.partage.bittorrent.vuze.VuzeAsk
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.VuzeNet
import fr.lillite.partage.bittorrent.vuze.VuzeReply
import fr.lillite.partage.bittorrent.vuze.VuzeReplyHeader
import fr.lillite.partage.bittorrent.vuze.VuzeStore
import fr.lillite.partage.bittorrent.vuze.VuzeTable
import fr.lillite.partage.bittorrent.vuze.VuzeWire
import fr.lillite.partage.bittorrent.vuze.actionOf
import java.io.Closeable
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * LF-19: a node of BiglyBT's anonymous Vuze DHT, the one its I2P plugin runs for the chat
 * (DHTAZClient on DHTTransportAZ on DHTTransportI2PRealImpl), on our own I2P destination.
 *
 * Requests go as « azrequest » queries of the I2P DHT: a signed datagram to the node's query port,
 * the Vuze request in `a.p`, `_v` « AZ4 »; the reply comes back unsigned to our query port + 1 and is
 * matched by its 8-byte `t`. A node gives a `token` in its replies, sent back with every later
 * request to it (its anti-spoofing « random id 2 »). Like BiglyBT's chat client the node sleeps: it
 * answers no request, and only takes the DATA requests marked `z` (msg-sync's calls), so that no
 * one routes through a phone.
 *
 * The NID follows the secure form of I2P's DHT (the first bytes of our destination's hash, the
 * port mixed in): [savedNid] keeps the one others may remember.
 */
// one node's whole life on one destination (asks, replies, data in): one class, as DHTTransportI2PRealImpl
@Suppress("TooManyFunctions")
class VuzeI2pNode(
    private val link: DatagramLink,
    myDestination: String,
    val queryPort: Int,
    savedNid: ByteArray? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    override val timeoutMs: Long = TIMEOUT_MS,
) : VuzeNet, Closeable {
    private val myHash: ByteArray = I2pAddr.hashOf(myDestination) ?: throw IllegalArgumentException("destination I2P invalide")

    val nid: ByteArray = savedNid?.takeIf { I2pDht.Node.valid(it, myHash, queryPort) } ?: ByteArray(20).also { n ->
        random.nextBytes(n)
        System.arraycopy(myHash, 0, n, 0, 6)
        n[4] = (n[4].toInt() xor (queryPort shr 8)).toByte()
        n[5] = (n[5].toInt() xor queryPort).toByte()
    }

    override val self: VuzeContact = VuzeAz.contactOf(nid, myHash, queryPort, VuzeAz.VERSION, myDestination)
    override val table = VuzeTable(nid)
    override val store = VuzeStore()

    @Volatile override var onData: ((VuzeAsk.Data, VuzeContact, Long) -> Unit)? = null

    private val instanceId = random.nextInt()

    /** DHTTransportAZ.TIME_OFFSET: our clock as told, a fixed ±2 minutes off, as BiglyBT's own. */
    private val timeOffset = random.nextInt(4 * 60_000) - 2 * 60_000L

    private class Pending(
        val to: VuzeContact,
        val ask: VuzeAsk?,
        val reply: CompletableFuture<VuzeReply?>? = null,
        val nodes: CompletableFuture<List<VuzeContact>>? = null,
    )

    private val pending = ConcurrentHashMap<String, Pending>()

    /** The token each contact gave (by NID), sent back with our next requests to it. */
    private val tokens = lru<ByteArray>()

    /** Full destinations learnt (by hash), so that a send needs no lookup by the router. */
    private val dests = lru<String>()

    /** DHTTransportAZ.MAX_DATA_SIZE: BiglyBT's DATA pieces on I2P, where each round trip takes seconds. */
    override val maxData: Int get() = MAX_DATA_PIECE

    val sent = AtomicLong()
    val received = AtomicLong()

    @Volatile private var open = true

    // CompletableFuture.orTimeout exists on Android only from API 31 (the app runs from 28)
    private val timeouts = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "dht-vuze-i2p-delais").apply { isDaemon = true } }.apply {
        removeOnCancelPolicy = true
    }

    override fun now(): Long = clock()

    override fun reachable(c: VuzeContact): Boolean {
        val ref = c.i2p ?: return false
        return open && c.version >= VuzeAz.MIN_VERSION && ref.hash != self.i2p?.hash
    }

    override fun newConnection(): Long = Long.MIN_VALUE or random.nextLong()

    override fun ask(to: VuzeContact, ask: VuzeAsk, timeoutMs: Long): CompletableFuture<VuzeReply?> {
        if (ask is VuzeAsk.Data || !reachable(to) || pending.size >= MAX_PENDING) return CompletableFuture.completedFuture(null)
        val t = ByteArray(8).also(random::nextBytes)
        val f = CompletableFuture<VuzeReply?>()
        return await(VuzeAz.hex(t), Pending(to, ask, f), f, null, timeoutMs) { send(to, t, ask, VuzeAz.encode(ask), wake = false) }
    }

    /** Keeps [f] under [key] until its reply or [timeoutMs]; [none] at once when [send] could not send it. */
    private fun <T> await(key: String, entry: Pending, f: CompletableFuture<T>, none: T, timeoutMs: Long, send: () -> Boolean): CompletableFuture<T> {
        pending[key] = entry
        val overdue = if (send()) runCatching { timeouts.schedule({ expire(key, f, none) }, timeoutMs, TimeUnit.MILLISECONDS) }.getOrNull() else null
        if (overdue == null) {
            pending.remove(key)
            return CompletableFuture.completedFuture(none)
        }
        f.whenComplete { _, _ -> overdue.cancel(false) }
        return f
    }

    private fun <T> expire(key: String, f: CompletableFuture<T>, none: T) {
        pending.remove(key)
        f.complete(none)
    }

    /**
     * The nodes [to] knows closest to [target], by the I2P DHT's own find_node (DHTAZ fills its Vuze
     * table from the I2P DHT's contacts the same way): compact entries, which carry no version; they
     * are taken as speaking the current one until they answer.
     */
    fun findNodes(to: VuzeContact, target: ByteArray = nid): CompletableFuture<List<VuzeContact>> {
        val ref = to.i2p
        if (ref == null || !open || pending.size >= MAX_PENDING) return CompletableFuture.completedFuture(emptyList())
        val t = ByteArray(8).also(random::nextBytes)
        val f = CompletableFuture<List<VuzeContact>>()
        val msg = mapOf("y" to "q", "t" to t, "q" to "find_node", "a" to mapOf("id" to nid, "target" to target, "_v" to "AZ${VuzeAz.VERSION}"))
        val dest = ref.dest ?: synchronized(dests) { dests[ref.hash] } ?: to.address.hostString
        return await(VuzeAz.hex(t), Pending(to, null, nodes = f), f, emptyList(), timeoutMs) {
            runCatching { link.sendRepliable(dest, to.address.port, Bencode.encode(msg)) }.onSuccess { sent.incrementAndGet() }.isSuccess
        }
    }

    /** msg-sync's packets: one way, and marked `z` so that a sleeping node takes them too. */
    override fun sendData(to: VuzeContact, connection: Long, data: VuzeAsk.Data): Boolean {
        if (!reachable(to)) return false
        val p = VuzeAz.encode(data).also { it["c"] = connection }
        return send(to, ByteArray(8).also(random::nextBytes), data, p, wake = true)
    }

    private fun send(to: VuzeContact, t: ByteArray, ask: VuzeAsk, p: MutableMap<String, Any>, wake: Boolean): Boolean {
        val ref = to.i2p ?: return false
        p["_m"] = VuzeAz.method(ask).toLong()
        p["_i"] = instanceId.toLong()
        p["_t"] = clock() + timeOffset
        p["_f"] = VuzeAz.FLAG_SLEEPING.toLong()
        val args = mutableMapOf<String, Any>("p" to p, "id" to nid, "_v" to "AZ${VuzeAz.VERSION}")
        synchronized(tokens) { tokens[ref.nid] }?.let { args["token"] = it }
        val msg = mutableMapOf<String, Any>("y" to "q", "t" to t, "q" to "azrequest", "a" to args)
        if (wake) msg["z"] = 0L
        val dest = ref.dest ?: synchronized(dests) { dests[ref.hash] } ?: to.address.hostString
        return runCatching { link.sendRepliable(dest, to.address.port, Bencode.encode(msg)) }.onSuccess { sent.incrementAndGet() }.isSuccess
    }

    /** A signed datagram on our query port: only msg-sync's DATA requests are taken (we sleep). */
    fun onRepliable(srcDest: String, fromPort: Int?, payload: ByteArray) {
        if (!open) return
        received.incrementAndGet()
        val args = decode(payload)?.let(::dataArgs) ?: return
        val from = senderOf(srcDest, fromPort, args) ?: return
        val (data, connection) = (args["p"] as? Map<*, *>)?.let(VuzeAz::data) ?: return
        // a DATA sender's token is not kept: only those of nodes that answered our requests (no eviction by strangers)
        learn(from, null)
        runCatching { onData?.invoke(data, from, connection) }
    }

    /** The arguments of a z-marked « azrequest » carrying a DATA request, or null. */
    private fun dataArgs(m: Map<String, Any>): Map<*, *>? {
        val args = m["a"] as? Map<*, *>
        val p = args?.get("p") as? Map<*, *>
        val request = m["y"].str() == "q" && m["q"].str() == "azrequest" && m.containsKey("z")
        return args.takeIf { request && (p?.get("_m") as? Long)?.toInt() == VuzeAz.DATA }
    }

    /** The sender of [args]: its secure NID matches the signed source and the port it sent from, version 2 or more. */
    @Suppress("ReturnCount") // each check of the sender ends the reading
    private fun senderOf(srcDest: String, fromPort: Int?, args: Map<*, *>): VuzeContact? {
        val hash = I2pAddr.hashOf(srcDest) ?: return null
        val theirNid = (args["id"] as? ByteArray)?.takeIf { it.size == 20 } ?: return null
        val port = I2pDht.Node.portOf(theirNid, hash)
        val wrongPort = fromPort != null && fromPort > 0 && fromPort != port
        if (port <= 0 || wrongPort) return null
        val version = VuzeAz.version(args["_v"]).takeIf { it >= VuzeAz.MIN_VERSION } ?: return null
        return VuzeAz.contactOf(theirNid, hash, port, version, srcDest)
    }

    /** An unsigned datagram on our reply port: the replies to our requests. */
    fun onRaw(payload: ByteArray) {
        if (!open) return
        received.incrementAndGet()
        val m = decode(payload) ?: return
        val type = m["y"].str()?.takeIf { it == "r" || it == "e" } ?: return
        val p = (m["t"] as? ByteArray)?.let { pending.remove(VuzeAz.hex(it)) } ?: return
        // an error (« e ») answers nothing
        val r = (m["r"] as? Map<*, *>)?.takeIf { type == "r" }
        p.nodes?.complete(compactNodes(r?.get("nodes") as? ByteArray))
        p.reply?.complete(r?.let { replyOf(p, it) })
    }

    /** The reply [r] to the request [p], or null when it answers something else or speaks too old a version. */
    private fun replyOf(p: Pending, r: Map<*, *>): VuzeReply? {
        val body = r["p"] as? Map<*, *>
        val ask = p.ask
        val answer = (if (ask != null && body != null) VuzeAz.answer(ask, body, nid) else null) ?: return null
        val version = VuzeAz.version(r["_v"]).takeIf { it >= VuzeAz.MIN_VERSION } ?: return null
        val from = VuzeContact(p.to.address, version, p.to.i2p)
        learn(from, r["token"] as? ByteArray)
        table.seen(from, clock())
        val header = VuzeReplyHeader(version, VuzeWire.VENDOR_NONE, NETWORK, ((body?.get("_i") as? Long) ?: 0L).toInt())
        return VuzeReply(VuzeWire.replyOf(actionOf(requireNotNull(ask))), 0, 0L, header, answer)
    }

    private fun compactNodes(b: ByteArray?): List<VuzeContact> {
        if (b == null) return emptyList()
        return (0 until minOf(b.size / I2pDht.Node.LENGTH, VuzeAz.MAX_CONTACTS)).mapNotNull { i ->
            I2pDht.Node.parse(b, i * I2pDht.Node.LENGTH)?.takeIf { !it.nid.contentEquals(nid) }?.let { n -> VuzeAz.contactOf(n.nid, n.hash, n.port, VuzeAz.VERSION) }
        }
    }

    private fun learn(c: VuzeContact, token: ByteArray?) {
        val ref = c.i2p ?: return
        if (token != null && token.size in 1..MAX_TOKEN) {
            synchronized(tokens) { tokens[ref.nid] = token }
        }
        ref.dest?.let {
            synchronized(dests) { dests[ref.hash] = it }
        }
    }

    /** Contacts to start from: the saved table, BiglyBT's bootstrap node. */
    fun seeds(saved: List<VuzeContact>): List<VuzeContact> = (saved + BOOTSTRAP).distinctBy { it.address }

    @Suppress("UNCHECKED_CAST")
    private fun decode(b: ByteArray): Map<String, Any>? = runCatching { Bencode.decode(b, MAX_DEPTH) as? Map<String, Any> }.getOrNull()

    private fun Any?.str(): String? = (this as? ByteArray)?.toString(Charsets.ISO_8859_1)

    override fun close() {
        open = false
        timeouts.shutdownNow()
        pending.values.forEach {
            it.reply?.complete(null)
            it.nodes?.complete(emptyList())
        }
        pending.clear()
    }

    companion object {
        /** DHTUtilsI2P.REQUEST_TIMEOUT: requests on I2P rarely complete in more than 30 s. */
        const val TIMEOUT_MS = 30_000L

        /** DHTUtilsI2P.DHT_NETWORK, as the replies' header tells. */
        const val NETWORK = 10

        /**
         * The DHT ports of BiglyBT's chat client: 10 000 + 100 × the index of its DHT (I2PHelperPlugin.getProxyDHT,
         * the « non mix » one = 1). Ours is the same, so that ours looks like any BiglyBT chat client.
         */
        const val CHAT_PORT = 10_100

        private const val MAX_PENDING = 256
        private const val MAX_TOKEN = 64
        private const val MAX_REMEMBERED = 4096
        private const val MAX_DATA_PIECE = 10 * 1024

        /** At most [MAX_REMEMBERED] entries, the oldest used dropped first (reads and writes under its own lock). */
        private fun <V> lru(): MutableMap<String, V> = object : LinkedHashMap<String, V>(MAX_REMEMBERED, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?) = size > MAX_REMEMBERED
        }
        private const val MAX_DEPTH = 12

        /**
         * BiglyBT's bootstrap node of its I2P DHTs, as its plugin builds it (I2PHelperRouterDHT: destination,
         * port 52896, NID in base 32). The only fixed entry: every other contact comes from the DHT.
         */
        val BOOTSTRAP: VuzeContact by lazy {
            val dest = "N0e4jfsxy~NYzyr-0bY1nwpnhTza8fn1wWr6IHHOmaIEnbEvgltJvyJn8LWvwlu589mUPhQXQb9BtMrkEan8RZSL4Vo2iFgMCxjTOnfA2dW1~" +
                "JpL0ddGM28OQITya-1YDgNZFmyX0Me-~RjJjTg31YNozDoosIQ-Uvz2s5aUrzI0gt0r3M4PFUThb0eefd51Yb-eEQMpBb-Hd~EU07yw46ljy2uP4tiEPlWt0l0YR8nb" +
                "eH0Eg6i3fCoSVgWpSeRjJ9vJeHvwGymO2rPHCSCPgIVwwyqNYpgkqGWnn9Qg97Wc-zrTBiRJp0Dn4lcYvkbbeBrblZDOy6PnPFp33-WZ7lcaVeR6uNGqphQxCYv8pbti5Q9" +
                "QYcc6IzYpvzsgDCbIVhuzQ9Px2-l6qVg6S-i-cYwQfxBYnVSyVmryuGSkIha2AezYJk2~0k7-byeJ0q57Re~aZy6boIDa2qtaOyi-RDbCWAoIIfOycwkAvqf5nG8KOVwGzvF" +
                "EjYuExyP3f9ZlAAAA"
            val hash = requireNotNull(I2pAddr.hashOf(dest))
            VuzeAz.contactOf(base32("6d3dh2bwrafjdx4ba46zb6jvbnnt2g3r"), hash, BOOTSTRAP_PORT, VuzeAz.VERSION, dest)
        }

        private const val BOOTSTRAP_PORT = 52_896

        /** I2P's base 32 (RFC 4648 alphabet in lower case, no padding). */
        internal fun base32(s: String): ByteArray {
            val alphabet = "abcdefghijklmnopqrstuvwxyz234567"
            val out = java.io.ByteArrayOutputStream()
            var buffer = 0
            var bits = 0
            for (ch in s.lowercase()) {
                val v = alphabet.indexOf(ch)
                require(v >= 0) { "base 32 : $ch" }
                buffer = (buffer shl 5) or v
                bits += 5
                if (bits >= 8) {
                    out.write((buffer shr (bits - 8)) and 0xff)
                    bits -= 8
                }
            }
            return out.toByteArray()
        }
    }
}
