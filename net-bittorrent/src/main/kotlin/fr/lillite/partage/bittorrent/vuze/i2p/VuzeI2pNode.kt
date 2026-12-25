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
    private val tokens = ConcurrentHashMap<String, ByteArray>()

    /** Full destinations learnt (by hash), so that a send needs no lookup by the router. */
    private val dests = ConcurrentHashMap<String, String>()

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
        if (ask is VuzeAsk.Data || !reachable(to)) return CompletableFuture.completedFuture(null)
        if (pending.size >= MAX_PENDING) return CompletableFuture.completedFuture(null)
        val t = ByteArray(8).also(random::nextBytes)
        val key = VuzeAz.hex(t)
        val f = CompletableFuture<VuzeReply?>()
        pending[key] = Pending(to, ask, f)
        if (!send(to, t, ask, VuzeAz.encode(ask), wake = false)) {
            pending.remove(key)
            return CompletableFuture.completedFuture(null)
        }
        val overdue = runCatching { timeouts.schedule({ pending.remove(key); f.complete(null) }, timeoutMs, TimeUnit.MILLISECONDS) }.getOrElse {
            pending.remove(key)
            return CompletableFuture.completedFuture(null)
        }
        f.whenComplete { _, _ -> overdue.cancel(false) }
        return f
    }

    /**
     * The nodes [to] knows closest to [target], by the I2P DHT's own find_node (DHTAZ fills its Vuze
     * table from the I2P DHT's contacts the same way): compact entries, which carry no version; they
     * are taken as speaking the current one until they answer.
     */
    fun findNodes(to: VuzeContact, target: ByteArray = nid): CompletableFuture<List<VuzeContact>> {
        val none = CompletableFuture.completedFuture(emptyList<VuzeContact>())
        val ref = to.i2p ?: return none
        if (!open || pending.size >= MAX_PENDING) return none
        val t = ByteArray(8).also(random::nextBytes)
        val key = VuzeAz.hex(t)
        val f = CompletableFuture<List<VuzeContact>>()
        pending[key] = Pending(to, null, nodes = f)
        val msg = mapOf("y" to "q", "t" to t, "q" to "find_node", "a" to mapOf("id" to nid, "target" to target, "_v" to "AZ${VuzeAz.VERSION}"))
        val dest = ref.dest ?: dests[ref.hash] ?: to.address.hostString
        val ok = runCatching { link.sendRepliable(dest, to.address.port, Bencode.encode(msg)) }.onSuccess { sent.incrementAndGet() }.isSuccess
        if (!ok) {
            pending.remove(key)
            return none
        }
        val overdue = runCatching { timeouts.schedule({ pending.remove(key); f.complete(emptyList()) }, timeoutMs, TimeUnit.MILLISECONDS) }.getOrElse {
            pending.remove(key)
            return none
        }
        f.whenComplete { _, _ -> overdue.cancel(false) }
        return f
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
        tokens[ref.nid]?.let { args["token"] = it }
        val msg = mutableMapOf<String, Any>("y" to "q", "t" to t, "q" to "azrequest", "a" to args)
        if (wake) msg["z"] = 0L
        val dest = ref.dest ?: dests[ref.hash] ?: to.address.hostString
        return runCatching { link.sendRepliable(dest, to.address.port, Bencode.encode(msg)) }.onSuccess { sent.incrementAndGet() }.isSuccess
    }

    /** A signed datagram on our query port: only msg-sync's DATA requests are taken (we sleep). */
    fun onRepliable(srcDest: String, fromPort: Int?, payload: ByteArray) {
        if (!open) return
        received.incrementAndGet()
        val m = decode(payload) ?: return
        if (m["y"].str() != "q" || !m.containsKey("z") || m["q"].str() != "azrequest") return
        val hash = I2pAddr.hashOf(srcDest) ?: return
        val args = m["a"] as? Map<*, *> ?: return
        val theirNid = (args["id"] as? ByteArray)?.takeIf { it.size == 20 } ?: return
        val port = I2pDht.Node.portOf(theirNid, hash)
        if (port <= 0 || (fromPort != null && fromPort > 0 && fromPort != port)) return
        val version = VuzeAz.version(args["_v"]).takeIf { it >= VuzeAz.MIN_VERSION } ?: return
        val p = args["p"] as? Map<*, *> ?: return
        if ((p["_m"] as? Long)?.toInt() != VuzeAz.DATA) return
        val (data, connection) = VuzeAz.data(p) ?: return
        val from = VuzeAz.contactOf(theirNid, hash, port, version, srcDest)
        learn(from, args["token"] as? ByteArray)
        runCatching { onData?.invoke(data, from, connection) }
    }

    /** An unsigned datagram on our reply port: the replies to our requests. */
    fun onRaw(payload: ByteArray) {
        if (!open) return
        received.incrementAndGet()
        val m = decode(payload) ?: return
        val t = m["t"] as? ByteArray ?: return
        val type = m["y"].str()
        if (type != "r" && type != "e") return
        val p = pending.remove(VuzeAz.hex(t)) ?: return
        val r = m["r"] as? Map<*, *>
        p.nodes?.let { f ->
            f.complete(if (type == "r") compactNodes(r?.get("nodes") as? ByteArray) else emptyList())
            return
        }
        val ask = p.ask ?: return
        val reply = p.reply ?: return
        val body = r?.get("p") as? Map<*, *>
        val answer = body?.let { VuzeAz.answer(ask, it, nid) }
        val version = VuzeAz.version(r?.get("_v"))
        if (type == "e" || r == null || answer == null || version < VuzeAz.MIN_VERSION) {
            reply.complete(null)
            return
        }
        val from = VuzeContact(p.to.address, version, p.to.i2p)
        learn(from, r["token"] as? ByteArray)
        table.seen(from, clock())
        val header = VuzeReplyHeader(version, VuzeWire.VENDOR_NONE, NETWORK, ((body["_i"] as? Long) ?: 0L).toInt())
        reply.complete(VuzeReply(VuzeWire.replyOf(actionOf(ask)), 0, 0L, header, answer))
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
            if (tokens.size >= MAX_REMEMBERED) tokens.clear()
            tokens[ref.nid] = token
        }
        ref.dest?.let {
            if (dests.size >= MAX_REMEMBERED) dests.clear()
            dests[ref.hash] = it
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
        pending.values.forEach { it.reply?.complete(null); it.nodes?.complete(emptyList()) }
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
