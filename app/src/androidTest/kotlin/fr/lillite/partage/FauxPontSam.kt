package fr.lillite.partage

import fr.lillite.partage.bittorrent.i2p.I2pAddr
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.random.Random

/**
 * LF-19 screen test: a SAM 3.3 bridge on the phone's loopback, given to BitTorrent as « I2P app » proxy,
 * so that the anonymous chat opens its session without the real router (no I2P traffic from the CI, no
 * router left building tunnels on the emulator). It answers the handshake of SamPrimarySession (HELLO,
 * SESSION CREATE, SESSION ADD, NAMING LOOKUP NAME=ME) and refuses the rest; its UDP port (the SAM port
 * minus one, as the chat expects) takes the datagrams and drops them.
 */
internal class FauxPontSam : Closeable {
    private val loopback = InetAddress.getLoopbackAddress()
    private val udp: DatagramSocket
    private val tcp: ServerSocket

    init {
        var pair: Pair<DatagramSocket, ServerSocket>? = null
        while (pair == null) {
            val u = DatagramSocket(InetSocketAddress(loopback, 0))
            pair = try {
                u to ServerSocket(u.localPort + 1, 50, loopback)
            } catch (_: BindException) {
                u.close()
                null
            }
        }
        udp = pair.first
        tcp = pair.second
        Thread({ accept() }, "faux-sam").apply { isDaemon = true }.start()
        Thread({ drop() }, "faux-sam-udp").apply { isDaemon = true }.start()
    }

    val port: Int get() = tcp.localPort

    private fun accept() {
        while (!tcp.isClosed) {
            val s = runCatching { tcp.accept() }.getOrNull() ?: return
            Thread({ control(s) }, "faux-sam-session").apply { isDaemon = true }.start()
        }
    }

    private fun control(s: Socket) = runCatching {
        s.use {
            val input = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
            val out = s.getOutputStream()
            var dest = ""
            while (true) {
                val l = input.readLine() ?: break
                val reply = when {
                    l.startsWith("HELLO VERSION") -> "HELLO REPLY RESULT=OK VERSION=3.3"

                    l.startsWith("SESSION CREATE") -> {
                        dest = I2pAddr.encode64(Random.nextBytes(DEST_BYTES))
                        // a private key as the router gives it: the destination, then the keys
                        "SESSION STATUS RESULT=OK DESTINATION=$dest${"A".repeat(KEY_CHARS)}"
                    }

                    l.startsWith("SESSION ADD") -> "SESSION STATUS RESULT=OK"

                    l == "NAMING LOOKUP NAME=ME" && dest.isNotEmpty() -> "NAMING REPLY RESULT=OK NAME=ME VALUE=$dest"

                    else -> "UNKNOWN RESULT=I2P_ERROR"
                }
                out.write("$reply\n".toByteArray(Charsets.US_ASCII))
                out.flush()
            }
        }
    }

    private fun drop() {
        val p = java.net.DatagramPacket(ByteArray(65_536), 65_536)
        while (!udp.isClosed) runCatching { udp.receive(p) }.getOrNull() ?: return
    }

    override fun close() {
        runCatching { tcp.close() }
        runCatching { udp.close() }
    }

    private companion object {
        const val DEST_BYTES = 391
        const val KEY_CHARS = 300
    }
}
