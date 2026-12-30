package fr.lillite.partage.bittorrent

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * VP-1, VP-3: where BitTorrent listens while a VPN carries the traffic and no interface is chosen.
 * The VPN's own addresses, first (WebRTC takes the first one, libtorrent patch 0019), then the
 * private addresses of the home network, marked local (« l »): local peers are still found and
 * served, but no tracker nor DHT node is spoken to from them. The phone's other public addresses are
 * left out, so that none is announced.
 */
internal object VpnListen {
    fun interfaces(vpn: List<InetAddress>, phone: List<InetAddress>, port: Int, version: IpVersion): String {
        fun wanted(a: InetAddress) = when (version) {
            IpVersion.BOTH -> true
            IpVersion.IPV4 -> a is Inet4Address
            IpVersion.IPV6 -> a is Inet6Address
        }
        val tunnel = vpn.filter { wanted(it) && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
            .sortedBy { if (it is Inet4Address) 0 else 1 }.map { text(it) }.distinct()
        val home = phone.filter { wanted(it) && (it.isLoopbackAddress || isPrivate(it)) }.map { text(it) }.distinct() - tunnel.toSet()
        // nothing usable: the loopback alone, never « every interface »
        if (tunnel.isEmpty() && home.isEmpty()) return "127.0.0.1:${port}l"
        return (tunnel.map { "$it:$port" } + home.map { "$it:${port}l" }).joinToString(",")
    }

    /** Every address of the interfaces that are up. */
    fun phoneAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { it.inetAddresses.toList() }
    }.getOrDefault(emptyList())

    private fun isPrivate(a: InetAddress): Boolean = when (a) {
        is Inet4Address -> a.isSiteLocalAddress
        else -> (a.address[0].toInt() and 0xFE) == 0xFC // ULA, fc00::/7
    }

    private fun text(a: InetAddress): String = a.hostAddress.orEmpty().substringBefore('%').let { if (a is Inet6Address) "[$it]" else it }
}
