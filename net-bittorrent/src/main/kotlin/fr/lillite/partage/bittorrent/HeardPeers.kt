package fr.lillite.partage.bittorrent

import java.net.InetAddress

/**
 * RS-87: peers the DHT heard announcing a torrent we have (alert dht_announce) are given to that
 * torrent, not only to the index. A public torrent only, a public address only, and at most
 * [perWindow] peers per torrent every [windowMs]: what an announce brings is one connection.
 */
class HeardPeers(
    private val perWindow: Int = 50,
    private val windowMs: Long = 10 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Window(var start: Long, var given: Int)

    private val windows = HashMap<String, Window>()

    /** Whether the peer [ip]:[port] heard for torrent [id] (lowercase hex) is to be connected now. */
    @Synchronized fun take(id: String, ip: String, port: Int, isPrivate: Boolean): Boolean {
        if (isPrivate || port !in 1..65535 || !isPublic(ip)) return false
        val t = now()
        val w = windows.getOrPut(id) { Window(t, 0) }
        if (t - w.start >= windowMs) { w.start = t; w.given = 0 }
        if (w.given >= perWindow) return false
        w.given++
        if (windows.size > MAX_TORRENTS) windows.entries.removeIf { t - it.value.start >= windowMs }
        return true
    }

    companion object {
        private const val MAX_TORRENTS = 10_000

        /** A literal internet address (never a name: nothing is looked up), not local nor reserved. */
        fun isPublic(ip: String): Boolean {
            val literal = ip.isNotEmpty() && (ip.all { it.isDigit() || it == '.' } || ':' in ip)
            if (!literal) return false
            val a = runCatching { InetAddress.getByName(ip.removePrefix("[").removeSuffix("]")) }.getOrNull() ?: return false
            if (localKinds(a).any { it }) return false
            val b = a.address.map { it.toInt() and 0xFF }
            return if (a is java.net.Inet6Address) (b[0] and 0xFE) != 0xFC else !reservedV4(b[0], b[1])
        }

        private fun localKinds(a: InetAddress) =
            listOf(a.isAnyLocalAddress, a.isLoopbackAddress, a.isLinkLocalAddress, a.isSiteLocalAddress, a.isMulticastAddress)

        /** 0/8, 100.64/10 (carrier NAT), 240/4 and the broadcast address: never a reachable peer. */
        private fun reservedV4(first: Int, second: Int): Boolean =
            first == 0 || first >= 240 || (first == 100 && second in 64..127)
    }
}
