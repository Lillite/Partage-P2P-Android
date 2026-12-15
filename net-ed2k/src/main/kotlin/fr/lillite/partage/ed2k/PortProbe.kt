package fr.lillite.partage.ed2k

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/** CX-41: whether a listening port is free on the phone, and the next free one. */
internal object PortProbe {
    /** Tries after the kept port before giving up (the kept one is then used, and its error shown). */
    const val TRIES = 10

    /** Listening on [at] (a VPN's address) or on every address, as eMule will. */
    fun tcpFree(port: Int, at: InetAddress? = null): Boolean =
        port in 1..65_535 && runCatching { ServerSocket().use { it.bind(InetSocketAddress(at, port)) } }.isSuccess

    fun udpFree(port: Int, at: InetAddress? = null): Boolean =
        port in 1..65_535 && runCatching { DatagramSocket(InetSocketAddress(at, port)).close() }.isSuccess

    /** The TCP port, the server UDP port and the Kad port (null: Kad off) are all free. */
    fun allFree(tcp: Int, udp: Int, kad: Int?, at: InetAddress? = null): Boolean =
        tcpFree(tcp, at) && udpFree(udp, at) && (kad == null || udpFree(kad, at))

    /** [port] when free, else the next free one among the following [TRIES] (never one of [avoid], never above [max]), null when none. */
    fun next(port: Int, avoid: Set<Int>, max: Int = 65_535, free: (Int) -> Boolean): Int? =
        (0..TRIES).asSequence().map { port + it }.filter { it in 1..max && it !in avoid }.firstOrNull(free)
}
