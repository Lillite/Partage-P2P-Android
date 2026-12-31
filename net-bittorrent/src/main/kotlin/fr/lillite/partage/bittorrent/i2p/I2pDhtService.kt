package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.net.Loopback
import fr.lillite.partage.core.net.WhileOpen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Datagrams through a SAM bridge (SAM 3.3): sent to its UDP port with the subsession ID, received
 * on the two local ports the subsessions forward to (signed: "destination[ options]\n" then the
 * data; raw: the data only).
 */
class SamUdpLink(
    private val samHost: InetAddress,
    private val samUdpPort: Int,
    private val id: String,
    private val queryPort: Int,
    private val trackerPort: Int = 0,
) : DatagramLink, I2pUdpTracker.Link, AutoCloseable {
    private val out = DatagramSocket()
    val queryIn = DatagramSocket(InetSocketAddress(Loopback.IPV4, 0))
    val replyIn = DatagramSocket(InetSocketAddress(Loopback.IPV4, 0))
    /** UDP trackers: their raw replies (and any signed datagram sent to our tracker port). */
    val trackerIn = DatagramSocket(InetSocketAddress(Loopback.IPV4, 0))

    override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) = send("q", dest, toPort, payload)
    override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) = send("r", dest, toPort, payload)

    /** Datagram2 (2) or Datagram3 (3) from the tracker port. */
    override fun send(datagram: Int, dest: String, toPort: Int, payload: ByteArray) =
        send("$datagram", dest, toPort, payload, trackerPort)

    private fun send(sub: String, dest: String, toPort: Int, payload: ByteArray, fromPort: Int = queryPort) {
        // FROM_PORT is required: i2psnark reads the querier's port from it, UDP trackers
        // compare it with the port field of the announce
        val head = "3.3 $id$sub $dest FROM_PORT=$fromPort TO_PORT=$toPort\n".toByteArray(Charsets.US_ASCII)
        val b = head + payload
        out.send(DatagramPacket(b, b.size, samHost, samUdpPort))
    }

    /** Reads both ports until closed. */
    fun receive(
        scope: CoroutineScope,
        onSigned: (String, Int?, ByteArray) -> Unit,
        onRaw: (ByteArray) -> Unit,
        onTrackerRaw: (ByteArray) -> Unit = {},
    ): List<Job> = listOf(
        scope.launch(Dispatchers.IO) {
            val buf = ByteArray(65_536)
            while (isActive && !queryIn.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                // a lasting failure waits before the next try, instead of holding a core
                WhileOpen.next("DHT I2P (requêtes)", { queryIn.isClosed }) { queryIn.receive(p) } ?: return@launch
                parseSigned(buf.copyOf(p.length))?.let { (d, port, data) -> runCatching { onSigned(d, port, data) } }
            }
        },
        scope.launch(Dispatchers.IO) {
            val buf = ByteArray(65_536)
            while (isActive && !replyIn.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                // a lasting failure waits before the next try, instead of holding a core
                WhileOpen.next("DHT I2P (réponses)", { replyIn.isClosed }) { replyIn.receive(p) } ?: return@launch
                runCatching { onRaw(buf.copyOf(p.length)) }
            }
        },
        scope.launch(Dispatchers.IO) {
            val buf = ByteArray(65_536)
            while (isActive && !trackerIn.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                // a lasting failure waits before the next try, instead of holding a core
                WhileOpen.next("Trackers UDP d'I2P", { trackerIn.isClosed }) { trackerIn.receive(p) } ?: return@launch
                // tracker replies start with the action (0..3, big endian); a signed datagram
                // starts with the sender's base64 destination
                if (p.length >= 8 && buf[0] == 0.toByte()) runCatching { onTrackerRaw(buf.copyOf(p.length)) }
            }
        },
    )

    override fun close() {
        runCatching { out.close() }; runCatching { queryIn.close() }; runCatching { replyIn.close() }; runCatching { trackerIn.close() }
    }

    companion object {
        /** "destination[ FROM_PORT=n TO_PORT=n]\n" then the data (i2pd sends the destination alone, Java I2P adds the ports). */
        fun parseSigned(b: ByteArray): Triple<String, Int?, ByteArray>? {
            val nl = b.indexOf('\n'.code.toByte()).takeIf { it in 1..4096 } ?: return null
            val head = String(b, 0, nl, Charsets.US_ASCII).trim().split(' ')
            val dest = head.first()
            val from = head.drop(1).firstOrNull { it.startsWith("FROM_PORT=") }?.substringAfter('=')?.toIntOrNull()
            return Triple(dest, from, b.copyOfRange(nl + 1, b.size))
        }
    }
}

/**
 * When each torrent was last announced on the I2P DHT. Announces are made under our destination:
 * a new one (the router restarted) makes every torrent due at once, or the other nodes would keep
 * pointing to the old destination, which no longer answers, for up to [intervalMs].
 */
internal class AnnounceClock(private val intervalMs: Long) {
    private val last = ConcurrentHashMap<String, Long>()

    fun due(id: String, now: Long): Boolean = now - (last[id] ?: Long.MIN_VALUE / 2) >= intervalMs

    fun mark(id: String, now: Long) { last[id] = now }

    /** Forgets the torrents no longer here. */
    fun keepOnly(ids: Set<String>) { last.keys.retainAll(ids) }

    fun newDestination() = last.clear()
}

/**
 * Runs the I2P DHT next to libtorrent's I2P session: opens the forward ports, hands their
 * numbers to libtorrent (datagram subsessions of patch 0004), starts the DHT once the session has
 * a destination, feeds it the DHT ports learned from peers, and looks up and announces the public
 * torrents every 15 minutes. Peers found are given to libtorrent.
 */
class I2pDhtService(
    private val scope: CoroutineScope,
    private val stateDir: File,
    private val host: Host,
) {
    interface Host {
        /** Sets the subsessions libtorrent opens with its next I2P session. */
        fun configure(queryPort: Int, forwardHost: String, queryForward: Int, replyForward: Int, id: String, trackerPort: Int, trackerForward: Int)
        /** 1 subsessions open, -1 refused by the router, 0 not yet. */
        fun state(): Int
        /** Same for the UDP tracker subsessions (Datagram2, Datagram3, raw). */
        fun trackerState(): Int
        /** Torrents with udp://name.i2p trackers (private ones too: they are their own trackers). */
        fun udpTrackerTorrents(): List<I2pUdpTrackers.Torrent>
        /** Our peer ID: the client fingerprint and random bytes, 20 bytes. */
        fun peerId(): ByteArray
        fun addTrackerPeer(id: String, destinationHash: ByteArray)
        fun localDestination(): String
        /** 34 bytes per node: destination hash, query port. */
        fun popNodes(): ByteArray
        /** Public torrents that may use I2P peers: id, 20-byte info hash, seeding. */
        fun torrents(): List<Triple<String, ByteArray, Boolean>>
        fun addPeer(id: String, destinationHash: ByteArray)
    }

    data class Status(val state: String, val nodes: Int, val peersFound: Int, val torrentsAnnounced: Int)

    @Volatile var dht: I2pDht? = null
        private set

    /** IP-3: info-hashes other I2P nodes ask or announce to ours (the engine gives them to the I2P catalogue). */
    @Volatile var onHeard: ((ByteArray) -> Unit)? = null

    /** The DHT can be turned off on its own; the UDP trackers keep working. */
    @Volatile var dhtEnabled = true
    val trackers = I2pUdpTrackers(scope)
    @Volatile private var tracker: I2pUdpTracker? = null
    private val peerId: ByteArray by lazy { host.peerId() }
    private var link: SamUdpLink? = null
    private var jobs: List<Job> = emptyList()
    private val announces = AnnounceClock(ANNOUNCE_INTERVAL)

    /** The destination the torrents were last announced under (a session that only blinks keeps it). */
    @Volatile private var lastDestHash: ByteArray? = null
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val lookups = Semaphore(3)
    @Volatile private var found = 0
    @Volatile private var announced = 0
    @Volatile private var refused = false
    private val nodesFile = File(stateDir, "i2p-dht.dat")
    private val portFile = File(stateDir, "i2p-dht.port")

    /** Before the I2P session opens. [samHost] must be this device: the router forwards to 127.0.0.1. */
    @Synchronized
    fun prepare(samHost: String, samPort: Int) {
        if (link != null) return
        val addr = runCatching { InetAddress.getByName(samHost) }.getOrNull()
        if (addr == null || !addr.isLoopbackAddress) {
            Journal.i(TAG, "DHT I2P : routeur SAM sur une autre machine ($samHost), DHT I2P désactivée")
            return
        }
        // a fixed port keeps our node ID, which other nodes remember
        val port = portFile.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.takeIf { it in 10_000..60_000 }
            ?: (10_000..60_000).random().also { runCatching { portFile.writeTextAtomically("$it") } }
        val id = "ppdht" + (1..6).map { "0123456789abcdef".random() }.joinToString("")
        // UDP trackers: their own port, never the DHT's (the spec forbids it)
        val trackerPort = port + 2
        val l = runCatching { SamUdpLink(addr, samPort - 1, id, port, trackerPort) }.getOrElse {
            Journal.e(TAG, "DHT I2P : ports locaux impossibles", it); return
        }
        link = l
        host.configure(port, "127.0.0.1", l.queryIn.localPort, l.replyIn.localPort, id, trackerPort, l.trackerIn.localPort)
        val t = I2pUdpTracker(l, trackerPort)
        tracker = t
        jobs = l.receive(scope, { d, p, data -> dht?.onRepliable(d, p, data) }, { data -> dht?.onRaw(data) }, { data -> t.onRaw(data) }) +
            scope.launch { loop(l, port) }
    }

    @Synchronized
    fun stop() {
        save()
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        link?.close(); link = null
        host.configure(0, "", 0, 0, "", 0, 0)
        dht = null
        tracker = null
    }

    fun status(): Status {
        val d = dht
        val s = when {
            link == null || !dhtEnabled -> Texts.get("bt.i2pDhtService.coupee")
            refused -> Texts.get("bt.i2pDhtService.refuseeRouteurSam")
            d == null -> Texts.get("bt.i2pDhtService.attenteSession")
            !d.stats().bootstrapped -> Texts.get("bt.i2pDhtService.rechercheNoeuds")
            else -> Texts.get("bt.i2pDhtService.active")
        }
        return Status(s, d?.stats()?.nodes ?: 0, found, announced)
    }

    private suspend fun loop(l: SamUdpLink, port: Int) {
        var n = 0L
        while (scope.isActive) {
            delay(5_000)
            n++
            val ts = runCatching { host.trackerState() }.getOrDefault(0)
            runCatching {
                trackers.tick(tracker?.takeIf { ts == 1 }, host.udpTrackerTorrents(), peerId) { id, h -> host.addTrackerPeer(id, h) }
            }.onFailure { Journal.e(TAG, "Trackers UDP I2P", it) }
            val st = runCatching { host.state() }.getOrDefault(0)
            refused = st == -1
            if (st != 1 || !dhtEnabled) { if (dht != null) { save(); dht = null }; continue }
            val dest = runCatching { host.localDestination() }.getOrDefault("")
            if (dest.isEmpty()) continue
            var d = dht
            if (d == null || I2pAddr.hashOf(dest)?.contentEquals(d.myHash) != true) {
                d = runCatching { I2pDht(l, dest, port) }.getOrNull() ?: continue
                runCatching { if (nodesFile.isFile) d.import(nodesFile.readBytes()) }
                d.onHeard = { ih -> onHeard?.invoke(ih) }
                dht = d
                // a new destination (the router restarted): the torrents are announced under it at
                // once, not after the 15 min left of the old one's announces
                val hash = I2pAddr.hashOf(dest)
                if (lastDestHash?.contentEquals(hash) != true) announces.newDestination()
                lastDestHash = hash
                Journal.i(TAG, "DHT I2P démarrée, ${d.stats().nodes} nœud(s) connu(s)")
                // saved nodes may be gone: ping a few, the replies refill the table
                d.knownNodes().sortedByDescending { it.lastSeen }.take(16).forEach { d.addNodeHint(it.hash, it.port, it.dest) }
            }
            val hints = runCatching { host.popNodes() }.getOrDefault(ByteArray(0))
            var off = 0
            while (off + 34 <= hints.size) {
                val h = hints.copyOfRange(off, off + 32)
                val p = ((hints[off + 32].toInt() and 0xFF) shl 8) or (hints[off + 33].toInt() and 0xFF)
                d.addNodeHint(h, p)
                off += 34
            }
            if (n % 12 == 0L) runCatching { d.maintenance() }
            if (n % 360 == 0L) save()
            // fill the table: towards our ID while it is small, towards random points always
            if (n % 180 == 1L && d.stats().nodes in 1 until 64) scope.launch { runCatching { d.explore() } }
            if (n % 360 == 90L && d.stats().nodes > 0) scope.launch { runCatching { d.explore(ByteArray(20).also { java.security.SecureRandom().nextBytes(it) }) } }
            if (d.stats().nodes == 0) continue
            val now = System.currentTimeMillis()
            for ((id, ih, seed) in runCatching { host.torrents() }.getOrDefault(emptyList())) {
                if (!announces.due(id, now) || !running.add(id)) continue
                announces.mark(id, now)
                scope.launch {
                    try {
                        lookups.withPermit {
                            val r = d.getPeers(ih, announce = true, seed = seed, noSeed = seed)
                            if (r.announcedTo > 0) announced++
                            r.peers.forEach { host.addPeer(id, it); found++ }
                        }
                    } catch (e: Exception) {
                        Journal.e(TAG, "DHT I2P : recherche impossible", e)
                    } finally { running.remove(id) }
                }
            }
            runCatching { host.torrents().map { it.first }.toSet() }.onSuccess(announces::keepOnly)
        }
    }

    private fun save() {
        val d = dht ?: return
        runCatching {
            val b = d.export()
            if (b.isNotEmpty()) nodesFile.writeBytesAtomically(b)
        }
    }

    companion object {
        private const val TAG = "I2pDht"
        const val ANNOUNCE_INTERVAL = 15 * 60_000L
    }
}
