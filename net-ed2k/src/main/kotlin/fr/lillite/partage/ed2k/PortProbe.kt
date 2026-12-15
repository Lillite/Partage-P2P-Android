package fr.lillite.partage.ed2k

import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket

/** CX-41: whether a listening port is free on the phone, and the next free one. */
internal object PortProbe {
    /** Tries after the kept port before giving up (the kept one is then used, and its error shown). */
    const val TRIES = 10

    /** Listening on every address, as eMule does (another app listening there makes it fail). */
    fun tcpFree(port: Int): Boolean = port in 1..65_535 && runCatching { ServerSocket().use { it.bind(InetSocketAddress(port)) } }.isSuccess

    fun udpFree(port: Int): Boolean = port in 1..65_535 && runCatching { DatagramSocket(InetSocketAddress(port)).close() }.isSuccess

    /** The TCP port, the server UDP port and the Kad port (null: Kad off) are all free. */
    fun allFree(tcp: Int, udp: Int, kad: Int?): Boolean = tcpFree(tcp) && udpFree(udp) && (kad == null || udpFree(kad))

    /** [port] when free, else the next free one among the following [TRIES] (never one of [avoid]), null when none. */
    fun next(port: Int, avoid: Set<Int>, free: (Int) -> Boolean): Int? =
        (0..TRIES).asSequence().map { port + it }.filter { it in 1..65_531 && it !in avoid }.firstOrNull(free)
}
