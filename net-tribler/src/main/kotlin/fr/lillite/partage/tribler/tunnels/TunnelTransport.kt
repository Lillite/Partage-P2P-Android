package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.tribler.Ipv8Transport
import fr.lillite.partage.tribler.Ipv8TransportFactory
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * LH-13: the node's socket handed to the tunnel engine. The engine keeps the tunnel cells and gives
 * back every other packet, so Content Discovery and the tunnel community share one port, as in
 * Tribler. [descriptor] turns the socket the gate opened (bound to the chosen network) into a file
 * descriptor the engine takes over (on Android: a dup by ParcelFileDescriptor); without it, the
 * socket is closed and the engine binds the same address itself.
 */
class TunnelTransports(private val descriptor: ((DatagramSocket) -> Int)? = null) : Ipv8TransportFactory {
    companion object {
        /** Why the tunnel engine cannot run here (its library is absent), or null when it can. */
        fun unavailable(): Throwable? = NativeTunnels.load()
    }

    override fun open(socket: DatagramSocket, onPacket: (InetSocketAddress, ByteArray) -> Unit): Ipv8Transport {
        NativeTunnels.load()?.let { throw IllegalStateException("moteur des tunnels absent : ${it.message}", it) }
        val seeders = java.util.concurrent.atomic.AtomicReference<(ByteArray, InetSocketAddress) -> Unit>()
        val receiver = object : NativeTunnels.Receiver {
            override fun onPacket(ip: String, port: Int, data: ByteArray) {
                // a packet the node cannot place is dropped here, never thrown into the engine
                runCatching { onPacket(InetSocketAddress(InetAddress.getByName(ip), port), data) }
            }

            override fun onSeeder(infohash: ByteArray, ip: String, port: Int) {
                // a virtual address (1.x.x.x from the circuit id): only libtorrent's SOCKS5 dials it
                runCatching { seeders.get()?.invoke(infohash, InetSocketAddress(InetAddress.getByName(ip), port)) }
            }
        }
        val handle = if (descriptor != null) {
            val fd = try {
                descriptor.invoke(socket)
            } finally {
                socket.close()
            }
            NativeTunnels.openFd(fd, receiver)
        } else {
            val ip = socket.localAddress?.hostAddress ?: "0.0.0.0"
            val port = socket.localPort
            socket.close()
            NativeTunnels.open(ip, port, receiver)
        }
        check(handle != 0L) { "moteur des tunnels non ouvert" }
        return TunnelTransport(handle, seeders)
    }
}

/**
 * One open engine. Calls share a read lock and [close] takes the write lock, so the handle is never
 * used once freed; every call after the close answers « nothing ».
 */
class TunnelTransport internal constructor(
    handle: Long,
    private val seeders: java.util.concurrent.atomic.AtomicReference<(ByteArray, InetSocketAddress) -> Unit> = java.util.concurrent.atomic.AtomicReference(),
) : Ipv8Transport {
    private val lock = ReentrantReadWriteLock()

    /** LH-15: who hears of hidden seeders (the anonymous BitTorrent session adds them as peers). */
    fun onSeeder(listener: ((infohash: ByteArray, at: InetSocketAddress) -> Unit)?) = seeders.set(listener)

    @Volatile private var handle: Long = handle

    private inline fun <T> call(closed: T, f: (Long) -> T): T = lock.read {
        val h = handle
        if (h == 0L) closed else runCatching { f(h) }.getOrDefault(closed)
    }

    override val localPort: Int get() = call(0) { NativeTunnels.localPort(it) }

    override fun send(to: InetSocketAddress, packet: ByteArray): Boolean {
        val ip = to.address?.hostAddress ?: return false
        return call(false) { NativeTunnels.send(it, ip, to.port, packet) }
    }

    fun start(key: ByteArray, prefix: ByteArray, minCircuits: Int, maxCircuits: Int, flags: Int): Boolean =
        call(false) { NativeTunnels.start(it, key, prefix, minCircuits, maxCircuits, flags) }

    fun setPeers(peers: List<TunnelCandidate>): Int = call(-1) { h ->
        NativeTunnels.setPeers(
            h,
            peers.map { it.address.address.hostAddress }.toTypedArray(),
            peers.map { it.address.port }.toIntArray(),
            peers.map { it.key }.toTypedArray(),
            peers.map { it.flags }.toIntArray(),
        )
    }

    fun setWan(wan: InetSocketAddress) {
        val ip = wan.address?.hostAddress ?: return
        call(Unit) { NativeTunnels.setWan(it, ip, wan.port) }
    }

    /** LH-16: our flags while running (the relay follows Wi-Fi, the charger and its ceiling). */
    fun setFlags(flags: Int) = call(Unit) { NativeTunnels.setFlags(it, flags) }

    /** A local SOCKS5 server through [hops] relays; its port, or 0 when it could not start. */
    fun socks5(port: Int, hops: Int): Int = call(0) { NativeTunnels.socks5(it, port, hops) }.coerceAtLeast(0)

    fun joinSwarm(infohash: ByteArray, hops: Int, seeding: Boolean): Boolean = call(false) { NativeTunnels.joinSwarm(it, infohash, hops, seeding) }

    fun leaveSwarm(infohash: ByteArray) = call(Unit) { NativeTunnels.leaveSwarm(it, infohash) }

    fun counts(): TunnelCounts = TunnelCounts.parse(call("") { NativeTunnels.counts(it) })

    override fun close() = lock.write {
        val h = handle
        handle = 0L
        if (h != 0L) runCatching { NativeTunnels.close(h, CLOSE_SECS) }
        Unit
    }

    private companion object {
        const val CLOSE_SECS = 2
    }
}

/** A peer of the tunnel community, with the flags it announced (relay, exit…). */
data class TunnelCandidate(val address: InetSocketAddress, val key: ByteArray, val flags: Int) {
    override fun equals(other: Any?) = other is TunnelCandidate && other.address == address && other.key.contentEquals(key) && other.flags == flags

    override fun hashCode() = address.hashCode() * 31 + flags
}

/** LH-17: what the engine runs now, for the status page. */
data class TunnelCounts(
    val running: Boolean = false,
    val ready: Int = 0,
    val building: Int = 0,
    val hidden: Int = 0,
    val relays: Int = 0,
    val exits: Int = 0,
    val peers: Int = 0,
    /** Bytes of the circuits, relays and exits open now (closed ones leave these sums). */
    val ourBytes: Long = 0,
    val relayBytes: Long = 0,
    val exitBytes: Long = 0,
) {
    companion object {
        private val FIELD = Regex(""""(\w+)":(true|false|\d+)""")

        /** Reads the engine's small JSON; anything else gives « stopped ». */
        fun parse(json: String): TunnelCounts {
            val m = FIELD.findAll(json).associate { it.groupValues[1] to it.groupValues[2] }
            fun n(k: String) = m[k]?.toIntOrNull() ?: 0
            fun l(k: String) = m[k]?.toLongOrNull() ?: 0L
            return TunnelCounts(m["running"] == "true", n("ready"), n("building"), n("hidden"), n("relays"), n("exits"), n("peers"), l("ourBytes"), l("relayBytes"), l("exitBytes"))
        }
    }
}
