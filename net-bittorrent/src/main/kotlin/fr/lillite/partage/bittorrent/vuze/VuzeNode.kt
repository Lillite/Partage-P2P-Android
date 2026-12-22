package fr.lillite.partage.bittorrent.vuze

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * One node of the Vuze/BiglyBT DHT on its own UDP [socket] (never libtorrent's: the two DHTs do not
 * share a format). It answers the four requests a full node answers (ping, find node, find value,
 * store) and sends them for [VuzeLookup]. [external] is the address the others see: learnt from
 * the « address wrong » error a node sends when ours does not match its id.
 */
class VuzeNode(
    private val socket: DatagramSocket,
    val network: Int = VuzeWire.NETWORK_V4,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) : Closeable {
    private val random = SecureRandom()
    private val instanceId = random.nextInt()
    private val transactions = AtomicInteger(random.nextInt())
    private val pending = ConcurrentHashMap<Int, Pair<Long, CompletableFuture<VuzeReply>>>()

    @Volatile var external: InetSocketAddress = socket.localSocketAddress as InetSocketAddress
        private set

    /** True once a node we never asked anything reached us: others may then route through us. */
    @Volatile var routable = false

    @Volatile private var self = VuzeContact(external, VuzeWire.VERSION)

    /** Rebuilt around our new id when our address changes (the id comes from it). */
    @Volatile var table = VuzeTable(self.id)
        private set
    val store = VuzeStore()
    val sent = AtomicLong()

    /** Last failure to send a request (no route, socket closed), for the diagnostics. */
    @Volatile var lastSendError: IOException? = null
        private set
    val received = AtomicLong()
    private val asked = ConcurrentHashMap.newKeySet<InetSocketAddress>()

    @Volatile private var open = true
    private val reader = Thread({ readLoop() }, "dht-vuze").apply {
        isDaemon = true
        start()
    }

    val id: ByteArray get() = self.id

    /** Sets the address the others see (from a « wrong address » error, or the port mapping). */
    fun learnExternal(a: InetSocketAddress) {
        if (a == external) return
        log("Adresse vue par le DHT Vuze : ${a.address.hostAddress}:${a.port}")
        external = a
        self = VuzeContact(a, VuzeWire.VERSION)
        val old = table
        table = VuzeTable(self.id).also { t -> old.all().forEach { t.seen(it, clock()) } }
    }

    /**
     * Sends [ask] to [to]; the reply, or null after [timeoutMs]. A « wrong address » error teaches
     * us our address and the request is sent once more with it.
     */
    fun ask(to: InetSocketAddress, ask: VuzeAsk, timeoutMs: Long = TIMEOUT_MS, version: Int = VuzeWire.VERSION): CompletableFuture<VuzeReply?> =
        send(to, ask, timeoutMs, version).thenCompose { r ->
            val e = r?.answer as? VuzeAnswer.Error
            if (e?.type == VuzeWire.ERROR_ADDRESS_WRONG && e.seen != null && e.seen != external) {
                learnExternal(e.seen)
                send(to, ask, timeoutMs, version)
            } else {
                CompletableFuture.completedFuture(r)
            }
        }

    private fun send(to: InetSocketAddress, ask: VuzeAsk, timeoutMs: Long, version: Int): CompletableFuture<VuzeReply?> {
        val t = transactions.incrementAndGet()
        val connection = Long.MIN_VALUE or random.nextLong()
        val header = VuzeRequestHeader(version, VuzeWire.VENDOR_NONE, network, VuzeWire.VERSION, external, instanceId, clock())
        val f = CompletableFuture<VuzeReply>()
        pending[t] = connection to f
        if (asked.size > MAX_ASKED) asked.clear()
        asked += to
        try {
            val bytes = VuzeCodec.encode(VuzeRequest(connection, t, header, ask))
            socket.send(DatagramPacket(bytes, bytes.size, to))
            sent.incrementAndGet()
        } catch (e: IOException) {
            // no route, socket closed: the ask fails like a timeout; the cause stays readable for the diagnostics
            lastSendError = e
            pending.remove(t)
            return CompletableFuture.completedFuture(null)
        }
        return f.orTimeout(timeoutMs, TimeUnit.MILLISECONDS).handle { r, _ -> pending.remove(t); r }
            .thenApply { r -> r?.also { onReply(to, it) } }
    }

    private fun onReply(from: InetSocketAddress, r: VuzeReply) {
        if (r.answer is VuzeAnswer.Error) return
        table.seen(VuzeContact(from, r.header.version), clock())
    }

    private fun readLoop() {
        val buf = ByteArray(VuzeWire.MAX_PACKET * 2)
        while (open) {
            val p = DatagramPacket(buf, buf.size)
            try {
                socket.receive(p)
            } catch (e: SocketException) {
                if (open) log("DHT Vuze : réception arrêtée (${e.message})")
                return
            } catch (_: IOException) {
                continue
            }
            received.incrementAndGet()
            val from = p.socketAddress as InetSocketAddress
            runCatching { onPacket(buf, p.length, from) }.onFailure { log("DHT Vuze : paquet illisible de $from (${it.message})") }
        }
    }

    private fun onPacket(buf: ByteArray, length: Int, from: InetSocketAddress) {
        if (!VuzeWire.isRequest(buf, length)) {
            val r = VuzeCodec.decodeReply(buf, length)
            val (connection, f) = pending[r.transactionId] ?: return
            if (connection == r.connectionId) f.complete(r)
            return
        }
        val request = VuzeCodec.decodeRequest(buf, length) ?: return
        if (request.header.network != network) return
        if (from !in asked) routable = true
        val started = clock()
        val answer = VuzeServer.answer(this, request, from)
        val version = minOf(request.header.version, VuzeWire.VERSION)
        val header = VuzeReplyHeader(version, VuzeWire.VENDOR_NONE, network, instanceId, processingMs = (clock() - started).toInt())
        val action = if (answer is VuzeAnswer.Error) VuzeWire.ERROR else VuzeWire.replyOf(request.action)
        val bytes = VuzeCodec.encode(VuzeReply(action, request.transactionId, request.connectionId, header, answer))
        socket.send(DatagramPacket(bytes, bytes.size, from))
        sent.incrementAndGet()
    }

    internal fun now(): Long = clock()

    override fun close() {
        open = false
        socket.close()
        pending.values.forEach { it.second.complete(null) }
        reader.join(JOIN_MS)
    }

    companion object {
        const val TIMEOUT_MS = 10_000L
        const val JOIN_MS = 2_000L

        /** Addresses we asked (to tell an unsolicited request, proof that others reach us). */
        const val MAX_ASKED = 8_192
    }
}

/** How our node answers a request (DHTControlImpl's *Request handlers, the parts a node must do). */
internal object VuzeServer {
    fun answer(node: VuzeNode, r: VuzeRequest, from: InetSocketAddress): VuzeAnswer {
        val now = node.now()
        // the address it gives must give the id the address we see gives: else tell it (it learns its address)
        val claimed = VuzeContact(r.header.originator, r.header.originatorVersion)
        val seen = VuzeContact(from, r.header.originatorVersion)
        if (!claimed.id.contentEquals(seen.id)) return VuzeAnswer.Error(VuzeWire.ERROR_ADDRESS_WRONG, from)
        node.table.seen(seen, now)
        return when (val a = r.ask) {
            VuzeAsk.Ping -> VuzeAnswer.Ping

            is VuzeAsk.FindNode -> VuzeAnswer.FindNode(
                node.store.tokenFor(from),
                node.table.closest(a.id) { it.address == from },
                if (node.routable) VuzeWire.NODE_ROUTABLE else 0,
                node.table.size(),
            )

            is VuzeAsk.FindValue -> {
                val values = node.store.get(a.key, now, a.max.coerceAtLeast(1))
                if (values.isEmpty()) VuzeAnswer.FindValue(null, node.table.closest(a.key) { it.address == from }) else VuzeAnswer.FindValue(values, emptyList())
            }

            is VuzeAsk.Store -> {
                if (a.randomId == node.store.tokenFor(from)) {
                    a.keys.zip(a.values).forEach { (k, vs) -> vs.forEach { v -> node.store.put(k, v, now) } }
                }
                // a wrong token stores nothing (DHTControlImpl does the same, silently)
                VuzeAnswer.Store(ByteArray(a.keys.size) { VuzeWire.DIV_NONE.toByte() })
            }
        }
    }
}
