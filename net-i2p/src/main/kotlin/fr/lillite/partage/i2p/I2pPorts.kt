package fr.lillite.partage.i2p

import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * CX-49: the port of the built-in router (NTCP2 in TCP, SSU2 in UDP on the same number), drawn
 * once by the app so that it can be opened on the box and kept. Same range as i2pd's own draw.
 */
object I2pPorts {
    val RANGE = 9111..30777

    /** A port of [RANGE] free in TCP and UDP on the phone and not in [taken] (the other networks' ports). */
    fun draw(taken: Set<Int>, random: java.util.Random = java.util.Random(), free: (Int) -> Boolean = ::free): Int {
        repeat(200) {
            val p = RANGE.first + random.nextInt(RANGE.last - RANGE.first + 1)
            if (p !in taken && free(p)) return p
        }
        // a phone where 200 draws all failed: the first free one in order
        return RANGE.firstOrNull { it !in taken && free(it) } ?: RANGE.first
    }

    /** Nothing listens on [port] in TCP nor in UDP. */
    fun free(port: Int): Boolean =
        runCatching { ServerSocket().use { it.bind(InetSocketAddress(port)) } }.isSuccess &&
            runCatching { DatagramSocket(InetSocketAddress(port)).close() }.isSuccess
}
