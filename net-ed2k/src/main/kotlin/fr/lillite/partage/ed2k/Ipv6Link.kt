package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.WhileOpen
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * IPv6 between Partage P2P clients (step 9): eD2k and Kad only know IPv4, but mobile IPv6
 * avoids the operator's CGNAT when it lets incoming connections through. We listen on our
 * global IPv6 addresses (same port as eD2k TCP), announce "[address]:port" in the Hello
 * and in our Kad sources, and reach other Partage clients there; the [PeerBridge] hands the
 * connection to jed2k.
 */
class Ipv6Link(
    private val port: () -> Int,
    private val bridge: PeerBridge,
    /** jed2k's listening socket, where incoming connections are handed. */
    private val jed2k: () -> InetSocketAddress,
    /** Global IPv6 addresses; any address in tests (the container may have no IPv6). */
    private val addresses: () -> List<InetAddress> = ::globalAddresses,
    /** IP filter and bans: checked on both directions, like every other path into jed2k. */
    private val blocked: (InetAddress) -> Boolean = { false },
) {
    private val listeners = ConcurrentHashMap<String, ServerSocket>()
    /**
     * Addresses where eMule's own listening socket already answers (DG-9): jed2k listens on the
     * wildcard, which on Android is dual-stack, so it receives IPv6 connections itself and our bind
     * there fails (address in use). Address → port.
     */
    private val covered = ConcurrentHashMap<String, Int>()
    /** Connections both ways, for [cut]; the closed ones leave at the next one. */
    private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    @Volatile var enabled = false
        private set
    @Volatile var accepted = 0
        private set
    @Volatile var connected = 0
        private set

    /** "[2a01:…]:4662", or null without a global IPv6 address. */
    fun advertised(): String? = if (!enabled) null else (listeners.keys.firstOrNull() ?: covered.keys.firstOrNull())?.let { "[$it]:${port()}" }

    /** Follows the addresses (they change with the network): every minute and on start. */
    @Synchronized
    fun refresh(on: Boolean) {
        enabled = on
        val want = if (on) addresses().map { it.hostAddress.substringBefore('%') }.toSet() else emptySet()
        for ((a, s) in listeners.entries.toList()) if (a !in want || s.localPort != port()) { runCatching { s.close() }; listeners.remove(a) }
        for ((a, p) in covered.entries.toList()) if (a !in want || p != port()) covered.remove(a)
        for (a in want) {
            if (listeners.containsKey(a) || covered.containsKey(a)) continue
            var opened: ServerSocket? = null
            val s = runCatching { ServerSocket().also { opened = it }.apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName(a), port()), 16) } }
                .onFailure { e ->
                    // DG-8: a socket whose bind failed is still open; closed here, not left to the finalizer.
                    runCatching { opened?.close() }
                    if (e is java.net.BindException && servedByEmule(a)) {
                        covered[a] = port()
                        Journal.i(TAG, "IPv6 : [$a]:${port()} déjà servi par l'écoute d'eMule (double pile)")
                    } else Journal.d(TAG, "IPv6 : écoute impossible sur [$a]:${port()} (${e.message})")
                }.getOrNull() ?: continue
            listeners[a] = s
            Journal.i(TAG, "IPv6 : écoute sur [$a]:${port()}")
            Thread({ acceptLoop(s) }, "ipv6-écoute").apply { isDaemon = true; start() }
        }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = WhileOpen.next("IPv6 eMule", s::isClosed) { s.accept() } ?: break
            if (runCatching { blocked(c.inetAddress) }.getOrDefault(true)) { runCatching { c.close() }; continue }
            if (!tracked(c)) { runCatching { c.close() }; continue }
            accepted++
            bridge.incoming(SocketStream(c, KIND), jed2k(), null)
        }
    }

    /** Connects to a Partage client's "[address]:port"; null when unreachable. Blocking (5 s). */
    fun connect(target: String): PeerStream? {
        val (host, p) = parse(target) ?: return null
        if (!enabled || (listeners.isEmpty() && covered.isEmpty())) return null
        if (blocked(host)) return null
        val s = Socket()
        return runCatching {
            check(tracked(s)) { "coupé" }
            s.connect(InetSocketAddress(host, p), 5_000)
            connected++
            SocketStream(s, KIND)
        }.onFailure { runCatching { s.close() } }.getOrNull()
    }

    /** Known to [cut]; false when it already happened. */
    private fun tracked(s: Socket): Boolean {
        sockets.removeIf { it.isClosed }
        sockets.add(s)
        return enabled
    }

    fun close() = refresh(false)

    /** VP-4: closed at once, without waiting for a [refresh] under way (its caller cuts again after it). */
    fun cut() {
        enabled = false
        listeners.values.forEach { runCatching { it.close() } }
        listeners.clear()
        covered.clear()
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
    }

    /**
     * True when jed2k listens on the wildcard of our port (its handover address is loopback or
     * « any ») and a connection to [a] on that port is answered: then IPv6 peers reach eMule
     * directly. One short local connection, once per address.
     */
    private fun servedByEmule(a: String): Boolean = runCatching {
        val j = jed2k()
        if (j.port != port() || !(j.address.isLoopbackAddress || j.address.isAnyLocalAddress)) return false
        Socket().use { it.connect(InetSocketAddress(InetAddress.getByName(a), port()), 1_000) }
        true
    }.getOrDefault(false)

    companion object {
        const val KIND = "IPv6"
        private const val TAG = "eMule client"

        /** "[addr]:port" → (address, port); global unicast IPv6 only. */
        fun parse(s: String): Pair<InetAddress, Int>? {
            val m = Regex("""^\[([0-9A-Fa-f:.]+)]:(\d{1,5})$""").find(s.trim()) ?: return null
            val a = runCatching { InetAddress.getByName(m.groupValues[1]) }.getOrNull() as? Inet6Address ?: return null
            val p = m.groupValues[2].toInt()
            return if (p in 1..65535 && isGlobal(a)) a to p else null
        }

        fun isGlobal(a: Inet6Address): Boolean {
            val b0 = a.address[0].toInt() and 0xFF
            return !a.isLoopbackAddress && !a.isLinkLocalAddress && !a.isSiteLocalAddress && !a.isMulticastAddress &&
                !a.isAnyLocalAddress && (b0 and 0xFE) != 0xFC && (b0 and 0xE0) == 0x20 // 2000::/3, not ULA
        }

        /** VP-2: the global IPv6 addresses to listen on: those of the [vpn] when there is one, else the phone's. */
        fun announceable(vpn: List<InetAddress>?, phone: () -> List<InetAddress> = ::globalAddresses): List<InetAddress> =
            vpn?.filter { it is Inet6Address && isGlobal(it) } ?: phone()

        fun globalAddresses(): List<Inet6Address> = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback }
                .flatMap { Collections.list(it.inetAddresses) }
                .filterIsInstance<Inet6Address>().filter { isGlobal(it) }
        }.getOrDefault(emptyList())
    }
}
