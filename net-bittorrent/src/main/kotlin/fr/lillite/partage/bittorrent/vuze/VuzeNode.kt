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
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * One node of the Vuze/BiglyBT DHT on its own UDP [socket] (never libtorrent's: the two DHTs do not
 * share a format). It answers the four requests a full node answers (ping, find node, find value,
 * store) and sends them for [VuzeLookup]. [external] is the address the others see: learnt from
 * the « address wrong » error a node sends when ours does not match its id.
 */
// the node's whole life on one socket (asks, replies, data, its address as others see it): one class, as DHTTransportUDPImpl
@Suppress("TooManyFunctions")
class VuzeNode(
    private val socket: DatagramSocket,
    val network: Int = VuzeWire.NETWORK_V4,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) : VuzeNet, Closeable {
    private val random = SecureRandom()
    private val instanceId = random.nextInt()
    private val transactions = AtomicInteger(random.nextInt())
    private val pending = ConcurrentHashMap<Int, Pair<Long, CompletableFuture<VuzeReply>>>()

    @Volatile var external: InetSocketAddress = socket.localSocketAddress as InetSocketAddress
        private set

    /** True once a node we never asked anything reached us: others may then route through us. */
    @Volatile var routable = false

    @Volatile override var self = VuzeContact(external, VuzeWire.VERSION)
        private set

    /** Rebuilt around our new id when our address changes (the id comes from it). */
    @Volatile override var table = VuzeTable(self.id)
        private set
    override val store = VuzeStore()
    override val timeoutMs: Long get() = TIMEOUT_MS
    val sent = AtomicLong()

    /** Last failure to send a request (no route, socket closed), for the diagnostics. */
    @Volatile var lastSendError: IOException? = null
        private set
    val received = AtomicLong()
    private val asked = ConcurrentHashMap.newKeySet<InetSocketAddress>()

    /** A node bound to the loopback (the tests): local addresses are then the only ones there are. */
    private val local = (socket.localAddress?.isLoopbackAddress == true)

    /** Changes of our address told by others, after the first: [reported] limits them (DHTTransportUDPImpl). */
    @Volatile private var confirmedAt = 0L
    private val candidates = ConcurrentHashMap<InetSocketAddress, MutableSet<java.net.InetAddress>>()

    /** Values of a FIND_VALUE reply spread over several packets (« more »), by transaction. */
    private val partial = ConcurrentHashMap<Int, MutableList<VuzeValue>>()

    @Volatile private var lastBadLog = 0L

    @Volatile private var open = true

    /** LF-18: where the DATA packets go ([VuzeTransfer]); none dropped them. Called on the reading thread: never blocks. */
    @Volatile override var onData: ((VuzeAsk.Data, VuzeContact, Long) -> Unit)? = null

    // Ask timeouts. CompletableFuture.orTimeout exists on Android only from API 31 (the app runs from 28):
    // one daemon thread per node completes the overdue asks, and a cancelled timeout leaves the queue at once.
    private val timeouts = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "dht-vuze-delais").apply { isDaemon = true } }.apply {
        removeOnCancelPolicy = true
    }
    private val reader = Thread({ readLoop() }, "dht-vuze").apply {
        isDaemon = true
        start()
    }

    override val id: ByteArray get() = self.id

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
    override fun ask(to: VuzeContact, ask: VuzeAsk, timeoutMs: Long): CompletableFuture<VuzeReply?> =
        ask(to.address, ask, timeoutMs, minOf(to.version, VuzeWire.VERSION))

    override fun reachable(c: VuzeContact): Boolean = c.i2p == null && reachable(c.address)

    fun ask(to: InetSocketAddress, ask: VuzeAsk, timeoutMs: Long = TIMEOUT_MS, version: Int = VuzeWire.VERSION): CompletableFuture<VuzeReply?> {
        if (!reachable(to)) return CompletableFuture.completedFuture(null)
        return send(to, ask, timeoutMs, version).thenCompose { r ->
            val seen = (r?.answer as? VuzeAnswer.Error)?.takeIf { it.type == VuzeWire.ERROR_ADDRESS_WRONG }?.seen
            if (seen != null && seen != external && reported(seen, to)) {
                send(to, ask, timeoutMs, version)
            } else {
                CompletableFuture.completedFuture(r)
            }
        }
    }

    /**
     * Whether we may talk with [a]: an address of the Internet of our family, never port 0, never
     * the phone's own network or the box (BiglyBT's checkAddress), except between test nodes on the loopback.
     */
    fun reachable(a: InetSocketAddress): Boolean {
        val ip = a.address ?: return false
        if (a.port == 0 || (ip is java.net.Inet6Address) != (network == VuzeWire.NETWORK_V6)) return false
        return if (local) ip.isLoopbackAddress else onTheInternet(ip)
    }

    /**
     * An address [by] says it sees for us (« wrong address » error): never of another family, never a
     * local one, never the teller's own. The first one is taken; after it, a change needs two nodes
     * telling the same and 5 minutes since the last one (DHTTransportUDPImpl.externalAddressChange).
     */
    internal fun reported(seen: InetSocketAddress, by: InetSocketAddress): Boolean {
        if (!reachable(seen) || seen.address == by.address) return false
        val now = clock()
        if (confirmedAt == 0L) {
            confirmedAt = now
            learnExternal(seen)
            return true
        }
        if (candidates.size > MAX_CANDIDATES) candidates.clear()
        val tellers = candidates.getOrPut(seen) { ConcurrentHashMap.newKeySet() }.apply { add(by.address) }
        if (tellers.size < CHANGE_TELLERS || now - confirmedAt < CHANGE_MIN_MS) return false
        candidates.clear()
        confirmedAt = now
        learnExternal(seen)
        return true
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
        // closed node: the timer is stopped, the ask ends at once like a timeout
        val overdue = runCatching { timeouts.schedule({ f.complete(null) }, timeoutMs, TimeUnit.MILLISECONDS) }.getOrElse {
            f.complete(null)
            null
        }
        f.whenComplete { _, _ -> overdue?.cancel(false) }
        return f.handle { r, _ ->
            pending.remove(t)
            // a reply in several packets cut short by the timeout: what came is kept
            val got = partial.remove(t)
            r ?: got?.let { VuzeReply(VuzeWire.replyOf(VuzeWire.FIND_VALUE), t, connection, VuzeReplyHeader(version, VuzeWire.VENDOR_NONE, network, 0), VuzeAnswer.FindValue(it, emptyList())) }
        }.thenApply { r -> r?.also { onReply(to, it) } }
    }

    /**
     * LF-18: sends one DATA packet to [to] (no reply packet comes back: [VuzeTransfer] matches the
     * other side's own packets by [connection]). False when it could not leave.
     */
    override fun sendData(to: VuzeContact, connection: Long, data: VuzeAsk.Data): Boolean {
        if (!reachable(to.address)) return false
        val version = minOf(to.version, VuzeWire.VERSION)
        val header = VuzeRequestHeader(version, VuzeWire.VENDOR_NONE, network, VuzeWire.VERSION, external, instanceId, clock())
        return try {
            val bytes = VuzeCodec.encode(VuzeRequest(connection, transactions.incrementAndGet(), header, data))
            socket.send(DatagramPacket(bytes, bytes.size, to.address))
            sent.incrementAndGet()
            true
        } catch (e: IOException) {
            lastSendError = e
            false
        }
    }

    /** A new transfer connection id: top bit set, as every request's (DHTTransportUDPImpl.getConnectionID). */
    override fun newConnection(): Long = Long.MIN_VALUE or random.nextLong()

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
            runCatching { onPacket(buf, p.length, from) }.onFailure { e ->
                // one line every 10 s at most: a stream of broken packets never floods the Journal
                val now = clock()
                if (now - lastBadLog >= BAD_LOG_MS) {
                    lastBadLog = now
                    log("DHT Vuze : paquet illisible de ${from.address.hostAddress} (${e.message})")
                }
            }
        }
    }

    private fun onPacket(buf: ByteArray, length: Int, from: InetSocketAddress) {
        if (!VuzeWire.isRequest(buf, length)) {
            onReplyPacket(VuzeCodec.decodeReply(buf, length))
            return
        }
        val request = VuzeCodec.decodeRequest(buf, length)?.takeIf { reachable(from) && it.header.network == network } ?: return
        if (from !in asked) routable = true
        val data = request.ask as? VuzeAsk.Data
        val seen = VuzeContact(from, request.header.originatorVersion)
        if (data != null && VuzeContact(request.header.originator, request.header.originatorVersion).id.contentEquals(seen.id)) {
            // a piece of a transfer: no reply packet. From a node whose address does not give its id,
            // the « address wrong » error below instead, as BiglyBT does (it learns its address)
            onData?.invoke(data, seen, request.connectionId)
            return
        }
        val started = clock()
        val answer = VuzeServer.answer(this, request, from)
        val version = minOf(request.header.version, VuzeWire.VERSION)
        val header = VuzeReplyHeader(version, VuzeWire.VENDOR_NONE, network, instanceId, processingMs = (clock() - started).toInt())
        val action = if (answer is VuzeAnswer.Error) VuzeWire.ERROR else VuzeWire.replyOf(request.action)
        val bytes = VuzeCodec.encode(VuzeReply(action, request.transactionId, request.connectionId, header, answer))
        socket.send(DatagramPacket(bytes, bytes.size, from))
        sent.incrementAndGet()
    }

    private fun onReplyPacket(r: VuzeReply) {
        val (connection, f) = pending[r.transactionId]?.takeIf { it.first == r.connectionId } ?: return
        val a = r.answer
        val gathering = a is VuzeAnswer.FindValue && a.values != null && (a.more || partial.containsKey(r.transactionId))
        if (!gathering) {
            f.complete(r)
            return
        }
        // BiglyBT spreads many values over several packets: gathered until the last one
        a as VuzeAnswer.FindValue
        val got = partial.getOrPut(r.transactionId) { java.util.Collections.synchronizedList(ArrayList()) }
        if (got.size < MAX_GATHERED) got += a.values.orEmpty()
        if (a.more) return
        partial.remove(r.transactionId)
        f.complete(VuzeReply(r.action, r.transactionId, connection, r.header, VuzeAnswer.FindValue(got.toList(), emptyList(), a.diversification)))
    }

    override fun now(): Long = clock()

    override fun close() {
        open = false
        socket.close()
        pending.values.forEach { it.second.complete(null) }
        timeouts.shutdownNow()
        reader.join(JOIN_MS)
    }

    companion object {
        const val TIMEOUT_MS = 10_000L
        const val JOIN_MS = 500L

        /** Addresses we asked (to tell an unsolicited request, proof that others reach us). */
        const val MAX_ASKED = 8_192
        const val MAX_CANDIDATES = 64
        const val CHANGE_TELLERS = 2
        const val CHANGE_MIN_MS = 5 * 60_000L
        const val BAD_LOG_MS = 10_000L
        const val MAX_GATHERED = 512
    }
}

/** Neither the phone, nor its network, nor the box: an address of the Internet. */
internal fun onTheInternet(ip: java.net.InetAddress): Boolean {
    val uniqueLocal = ip is java.net.Inet6Address && (ip.address[0].toInt() and 0xfe) == 0xfc
    val local = ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress
    return !(local || ip.isMulticastAddress || uniqueLocal)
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
                val values = fittingReply(node.store.get(a.key, now, a.max.coerceAtLeast(1)))
                if (values.isEmpty()) VuzeAnswer.FindValue(null, node.table.closest(a.key) { it.address == from }) else VuzeAnswer.FindValue(values, emptyList())
            }

            is VuzeAsk.Store -> {
                if (a.randomId == node.store.tokenFor(from)) {
                    a.keys.zip(a.values).forEach { (k, vs) -> vs.forEach { v -> node.store.put(k, v, now, from.address) } }
                }
                // a wrong token stores nothing (DHTControlImpl does the same, silently)
                VuzeAnswer.Store(ByteArray(a.keys.size) { VuzeWire.DIV_NONE.toByte() })
            }

            // handled before (VuzeNode.onPacket): no reply packet exists for it
            is VuzeAsk.Data -> VuzeAnswer.Error(0, null)
        }
    }
}
