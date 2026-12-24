package fr.lillite.partage.tribler

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * LH-9: what the app lets the node do. [canSend] is false while the VPN is down (kill switch) or the
 * data profile forbids it: then nothing leaves. [socket] opens the UDP socket the way the app wants
 * (bound to the VPN, a fixed port…).
 */
interface Ipv8Gate {
    fun canSend(): Boolean

    fun socket(port: Int): DatagramSocket = DatagramSocket(port)

    object Open : Ipv8Gate {
        override fun canSend() = true
    }
}

/** A part of IPv8 that answers on its own prefix (a community). */
interface Ipv8Listener {
    val prefix: ByteArray

    fun onPacket(source: InetSocketAddress, packet: ByteArray)
}

/**
 * How the node's packets come and go. The plain one reads its socket on a thread of its own; the
 * tunnel engine (LH-13) takes the socket over, keeps the tunnel cells for itself and hands the rest.
 */
interface Ipv8Transport : AutoCloseable {
    val localPort: Int

    fun send(to: InetSocketAddress, packet: ByteArray): Boolean
}

/** Opens a transport on a socket the gate made: every packet that is not the engine's goes to [onPacket]. */
fun interface Ipv8TransportFactory {
    fun open(socket: DatagramSocket, onPacket: (InetSocketAddress, ByteArray) -> Unit): Ipv8Transport
}

/** The plain transport: the socket itself, read on the thread « ipv8-udp ». */
class UdpTransport private constructor(private val socket: DatagramSocket, private val onPacket: (InetSocketAddress, ByteArray) -> Unit) : Ipv8Transport {
    private val reader = Thread({ readLoop() }, "ipv8-udp").apply { isDaemon = true }

    override val localPort: Int get() = socket.localPort

    private fun readLoop() {
        val buf = ByteArray(Packets.MAX_PACKET * 2)
        while (!socket.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try {
                socket.receive(p)
            } catch (_: SocketException) {
                break
            }
            onPacket(p.socketAddress as InetSocketAddress, buf.copyOf(p.length))
        }
    }

    override fun send(to: InetSocketAddress, packet: ByteArray): Boolean =
        runCatching { socket.send(DatagramPacket(packet, packet.size, to)) }.isSuccess

    override fun close() {
        socket.close()
        reader.join(JOIN_MS)
    }

    companion object : Ipv8TransportFactory {
        private const val JOIN_MS = 2_000L

        override fun open(socket: DatagramSocket, onPacket: (InetSocketAddress, ByteArray) -> Unit): Ipv8Transport =
            UdpTransport(socket, onPacket).also { it.reader.start() }
    }
}

/**
 * LH-1, LH-2: one UDP socket for every community (as py-ipv8 does), our identity, and the global
 * time. Packets are handed to the community whose prefix they carry; nothing is sent while the
 * gate is shut.
 */
class Ipv8Node(
    val key: Ipv8PrivateKey,
    private val port: Int = 0,
    private val gate: Ipv8Gate = Ipv8Gate.Open,
    private val transports: Ipv8TransportFactory = UdpTransport,
) : AutoCloseable {
    private val listeners = CopyOnWriteArrayList<Ipv8Listener>()
    private val clock = AtomicLong(1)

    @Volatile private var transport: Ipv8Transport? = null

    /** Packets received and sent, for the status page (LH-11). */
    val received = AtomicLong()
    val sent = AtomicLong()

    val localPort: Int get() = transport?.localPort ?: 0

    /** The transport in use (the tunnel engine's, when tunnels are on), null when stopped. */
    fun transport(): Ipv8Transport? = transport

    @Synchronized fun start() {
        if (transport != null) return
        val s = gate.socket(port)
        transport = try {
            transports.open(s, ::deliver)
        } catch (e: java.io.IOException) {
            s.close()
            throw e
        } catch (e: IllegalStateException) {
            s.close()
            throw e
        }
    }

    private fun deliver(from: InetSocketAddress, data: ByteArray) {
        if (data.size < Packets.HEADER_LEN) return
        received.incrementAndGet()
        for (l in listeners) {
            if (Packets.hasPrefix(data, l.prefix)) {
                // a community that cannot read a packet drops it; the node goes on
                runCatching { l.onPacket(from, data) }
                break
            }
        }
    }

    fun add(listener: Ipv8Listener) {
        listeners += listener
    }

    fun remove(listener: Ipv8Listener) {
        listeners -= listener
    }

    /** Lamport time of IPv8: raised by what others claim, one more for each message we make. */
    fun claimGlobalTime(): Long = clock.incrementAndGet()

    fun seeGlobalTime(t: Long) {
        clock.updateAndGet { maxOf(it, minOf(t, it + MAX_TIME_JUMP)) }
    }

    /** Whether a packet may leave now (socket open and gate open): the walker asks before any bootstrap. */
    fun canSend(): Boolean = transport != null && gate.canSend()

    /** Sends when allowed; false when the gate is shut or the socket is gone. */
    fun send(to: InetSocketAddress, packet: ByteArray): Boolean {
        val t = transport ?: return false
        if (!gate.canSend() || packet.size > Packets.MAX_PACKET || to.isUnresolved || to.port == 0) return false
        return t.send(to, packet).also { if (it) sent.incrementAndGet() }
    }

    override fun close() {
        transport?.close()
        transport = null
    }

    companion object {
        /** A peer cannot push our clock further than this at once (a liar would freeze it at the top). */
        const val MAX_TIME_JUMP = 1_000_000L
    }
}
