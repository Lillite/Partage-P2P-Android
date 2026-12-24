package fr.lillite.partage.tribler

import fr.lillite.partage.bittorrent.AnonymousTunnels
import fr.lillite.partage.tribler.tunnels.TunnelTransport
import java.util.concurrent.ConcurrentHashMap

/**
 * LH-14, LH-15: the tunnels of the running Tribler node, as the BitTorrent engine's anonymous sessions
 * see them: one SOCKS5 server per number of relays, opened at the first need and kept while this
 * engine lives (a new node gives a new link, so new ports).
 */
class AnonymousTunnelsLink(private val engine: TunnelTransport) : AnonymousTunnels {
    private val ports = ConcurrentHashMap<Int, Int>()

    override fun socksPort(hops: Int): Int {
        ports[hops]?.let { return it }
        // 0: the engine could not open it now; asked again at the next look
        val p = engine.socks5(0, hops)
        if (p > 0) ports[hops] = p
        return p
    }

    override fun joinSwarm(infohash: ByteArray, hops: Int, seeding: Boolean) {
        engine.joinSwarm(infohash, hops, seeding)
    }

    override fun leaveSwarm(infohash: ByteArray) = engine.leaveSwarm(infohash)
}
