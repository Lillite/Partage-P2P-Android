package fr.lillite.partage.ed2k

import org.dkf.jed2k.alert.ServerListAlert
import java.net.Inet6Address
import java.net.InetAddress

/** The servers the app may use, best first: sorted again only when the list changed (they are asked for every second). */
internal class CandidateCache(private val list: ServerList, private val now: () -> Long) {
    private class Kept(val from: List<ServerEntry>, val at: Long, val sorted: List<ServerEntry>)

    @Volatile private var kept: Kept? = null

    fun get(): List<ServerEntry> {
        val all = list.servers.value
        val t = now()
        kept?.takeIf { it.from === all && t - it.at in 0 until KEEP }?.let { return it.sorted }
        return list.candidates().also { kept = Kept(all, t, it) }
    }

    private companion object {
        /** While the list does not change; the IP filter may. */
        const val KEEP = 10_000L
    }
}

/** The servers that a server announces. */
internal fun announced(a: ServerListAlert): List<ServerEntry> {
    val found = a.servers.mapNotNull { ep ->
        runCatching { ep.toInetSocketAddress() }.getOrNull()?.let { ServerEntry(it.address.hostAddress, it.address.hostAddress, it.port) }
    }
    // and the optional IPv6 block of eMule Qt's extension (IPv6-only entries, dialled last)
    val found6 = a.serversV6.mapNotNull { v ->
        val ip = runCatching { InetAddress.getByAddress(v.address) as? Inet6Address }.getOrNull()
        ip?.takeIf { v.port in 1..65535 && Ipv6Rules.isGlobalUnicast(it) }?.hostAddress?.substringBefore('%')
            ?.let { h -> ServerEntry(h, h, v.port) }
    }
    return found + found6
}
