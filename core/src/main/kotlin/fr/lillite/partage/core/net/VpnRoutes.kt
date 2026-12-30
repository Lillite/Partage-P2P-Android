package fr.lillite.partage.core.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * VP-7: whether a VPN carries the Internet, judged from its routes. One that only reaches a private
 * network, or only its own DNS server, does not; one that leaves out the home network does. Never
 * asked through « default route »: many VPN use 0.0.0.0/1 and 128.0.0.0/1 instead.
 */
object VpnRoutes {
    /** Public addresses spread over the whole range, no name asked and nothing sent. */
    private val V4 = listOf("5.9.1.1", "31.13.1.1", "62.4.1.1", "91.1.1.1", "129.1.1.1", "151.1.1.1", "185.1.1.1", "212.1.1.1").map(::literal)
    private val V6 = listOf("2001:41d0::1", "2400:cb00::1", "2607:f8b0::1", "2a00:1450::1", "2c0f:fb50::1").map(::literal)

    private fun literal(a: String): InetAddress = InetAddress.getByName(a)

    /**
     * [covered] says whether a route of the VPN takes an address. A family without an [own] address in
     * the VPN does not count: Android then adds a route that blocks it (::/0, unreachable).
     */
    fun carriesInternet(own: Collection<InetAddress>, covered: (InetAddress) -> Boolean): Boolean {
        val v4 = own.any { it is Inet4Address }
        val v6 = own.any { it is Inet6Address && !it.isLinkLocalAddress }
        return (v4 && mostly(V4, covered)) || (v6 && mostly(V6, covered))
    }

    private fun mostly(sample: List<InetAddress>, covered: (InetAddress) -> Boolean) = sample.count(covered) * 2 > sample.size
}
