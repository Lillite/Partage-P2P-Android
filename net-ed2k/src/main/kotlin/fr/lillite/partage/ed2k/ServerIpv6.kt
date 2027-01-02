package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.ServerConnection
import org.dkf.jed2k.ServerIpv6Hook
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.server.Ipv6Source
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap

/**
 * eMule Qt's IPv6 extension on the server link (SE-18, docs/protocol/ipv6-spec.md §4), shared by
 * eNode-go, ed2k-server, JEmuleServer and aMule 3.2: our IPv6 in the login (so the server probes
 * it and publishes us as an IPv6 source), IPv6 sources inside its source lists (dialled directly,
 * whatever our IPv4 ID: no CGNAT on IPv6), its verdict on our address and the IPv6 callback.
 *
 * It sits beside Partage's own IPv6 (Ipv6Link, `PPv6`): the same listener and the same bridge to
 * jed2k serve both.
 */
class ServerIpv6(
    /** The IPv6 we listen on (Ipv6Link), null without one. */
    private val ours: () -> InetAddress?,
    /** Dials an IPv6 source of a file: "[addr]:port", its user hash and crypt options when known. */
    private val reach: (file: Hash, at: String, userHash: ByteArray?, crypt: Int) -> Unit,
    /** Dials a requester waiting for our upload (0x26), obfuscated with its hash when given. */
    private val callBack: (at: String, obfuscate: ByteArray?) -> Unit,
    /** The IP filter and bans. */
    private val blocked: (InetAddress) -> Boolean,
    /** The server's own IPv6 (CT_MOD_SVR_IP_V6), to keep beside its IPv4 in the list. */
    private val onServerAddress: (sc: ServerConnection, v6: Inet6Address) -> Unit = { _, _ -> },
    /** The next route for a LowID source when the IPv6 callback is refused or times out. */
    private val fallback: (sc: ServerConnection, lowId: Int, file: Hash) -> Boolean = { _, _, _ -> false },
    private val now: () -> Long = System::currentTimeMillis,
) : ServerIpv6Hook {
    /** What the servers said of our IPv6, for the peer gate (advertise only a proven address). */
    enum class Verdict { UNKNOWN, REACHABLE, UNREACHABLE }

    @Volatile var verdict = Verdict.UNKNOWN; private set
    @Volatile private var verdictFor: InetAddress? = null

    data class Stats(val sources: Int = 0, val callbacksIn: Int = 0, val callbacksAsked: Int = 0, val refused: Int = 0)
    @Volatile var stats = Stats(); private set

    private class Pending(val file: Hash, val at: Long)

    private class ServerState {
        var status = -1
        var offered = false
        var stopped = false
        val pending = LinkedHashMap<Int, Pending>()
        val nextTry = LinkedHashMap<Int, Long>()
    }

    private val servers = IdentityHashMap<Any, ServerState>()

    private fun st(key: Any): ServerState = synchronized(servers) { servers.getOrPut(key) { ServerState() } }

    /** Ours, when it is a global unicast address (serverGate: sent unverified so it can be probed). */
    override fun loginAddress(): ByteArray? {
        val a = ours() as? Inet6Address ?: return null
        if (!Ipv6Rules.isGlobalUnicast(a)) return null
        if (verdictFor != null && verdictFor != a) { verdict = Verdict.UNKNOWN; verdictFor = null }
        return a.address
    }

    override fun onSources(sc: ServerConnection, file: Hash, sources: List<Ipv6Source>) = sources(file, sources)

    internal fun sources(file: Hash, sources: List<Ipv6Source>) {
        if (ours() == null) return // no IPv6 route here: nothing to dial
        var n = 0
        for (s in sources.take(MAX_PER_LIST)) {
            val a = accept(s.address, s.port) ?: continue
            reach(file, "[${a.hostAddress}]:${s.port}", s.userHash, s.cryptOptions)
            n++
        }
        if (n > 0) {
            stats = stats.copy(sources = stats.sources + n)
            Journal.debug(TAG) { "$n source(s) IPv6 pour $file" }
        }
    }

    /** The s6= sources of a link ("address", port). */
    fun linkSources(file: Hash, list: List<Pair<String, Int>>) =
        sources(file, list.mapNotNull { (a, p) -> runCatching { InetAddress.getByName(a) as? Inet6Address }.getOrNull()?.let { Ipv6Source(it.address, p, 0, null) } })

    /** IPv6 sources from a server's UDP answer. */
    fun udpSources(file: Hash, list: List<java.net.InetSocketAddress>) =
        sources(file, list.mapNotNull { a -> (a.address as? Inet6Address)?.let { Ipv6Source(it.address, a.port, 0, null) } })

    override fun onIdent(sc: ServerConnection, status: Int, callback: Int, serverIpv6: ByteArray?, yourIpv6: ByteArray?) {
        ident(sc, status, callback, serverIpv6) { op, p -> sc.sendRaw(op, p) }
        serverIpv6?.let { runCatching { InetAddress.getByAddress(it) as? Inet6Address }.getOrNull() }
            ?.takeIf { Ipv6Rules.isGlobalUnicast(it) }?.let { onServerAddress(sc, it) }
    }

    internal fun ident(key: Any, status: Int, callback: Int, serverIpv6: ByteArray?, send: (Byte, ByteArray) -> Unit) {
        val st = st(key)
        st.stopped = false // refusals 1 to 3 last until the next ident
        if (status >= 0) {
            st.status = status
            // only a real probe carries a verdict; « assumed reachable » proves nothing
            if (status and IPV6ST_PROBED != 0) {
                verdict = if (status and IPV6ST_REACHABLE != 0) Verdict.REACHABLE else Verdict.UNREACHABLE
                verdictFor = ours()
            }
        }
        st.offered = callback >= 0 && callback and IPV6CB_CALLBACK != 0
        // opt in after every ident that offers it (a repeat is harmless): the server may then
        // have LowID requesters reach us through our IPv6
        if (st.offered && loginAddress() != null) send(ServerConnection.OP_IPV6_CALLBACK_OPTIN, byteArrayOf(1))
    }

    override fun onCallback(sc: ServerConnection, requester: Ipv6Source) = callback(requester)

    internal fun callback(requester: Ipv6Source) {
        if (ours() == null) return
        val a = accept(requester.address, requester.port) ?: return
        stats = stats.copy(callbacksIn = stats.callbacksIn + 1)
        val obfuscate = requester.userHash?.takeIf { requester.cryptOptions and 0x01 != 0 }
        callBack("[${a.hostAddress}]:${requester.port}", obfuscate)
    }

    override fun lowToLow(sc: ServerConnection, lowId: Int, file: Hash): Boolean = ask(sc, lowId, file) { op, p -> sc.sendRaw(op, p) }

    /** Asks [lowId]'s IPv6 callback: only when offered and our IPv6 was verified reachable (0x07). */
    internal fun ask(key: Any, lowId: Int, file: Hash, send: (Byte, ByteArray) -> Unit): Boolean {
        val st = st(key)
        if (!st.offered || st.stopped || st.status != IPV6ST_VERIFIED || loginAddress() == null) return false
        if (st.pending.containsKey(lowId)) return true
        val t = now()
        if ((st.nextTry[lowId] ?: 0L) > t) return false
        send(ServerConnection.OP_IPV6_CALLBACK_REQUEST, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(lowId).array())
        st.pending[lowId] = Pending(file, t)
        if (st.nextTry.size > 4096) st.nextTry.entries.iterator().let { it.next(); it.remove() }
        stats = stats.copy(callbacksAsked = stats.callbacksAsked + 1)
        return true
    }

    override fun onCallbackFailed(sc: ServerConnection, target: Int, reason: Int) {
        failed(sc, target, reason)?.let { fallback(sc, target, it) }
    }

    /** The file whose source goes on to its next route, or null. */
    internal fun failed(key: Any, target: Int, reason: Int): Hash? {
        val st = st(key)
        if (target == 0) return null // the empty form names nobody
        val p = st.pending.remove(target) ?: return null
        stats = stats.copy(refused = stats.refused + 1)
        when (reason) {
            1, 2, 3 -> st.stopped = true
            4, 5, 6 -> st.nextTry[target] = now() + 30 * 60_000L
            else -> st.nextTry[target] = now() + 60_000L
        }
        Journal.debug(TAG) { "Rappel IPv6 vers l'ID basse $target refusé (raison $reason)" }
        return p.file
    }

    override fun onTick(sc: ServerConnection, now: Long) {
        expired(sc, now).forEach { (id, file) -> fallback(sc, id, file) }
    }

    internal fun expired(key: Any, now: Long): List<Pair<Int, Hash>> {
        val st = synchronized(servers) { servers[key] } ?: return emptyList()
        val out = ArrayList<Pair<Int, Hash>>()
        val it = st.pending.entries.iterator()
        while (it.hasNext()) {
            val (id, p) = it.next()
            if (now - p.at >= TIMEOUT_MS) {
                it.remove()
                st.nextTry[id] = now + 30 * 60_000L
                out += id to p.file
            }
        }
        return out
    }

    override fun onClosed(sc: ServerConnection) {
        synchronized(servers) { servers.remove(sc) }
    }

    /** eMule stopped: no server connection is left. */
    internal fun stopped() = synchronized(servers) { servers.clear() }
    internal val tracked: Int get() = synchronized(servers) { servers.size }

    private fun accept(bytes: ByteArray, port: Int): Inet6Address? {
        if (bytes.size != 16 || port !in 1..65535) return null
        val a = runCatching { InetAddress.getByAddress(bytes) }.getOrNull() as? Inet6Address ?: return null
        if (!Ipv6Rules.isGlobalUnicast(a) || blocked(a)) return null
        return a
    }

    companion object {
        private const val TAG = "eMule IPv6"
        const val IPV6ST_HAVE = 0x01
        const val IPV6ST_REACHABLE = 0x02
        const val IPV6ST_PROBED = 0x04
        const val IPV6ST_VERIFIED = IPV6ST_HAVE or IPV6ST_REACHABLE or IPV6ST_PROBED
        const val IPV6CB_CALLBACK = 0x01
        /** After this long without the requester's call, the source goes on to its next route. */
        const val TIMEOUT_MS = 45_000L
        /** A source list holds at most 255 records; dial at most this many IPv6 ones from one. */
        const val MAX_PER_LIST = 255
    }
}

/** IPv6 acceptance rules of eMule Qt's extension (§7): global unicast only. */
object Ipv6Rules {
    private data class Prefix(val bytes: ByteArray, val bits: Int)

    private fun p(text: String, bits: Int) = Prefix(InetAddress.getByName(text).address, bits)

    private val REJECTED = listOf(
        p("::", 128), p("::1", 128), p("fe80::", 10), p("fc00::", 7), p("::ffff:0:0", 96),
        p("64:ff9b::", 96), p("100::", 64), p("2001::", 32), p("2001:20::", 28), p("2001:db8::", 32),
        p("2002::", 16), p("5f00::", 16), p("ff00::", 8),
    )

    private fun inPrefix(a: ByteArray, pf: Prefix): Boolean {
        var bits = pf.bits
        var i = 0
        while (bits >= 8) { if (a[i] != pf.bytes[i]) return false; i++; bits -= 8 }
        if (bits == 0) return true
        val mask = (0xFF shl (8 - bits)) and 0xFF
        return (a[i].toInt() and mask) == (pf.bytes[i].toInt() and mask)
    }

    fun isGlobalUnicast(a: Inet6Address): Boolean {
        val b = a.address
        // the IPv4-mapped form is normalised by Java to Inet4Address; the table covers the rest
        return REJECTED.none { inPrefix(b, it) }
    }

    fun isGlobalUnicast(a: InetAddress): Boolean = a is Inet6Address && isGlobalUnicast(a)
}
