package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/** A Partage P2P client heard on the local network. */
data class LanPeer(val address: InetAddress, val tcpPort: Int, val userHash: String, val seenAt: Long)

/**
 * LanCast (eMule mods' LAN sharing): Partage clients on the same Wi-Fi tell each other
 * where they listen, every minute, on a multicast group no other software uses. Each one
 * heard becomes a source of every download: it answers the usual file request, so one that
 * lacks the file is dropped as eMule drops any source, and one that has it sends at LAN speed.
 * Off by default: it tells the local network that this phone runs the app (not what it shares).
 * Only private, link-local or loopback senders are believed (never an Internet address).
 *
 * Packet: "PPLAN" + version 1 + user hash (16 bytes) + TCP port (u16, big endian).
 */
class LanCast(
    private val userHash: () -> ByteArray,
    private val tcpPort: () -> Int,
    private val group: InetSocketAddress = InetSocketAddress(GROUP, PORT),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val peers = ConcurrentHashMap<String, LanPeer>()
    @Volatile private var socket: MulticastSocket? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var lastAnnounce = 0L
    /** Called once for each new client heard. */
    @Volatile var onPeer: (LanPeer) -> Unit = {}

    val running: Boolean get() = socket != null

    @Synchronized
    fun start() {
        if (socket != null) return
        val s = runCatching {
            MulticastSocket(group.port).apply {
                reuseAddress = true
                soTimeout = 1_000
                timeToLive = 1 // never past the router
                runCatching { joinGroup(group, null) }.onFailure { Journal.w(TAG, "Groupe LAN refusé : ${it.message}") }
            }
        }.getOrElse { Journal.w(TAG, "LanCast impossible : ${it.message}"); return }
        socket = s
        thread = Thread({ listen(s) }, "lancast").apply { isDaemon = true; start() }
        announce()
        Journal.i(TAG, "LanCast démarré")
    }

    @Synchronized
    fun stop() {
        val s = socket ?: return
        socket = null
        runCatching { s.leaveGroup(group, null) }
        s.close()
        runCatching { thread?.join(1_500) }
        thread = null
        peers.clear()
    }

    /** Announces us now (also done every minute by [tick]). */
    fun announce() {
        val s = socket ?: return
        lastAnnounce = now()
        val data = packet(userHash(), tcpPort())
        runCatching { s.send(DatagramPacket(data, data.size, group)) }
            .onFailure { Journal.d(TAG, "Annonce LAN : ${it.message}") }
    }

    /** Announces every minute and forgets clients silent for 3 minutes. */
    fun tick() {
        if (socket == null) return
        if (now() - lastAnnounce >= ANNOUNCE_MS) announce()
        val old = now() - EXPIRE_MS
        peers.values.removeIf { it.seenAt < old }
    }

    fun isPeer(a: InetAddress): Boolean = peers.values.any { it.address == a }

    fun peers(): List<LanPeer> = peers.values.sortedBy { it.address.hostAddress }

    private fun listen(s: MulticastSocket) {
        val buf = ByteArray(64)
        while (socket === s) {
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            heard(p.address, buf.copyOf(p.length))
        }
    }

    /** Handles one packet; public for tests. */
    fun heard(from: InetAddress, data: ByteArray) {
        if (!(from.isSiteLocalAddress || from.isLinkLocalAddress || from.isLoopbackAddress)) return
        val (hash, port) = parse(data) ?: return
        if (hash.contentEquals(userHash())) return
        val hex = hash.joinToString("") { "%02x".format(it) }
        val peer = LanPeer(from, port, hex, now())
        val before = peers.put(hex, peer)
        if (before == null || before.address != from || before.tcpPort != port) {
            Journal.i(TAG, "Client Partage sur le réseau local : ${from.hostAddress}:$port")
            onPeer(peer)
        }
    }

    companion object {
        private const val TAG = "LanCast"
        const val GROUP = "239.255.77.84"
        const val PORT = 4673
        const val ANNOUNCE_MS = 60_000L
        const val EXPIRE_MS = 180_000L
        private val MAGIC = "PPLAN".toByteArray()

        fun packet(hash: ByteArray, port: Int): ByteArray =
            MAGIC + byteArrayOf(1) + hash.copyOf(16) + byteArrayOf((port shr 8).toByte(), port.toByte())

        fun parse(d: ByteArray): Pair<ByteArray, Int>? {
            if (d.size < 24 || !d.copyOf(5).contentEquals(MAGIC) || d[5] != 1.toByte()) return null
            val port = ((d[22].toInt() and 0xFF) shl 8) or (d[23].toInt() and 0xFF)
            if (port !in 1..65535) return null
            return d.copyOfRange(6, 22) to port
        }
    }
}
