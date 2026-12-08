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
}
