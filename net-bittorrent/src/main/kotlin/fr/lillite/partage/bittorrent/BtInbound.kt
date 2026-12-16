package fr.lillite.partage.bittorrent

import java.net.Inet6Address
import java.net.InetAddress

/**
 * CX-56: the peers that reached BitTorrent's port from the Internet by themselves, read by
 * « Tester mes ports maintenant » and once a minute, per transport and address family.
 */
data class BtInbound(
    val tcpV4: Boolean = false,
    val utpV4: Boolean = false,
    val tcpV6: Boolean = false,
    val utpV6: Boolean = false,
) {
    val all: Boolean get() = tcpV4 && utpV4 && tcpV6 && utpV6

    operator fun plus(k: Kind): BtInbound = when (k) {
        Kind.TCP_V4 -> copy(tcpV4 = true)
        Kind.UTP_V4 -> copy(utpV4 = true)
        Kind.TCP_V6 -> copy(tcpV6 = true)
        Kind.UTP_V6 -> copy(utpV6 = true)
    }

    enum class Kind { TCP_V4, UTP_V4, TCP_V6, UTP_V6 }

    companion object {
        /** peer_info::local_connection (libtorrent 2.1 peer_info.hpp): we opened the connection. */
        const val LOCAL_CONNECTION = 1 shl 5

        /** peer_info::lsd (peer_source_flags): found by local peer discovery, on the Wi-Fi. */
        const val SOURCE_LSD = 1 shl 3

        /**
         * What one peer proves of our port, null when nothing: a connection we opened, a hole we
         * punched, I2P or WebTorrent, a peer of the local network (the box forwarded nothing), or one
         * still connected on an address the phone no longer has (the previous network).
         */
        fun kind(flags: Int, source: Int, remote: InetAddress?, local: InetAddress?, ours: Set<InetAddress>): Kind? {
            val nothing = remote == null || local == null || local !in ours ||
                flags and LOCAL_CONNECTION != 0 ||
                flags and (PeerFlags.HOLEPUNCHED or PeerFlags.I2P or PeerFlags.RTC) != 0 ||
                source and SOURCE_LSD != 0 || isLocal(remote)
            if (nothing) return null
            val utp = flags and PeerFlags.UTP != 0
            return when {
                remote is Inet6Address && utp -> Kind.UTP_V6
                remote is Inet6Address -> Kind.TCP_V6
                utp -> Kind.UTP_V4
                else -> Kind.TCP_V4
            }
        }

        /** Loopback, link-local, private IPv4 (10/8, 172.16/12, 192.168/16) and unique-local IPv6 (fc00::/7). */
        fun isLocal(a: InetAddress): Boolean = a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress ||
            a.isAnyLocalAddress || (a is Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc) ||
            // 100.64.0.0/10: a peer of the same carrier behind CGNAT reaches the phone without the box
            (a !is Inet6Address && a.address[0].toInt() == 100 && (a.address[1].toInt() and 0xc0) == 64)
    }
}
