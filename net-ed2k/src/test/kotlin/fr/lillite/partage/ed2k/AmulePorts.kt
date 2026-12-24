package fr.lillite.partage.ed2k

import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Ports for the aMule of the interoperability tests (#318). aMule opens its server UDP socket on its
 * TCP port + [SERVER_UDP_OFFSET]; when that port is already taken on the machine, amuled 2.3.3 stops on
 * a fatal error (« Error creating UDP socket … Address already in use » then « aMule has crashed »,
 * reproduced locally), and the test waits for nothing until its delay. A TCP port is kept only when
 * its UDP port + 3 is free too (checked on every address, the strictest bind), and the client UDP port
 * never falls on it.
 */
internal object AmulePorts {
    const val SERVER_UDP_OFFSET = 3
    private const val TRIES = 200

    fun freeTcp(address: String? = null): Int = ServerSocket().use {
        it.bind(InetSocketAddress(address ?: "0.0.0.0", 0))
        it.localPort
    }

    fun freeUdp(address: String? = null): Int = DatagramSocket(InetSocketAddress(address ?: "0.0.0.0", 0)).use { it.localPort }

    /** True when UDP [port] can be bound on every address (so also on any single one). */
    fun udpFree(port: Int): Boolean = port in 1..65535 && runCatching { DatagramSocket(InetSocketAddress("0.0.0.0", port)).close() }.isSuccess

    /** Waits up to [timeoutMs] for UDP [port] to be free again (an aMule just stopped); says so if it never is. */
    fun waitUdpFree(port: Int, timeoutMs: Long = 15_000) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!udpFree(port)) {
            check(System.currentTimeMillis() < until) { "port UDP $port toujours pris : aMule planterait au redémarrage (#318)" }
            Thread.sleep(200)
        }
    }

    /**
     * A TCP port for aMule on [address] whose server UDP port (+3) is free and not in [reserved]
     * (ports already given to this aMule, its client UDP port for one).
     */
    fun tcp(
        address: String? = null,
        reserved: Set<Int> = emptySet(),
        candidate: () -> Int = { freeTcp(address) },
        isUdpFree: (Int) -> Boolean = ::udpFree,
    ): Int {
        repeat(TRIES) {
            val p = candidate()
            val serverUdp = p + SERVER_UDP_OFFSET
            if (serverUdp !in reserved && p !in reserved && isUdpFree(serverUdp)) return p
        }
        error("aucun port TCP libre dont le port UDP +$SERVER_UDP_OFFSET est libre aussi (#318)")
    }

    /** A client UDP port for aMule on [address], never the server UDP port of [tcp]. */
    fun udp(tcp: Int, address: String? = null, candidate: () -> Int = { freeUdp(address) }): Int {
        repeat(TRIES) {
            val p = candidate()
            if (p != tcp + SERVER_UDP_OFFSET) return p
        }
        error("aucun port UDP libre hors du port serveur d'aMule (#318)")
    }
}
