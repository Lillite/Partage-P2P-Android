package fr.lillite.partage.tribler

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * A peer known by a valid signature (py-ipv8's « verified peer »). [proven]: it answered an
 * introduction-request we sent to this very address, so the address is really its own (a spoofed
 * source cannot read our request); only proven peers get our answers (LH-12, no amplification).
 */
class Ipv8Peer(val key: Ipv8PublicKey, val address: InetSocketAddress, @Volatile var newStyle: Boolean) {
    @Volatile var lastSeen: Long = System.currentTimeMillis()
    @Volatile var proven: Boolean = false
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

    /** Introduction-requests we sent and wait for: address → (identifier, time). */
    private val pending = ConcurrentHashMap<InetSocketAddress, Pair<Int, Long>>()
    private val random = Random.Default

    @Volatile var estimatedWan: InetSocketAddress = NO_ADDRESS
        private set

    /** Our LAN address as the app sees it (set by the app; the walker cannot know it). */
    @Volatile var estimatedLan: InetSocketAddress = NO_ADDRESS

    @Volatile private var bootstrapped = 0L

    private var steps = 0L

    fun peers(): List<Ipv8Peer> = peers.values.toList()

    fun peerCount(): Int = peers.size

    /** Drops a peer (a community trimming its list, as py-ipv8's network.remove_peer). */
    protected fun forget(address: InetSocketAddress) {
        peers.remove(address)
    }

    /** LH-2: one step of the walk; the caller runs it every [STEP_MS] (and stops when the network is off). */
    fun step(now: Long = System.currentTimeMillis()) {
        peers.values.removeIf { now - it.lastSeen > PEER_TIMEOUT_MS }
        discovered.entries.removeIf { now - it.value > DISCOVERED_TIMEOUT_MS }
        pending.entries.removeIf { now - it.value.second > PENDING_MS }
        // as py-ipv8's bootstrapper: a round every 30 s at most while we know few, every 60 s else;
        // never while the gate is shut (not even the DNS of the names)
        val every = if (peers.size < FEW_PEERS) BOOTSTRAP_FEW_MS else BOOTSTRAP_EVERY_MS
        // every other step, a known peer not proven yet (it walked to us; its NAT is open towards us):
        // our request proves it, so it gets answers (else Tribler would drop us after its timeout)
        val unproven = if (++steps % 2 == 0L) peers.values.filter { !it.proven }.randomOrNull(random)?.address else null
        val target = unproven ?: discovered.keys.randomOrNull(random)?.also { discovered.remove(it) }
            ?: if (peers.size < maxPeers && now - bootstrapped > every && node.canSend()) {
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
        val req = Discovery.IntroRequest(to, lanOrNone(), estimatedWan, advice = true, identifier = random.nextInt(0x10000), supportsNewStyle = true, newStyle = newStyle, extra = introExtra())
        val id = if (newStyle) Discovery.NEW_INTRO_REQUEST else Discovery.INTRO_REQUEST
        if (pending.size < MAX_PENDING || pending.containsKey(to)) pending[to] = req.identifier to System.currentTimeMillis()
        node.send(to, Packets.signed(prefix, id, node.key, Discovery.introRequest(node.claimGlobalTime(), req)))
    }

    private fun lanOrNone(): InetSocketAddress =
        if (estimatedLan.isNone()) NO_ADDRESS else InetSocketAddress(estimatedLan.address, node.localPort)

    /** LH-12: a packet we cannot read is dropped here, whatever it holds; nothing escapes to the node. */
    final override fun onPacket(source: InetSocketAddress, packet: ByteArray) {
        if (packet.size > Packets.MAX_PACKET || packet.size < Packets.HEADER_LEN) return
        try {
            dispatch(source, packet)
        } catch (_: WireException) {
        }
    }

    private fun dispatch(source: InetSocketAddress, packet: ByteArray) {
        val id = Packets.msgId(packet)
        if (id == Discovery.PUNCTURE_REQUEST || id == Discovery.NEW_PUNCTURE_REQUEST) {
            onPunctureRequest(source, packet, id == Discovery.NEW_PUNCTURE_REQUEST)
            return
        }
        val signed = Packets.openSigned(packet) ?: run {
            // DG-68: py-ipv8's bootstrap servers still sign with an old M2Crypto key; their answer to our
            // request is read for the peers it introduces, and the server itself is never a peer of ours
            // only from an address we asked: the ECDSA check costs ten times an Ed25519 one
            val bootstrapAnswer = (id == Discovery.INTRO_RESPONSE || id == Discovery.NEW_INTRO_RESPONSE) && pending.containsKey(source)
            if (bootstrapAnswer) Packets.openEcSigned(packet)?.let { onIntroResponse(source, null, it.body, id == Discovery.NEW_INTRO_RESPONSE) }
            return
        }
        // the peer at this address only if it is the one that signed (a spoofed source gets nothing of it)
        val known = peers[source]?.takeIf { it.key == signed.sender }
        known?.lastSeen = System.currentTimeMillis()
        when (id) {
            Discovery.INTRO_REQUEST, Discovery.NEW_INTRO_REQUEST -> onIntroRequest(source, signed, id == Discovery.NEW_INTRO_REQUEST)
            Discovery.INTRO_RESPONSE, Discovery.NEW_INTRO_RESPONSE -> onIntroResponse(source, signed.sender, signed.body, id == Discovery.NEW_INTRO_RESPONSE)
            Discovery.PUNCTURE, Discovery.NEW_PUNCTURE -> Unit
            // as py-ipv8's lazy_wrapper: an unknown sender is a throwaway peer, never added nor moved
            else -> onMessage(id, known ?: Ipv8Peer(signed.sender, source, false), signed.body)
        }
    }

    /**
     * A community's own message, signature already checked; [peer] may not be in the verified list
     * (then not [Ipv8Peer.proven]): a community answers only proven peers.
     */
    protected abstract fun onMessage(id: Int, peer: Ipv8Peer, body: WireReader)

    /** What this community adds at the end of its introductions (py-ipv8's extra_bytes); none by default. */
    protected open fun introExtra(): ByteArray = ByteArray(0)

    /** What a peer added at the end of its introduction (request or response). */
    protected open fun onIntroExtra(peer: Ipv8Peer, extra: ByteArray) = Unit

    /** Sends one of the community's own signed messages (`ez_send`). */
    protected fun send(peer: Ipv8Peer, msgId: Int, body: ByteArray): Boolean =
        node.send(peer.address, Packets.signed(prefix, msgId, node.key, body))

    /** Adds or refreshes a peer; a new one only below [maxPeers]. Returns it, or null when refused. */
    private fun addPeer(key: Ipv8PublicKey, address: InetSocketAddress, newStyle: Boolean, proven: Boolean): Ipv8Peer? {
        if (key == node.key.public) return null
        val here = peers[address]
        if (here != null && here.key != key) {
            // another key at this address: taken over only by a proven answer
            if (!proven) return null
            peers.remove(address)
        }
        if (peers[address] == null && peers.size >= maxPeers) {
            // full: a proven peer takes the place of the oldest unproven one (no eclipse by mere requests)
            val oldest = if (proven) peers.values.filter { !it.proven }.minByOrNull { it.lastSeen } else null
            if (oldest == null) return null
            peers.remove(oldest.address)
        }
        // a key at another address: moved only by a proven answer
        if (proven) peers.values.removeIf { it.key == key && it.address != address } else if (peers.values.any { it.key == key && it.address != address }) return null
        val p = peers.getOrPut(address) { Ipv8Peer(key, address, newStyle) }
        p.lastSeen = System.currentTimeMillis()
        p.newStyle = p.newStyle || newStyle
        if (proven) p.proven = true
        return p
    }

    private fun onIntroRequest(source: InetSocketAddress, signed: Packets.Signed, newStyle: Boolean) {
        val req = Discovery.readIntroRequest(signed.body, newStyle)
        if (!usable(source.address, source.port, source)) return
        // as py-ipv8: the requester is kept (not proven yet: we prove it when our walk reaches it)
        addPeer(signed.sender, source, newStyle || req.supportsNewStyle, proven = false)?.let { onIntroExtra(it, req.extra) }
        val other = peers.values.filter { it.address != source }.randomOrNull(random)
        val introWan = other?.address ?: NO_ADDRESS
        val resp = Discovery.IntroResponse(
            destination = source, sourceLan = lanOrNone(), sourceWan = estimatedWan, introLan = NO_ADDRESS, introWan = introWan,
            identifier = req.identifier, supportsNewStyle = true, introSupportsNewStyle = other?.newStyle == true,
            peerLimitReached = peers.size >= maxPeers, newStyle = newStyle, extra = introExtra(),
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

    /** [sender] is null for a bootstrap server's answer (DG-68): read, but the server is not kept as a peer. */
    private fun onIntroResponse(source: InetSocketAddress, sender: Ipv8PublicKey?, body: WireReader, newStyle: Boolean) {
        val resp = Discovery.readIntroResponse(body, newStyle)
        // only the answer to a request of ours, from the address we sent it to, with its identifier
        val asked = pending[source] ?: return
        if (asked.first != resp.identifier) return
        pending.remove(source)
        if (resp.destination.address is Inet4Address && !isLan(resp.destination.address)) estimatedWan = resp.destination
        if (sender != null) addPeer(sender, source, newStyle || resp.supportsNewStyle, proven = true)?.let { onIntroExtra(it, resp.extra) }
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
        for (a in intros) if (usable(a.address, a.port, source) && !peers.containsKey(a) && discovered.size < MAX_DISCOVERED) discovered[a] = now
    }

    /**
     * LH-12: an address worth a packet: unicast, a port above 1023, not « any »; loopback only when
     * the one who named it is on loopback too (tests, a local Tribler).
     */
    private fun usable(a: InetAddress?, port: Int, from: InetSocketAddress): Boolean {
        if (a == null || port < MIN_PORT || port > MAX_PORT) return false
        if (a.isMulticastAddress || a.isAnyLocalAddress) return false
        if (a is Inet4Address && a.address.all { it == 0xFF.toByte() }) return false
        if (a.isLoopbackAddress) return from.address?.isLoopbackAddress == true
        return true
    }

    private fun onPunctureRequest(source: InetSocketAddress, packet: ByteArray, newStyle: Boolean) {
        // unsigned, so its source can be forged: honoured only from a peer we know (one packet for one, no
        // amplification); py-ipv8 honours any
        if (peers[source] == null) return
        val r = WireReader(packet, Packets.HEADER_LEN)
        val req = Discovery.readPunctureRequest(r, newStyle)
        val target = if (req.wanWalker.address == estimatedWan.address) req.lanWalker else req.wanWalker
        if (target.isNone() || !usable(target.address, target.port, source)) return
        val id = if (newStyle) Discovery.NEW_PUNCTURE else Discovery.PUNCTURE
        node.send(target, Packets.signed(prefix, id, node.key, Discovery.puncture(node.claimGlobalTime(), lanOrNone(), req.wanWalker, req.identifier, newStyle)))
    }

    private fun isLan(a: InetAddress) = a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress

    companion object {
        const val MAX_PEERS = 30
        const val STEP_MS = 500L
        private const val FEW_PEERS = 5
        private const val BOOTSTRAP_EVERY_MS = 60_000L
        private const val BOOTSTRAP_FEW_MS = 30_000L
        private const val PENDING_MS = 10_000L
        private const val MAX_PENDING = 256
        private const val MIN_PORT = 1024
        private const val MAX_PORT = 65_535
        private const val PEER_TIMEOUT_MS = 120_000L
        private const val DISCOVERED_TIMEOUT_MS = 30_000L
        private const val MAX_DISCOVERED = 200
    }
}

/**
 * LH-2: py-ipv8 3.2's bootstrap servers (configuration.py), by address and by name. The seven
 * 131.180.27.x addresses of that file were added on 31 Dec. 2026: all thirteen answered an
 * introduction request from a GitHub machine that day.
 */
object Bootstrap {
    val ADDRESSES = listOf(
        "130.161.119.206" to 6421, "130.161.119.206" to 6422, "130.161.119.215" to 6525,
        "130.161.119.215" to 6526, "130.161.119.201" to 6527, "130.161.119.201" to 6528,
        "131.180.27.155" to 6423, "131.180.27.156" to 6424, "131.180.27.161" to 6427,
        "131.180.27.161" to 6521, "131.180.27.161" to 6522, "131.180.27.162" to 6523,
        "131.180.27.162" to 6524,
    )
    val NAMES = listOf(
        "dispersy1.tribler.org" to 6421, "dispersy1.st.tudelft.nl" to 6421, "dispersy2.tribler.org" to 6422,
        "dispersy2.st.tudelft.nl" to 6422, "dispersy3.tribler.org" to 6423, "dispersy3.st.tudelft.nl" to 6423,
        "dispersy4.tribler.org" to 6424,
    )

    @Volatile private var cache: List<InetSocketAddress> = emptyList()
    @Volatile private var cachedAt = 0L

    private val fixed: List<InetSocketAddress> by lazy { ADDRESSES.map { (h, p) -> InetSocketAddress(InetAddress.getByName(h), p) } }

    @Volatile private var resolving = false

    /**
     * The fixed addresses at once, plus the names as last resolved; the names are looked up again
     * once an hour on a thread of their own (a slow DNS never holds the walk).
     */
    fun resolve(now: Long = System.currentTimeMillis()): List<InetSocketAddress> {
        if (now - cachedAt >= HOUR_MS && !resolving) {
            resolving = true
            Thread({
                try {
                    val found = NAMES.flatMap { (h, p) -> runCatching { InetAddress.getAllByName(h).map { InetSocketAddress(it, p) } }.getOrDefault(emptyList()) }
                    // nothing found (network not ready yet): asked again at the next bootstrap, not in an hour
                    if (found.isNotEmpty()) {
                        cache = found
                        cachedAt = now
                    }
                } finally {
                    resolving = false
                }
            }, "tribler-dns").apply { isDaemon = true }.start()
        }
        return (fixed + cache).distinct()
    }

    private const val HOUR_MS = 3_600_000L
}
