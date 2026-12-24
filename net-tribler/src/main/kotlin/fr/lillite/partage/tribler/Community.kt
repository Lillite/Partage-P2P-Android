package fr.lillite.partage.tribler

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** A peer that answered us with a valid signature (py-ipv8's « verified peer »). */
class Ipv8Peer(val key: Ipv8PublicKey, @Volatile var address: InetSocketAddress, @Volatile var newStyle: Boolean) {
    @Volatile var lastSeen: Long = System.currentTimeMillis()
    val mid: ByteArray get() = key.mid
}

/**
 * LH-2: one IPv8 community: its prefix, its verified peers (30 at most, as py-ipv8), and the random
 * walk that keeps them: every [stepMillis] an introduction-request goes to a peer, to an address
 * someone introduced, or to a bootstrap server while we know too few. Answers, punctures and the
 * NAT traversal follow py-ipv8 3.2 (community.py).
 */
abstract class Community(
    protected val node: Ipv8Node,
    communityId: ByteArray,
    private val bootstrap: () -> List<InetSocketAddress> = { Bootstrap.resolve() },
    val maxPeers: Int = MAX_PEERS,
) : Ipv8Listener {
    final override val prefix: ByteArray = Packets.prefix(communityId)

    private val peers = ConcurrentHashMap<InetSocketAddress, Ipv8Peer>()
    private val discovered = ConcurrentHashMap<InetSocketAddress, Long>()
    private val random = Random.Default

    @Volatile var estimatedWan: InetSocketAddress = NO_ADDRESS
        private set

    /** Our LAN address as the app sees it (set by the app; the walker cannot know it). */
    @Volatile var estimatedLan: InetSocketAddress = NO_ADDRESS

    @Volatile private var bootstrapped = 0L

    fun peers(): List<Ipv8Peer> = peers.values.toList()

    fun peerCount(): Int = peers.size

    /** LH-2: one step of the walk; the caller runs it every [STEP_MS] (and stops when the network is off). */
    fun step(now: Long = System.currentTimeMillis()) {
        peers.values.removeIf { now - it.lastSeen > PEER_TIMEOUT_MS }
        discovered.entries.removeIf { now - it.value > DISCOVERED_TIMEOUT_MS }
        val target = discovered.keys.randomOrNull(random)?.also { discovered.remove(it) }
            ?: if (peers.size < maxPeers && (peers.size < FEW_PEERS || now - bootstrapped > BOOTSTRAP_EVERY_MS)) {
                bootstrapped = now
                bootstrap().forEach { introduce(it, newStyle = false) }
                null
            } else {
                peers.values.randomOrNull(random)?.address
            }
        if (target != null) introduce(target, newStyle = peers[target]?.newStyle == true)
    }

    /** Sends an introduction-request (also a ping to a known peer). */
    fun introduce(to: InetSocketAddress, newStyle: Boolean) {
        val req = Discovery.IntroRequest(to, lanOrNone(), estimatedWan, advice = true, identifier = random.nextInt(0x10000), supportsNewStyle = true, newStyle = newStyle)
        val id = if (newStyle) Discovery.NEW_INTRO_REQUEST else Discovery.INTRO_REQUEST
        node.send(to, Packets.signed(prefix, id, node.key, Discovery.introRequest(node.claimGlobalTime(), req)))
    }

    private fun lanOrNone(): InetSocketAddress =
        if (estimatedLan.isNone()) NO_ADDRESS else InetSocketAddress(estimatedLan.address, node.localPort)

    final override fun onPacket(source: InetSocketAddress, packet: ByteArray) {
        if (packet.size > Packets.MAX_PACKET) return
        val id = Packets.msgId(packet)
        if (id == Discovery.PUNCTURE_REQUEST || id == Discovery.NEW_PUNCTURE_REQUEST) {
            onPunctureRequest(packet, id == Discovery.NEW_PUNCTURE_REQUEST)
            return
        }
        val signed = Packets.openSigned(packet) ?: return
        val known = peers[source]
        known?.lastSeen = System.currentTimeMillis()
        when (id) {
            Discovery.INTRO_REQUEST, Discovery.NEW_INTRO_REQUEST -> onIntroRequest(source, signed, id == Discovery.NEW_INTRO_REQUEST)
            Discovery.INTRO_RESPONSE, Discovery.NEW_INTRO_RESPONSE -> onIntroResponse(source, signed, id == Discovery.NEW_INTRO_RESPONSE)
            Discovery.PUNCTURE, Discovery.NEW_PUNCTURE -> Unit
            else -> onMessage(id, known ?: peerFor(signed.sender, source), signed.body)
        }
    }

    private fun peerFor(key: Ipv8PublicKey, address: InetSocketAddress): Ipv8Peer =
        peers.values.firstOrNull { it.key == key }?.also { it.address = address } ?: Ipv8Peer(key, address, false)

    /** A community's own message, signature already checked; [peer] may not be in the verified list. */
    protected abstract fun onMessage(id: Int, peer: Ipv8Peer, body: WireReader)

    /** Sends one of the community's own signed messages (`ez_send`). */
    protected fun send(peer: Ipv8Peer, msgId: Int, body: ByteArray): Boolean =
        node.send(peer.address, Packets.signed(prefix, msgId, node.key, body))

    private fun addPeer(key: Ipv8PublicKey, address: InetSocketAddress, newStyle: Boolean) {
        if (key == node.key.public) return
        peers.values.removeIf { it.key == key && it.address != address }
        val p = peers.getOrPut(address) { Ipv8Peer(key, address, newStyle) }
        p.lastSeen = System.currentTimeMillis()
        p.newStyle = p.newStyle || newStyle
    }

    private fun onIntroRequest(source: InetSocketAddress, signed: Packets.Signed, newStyle: Boolean) {
        val req = Discovery.readIntroRequest(signed.body, newStyle)
        if (peers.size > maxPeers && !peers.containsKey(source)) return
        addPeer(signed.sender, source, newStyle || req.supportsNewStyle)
        val other = peers.values.filter { it.address != source }.randomOrNull(random)
        val introWan = other?.address ?: NO_ADDRESS
        val resp = Discovery.IntroResponse(
            destination = source, sourceLan = lanOrNone(), sourceWan = estimatedWan, introLan = NO_ADDRESS, introWan = introWan,
            identifier = req.identifier, supportsNewStyle = true, introSupportsNewStyle = other?.newStyle == true,
            peerLimitReached = peers.size >= maxPeers, newStyle = newStyle,
        )
        val respId = if (newStyle) Discovery.NEW_INTRO_RESPONSE else Discovery.INTRO_RESPONSE
        if (other != null) {
            // the introduced peer opens its NAT towards the one we answer
            val punct = Discovery.PunctureRequest(req.sourceLan, source, req.identifier)
            val useNew = other.newStyle || source.address !is Inet4Address
            node.send(other.address, Packets.unsigned(prefix, if (useNew) Discovery.NEW_PUNCTURE_REQUEST else Discovery.PUNCTURE_REQUEST, Discovery.punctureRequest(node.claimGlobalTime(), punct, useNew)))
        }
        node.send(source, Packets.signed(prefix, respId, node.key, Discovery.introResponse(node.claimGlobalTime(), resp)))
    }

    private fun onIntroResponse(source: InetSocketAddress, signed: Packets.Signed, newStyle: Boolean) {
        val resp = Discovery.readIntroResponse(signed.body, newStyle)
        if (resp.destination.address is Inet4Address && !isLan(resp.destination.address)) estimatedWan = resp.destination
        addPeer(signed.sender, source, newStyle || resp.supportsNewStyle)
        val now = System.currentTimeMillis()
        val intros = buildList {
            if (!resp.introWan.isNone() && resp.introWan.address != estimatedWan.address) {
                if (!resp.introLan.isNone()) add(resp.introLan)
                add(resp.introWan)
            } else if (!resp.introLan.isNone() && resp.introWan.address == estimatedWan.address) {
                add(resp.introLan)
            } else if (!resp.introWan.isNone()) {
                add(resp.introWan)
            }
        }
        for (a in intros) if (!peers.containsKey(a) && discovered.size < MAX_DISCOVERED) discovered[a] = now
    }

    private fun onPunctureRequest(packet: ByteArray, newStyle: Boolean) {
        val r = WireReader(packet, Packets.HEADER_LEN)
        val req = runCatching { Discovery.readPunctureRequest(r, newStyle) }.getOrNull() ?: return
        val target = if (req.wanWalker.address == estimatedWan.address) req.lanWalker else req.wanWalker
        if (target.isNone()) return
        val id = if (newStyle) Discovery.NEW_PUNCTURE else Discovery.PUNCTURE
        node.send(target, Packets.signed(prefix, id, node.key, Discovery.puncture(node.claimGlobalTime(), lanOrNone(), req.wanWalker, req.identifier, newStyle)))
    }

    private fun isLan(a: InetAddress) = a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress

    companion object {
        const val MAX_PEERS = 30
        const val STEP_MS = 500L
        private const val FEW_PEERS = 5
        private const val BOOTSTRAP_EVERY_MS = 60_000L
        private const val PEER_TIMEOUT_MS = 120_000L
        private const val DISCOVERED_TIMEOUT_MS = 30_000L
        private const val MAX_DISCOVERED = 200
    }
}

/** LH-2: py-ipv8 3.2's bootstrap servers (configuration.py), by address and by name. */
object Bootstrap {
    val ADDRESSES = listOf(
        "130.161.119.206" to 6421, "130.161.119.206" to 6422, "130.161.119.215" to 6525,
        "130.161.119.215" to 6526, "130.161.119.201" to 6527, "130.161.119.201" to 6528,
    )
    val NAMES = listOf(
        "dispersy1.tribler.org" to 6421, "dispersy1.st.tudelft.nl" to 6421, "dispersy2.tribler.org" to 6422,
        "dispersy2.st.tudelft.nl" to 6422, "dispersy3.tribler.org" to 6423, "dispersy3.st.tudelft.nl" to 6423,
        "dispersy4.tribler.org" to 6424,
    )

    @Volatile private var cache: List<InetSocketAddress> = emptyList()
    @Volatile private var cachedAt = 0L

    /** The addresses, and the names resolved once an hour (a dead name costs nothing). */
    fun resolve(now: Long = System.currentTimeMillis()): List<InetSocketAddress> {
        if (now - cachedAt < HOUR_MS && cache.isNotEmpty()) return cache
        val byName = NAMES.flatMap { (h, p) -> runCatching { InetAddress.getAllByName(h).map { InetSocketAddress(it, p) } }.getOrDefault(emptyList()) }
        cache = (ADDRESSES.map { (h, p) -> InetSocketAddress(InetAddress.getByName(h), p) } + byName).distinct()
        cachedAt = now
        return cache
    }

    private const val HOUR_MS = 3_600_000L
}
