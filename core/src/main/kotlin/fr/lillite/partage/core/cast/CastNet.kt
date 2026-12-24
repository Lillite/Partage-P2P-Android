package fr.lillite.partage.core.cast

import fr.lillite.partage.core.LocalHosts
import java.net.InetAddress

/**
 * LG-14, LG-19, LG-20: where the stream for a TV may be opened. Only on the phone's address of
 * the TV's own network (same subnet), never a VPN interface, never towards an address outside
 * the local network; and only that TV may read it (the stream checks the peer's address).
 */
object CastNet {
    data class Iface(val name: String, val address: InetAddress, val prefix: Int, val vpn: Boolean)

    /** A TV is on the local network: private, link-local or ULA, not the phone itself. */
    fun isTv(a: InetAddress): Boolean = LocalHosts.isLocalAddress(a) && !a.isLoopbackAddress && !a.isAnyLocalAddress

    /** The phone's address to open the stream on for [tv], or null (then nothing is sent). */
    fun localFor(tv: InetAddress, ifaces: List<Iface>): InetAddress? {
        if (!isTv(tv)) return null
        return ifaces.firstOrNull { !it.vpn && it.address.javaClass == tv.javaClass && sameSubnet(it.address, tv, it.prefix) }?.address
    }

    fun sameSubnet(a: InetAddress, b: InetAddress, prefix: Int): Boolean {
        val x = a.address
        val y = b.address
        if (x.size != y.size || prefix < 0 || prefix > x.size * 8) return false
        val full = prefix / 8
        for (i in 0 until full) if (x[i] != y[i]) return false
        val rest = prefix % 8
        if (rest == 0) return true
        val mask = (0xFF shl (8 - rest)) and 0xFF
        return (x[full].toInt() and mask) == (y[full].toInt() and mask)
    }
}
