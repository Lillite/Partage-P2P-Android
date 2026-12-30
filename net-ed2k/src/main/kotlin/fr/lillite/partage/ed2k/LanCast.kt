package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.WhileOpen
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
    private val join: (MulticastSocket) -> Unit = { s ->
        runCatching { s.leaveGroup(group, null) } // a membership of the last network would refuse a new one
        s.joinGroup(group, null)
    },
) {
    private val peers = ConcurrentHashMap<String, LanPeer>()
    @Volatile private var socket: MulticastSocket? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var lastAnnounce = 0L
    /** DG-60: in the group; without a local network Android refuses, and [tick] tries again. */
    @Volatile private var joined = false
    @Volatile private var refusalTold = false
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
            }
        }.getOrElse { Journal.w(TAG, "LanCast impossible : ${it.message}"); return }
        socket = s
        joined = false; refusalTold = false
        joinIfNeeded()
        thread = Thread({ listen(s) }, "lancast").apply { isDaemon = true; start() }
        announce()
        Journal.i(TAG, "LanCast démarré")
    }

    /** Joins the group when not in it yet; the refusal is written once, then the success. */
    @Synchronized
    private fun joinIfNeeded() {
        val s = socket ?: return
        if (joined) return
        runCatching { join(s) }
            .onSuccess {
                joined = true
                if (refusalTold) Journal.i(TAG, "Réseau local de nouveau écouté")
                refusalTold = false
            }
            .onFailure {
                if (!refusalTold) Journal.i(TAG, "Pas de réseau local à écouter (${it.message}) : nouvel essai chaque minute")
                refusalTold = true
            }
    }

    /** The phone changed network: the group is joined again on the new one, at the next [tick]. */
    @Synchronized
    fun networkChanged() {
        joined = false
        lastAnnounce = 0L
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

    /** Announces every minute (joining the group first when it was refused) and forgets clients silent for 3 minutes. */
    fun tick() {
        if (socket == null) return
        if (now() - lastAnnounce >= ANNOUNCE_MS) {
            joinIfNeeded()
            announce()
        }
        val old = now() - EXPIRE_MS
        peers.values.removeIf { it.seenAt < old }
    }

    fun isPeer(a: InetAddress): Boolean = peers.values.any { it.address == a }

    fun peers(): List<LanPeer> = peers.values.sortedBy { it.address.hostAddress }

    private fun listen(s: MulticastSocket) {
        val buf = ByteArray(64)
        while (socket === s) {
            val p = DatagramPacket(buf, buf.size)
            val came = WhileOpen.next("Réseau local", { socket !== s || s.isClosed }) {
                try {
                    s.receive(p)
                    true
                } catch (_: SocketTimeoutException) {
                    false // nothing said for a second: time to see whether we still listen
                }
            } ?: break
            if (came) heard(p.address, buf.copyOf(p.length))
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
