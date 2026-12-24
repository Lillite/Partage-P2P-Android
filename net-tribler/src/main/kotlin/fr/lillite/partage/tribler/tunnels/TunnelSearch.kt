package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.tribler.ContentDiscovery
import fr.lillite.partage.tribler.Ipv8Node
import fr.lillite.partage.tribler.Ipv8Peer
import fr.lillite.partage.tribler.Ipv8PrivateKey
import fr.lillite.partage.tribler.TorrentMetadata
import fr.lillite.partage.tribler.TriblerStore
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * LH-18: one Tribler search through a circuit. A node of its own, with a key drawn for this search
 * only, speaks IPv8 through the tunnel engine's SOCKS5 server ([Socks5UdpTransport]): the peers
 * see the exit's address and a key never seen before, never ours. It walks to the peers that our
 * own node knows ([peers]), asks them as Content Discovery does, never answers anyone, and keeps
 * what comes back in [store] (the node's own, so later searches find it at once).
 */
class TunnelSearch(
    socksPort: Int,
    private val store: TriblerStore,
    private val peers: () -> List<InetSocketAddress>,
    version: String,
    /** Whether a circuit is ready: the walk waits for it (a packet with no circuit is dropped by the engine). */
    private val ready: () -> Boolean,
) : AutoCloseable {
    private val node = Ipv8Node(Ipv8PrivateKey.generate(), 0, Socks5UdpTransport.Loopback, Socks5UdpTransport.factory(socksPort))
    private val discovery = ContentDiscovery(node, store, answerOthers = { false }, version = version, bootstrap = { peers().shuffled().take(ContentDiscovery.QUERY_PEERS) })
    private var timer: ScheduledExecutorService? = null

    /** Whether a circuit is ready for it. */
    fun circuitReady(): Boolean = ready()

    /** Peers reached through the circuit so far. */
    fun peerCount() = discovery.peerCount()

    /** The walk through the circuit; throws when the SOCKS5 server refuses the association. */
    @Synchronized fun start() {
        if (timer != null) return
        node.start()
        node.add(discovery)
        timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "tribler-tunnel-search").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({ runCatching { if (ready()) step() } }, 0, WALK_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun step() {
        discovery.step()
        discovery.expire()
    }

    /** Sends [text] to the peers reached; answers come to [onResults] on the network thread. */
    fun search(text: String, onResults: (Ipv8Peer, List<TorrentMetadata>) -> Unit): ContentDiscovery.Search = discovery.search(text, onResults)

    @Synchronized override fun close() {
        timer?.shutdownNow()
        timer = null
        node.remove(discovery)
        node.close()
    }

    private companion object {
        const val WALK_MS = 500L
    }
}
