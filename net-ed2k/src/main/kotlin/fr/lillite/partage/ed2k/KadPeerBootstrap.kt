package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.protocol.Endpoint
import java.net.Inet4Address

/**
 * Joins Kad through the eD2k clients met on servers, as aMule does (ClientTCPSocket.cpp: a client
 * that announces a Kad port and a Kad version above 1 becomes a bootstrap point). Every client
 * met is then a way into Kad, so Kad keeps working when every nodes.dat site is down.
 *
 * Only while the Kad table is short of contacts, at most one attempt every [SPACING_MS] and each
 * address once an hour: a full table needs nothing, and the rest of Kad's upkeep stays as it is.
 */
class KadPeerBootstrap(
    private val tracker: () -> DhtTracker?,
    private val now: () -> Long = System::currentTimeMillis,
) : ClientExtension {
    private val tried = LinkedHashMap<String, Long>()
    @Volatile private var last = 0L
    @Volatile var used = 0; private set

    override fun onHelloDone(c: PeerConnection) {
        runCatching {
            val info = c.remote() ?: return
            val kadPort = info.kadPort
            if (kadPort !in 1..65535 || info.kadVersion() < 2) return
            val t = tracker() ?: return
            val size = t.routingTableSize.let { it.left + it.right }
            if (size >= ENOUGH_CONTACTS) return
            val addr = c.socketAddress()?.address as? Inet4Address ?: return
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) return
            val key = "${addr.hostAddress}:$kadPort"
            val n = now()
            synchronized(tried) {
                if (n - last < SPACING_MS) return
                if ((tried[key] ?: 0L) > n - RETRY_MS) return
                tried[key] = n
                if (tried.size > 500) tried.entries.iterator().let { it.next(); it.remove() }
                last = n
            }
            t.bootstrapFrom(Endpoint.fromString(addr.hostAddress, kadPort))
            used++
            Journal.debug(TAG) { "Kad : amorçage par le client eD2k $key ($size contacts)" }
        }
    }

    companion object {
        private const val TAG = "eMule Kad"
        /** Below this many contacts the table is still being filled. */
        const val ENOUGH_CONTACTS = 50
        const val SPACING_MS = 2_000L
        const val RETRY_MS = 3_600_000L
    }
}
