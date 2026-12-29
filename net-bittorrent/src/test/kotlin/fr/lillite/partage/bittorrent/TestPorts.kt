package fr.lillite.partage.bittorrent

import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Free ports for test sessions. Fixed ports collided when Gradle ran the debug and release
 * unit tests of this module at the same time: sessions in two processes then shared ports.
 */
object TestPorts {
    fun free(): Int {
        repeat(50) {
            val p = ServerSocket(0).use { it.localPort }
            if (runCatching { DatagramSocket(p).close() }.isSuccess) return p
        }
        error("Aucun port libre")
    }

    /**
     * A TCP server and a UDP socket on the port just below it, both on the loopback address, the
     * way a SAM bridge listens (TCP 7656, UDP 7655): the app finds the UDP port from the TCP one
     * (`samPort - 1` in I2pDhtService and VuzeI2pChat).
     * The TCP port is chosen by the system, but its lower neighbour can already be taken by
     * another socket (seen 29 Dec. 2026 on main, build 2280: BindException « Address already in
     * use » in I2pDhtSamTest) : then both are closed and another pair is tried.
     */
    fun samPair(): Pair<ServerSocket, DatagramSocket> {
        val lo = InetAddress.getLoopbackAddress()
        repeat(50) {
            val tcp = ServerSocket(0, 50, lo)
            if (tcp.localPort > 1) {
                try {
                    return tcp to DatagramSocket(InetSocketAddress(lo, tcp.localPort - 1))
                } catch (_: BindException) {
                    // neighbour taken: try another pair
                } catch (e: java.net.SocketException) {
                    tcp.close()
                    throw e
                }
            }
            tcp.close()
        }
        error("Aucune paire de ports TCP et UDP voisins libre")
    }

    /**
     * The port [engine] really listens on, asked from libtorrent: the one peers must be pointed at.
     * [free] closes its probe before libtorrent binds, so another process (the debug and release
     * unit tests run at the same time) or an outgoing connection can take it in between; libtorrent
     * then listens on a neighbouring port, and a peer aimed at the planned one never reaches it
     * (seen 15 Dec. 2026: a whole minute without a byte, fine on the retry).
     */
    fun listening(engine: TorrentEngine): Int {
        val end = System.currentTimeMillis() + 10_000
        while (engine.listenPort() <= 0) {
            check(System.currentTimeMillis() < end) { "La session n'écoute sur aucun port" }
            Thread.sleep(20)
        }
        val real = engine.listenPort()
        if (real != engine.listenPort) println("Port prévu ${engine.listenPort} pris : la session écoute sur $real")
        return real
    }
}
