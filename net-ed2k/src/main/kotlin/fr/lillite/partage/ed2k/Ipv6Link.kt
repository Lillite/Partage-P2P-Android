package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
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
    @Volatile var enabled = false
        private set
    @Volatile var accepted = 0
        private set
    @Volatile var connected = 0
        private set

    /** "[2a01:…]:4662", or null without a global IPv6 address. */
    fun advertised(): String? = if (!enabled) null else listeners.keys.firstOrNull()?.let { "[$it]:${port()}" }

    /** Follows the addresses (they change with the network): every minute and on start. */
    @Synchronized
    fun refresh(on: Boolean) {
        enabled = on
        val want = if (on) addresses().map { it.hostAddress.substringBefore('%') }.toSet() else emptySet()
        for ((a, s) in listeners.entries.toList()) if (a !in want || s.localPort != port()) { runCatching { s.close() }; listeners.remove(a) }
        for (a in want) {
            if (listeners.containsKey(a)) continue
            val s = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName(a), port()), 16) } }
                .onFailure { Journal.d(TAG, "IPv6 : écoute impossible sur [$a]:${port()} (${it.message})") }.getOrNull() ?: continue
            listeners[a] = s
            Journal.i(TAG, "IPv6 : écoute sur [$a]:${port()}")
            Thread({ acceptLoop(s) }, "ipv6-écoute").apply { isDaemon = true; start() }
        }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = runCatching { s.accept() }.getOrNull() ?: break
            if (runCatching { blocked(c.inetAddress) }.getOrDefault(true)) { runCatching { c.close() }; continue }
            accepted++
            bridge.incoming(SocketStream(c, KIND), jed2k(), null)
        }
    }

    /** Connects to a Partage client's "[address]:port"; null when unreachable. Blocking (5 s). */
    fun connect(target: String): PeerStream? {
        val (host, p) = parse(target) ?: return null
        if (!enabled || listeners.isEmpty()) return null
        if (blocked(host)) return null
        val s = Socket()
        return runCatching {
            s.connect(InetSocketAddress(host, p), 5_000)
            connected++
            SocketStream(s, KIND)
        }.onFailure { runCatching { s.close() } }.getOrNull()
    }

    fun close() = refresh(false)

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

        fun globalAddresses(): List<Inet6Address> = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback }
                .flatMap { Collections.list(it.inetAddresses) }
                .filterIsInstance<Inet6Address>().filter { isGlobal(it) }
        }.getOrDefault(emptyList())
    }
}
