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
 * LH-1, LH-2: one UDP socket for every community (as py-ipv8 does), our identity, and the global
 * time. Packets are read on a thread of their own and handed to the community whose prefix they
 * carry; nothing is sent while the gate is shut.
 */
class Ipv8Node(
    val key: Ipv8PrivateKey,
    private val port: Int = 0,
    private val gate: Ipv8Gate = Ipv8Gate.Open,
) : AutoCloseable {
    private val listeners = CopyOnWriteArrayList<Ipv8Listener>()
    private val clock = AtomicLong(1)

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var reader: Thread? = null

    /** Packets received and sent, for the status page (LH-11). */
    val received = AtomicLong()
    val sent = AtomicLong()

    val localPort: Int get() = socket?.localPort ?: 0

    @Synchronized fun start() {
        if (socket != null) return
        val s = gate.socket(port)
        socket = s
        reader = Thread({ readLoop(s) }, "ipv8-udp").apply {
            isDaemon = true
            start()
        }
    }

    private fun readLoop(s: DatagramSocket) {
        val buf = ByteArray(Packets.MAX_PACKET * 2)
        while (!s.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
            } catch (_: SocketException) {
                break
            }
            if (p.length < Packets.HEADER_LEN) continue
            received.incrementAndGet()
            val data = buf.copyOf(p.length)
            val from = p.socketAddress as InetSocketAddress
            for (l in listeners) {
                if (Packets.hasPrefix(data, l.prefix)) {
                    // a community that cannot read a packet drops it; the node goes on
                    runCatching { l.onPacket(from, data) }
                    break
                }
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
    fun canSend(): Boolean = socket != null && gate.canSend()

    /** Sends when allowed; false when the gate is shut or the socket is gone. */
    fun send(to: InetSocketAddress, packet: ByteArray): Boolean {
        val s = socket ?: return false
        if (!gate.canSend() || packet.size > Packets.MAX_PACKET || to.isUnresolved || to.port == 0) return false
        return runCatching { s.send(DatagramPacket(packet, packet.size, to)) }.isSuccess.also { if (it) sent.incrementAndGet() }
    }

    override fun close() {
        socket?.close()
        socket = null
        reader?.join(JOIN_MS)
        reader = null
    }

    companion object {
        /** A peer cannot push our clock further than this at once (a liar would freeze it at the top). */
        const val MAX_TIME_JUMP = 1_000_000L
        private const val JOIN_MS = 2_000L
    }
}
