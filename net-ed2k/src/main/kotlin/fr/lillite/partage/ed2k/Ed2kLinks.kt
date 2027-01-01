package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.Loopback
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.Session
import org.dkf.jed2k.Transfer
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.tag.Tag
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Réglages › eMule › Ports et connexions › Entre applis Partage P2P. */
data class LinksConfig(
    /** Reach other Partage P2P clients over IPv6 (no CGNAT there). */
    val ipv6: Boolean = true,
    /** UDP hole punching between two firewalled Partage P2P clients. */
    val natTraversal: Boolean = true,
    /** UDP port of the NAT traversal; 0 = eD2k TCP port + 3. */
    val natPort: Int = 0,
    /** STUN servers ("host:port") that tell us our public UDP address. */
    val stunServers: List<String> = NatTraversal.DEFAULT_STUN,
    /** Largest UDP packet of the NAT traversal, bytes. */
    val packetSize: Int = 1_300,
)

/** For the Ports screen. */
data class LinksState(
    val ipv6Address: String?,
    val natAddress: String?,
    val links: List<PeerBridge.Link>,
    val punched: Int,
    val punchFailed: Int,
    val ipv6In: Int,
    val ipv6Out: Int,
)

/**
 * Low ID mitigations between Partage P2P clients (step 9). Two clients that both sit behind
 * a NAT or a CGNAT cannot reach each other in eMule; here they still can:
 *  - over IPv6, where operators rarely filter incoming connections ("PPv6" tag);
 *  - by UDP hole punching ("PPnt" tag): the downloader asks the source's Kad buddy to relay
 *    an OP_CALLBACK that carries its NAT traversal port, both sides punch, and the eD2k
 *    stream runs over [UdpStream].
 * The tags travel in the Hello and in our Kad source entries; other clients ignore them.
 * Either way the [PeerBridge] hands the stream to jed2k, which runs the usual protocol.
 */
class Ed2kLinks(
    private val session: () -> Session?,
    private val kad: () -> DhtTracker?,
    private val userHash: () -> ByteArray,
    /** eD2k TCP port (jed2k listens there; IPv6 too). */
    private val tcpPort: () -> Int,
    /** jed2k's bind address (VPN), null for any. */
    private val bind: () -> InetAddress?,
    /** False when other clients can reach our TCP port (high ID, Kad open): eMule's own callback works. */
    private val firewalled: () -> Boolean,
    /** The IP filter and bans. */
    private val blocked: (InetAddress) -> Boolean,
    /** VP-2: our global IPv6 addresses that may be listened on and announced. */
    private val ownIpv6: () -> List<InetAddress> = Ipv6Link::globalAddresses,
) : ClientExtension {
    val bridge = PeerBridge()
    @Volatile var config = LinksConfig()
    /** Off while eMule is tied to a VPN (no traffic outside the tunnel). */
    @Volatile var allowed = true
    private val ipv6 = Ipv6Link(tcpPort, bridge, ::jed2kAddress, { ownIpv6() }, blocked)
    @Volatile private var nat: NatTraversal? = null
    @Volatile private var natOn = 0
    /** VP-4: cut until [resume]. */
    @Volatile private var silent = false
    @Volatile private var natPacket = 0
    /** What other Partage clients told us in their Hello, by user hash. */
    private val known = ConcurrentHashMap<String, Pair<String?, String?>>()
    /** Sources we already bridge (user hash → time), so that each Kad answer does not redo it. */
    private val bridged = ConcurrentHashMap<String, Long>()
    private val work = ThreadPoolExecutor(0, 6, 30, TimeUnit.SECONDS, LinkedBlockingQueue(64)) { r ->
        Thread(r, "liens-partage").apply { isDaemon = true }
    }.apply { rejectedExecutionHandler = ThreadPoolExecutor.DiscardPolicy() }

    private fun jed2kAddress(): InetSocketAddress =
        InetSocketAddress(bind() ?: Loopback.IPV4, tcpPort())

    private fun natPort(): Int = config.natPort.takeIf { it in 1..65535 } ?: ((tcpPort() + 3 - 1) % 65535 + 1)

    /** Every few seconds from the engine loop: follows the settings and the network. */
    @Synchronized
    fun tick() {
        if (silent) return
        val c = config
        ipv6.refresh(allowed && c.ipv6)
        if (silent) { ipv6.cut(); return }
        val wantNat = allowed && c.natTraversal
        val n = nat
        if (wantNat && (n == null || natOn != natPort() || natPacket != c.packetSize)) {
            n?.close()
            nat = runCatching {
                NatTraversal(bind(), natPort(), userHash(), { config.stunServers }, ::onNatIncoming, c.packetSize).also {
                    nat = it // known before it opens: [cut] finds it, or it is seen here
                    if (silent) it.cut()
                    it.start()
                }
            }.onFailure { Journal.w(TAG, "Traversée de NAT : port UDP ${natPort()} indisponible (${it.message})") }.getOrNull()
            natOn = natPort()
            natPacket = c.packetSize
        } else if (!wantNat && n != null) {
            n.close(); nat = null; natOn = 0
        }
        val old = System.currentTimeMillis() - RETRY_MS
        bridged.entries.removeIf { it.value < old }
    }

    /** VP-4: IPv6 and NAT traversal closed at once and not opened again before [resume]. Never waits. */
    fun cut() {
        silent = true
        nat?.cut()
        ipv6.cut()
    }

    /** eMule starts again. */
    fun resume() { silent = false }

    @Synchronized
    fun stop() {
        ipv6.close()
        nat?.close(); nat = null; natOn = 0
        bridged.clear()
    }

    fun state() = LinksState(
        ipv6Address = ipv6.advertised(),
        natAddress = nat?.advertised(),
        links = bridge.links(),
        punched = nat?.punched ?: 0,
        punchFailed = nat?.failed ?: 0,
        ipv6In = ipv6.accepted,
        ipv6Out = ipv6.connected,
    )

    /** Our tags, for the Hello and the Kad source entries. */
    fun tags(): List<Tag> {
        val out = ArrayList<Tag>(3)
        runCatching {
            out.add(Tag.tag(0.toByte(), TAG_VERSION, VERSION))
            ipv6.advertised()?.let { out.add(Tag.tag(0.toByte(), TAG_IPV6, it)) }
            nat?.advertised()?.let { out.add(Tag.tag(0.toByte(), TAG_NAT, it)) }
        }
        return out
    }

    // ---- ClientExtension (session thread) ----

    override fun extraHelloTags(): List<Tag> = tags()

    /**
     * eMuleAI lowers the score of a client whose Hello carries a tag it does not know, string
     * names included ("Unknown tag: 0x0", score x0.9): our tags go only to Partage clients, those
     * that identified themselves in their own Hello (when we answer) or that we met before.
     */
    override fun extraHelloTags(c: PeerConnection): List<Tag> =
        if (isPartage(c) || metBefore(c)) tags() else emptyList()

    /** TCP endpoints of Partage clients met (bounded), so that a Hello we send first carries our tags. */
    private val partagePeers = object : LinkedHashMap<Long, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > 4_096
    }

    private fun key(ip: Int, port: Int) = (ip.toLong() and 0xFFFFFFFFL shl 16) or (port.toLong() and 0xFFFF)

    private fun metBefore(c: PeerConnection): Boolean = runCatching {
        c.hasEndpoint() && synchronized(partagePeers) { partagePeers.containsKey(key(c.endpoint.ip, c.endpoint.port)) }
    }.getOrDefault(false)

    private fun rememberPartage(c: PeerConnection) {
        runCatching {
            val keys = ArrayList<Long>(2)
            if (c.hasEndpoint()) keys += key(c.endpoint.ip, c.endpoint.port)
            val at = c.socketAddress()
            val port = c.remote().point.port
            if (at != null && port > 0) keys += key(Endpoint.fromInet(InetSocketAddress(at.address, port)).ip, port)
            synchronized(partagePeers) { keys.forEach { partagePeers[it] = true } }
        }
    }

    override fun onHelloDone(c: PeerConnection) {
        if (isPartage(c)) rememberPartage(c)
        val named = c.remote().named
        if (named.isEmpty()) return
        val user = c.remote().userHash.toString().lowercase()
        val v6 = named[TAG_IPV6]?.let { runCatching { it.stringValue() }.getOrNull() }
        val nt = named[TAG_NAT]?.let { runCatching { it.stringValue() }.getOrNull() }
        if (v6 != null || nt != null) {
            if (known.size > 2_000) known.clear()
            known[user] = v6 to nt
        }
    }

    override fun onKadSource(
        t: Transfer, userHash: Hash, ip: Int, tcpPort: Int, udpPort: Int, sourceType: Int,
        buddy: Endpoint?, buddyId: KadId?, extra: Map<String, Tag>,
    ): Boolean {
        // Open sources, or an open us (eMule's callback works): nothing to add.
        if (sourceType != 3 && sourceType != 5 && sourceType != 6) return false
        if (!allowed || !firewalled()) return false
        val v6 = extra[TAG_IPV6]?.let { runCatching { it.stringValue() }.getOrNull() }?.takeIf { ipv6.enabled && Ipv6Link.parse(it) != null }
        val nt = extra[TAG_NAT]?.let { runCatching { it.stringValue() }.getOrNull() }?.let(::parseV4)?.takeIf { nat?.advertised() != null }
        if (v6 == null && nt == null) return false
        val buddyAt = if (buddy != null && buddyId != null && buddy.ip != 0) runCatching { buddy.toInetSocketAddress() }.getOrNull() else null
        reachSource(t.hash, userHash, v6, nt, buddyAt, buddyId)
        return true
    }

    /**
     * Reaches a firewalled Partage source of [file] (IPv6, else NAT traversal with the help of
     * its buddy) and adds it to the download through the bridge. Off the calling thread.
     */
    fun reachSource(file: Hash, userHash: Hash, v6: String?, nt: InetSocketAddress?, buddyAt: InetSocketAddress?, buddyId: KadId?) {
        val user = userHash.toString().lowercase()
        if (bridged.putIfAbsent("$user/$file", System.currentTimeMillis()) != null) return
        val crypt = if (userHash.getValue().any { it != 0.toByte() }) userHash.getValue() else null
        work.execute {
            val open = { reach(v6, nt, buddyAt, buddyId, file) }
            val first = open()
            if (first == null) {
                bridged.remove("$user/$file")
                return@execute
            }
            val at = bridge.outgoing(first.kind, first.remote, user, first, open = open)
            if (at == null) {
                bridged.remove("$user/$file")
                return@execute
            }
            session()?.addPeer(file, Endpoint.fromInet(at), PEER_DHT, crypt, 0x01)
        }
    }

    /**
     * A uTP stream from eMuleAI's NAT traversal to a source of [file] ([EmuleAiNatT]): jed2k gets
     * it as a source on the loopback. eMule over uTP is never obfuscated (eMuleAI turns it off).
     */
    /**
     * [overKad]: an eMuleAI uTP stream, carried by the Kad socket (bound to the VPN like the rest
     * of Kad): allowed even when our own sockets (IPv6, NAT traversal) are off because of a binding.
     */
    fun bridgeSource(stream: PeerStream, userHash: Hash, file: Hash, overKad: Boolean = false) {
        if (!allowed && !overKad) { stream.close(); return }
        val user = userHash.toString().lowercase()
        val at = bridge.outgoing(stream.kind, stream.remote, user, stream, open = { null }) ?: return
        session()?.addPeer(file, Endpoint.fromInet(at), PEER_DHT, userHash.getValue(), 0)
    }

    /**
     * TM-1, TM-10: a uTP stream to a client met through a server or straight over UDP: a source of
     * [file], or (null) a client that downloads from us. [userHash] null: its hello says who it is.
     */
    fun bridgeMet(stream: PeerStream, userHash: Hash?, file: Hash?, server: Boolean) {
        val at = bridge.outgoing(stream.kind, stream.remote, userHash?.toString()?.lowercase(), stream, open = { null }) ?: return
        val s = session() ?: return
        val to = Endpoint.fromInet(at)
        if (file != null) {
            s.addPeer(file, to, if (server) PEER_SERVER else PEER_DHT, userHash?.getValue(), 0)
        } else {
            s.post { s.connectForUpload(to, null) }
        }
    }

    /** A uTP stream from an eMuleAI that asked through our buddy: to jed2k's listening port. */
    fun bridgeIncoming(stream: PeerStream, userHash: Hash?, overKad: Boolean = false) {
        if ((!allowed && !overKad) || blocked(InetAddress.getByName(stream.remote.substringBeforeLast(':')))) { stream.close(); return }
        bridge.incoming(stream, jed2kAddress(), userHash?.toString()?.lowercase())
    }

    /** Our IPv6 that other clients can dial (we listen there), or null. */
    fun ipv6Address(): InetAddress? = if (!allowed) null else ipv6.advertised()?.let { Ipv6Link.parse(it)?.first }

    /**
     * An IPv6 source of [file] from eMule Qt's extension (a server's source list, a link's `s6=`):
     * dialled directly and handed to jed2k through the bridge, whatever our IPv4 ID.
     */
    fun reachIpv6(file: Hash, at: String, userHash: ByteArray?, cryptOptions: Int) {
        if (!allowed || Ipv6Link.parse(at) == null) return
        val key = "v6:$at/$file"
        if (bridged.putIfAbsent(key, System.currentTimeMillis()) != null) return
        val hash = userHash?.takeIf { h -> h.size == 16 && h.any { it != 0.toByte() } }
        work.execute {
            val open = { ipv6.connect(at) }
            val first = open()
            if (first == null) {
                bridged.remove(key)
                return@execute
            }
            val local = bridge.outgoing(first.kind, first.remote, hash?.let { Hash.fromBytes(it).toString().lowercase() }, first, open = open)
            if (local == null) {
                bridged.remove(key)
                return@execute
            }
            session()?.addPeer(file, Endpoint.fromInet(local), PEER_SERVER, hash, if (hash != null) cryptOptions and 0x07 else 0)
        }
    }

    /** A server asks us to call a requester back on its IPv6 (0x26): connect for it to download. */
    fun ipv6ForUpload(at: String, obfuscate: ByteArray?) {
        if (!allowed || Ipv6Link.parse(at) == null) return
        work.execute {
            val open = { ipv6.connect(at) }
            val first = open() ?: return@execute
            val local = bridge.outgoing(first.kind, first.remote, obfuscate?.let { Hash.fromBytes(it).toString().lowercase() }, first, open = open) ?: return@execute
            session()?.let { s -> s.post { s.connectForUpload(Endpoint.fromInet(local), obfuscate) } }
        }
    }

    /** For tests: our NAT traversal (null while off). */
    internal fun natTraversal(): NatTraversal? = nat

    /** IPv6 first (direct), then NAT traversal (asks the source's buddy to make it punch). */
    private fun reach(v6: String?, nt: InetSocketAddress?, buddyAt: InetSocketAddress?, buddyId: KadId?, file: Hash): PeerStream? {
        if (v6 != null) ipv6.connect(v6)?.let { return it }
        val n = nat ?: return null
        if (nt == null || blocked(nt.address)) return null
        val ext = n.external ?: return null
        if (buddyAt != null && buddyId != null) {
            // eMule's callback carries a TCP port: ours is the NAT traversal's public port.
            runCatching { kad()?.callback(buddyAt, buddyId, file, ext.port) }
        }
        return n.connect(nt, PUNCH_MS)
    }

    /** The source's buddy relayed a callback: whoever asked may be a Partage client punching to us. */
    fun onBuddyCallback(ip: InetAddress, port: Int) {
        val n = nat ?: return
        if (!allowed || blocked(ip)) return
        n.probe(InetSocketAddress(ip, port))
    }

    /**
     * An upload slot for a low ID client in our queue that no server can call back: if it is a
     * Partage client, open a link and have jed2k connect through it. False when not possible.
     */
    fun reachForUpload(userHex: String, obfuscate: ByteArray?): Boolean {
        if (!allowed) return false
        val (v6, ntText) = known[userHex] ?: return false
        val v6ok = v6?.takeIf { ipv6.enabled && Ipv6Link.parse(it) != null }
        val nt = ntText?.let(::parseV4)?.takeIf { nat != null && !blocked(it.address) }
        if (v6ok == null && nt == null) return false
        work.execute {
            val open = { v6ok?.let { ipv6.connect(it) } ?: nt?.let { nat?.connect(it, PUNCH_MS) } }
            val first = open() ?: return@execute
            val at = bridge.outgoing(first.kind, first.remote, userHex, first, open = open) ?: return@execute
            session()?.let { s -> s.post { s.connectForUpload(Endpoint.fromInet(at), obfuscate) } }
        }
        return true
    }

    private fun onNatIncoming(stream: UdpStream) {
        if (!allowed || blocked(stream.peer.address)) { stream.close(); return }
        bridge.incoming(stream, jed2kAddress(), null)
    }

    companion object {
        private const val TAG = "eMule client"
        const val TAG_VERSION = "PPx"

        /** A Partage P2P client: our Hello tag, or our mod string (sent even when our tags are not). */
        fun isPartage(c: PeerConnection): Boolean = runCatching {
            c.remote().named.containsKey(TAG_VERSION) || ModName.isPartage(c.remote().modVersion)
        }.getOrDefault(false)
        const val TAG_IPV6 = "PPv6"
        const val TAG_NAT = "PPnt"
        const val VERSION = 1
        private const val PEER_DHT: Byte = 0x04 // PeerInfo.DHT
        private const val PEER_SERVER: Byte = 0x02 // PeerInfo.SERVER
        private const val PUNCH_MS = 20_000L
        private const val RETRY_MS = 10 * 60_000L

        /** "a.b.c.d:port" → address. */
        fun parseV4(s: String): InetSocketAddress? {
            val m = Regex("""^(\d{1,3}(?:\.\d{1,3}){3}):(\d{1,5})$""").find(s.trim()) ?: return null
            val p = m.groupValues[2].toInt()
            if (p !in 1..65535) return null
            val parts = m.groupValues[1].split('.').map { it.toInt() }
            if (parts.any { it > 255 }) return null
            val a = InetAddress.getByAddress(ByteArray(4) { parts[it].toByte() })
            return InetSocketAddress(a, p)
        }
    }
}
