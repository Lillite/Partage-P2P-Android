package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.core.net.WhileOpen
import fr.lillite.partage.core.net.Loopback as LocalAddress
import fr.lillite.partage.tribler.Ipv8Gate
import fr.lillite.partage.tribler.Ipv8Transport
import fr.lillite.partage.tribler.Ipv8TransportFactory
import fr.lillite.partage.tribler.Packets
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException

/**
 * LH-18: IPv8 over a SOCKS5 UDP association (RFC 1928, section 7) on the tunnel engine's own SOCKS5
 * server, on 127.0.0.1. Every packet sent here leaves by a circuit's exit, never from our address:
 * the socket is bound to the loopback and only ever talks to the engine's relay socket.
 */
class Socks5UdpTransport private constructor(
    private val socket: DatagramSocket,
    private val control: Socket,
    private val relay: InetSocketAddress,
    private val onPacket: (InetSocketAddress, ByteArray) -> Unit,
) : Ipv8Transport {
    private val reader = Thread({ readLoop() }, "ipv8-socks5").apply { isDaemon = true }

    override val localPort: Int get() = socket.localPort

    private fun readLoop() {
        val buf = ByteArray(Packets.MAX_PACKET * 2 + HEADER_V6)
        while (!socket.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            WhileOpen.next("Tunnels anonymes", socket::isClosed) { socket.receive(p) } ?: break
            // only the engine's relay socket speaks to us; anything else is dropped
            if (p.socketAddress != relay) continue
            unwrap(buf, p.length)?.let { (from, data) -> onPacket(from, data) }
        }
    }

    override fun send(to: InetSocketAddress, packet: ByteArray): Boolean {
        val framed = wrap(to, packet) ?: return false
        return runCatching { socket.send(DatagramPacket(framed, framed.size, relay)) }.isSuccess
    }

    override fun close() {
        runCatching { control.close() }
        socket.close()
        reader.join(JOIN_MS)
    }

    /** A gate for the search node: its socket on the loopback only (it reaches nothing but the engine). */
    object Loopback : Ipv8Gate {
        override fun canSend() = true

        override fun socket(port: Int): DatagramSocket = DatagramSocket(InetSocketAddress(LocalAddress.IPV4, port))
    }

    companion object {
        private const val JOIN_MS = 2_000L
        private const val CONNECT_MS = 5_000
        private const val HEADER_V4 = 10
        private const val HEADER_V6 = 22
        private const val VERSION = 5
        private const val NO_AUTH = 0
        private const val ASSOCIATE = 3
        private const val ATYP_V4 = 1
        private const val ATYP_V6 = 4

        /** Opens the association on the SOCKS5 server at 127.0.0.1:[socksPort] (one control connection kept open). */
        fun factory(socksPort: Int) = Ipv8TransportFactory { socket, onPacket ->
            val control = Socket()
            try {
                control.connect(InetSocketAddress(LocalAddress.IPV4, socksPort), CONNECT_MS)
                control.soTimeout = CONNECT_MS
                val relay = associate(control)
                control.soTimeout = 0
                Socks5UdpTransport(socket, control, relay, onPacket).also { it.reader.start() }
            } catch (e: IOException) {
                control.close()
                throw e
            }
        }

        /** The greeting without authentication, then UDP ASSOCIATE; returns the relay's address. */
        internal fun associate(control: Socket): InetSocketAddress {
            val out = control.getOutputStream()
            val input = DataInputStream(control.getInputStream())
            out.write(byteArrayOf(VERSION.toByte(), 1, NO_AUTH.toByte()))
            out.flush()
            val method = ByteArray(2).also { input.readFully(it) }
            if (method[0].toInt() != VERSION || method[1].toInt() != NO_AUTH) throw SocketException("SOCKS5 : authentification refusée")
            // the client's address is not known in advance: 0.0.0.0:0 (RFC 1928)
            out.write(byteArrayOf(VERSION.toByte(), ASSOCIATE.toByte(), 0, ATYP_V4.toByte(), 0, 0, 0, 0, 0, 0))
            out.flush()
            val head = ByteArray(4).also { input.readFully(it) }
            if (head[0].toInt() != VERSION || head[1].toInt() != 0) throw SocketException("SOCKS5 : association refusée (${head[1]})")
            val address = readAddress(input, head[3].toInt())
            val port = input.readUnsignedShort()
            // a relay given as 0.0.0.0 means « the server's own address »
            val host = if (address.isAnyLocalAddress) LocalAddress.IPV4 else address
            return InetSocketAddress(host, port)
        }

        private fun readAddress(input: DataInputStream, atyp: Int): InetAddress = when (atyp) {
            ATYP_V4 -> InetAddress.getByAddress(ByteArray(4).also { input.readFully(it) })
            ATYP_V6 -> InetAddress.getByAddress(ByteArray(16).also { input.readFully(it) })
            else -> throw SocketException("SOCKS5 : adresse de relais de type $atyp")
        }

        /** RSV RSV FRAG ATYP DST.ADDR DST.PORT DATA (no fragments). */
        internal fun wrap(to: InetSocketAddress, data: ByteArray): ByteArray? {
            val ip = to.address ?: return null
            val raw = ip.address
            val atyp = if (ip is Inet4Address) ATYP_V4 else ATYP_V6
            val out = ByteArray(4 + raw.size + 2 + data.size)
            out[3] = atyp.toByte()
            raw.copyInto(out, 4)
            out[4 + raw.size] = (to.port ushr 8).toByte()
            out[5 + raw.size] = to.port.toByte()
            data.copyInto(out, 6 + raw.size)
            return out
        }

        /** The source and the data of a datagram from the relay; null when it is not a whole one. */
        internal fun unwrap(buf: ByteArray, length: Int): Pair<InetSocketAddress, ByteArray>? {
            if (length < HEADER_V4 || buf[2].toInt() != 0) return null
            val len = when (buf[3].toInt()) {
                ATYP_V4 -> 4
                ATYP_V6 -> 16
                else -> return null
            }
            if (length < 4 + len + 2) return null
            val ip = InetAddress.getByAddress(buf.copyOfRange(4, 4 + len))
            val port = ((buf[4 + len].toInt() and 0xFF) shl 8) or (buf[5 + len].toInt() and 0xFF)
            return InetSocketAddress(ip, port) to buf.copyOfRange(6 + len, length)
        }
    }
}
