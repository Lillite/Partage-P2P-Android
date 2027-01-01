package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.NetGuard
import fr.lillite.partage.core.net.WhileOpen
import org.dkf.jed2k.crypt.UdpObfuscation
import org.dkf.jed2k.protocol.SearchEntry
import org.dkf.jed2k.protocol.server.SharedFileEntry
import org.dkf.jed2k.protocol.server.search.SearchRequest
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** What a server's UDP status answer says (OP_GLOBSERVSTATRES). */
data class ServerUdpStatus(
    val users: Long,
    val files: Long,
    val maxUsers: Long = 0,
    val softFiles: Long = 0,
    val hardFiles: Long = 0,
    val udpFlags: Long = 0,
    val lowIdUsers: Long = 0,
    val udpObfuscationPort: Int = 0,
    val tcpObfuscationPort: Int = 0,
    val udpKey: Long = 0,
    val pingMs: Long = 0,
)

/** Events of the server UDP channel; called on its receiving thread. */
interface ServerUdpListener {
    fun onStatus(serverId: String, status: ServerUdpStatus) {}
    fun onDescription(serverId: String, name: String?, description: String?, version: String?) {}
    fun onSearchResults(serverId: String, entries: List<SearchEntry>) {}
    fun onSources(serverId: String, hash: ByteArray, sources: List<InetSocketAddress>) {}
    /** TM-1: sources that answer has with a low ID on that server: only it can introduce us to them. */
    fun onLowIdSources(serverId: String, hash: ByteArray, lowIds: List<Int>) {}
    /** Sources given by IPv6 (eMule Qt's extension), dialled directly. */
    fun onSourcesV6(serverId: String, hash: ByteArray, sources: List<InetSocketAddress>) {}
}

/**
 * The UDP side of eD2k servers (eMule's "global" requests): status and description
 * of every server in the list, search on all of them at once, and sources asked of
 * all of them, not only the connected one. A server listens on its TCP port + 4.
 *
 * Plain (not obfuscated) packets, except the obfuscated status request ([cryptPing], TM-1): the
 * only one Lugdunum's servers answer with the key their NAT callback needs.
 */
@Suppress("TooManyFunctions") // one function per request of the protocol
class ServerUdp(
    port: Int,
    private val listener: ServerUdpListener,
    private val now: () -> Long = System::currentTimeMillis,
    /** Local address to bind to (a VPN's), null for any. */
    bind: java.net.InetAddress? = null,
) : Closeable {
    private val socket: DatagramSocket = runCatching { DatagramSocket(java.net.InetSocketAddress(bind, port)) }.getOrElse {
        Journal.w(TAG, "Port UDP $port occupé, port libre choisi pour les serveurs")
        DatagramSocket(java.net.InetSocketAddress(bind, 0))
    }
    private val random = SecureRandom()
    /** "ip:udpPort" of each known server → its id (host:tcpPort). */
    private val byAddress = ConcurrentHashMap<String, String>()
    /** Challenge of the last status request → server id and time sent. */
    private val pings = ConcurrentHashMap<Long, Pair<String, Long>>()
    private val descs = ConcurrentHashMap<Long, String>()
    /** TM-1: obfuscated status requests under way: server id → the challenge its answer is keyed with. */
    private val cryptPings = ConcurrentHashMap<String, Int>()
    @Volatile private var closed = false

    val localPort: Int get() = socket.localPort

    private val receiver = Thread({ receive() }, "ed2k-server-udp").apply { isDaemon = true; start() }

    /** Sends a status request (ping); the answer feeds [ServerUdpListener.onStatus]. */
    fun ping(s: ServerEntry) {
        val challenge = 0x55AA0000L or random.nextInt(0x10000).toLong()
        pings[challenge] = s.id to now()
        send(s, OP_GLOBSERVSTATREQ, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(challenge.toInt()).array())
        // Forget old challenges so a server that never answers cannot grow the map.
        if (pings.size > 2_000) pings.entries.removeIf { now() - it.value.second > 120_000 }
    }

    /**
     * TM-1: eMule's obfuscated status request (TCP port + 12): a challenge and up to 15 random
     * bytes; the answer comes encrypted with that challenge and always holds the server's UDP key.
     */
    fun cryptPing(s: ServerEntry) {
        if (silent()) return
        val address = runCatching { InetAddress.getByName(s.host) }.getOrNull() ?: return
        val udpPort = s.port + 12
        if (udpPort > 65535) return
        var challenge: Int
        do { challenge = random.nextInt() } while (challenge == 0)
        val data = ByteArray(4 + random.nextInt(16)).also { random.nextBytes(it) }
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(challenge)
        byAddress["${address.hostAddress}:$udpPort"] = s.id
        cryptPings[s.id] = challenge
        pings[challenge.toLong() and 0xFFFFFFFFL] = s.id to now()
        try {
            socket.send(DatagramPacket(data, data.size, address, udpPort))
        } catch (e: Exception) {
            Journal.debug(TAG) { "Envoi UDP vers ${s.id} impossible : ${e.message}" }
        }
    }

    /** The server we know at this address and TCP port (names of the list are resolved when written to), or null. */
    fun idAt(server: InetSocketAddress): String? = byAddress["${server.address?.hostAddress}:${server.port + 4}"]

    /** Where a server of the list was last written to, with its TCP port. */
    fun addressOf(id: String): InetSocketAddress? {
        val port = id.substringAfterLast(':').toIntOrNull() ?: return null
        val at = byAddress.entries.firstOrNull { it.value == id }?.key ?: return null
        return InetSocketAddress(InetAddress.getByName(at.substringBeforeLast(':')), port)
    }

    /** Asks for name, description and version (OP_SERVER_DESC_REQ). */
    fun describe(s: ServerEntry) {
        val challenge = (random.nextInt(0x10000).toLong() shl 16) or 0xF0FFL
        descs[challenge] = s.id
        send(s, OP_SERVER_DESC_REQ, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(challenge.toInt()).array())
        if (descs.size > 2_000) descs.clear()
    }

    /** Global search on one server, with the newest packet it understands. */
    fun search(s: ServerEntry, request: SearchRequest) {
        val body = ByteBuffer.allocate(request.bytesCount()).order(ByteOrder.LITTLE_ENDIAN).also { request.put(it) }.array()
        when {
            s.udpFlags and ServerEntry.UDP_FLAG_EXT_GETFILES != 0L && s.udpFlags and ServerEntry.UDP_FLAG_LARGEFILES != 0L -> {
                // OP_GLOBSEARCHREQ3: a tag list first, telling the server we read 64-bit sizes.
                val tag = Ed2kTag(CT_SERVER_UDPSEARCH_FLAGS, null, TagValue.U32(SRVCAP_UDP_NEWTAGS_LARGEFILES))
                val b = ByteBuffer.allocate(4 + Ed2kTags.size(tag) + body.size).order(ByteOrder.LITTLE_ENDIAN)
                b.putInt(1); Ed2kTags.write(b, tag); b.put(body)
                send(s, OP_GLOBSEARCHREQ3, b.array())
            }
            s.udpFlags and ServerEntry.UDP_FLAG_EXT_GETFILES != 0L -> send(s, OP_GLOBSEARCHREQ2, body)
            else -> send(s, OP_GLOBSEARCHREQ, body)
        }
    }

    /** Files this server takes in one source request. */
    fun filesPerPacket(s: ServerEntry): Int =
        if (s.udpFlags and (ServerEntry.UDP_FLAG_EXT_GETSOURCES2 or ServerEntry.UDP_FLAG_EXT_GETSOURCES) != 0L) MAX_FILES_PER_PACKET else 1

    /**
     * Asks one server for sources of several files in as few packets as it allows.
     * [files] holds the 16-byte MD4 hash and the size of each file.
     */
    fun getSources(s: ServerEntry, files: List<Pair<ByteArray, Long>>) {
        if (files.isEmpty()) return
        if (s.udpFlags and ServerEntry.UDP_FLAG_EXT_GETSOURCES2 != 0L) {
            // OP_GLOBGETSOURCES2: hash + size (0 then a 64-bit size above 4 GiB).
            files.chunked(MAX_FILES_PER_PACKET).forEach { chunk ->
                val b = ByteBuffer.allocate(chunk.sumOf { 16 + if (it.second > 0xFFFFFFFFL) 12 else 4 }).order(ByteOrder.LITTLE_ENDIAN)
                for ((hash, size) in chunk) {
                    b.put(hash)
                    if (size > 0xFFFFFFFFL) b.putInt(0).putLong(size) else b.putInt(size.toInt())
                }
                send(s, OP_GLOBGETSOURCES2, b.array())
            }
        } else {
            // Old servers: hashes only, so no file above 4 GiB (they would not know it anyway).
            val small = files.filter { it.second <= 0xFFFFFFFFL }
            val perPacket = if (s.udpFlags and ServerEntry.UDP_FLAG_EXT_GETSOURCES != 0L) MAX_FILES_PER_PACKET else 1
            small.chunked(perPacket).forEach { chunk ->
                val b = ByteBuffer.allocate(16 * chunk.size)
                chunk.forEach { b.put(it.first) }
                send(s, OP_GLOBGETSOURCES, b.array())
            }
        }
    }

    /** VP-4: closed, or everything held: not even the name of a server is looked up. */
    private fun silent() = closed || NetGuard.why() != null

    private fun send(s: ServerEntry, opcode: Int, payload: ByteArray) {
        if (silent()) return
        val address = runCatching { InetAddress.getByName(s.host) }.getOrNull() ?: return
        val udpPort = s.port + 4
        if (udpPort > 65535) return
        byAddress["${address.hostAddress}:$udpPort"] = s.id
        val data = ByteArray(2 + payload.size)
        data[0] = OP_EDONKEYPROT.toByte(); data[1] = opcode.toByte()
        payload.copyInto(data, 2)
        try {
            socket.send(DatagramPacket(data, data.size, address, udpPort))
        } catch (e: Exception) {
            Journal.debug(TAG) { "Envoi UDP vers ${s.id} impossible : ${e.message}" }
        }
    }

    private fun receive() {
        val buf = ByteArray(MAX_PACKET)
        while (!closed) {
            val p = DatagramPacket(buf, buf.size)
            WhileOpen.next("Serveurs eMule (UDP)", { closed || socket.isClosed }) { socket.receive(p) } ?: return
            val from = "${p.address.hostAddress}:${p.port}"
            val id = byAddress[from] ?: continue // only servers we wrote to
            try {
                val plain = if (p.length > 0 && (p.data[p.offset].toInt() and 0xFF) != OP_EDONKEYPROT) {
                    // only the answer to our obfuscated status request comes encrypted here
                    val raw = p.data.copyOfRange(p.offset, p.offset + p.length)
                    cryptPings[id]?.let { UdpObfuscation.decryptFromServer(raw, raw.size, it) } ?: continue
                } else {
                    p.data.copyOfRange(p.offset, p.offset + p.length)
                }
                handle(id, ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN))
            } catch (e: Exception) {
                Journal.debug(TAG) { "Paquet UDP illisible de $id : ${e.message}" }
            }
        }
    }

    internal fun handle(id: String, b: ByteBuffer) {
        // A datagram may carry several packets, each with its own two-byte header.
        while (b.remaining() >= 2) {
            val proto = b.get().toInt() and 0xFF
            if (proto != OP_EDONKEYPROT) return
            when (b.get().toInt() and 0xFF) {
                OP_GLOBSERVSTATRES -> { readStatus(id, b); return }
                OP_SERVER_DESC_RES -> { readDescription(id, b); return }
                OP_GLOBSEARCHRES -> {
                    val e = SharedFileEntry()
                    e.get(b)
                    listener.onSearchResults(id, listOf(e))
                }
                OP_GLOBFOUNDSOURCES -> {
                    val hash = ByteArray(16).also { b.get(it) }
                    val n = b.get().toInt() and 0xFF
                    val out = ArrayList<InetSocketAddress>(n)
                    val v6 = ArrayList<InetSocketAddress>()
                    val low = ArrayList<Int>()
                    repeat(n) {
                        if (b.remaining() < 6) return@repeat
                        val ip = ByteArray(4).also { b.get(it) }
                        val port = b.short.toInt() and 0xFFFF
                        if (ip.all { it == 0xFF.toByte() }) {
                            // eMule Qt's IPv6 record: the 16 address bytes must be read, or the
                            // rest of the datagram is misread (a short read ends the block)
                            if (b.remaining() < 16) { b.position(b.limit()); return@repeat }
                            val a = ByteArray(16).also { b.get(it) }
                            if (port != 0) v6 += InetSocketAddress(InetAddress.getByAddress(a), port)
                            return@repeat
                        }
                        // ID basse (last byte 0 in this order): reachable only through that server.
                        if (ip[3].toInt() != 0) {
                            if (port != 0) out += InetSocketAddress(InetAddress.getByAddress(ip), port)
                        } else {
                            low += ByteBuffer.wrap(ip).order(ByteOrder.LITTLE_ENDIAN).int
                        }
                    }
                    listener.onSources(id, hash, out)
                    if (low.isNotEmpty()) listener.onLowIdSources(id, hash, low)
                    if (v6.isNotEmpty()) listener.onSourcesV6(id, hash, v6)
                }
                else -> return
            }
        }
    }

    private fun readStatus(id: String, b: ByteBuffer) {
        val challenge = b.int.toLong() and 0xFFFFFFFFL
        val (expected, sent) = pings.remove(challenge) ?: return
        if (expected != id) return
        fun u32() = if (b.remaining() >= 4) b.int.toLong() and 0xFFFFFFFFL else 0L
        fun u16() = if (b.remaining() >= 2) b.short.toInt() and 0xFFFF else 0
        val users = u32(); val files = u32()
        val st = ServerUdpStatus(
            users = users, files = files, maxUsers = u32(), softFiles = u32(), hardFiles = u32(),
            udpFlags = u32(), lowIdUsers = u32(), udpObfuscationPort = u16(), tcpObfuscationPort = u16(), udpKey = u32(),
            pingMs = (now() - sent).coerceAtLeast(1),
        )
        listener.onStatus(id, st)
    }

    private fun readDescription(id: String, b: ByteBuffer) {
        val start = b.position()
        val first = if (b.remaining() >= 4) b.int.toLong() and 0xFFFFFFFFL else -1
        if (first != -1L && descs.remove(first) == id) {
            // New layout: challenge, then a tag list.
            val n = b.int.toLong() and 0xFFFFFFFFL
            val tags = (0 until minOf(n, 100L)).map { Ed2kTags.read(b) }
            fun str(t: Int) = tags.firstOrNull { it.id == t }?.string
            val version = tags.firstOrNull { it.id == ServerMet.ST_VERSION }?.let { t -> t.string ?: t.long?.let { "${it shr 16}.${it and 0xFFFF}" } }
            listener.onDescription(id, str(ServerMet.ST_SERVERNAME), str(ServerMet.ST_DESCRIPTION), version)
        } else {
            // Old layout: two strings.
            b.position(start)
            fun s(): String { val n = b.short.toInt() and 0xFFFF; return String(ByteArray(n).also { b.get(it) }, Charsets.UTF_8) }
            listener.onDescription(id, s(), s(), null)
        }
    }

    override fun close() {
        closed = true
        socket.close()
    }

    companion object {
        const val OP_EDONKEYPROT = 0xE3
        const val OP_GLOBSEARCHREQ3 = 0x90
        const val OP_GLOBSEARCHREQ2 = 0x92
        const val OP_GLOBGETSOURCES2 = 0x94
        const val OP_GLOBSERVSTATREQ = 0x96
        const val OP_GLOBSERVSTATRES = 0x97
        const val OP_GLOBSEARCHREQ = 0x98
        const val OP_GLOBSEARCHRES = 0x99
        const val OP_GLOBGETSOURCES = 0x9A
        const val OP_GLOBFOUNDSOURCES = 0x9B
        const val OP_SERVER_DESC_REQ = 0xA2
        const val OP_SERVER_DESC_RES = 0xA3
        const val CT_SERVER_UDPSEARCH_FLAGS = 0x0E
        const val SRVCAP_UDP_NEWTAGS_LARGEFILES = 0x01L
        /** eMule packs at most this many files into one source request. */
        const val MAX_FILES_PER_PACKET = 30
        const val MAX_PACKET = 8192
        private const val TAG = "eMule serveur"
    }
}
