package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Texts
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

/**
 * Keeps the router's IPv6 firewall open for our listening ports (P-3): one hole per global
 * IPv6 address of the phone and per port, opened by [PortMapper.openPinhole], renewed at half
 * its lease, closed when the address or the port goes away. Shared by BitTorrent and eMule.
 *
 * [sync] blocks (a few seconds per new hole): call it off the main thread, about once a
 * minute and when the network changes.
 */
class Ipv6Firewall(
    private val open: (MapProtocol, Inet6Address, Int, Long, InetAddress?, Pinhole?) -> PinholeResult,
    private val close: (Pinhole, InetAddress?) -> Unit,
    private val gateway6: () -> InetAddress? = { null },
    private val addresses: () -> List<Inet6Address> = ::globalIpv6Addresses,
    private val log: (String) -> Unit = {},
    private val lifetimeSeconds: Long = 7200,
    /**
     * DG-36: whether this network leads to the IPv6 Internet at all. An address without a route (a box
     * that hands out addresses while the operator gives no IPv6) can never be reached: nothing to open.
     */
    private val routed: () -> Boolean = { true },
) {
    constructor(mapper: PortMapper, gateway6: () -> InetAddress? = { null }, log: (String) -> Unit = {}, routed: () -> Boolean = { true }) : this(
        { p, a, port, life, gw, old -> mapper.openPinhole(p, a, port, life, gw, old) },
        { h, gw -> mapper.closePinhole(h, gw) },
        gateway6, log = log, routed = routed,
    )

    private data class Key(val address: String, val protocol: MapProtocol, val port: Int)

    private val holes = LinkedHashMap<Key, Pinhole>()
    /** Holes that failed, with when to try again (the box rarely changes its mind within minutes). */
    private val failedUntil = HashMap<Key, Long>()

    /** Short state for the screens and the diagnostic file. */
    @Volatile var status: String = Texts.get("ipv6.notTried")
        private set

    /** Opens, renews or closes holes so that exactly [ports] are open on every global address. */
    @Synchronized
    fun sync(ports: Set<Pair<MapProtocol, Int>>, now: Long = System.currentTimeMillis()) {
        val addrs = if (ports.isEmpty()) emptyList() else addresses()
        val want = addrs.flatMap { a -> ports.map { (p, port) -> Key(a.hostAddress.substringBefore('%'), p, port) to a } }.toMap()
        for ((k, h) in holes.entries.toList()) if (k !in want) { close(h, gateway6()); holes.remove(k) }
        failedUntil.keys.retainAll(want.keys)
        // the holes already open keep their lease: a route lost for a moment closes nothing
        if (want.isNotEmpty() && holes.isEmpty() && !routed()) {
            failedUntil.clear() // tried at once when the route comes
            val text = Texts.get("ipv6.noRoute")
            if (status != text) log(text)
            status = text
            return
        }
        val reasons = LinkedHashSet<String>()
        for ((k, addr) in want) {
            val have = holes[k]
            if (have != null && now < have.renewAtMillis()) continue
            if (have == null && now < (failedUntil[k] ?: 0)) continue
            when (val r = open(k.protocol, addr, k.port, lifetimeSeconds, gateway6(), have)) {
                is PinholeResult.Opened -> { holes[k] = r.pinhole; failedUntil.remove(k) }
                is PinholeResult.Failed -> {
                    holes.remove(k)
                    failedUntil[k] = now + RETRY_FAILED_MS
                    reasons += r.reasons
                }
            }
        }
        status = when {
            ports.isEmpty() -> Texts.get("ipv6.noPort")
            addrs.isEmpty() -> Texts.get("ipv6.noAddress")
            holes.isNotEmpty() -> Texts.get(
                "ipv6.open",
                holes.values.map { it.method.label }.distinct().joinToString(),
                holes.keys.map { "${it.port} ${it.protocol.name}" }.distinct().joinToString(),
                holes.keys.map { it.address }.distinct().size,
            )
            reasons.isNotEmpty() -> Texts.get("ipv6.notOpen", reasons.joinToString(" · "))
            else -> status
        }
    }

    /** Closes every hole (engines stopped, setting off). */
    @Synchronized
    fun closeAll() {
        for (h in holes.values) close(h, gateway6())
        holes.clear(); failedUntil.clear()
        status = Texts.get("ipv6.closed")
    }

    val openCount: Int @Synchronized get() = holes.size

    /** CX-55: the ports with a hole open now, on at least one of the phone's addresses. */
    val openPorts: Set<Pair<MapProtocol, Int>> @Synchronized get() = holes.keys.map { it.protocol to it.port }.toSet()

    companion object {
        private const val RETRY_FAILED_MS = 30 * 60_000L

        /** Global unicast IPv6 addresses of the interfaces that are up (2000::/3, no ULA or link-local). */
        fun globalIpv6Addresses(): List<Inet6Address> = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                .flatMap { Collections.list(it.inetAddresses) }
                .filterIsInstance<Inet6Address>().filter(::isGlobal)
        }.getOrDefault(emptyList())

        fun isGlobal(a: Inet6Address): Boolean {
            val b0 = a.address[0].toInt() and 0xFF
            return !a.isLoopbackAddress && !a.isLinkLocalAddress && !a.isSiteLocalAddress && !a.isMulticastAddress &&
                !a.isAnyLocalAddress && (b0 and 0xE0) == 0x20
        }
    }
}
