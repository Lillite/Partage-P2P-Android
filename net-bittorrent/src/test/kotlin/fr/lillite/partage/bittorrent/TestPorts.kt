package fr.lillite.partage.bittorrent

import java.net.DatagramSocket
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
