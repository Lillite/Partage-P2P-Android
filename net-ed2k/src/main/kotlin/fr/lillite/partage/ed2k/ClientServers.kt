package fr.lillite.partage.ed2k

import java.net.Inet4Address
import java.net.InetSocketAddress

/**
 * AE-9: eMule's "add servers from clients". A client tells, in its hello, which server it is
 * logged on to; that server joins the list when [ServerListRules.addFromClients] is on.
 *
 * Any client can name any address, so such a server is never trusted on its word: it comes in
 * with the [ServerOrigin.CLIENT] origin, which waits in quarantine until a status reply or a
 * main list vouches for it ([ServerTrust]). Only public IPv4 addresses are taken, each address
 * once per run, and at most [MAX_PER_HOUR] new ones an hour, so a crowd of clients naming junk
 * cannot fill the list.
 */
class ClientServers(
    private val list: ServerList,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val seen = LinkedHashSet<String>()
    private val addedAt = ArrayDeque<Long>()

    /** A client said it is logged on to [server]; returns whether it joined the list. */
    @Synchronized fun seen(server: InetSocketAddress): Boolean {
        val host = if (list.rules.addFromClients) hostOf(server) else null
        val id = host?.let { "$it:${server.port}" }
        if (host == null || id == null) return false
        if (id in seen || !roomThisHour()) return false
        // over the hourly limit the address is not marked seen (above): a later hour may take it
        seen.add(id)
        if (seen.size > MAX_SEEN) seen.remove(seen.first())
        val added = list.get(id) == null && list.merge(listOf(ServerEntry(host, host, server.port)), ServerOrigin.CLIENT) > 0
        if (added) addedAt.addLast(now())
        return added
    }

    /** The address of [server] when it may be a server of the list: public IPv4, a real port. */
    private fun hostOf(server: InetSocketAddress): String? {
        val ip = server.address as? Inet4Address
        return if (ip != null && server.port in 1..65535 && publicIpv4(ip)) ip.hostAddress else null
    }

    /** Whether one more server may come in this hour (the older ones are forgotten first). */
    private fun roomThisHour(): Boolean {
        val t = now()
        while (addedAt.isNotEmpty() && t - addedAt.first() >= HOUR) addedAt.removeFirst()
        return addedAt.size < MAX_PER_HOUR
    }

    companion object {
        /** New servers from clients taken in an hour at most. */
        const val MAX_PER_HOUR = 20

        /** Addresses remembered as already seen (the oldest are forgotten first). */
        const val MAX_SEEN = 4_096

        private const val HOUR = 3_600_000L

        /** A public unicast IPv4 address: not private, loopback, link-local, shared (100.64/10), multicast or reserved. */
        fun publicIpv4(ip: Inet4Address): Boolean {
            val b = ip.address.map { it.toInt() and 0xFF }
            return !(ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress) &&
                b[0] != 0 && b[0] < 240 && !(b[0] == 100 && b[1] in 64..127) && !(b[0] == 192 && b[1] == 0 && b[2] == 0) &&
                !(b[0] == 198 && b[1] in 18..19)
        }
    }
}
