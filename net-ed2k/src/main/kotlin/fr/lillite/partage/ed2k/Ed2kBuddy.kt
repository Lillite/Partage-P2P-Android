package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.ClientExtension
import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.Session
import org.dkf.jed2k.Utils
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.KadBuddyListener
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.RawPacket
import org.dkf.jed2k.protocol.kad.Kad2FindBuddyReq
import org.dkf.jed2k.protocol.kad.Kad2FindBuddyRes
import org.dkf.jed2k.protocol.kad.KadCallbackReq
import org.dkf.jed2k.protocol.kad.KadId
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Buddy state for the Kad screen. */
data class BuddyState(
    /** Our buddy (we are firewalled), "ip:port" or null. */
    val ourBuddy: String?,
    /** The firewalled client we relay callbacks for, or null. */
    val servedClient: String?,
    val callbacksRelayed: Int,
    val callbacksReceived: Int,
    /** TM-2: how long we needed a buddy, and had one, since eMule started. */
    val needMs: Long = 0,
    val withMs: Long = 0,
    /** What the last search that ended took, null before the first buddy; the current one's start (0: none). */
    val lastHuntMs: Long? = null,
    val huntSince: Long = 0,
    /** Nodes that offered to be our buddy, and good ones remembered. */
    val offers: Int = 0,
    val remembered: Int = 0,
)

/**
 * eMule's Kad buddies. Firewalled, we look for a buddy (FINDBUDDY search toward our inverted
 * Kad ID, then elsewhere, TM-2), keep a TCP connection to it (OP_BUDDYPING every 4 min), publish it in our source
 * entries, and connect out when it relays a callback (OP_CALLBACK). Open, we accept to be the
 * buddy of one firewalled client and relay the KADEMLIA_CALLBACK_REQ that downloaders send us.
 */
class Ed2kBuddy(
    private val session: () -> Session?,
    private val kad: () -> DhtTracker?,
    /** True when our TCP port is reachable: we can be a buddy. */
    private val open: () -> Boolean,
    /** True when we need a buddy (Kad says firewalled, no server high ID). */
    private val needBuddy: () -> Boolean,
    /** We share (or download) this file: a callback for it is worth answering. */
    private val hasFile: (Hash) -> Boolean,
    private val now: () -> Long = { System.currentTimeMillis() },
    /** Good buddies are remembered there (TM-2); null: in memory only. */
    private val memory: File? = null,
    /** Not needed any more, yet the sources we published still name our buddy: it is kept a while (AE-1). */
    private val hold: () -> Boolean = { false },
) : ClientExtension, KadBuddyListener {

    private class Pending(val userHash: Hash, val ip: Int, val kadPort: Int, val until: Long, val buddyId: ByteArray? = null)

    /** A node that offered to be our buddy: dialled at once, or kept while [MAX_DIALS] others are tried. */
    private class Offer(val userHash: Hash, val ip: Int, val kadPort: Int, val tcpPort: Int, val crypt: Boolean, val until: Long)

    private val relays = RelayMemory(memory)
    /** Offers waiting, and connections under way by IP; both under [hunt]. */
    private val hunt = Any()
    private val offers = ArrayDeque<Offer>()
    private val dialling = LinkedHashMap<Int, Pending>()
    private var lastDial = Long.MIN_VALUE / 2
    @Volatile private var offersSeen = 0
    @Volatile private var searches = 0
    @Volatile private var huntSince = 0L
    private var heldSince = 0L
    @Volatile private var lastHunt: Long? = null
    @Volatile private var lastTick = 0L
    @Volatile private var needMs = 0L
    @Volatile private var withMs = 0L
    @Volatile private var buddySince = 0L

    @Volatile private var buddy: PeerConnection? = null
    @Volatile private var buddyKadPort = 0
    @Volatile private var served: PeerConnection? = null
    /** The served client's buddy ID (its Kad ID inverted, as in its sources) and Kad UDP port. */
    @Volatile private var servedId: ByteArray? = null
    @Volatile private var servedKadPort = 0
    @Volatile private var expected: Pending? = null
    @Volatile private var lastSearch = 0L
    @Volatile private var lastPing = 0L
    @Volatile private var relayed = 0
    @Volatile private var received = 0
    @Volatile var enabled = true
    /** Accept to be the buddy of a firewalled client (Réglages › eMule › Kad). */
    @Volatile var serve = true
    /** Wait between buddy searches (eMule: 5 min); tests shorten it. */
    @Volatile var searchEvery = SEARCH_EVERY
    /** A relayed callback (downloader IP, port): Partage clients may punch through instead (step 9). */
    @Volatile var onCallback: (InetAddress, Int) -> Unit = { _, _ -> }
    /** eMuleAI's rendezvous relayed by our buddy: the requester's address as seen, what follows OP_RENDEZVOUS. */
    @Volatile var onRendezvous: (InetSocketAddress, ByteArray) -> Unit = { _, _ -> }
    /** Other client UDP for us (eMuleAI's hole punches, endpoint hints); true when handled. */
    @Volatile var onOtherClientUdp: (Byte, ByteArray, InetSocketAddress) -> Boolean = { _, _, _ -> false }
    /** UDP reasks relayed by the buddies we serve (eMule standard) and by ours. */
    @Volatile var reasksRelayed = 0
        private set

    /** What our source entries say when firewalled with a buddy; null without one. */
    fun reach(): KadReach.Buddy? {
        val b = buddy ?: return null
        val t = kad() ?: return null
        if (b.isClosed) return null
        val ip = b.socketAddress()?.let { Endpoint.fromInet(it).ip } ?: 0
        val port = b.remote().udpPort.takeIf { it != 0 } ?: buddyKadPort
        if (ip == 0 || port == 0) return null
        return KadReach.Buddy(ip, port, t.self.bitsInverse().toString())
    }

    private fun where(c: PeerConnection?): String? =
        c?.takeIf { !it.isClosed }?.socketAddress()?.let { "${it.address.hostAddress}:${it.port}" }

    /** The client we serve: its user hash and the buddy ID it gave us (tests and diagnosis). */
    fun servedClient(): Pair<Hash, ByteArray>? {
        val c = served?.takeIf { !it.isClosed } ?: return null
        val id = servedId ?: return null
        return Hash(c.remote().userHash) to id.copyOf()
    }

    fun state() = BuddyState(
        ourBuddy = where(buddy),
        servedClient = where(served),
        callbacksRelayed = relayed,
        callbacksReceived = received,
        needMs = needMs, withMs = withMs, lastHuntMs = lastHunt, huntSince = huntSince,
        offers = offersSeen, remembered = relays.size,
    )

    /** Another network: nothing learnt about buddies that did not answer holds, and the search starts afresh. */
    fun networkChanged() {
        synchronized(hunt) { offers.clear(); dialling.clear() }
        relays.forgive()
        searches = 0
        lastSearch = 0L
    }

    /** About every second, from the engine loop. */
    fun tick() {
        val t = now()
        val s = session() ?: return
        val b = buddy
        if (b != null && b.isClosed) buddy = null
        served?.let { if (it.isClosed) served = null }
        val since = (t - lastTick).takeIf { lastTick != 0L && it in 0..60_000 } ?: 0
        lastTick = t
        if (!enabled) { huntSince = 0; return }
        if (needBuddy()) {
            heldSince = 0L
            needMs += since
            if (buddy != null) {
                withMs += since
                if (t - buddySince >= GOOD_AFTER) relays.good(buddy?.socketAddress()?.address, buddyKadPort, t)
            } else if (huntSince == 0L) {
                huntSince = t
                // lost soon after it was found (or needed on and off): the pace goes on, no burst of searches
                if (startsAfresh(lastSearch, t)) { searches = 0; lastSearch = 0L }
            }
            val k = kad()
            val contacts = k?.let { runCatching { it.routingTableSize.left }.getOrDefault(0) } ?: 0
            if (buddy == null) {
                dialNext(s, t)
                if (k != null && contacts > 0) searchWhenDue(k, t)
            }
            buddy?.let { ping(s, it, t) }
        } else {
            // Reachable again: no need for a buddy any more.
            huntSince = 0L
            synchronized(hunt) { offers.clear() }
            val c = buddy ?: return
            if (heldSince == 0L) heldSince = t
            if (hold() && t - heldSince < HOLD) { ping(s, c, t); return }
            buddy = null
            s.post { c.keepAlive = false; c.closeUpload() }
        }
    }

    private fun ping(s: Session, c: PeerConnection, t: Long) {
        if (!pingDue(lastPing, t)) return
        lastPing = t
        s.post { if (!c.isClosed) c.send(RawPacket(EMULE, OP_BUDDYPING, ByteArray(0))) }
    }

    private fun searchWhenDue(k: DhtTracker, t: Long) {
        val idle = synchronized(hunt) { offers.isEmpty() && dialling.isEmpty() }
        if (!idle || t - lastSearch <= searchWait(searches, searchEvery)) return
        lastSearch = t
        // first those that were good before, then near our inverted ID, then elsewhere each time
        if (searches == 0) relays.toAsk(t).forEach { k.askBuddy(it) }
        k.findBuddy(searches > 0)
        searches++
        Journal.debug(TAG) { "Kad : recherche d'un buddy (n° $searches)" }
    }

    /**
     * TM-2: connects to the nodes that offered, up to [MAX_DIALS] at once and [DIAL_EVERY] apart: one
     * that never answers used to block the others for a minute. The first that greets us is the buddy.
     */
    private fun dialNext(s: Session, t: Long) {
        val o = synchronized(hunt) {
            val dead = dialling.values.filter { it.until < t }
            dead.forEach { dialling.remove(it.ip); relays.aside(it.ip, t) }
            offers.removeAll { it.until < t }
            val tooSoon = dialling.isNotEmpty() && t - lastDial < DIAL_EVERY
            if (offers.isEmpty() || dialling.size >= MAX_DIALS || tooSoon) return
            val o = offers.removeFirst()
            dialling[o.ip] = Pending(o.userHash, o.ip, o.kadPort, t + CONNECT_WAIT)
            lastDial = t
            o
        }
        s.post { s.connectForUpload(Endpoint(o.ip, o.tcpPort), if (o.crypt) o.userHash.value else null) }
    }

    // ---- Kad side (Kad thread) ----

    override fun onFindBuddyRequest(req: Kad2FindBuddyReq, from: InetSocketAddress, answerInMs: Long): Boolean {
        if (!enabled || !serve || !open()) return false
        if (served?.isClosed == false) return false
        if ((expected?.until ?: 0) > now()) return false
        val ip = Endpoint.fromInet(from).ip
        expected = Pending(Hash(req.userId), ip, from.port, now() + answerInMs.coerceAtLeast(0) + CONNECT_WAIT, req.buddyId.getValue().copyOf())
        Journal.debug(TAG) { "Kad : un client derrière un pare-feu nous demande d'être son buddy (${from.address.hostAddress})" }
        return true
    }

    override fun onFindBuddyResponse(res: Kad2FindBuddyRes, from: InetSocketAddress) {
        if (!enabled || buddy != null || !needBuddy()) return
        val s = session() ?: return
        val t = now()
        val ip = Endpoint.fromInet(from).ip
        if (res.tcpPort !in 1..65535 || relays.isAside(ip, t)) return
        val crypt = res.options >= 0 && (res.options and 0x01) != 0
        synchronized(hunt) {
            if (ip in dialling || offers.size >= MAX_OFFERS || offers.any { it.ip == ip }) return
            offers += Offer(Hash(res.userId), ip, from.port, res.tcpPort, crypt, t + OFFER_WAIT)
            offersSeen++
        }
        dialNext(s, t)
    }

    override fun onCallbackRequest(req: KadCallbackReq, from: InetSocketAddress) {
        val c = served ?: return
        val s = session() ?: return
        if (c.isClosed) return
        // OP_CALLBACK: buddy ID, file ID (Kad order), downloader IP (host order), its TCP port
        val b = ByteBuffer.allocate(16 + 16 + 4 + 2).order(ByteOrder.LITTLE_ENDIAN)
        req.buddyId.put(b)
        req.fileId.put(b)
        b.putInt(Utils.ntohl(Endpoint.fromInet(from).ip))
        b.putShort(req.tcpPort.toShort())
        relayed++
        s.post { if (!c.isClosed) c.send(RawPacket(EMULE, OP_CALLBACK, b.array())) }
    }

    // ---- client UDP (Kad thread) ----

    override fun onClientUdp(opcode: Byte, payload: ByteArray, from: InetSocketAddress) {
        if (opcode == OP_REASKCALLBACKUDP) { relayReask(payload, from); return }
        runCatching { onOtherClientUdp(opcode, payload, from) }
    }

    /**
     * eMule's OP_REASKCALLBACKUDP: a downloader reasks the firewalled client we serve. Relayed
     * over TCP as OP_REASKCALLBACKTCP with the address we saw ([IPv4][port] + the packet less the
     * buddy ID). eMuleAI puts its rendezvous in it (null hash, OP_RENDEZVOUS): then, as eMuleAI's
     * buddies do, we also give the requester the served client's address (OP_NATT_ENDPOINT_HINT,
     * when asked) and punch towards it.
     */
    private fun relayReask(p: ByteArray, from: InetSocketAddress) {
        if (!enabled || p.size < 17) return
        val c = served ?: return
        if (c.isClosed) return
        val s = session() ?: return
        val id = servedId ?: return
        val inverse = ByteArray(16) { (id[it].toInt() xor 0xFF).toByte() }
        val head = p.copyOfRange(0, 16)
        if (!head.contentEquals(id) && !head.contentEquals(inverse)) return
        val out = reaskTcp(from, p) ?: return
        reasksRelayed++
        s.post { if (!c.isClosed) c.send(RawPacket(EMULE, OP_REASKCALLBACKTCP, out)) }
        val custom = p.size >= 16 + 16 + 1 + 16 + 1 && (16 until 32).all { p[it] == 0.toByte() } && p[32] == OP_RENDEZVOUS_UDP
        if (!custom) return
        val k = kad() ?: return
        val options = p[33 + 16].toInt() and 0xFF
        val servedAt = c.socketAddress()
        val servedIp = servedAt?.address?.address?.takeIf { it.size == 4 }
        val servedPort = c.remote().udpPort.takeIf { it != 0 } ?: servedKadPort
        if (options and 0x20 != 0 && servedIp != null && servedPort != 0 && p.size >= 16 + 16 + 1 + 16 + 1 + 16) {
            val h = ByteBuffer.allocate(1 + 48 + 7).order(ByteOrder.LITTLE_ENDIAN)
            h.put(1)
            h.put(c.remote().userHash.getValue(), 0, 16)
            h.put(id, 0, 16)
            h.put(p, 16 + 16 + 1 + 16 + 1, 16) // the file
            h.put(servedIp).putShort(servedPort.toShort())
            h.put(c.remoteCryptOptions().toByte())
            k.sendClientUdpNow(OP_NATT_ENDPOINT_HINT, h.array(), from)
        }
        k.sendClientUdpNow(OP_HOLEPUNCH, ByteArray(0), from)
    }

    // ---- TCP side (session thread) ----

    override fun onHelloDone(c: PeerConnection) {
        val hash = c.remote().userHash
        val p = synchronized(hunt) {
            dialling.values.firstOrNull { it.userHash == hash }?.also { dialling.remove(it.ip) }
        }
        if (p != null) {
            // another one greeted us first: this one is free again for somebody else
            if (buddy != null) { c.closeUpload(); return }
            val t = now()
            synchronized(hunt) { offers.clear() }
            buddy = c
            buddyKadPort = p.kadPort
            buddySince = t
            c.keepAlive = true
            lastPing = t
            if (huntSince != 0L) lastHunt = t - huntSince
            huntSince = 0L
            Journal.i(TAG, "Kad : buddy trouvé (${where(c)}) en ${(lastHunt ?: 0) / 1000} s")
            return
        }
        expected?.let { e ->
            if (e.userHash == hash) {
                expected = null
                served = c
                servedId = e.buddyId
                servedKadPort = e.kadPort
                c.keepAlive = true
                Journal.i(TAG, "Kad : nous sommes le buddy d'un client derrière un pare-feu")
            }
        }
    }

    override fun onPacket(c: PeerConnection, protocol: Byte, opcode: Byte, payload: ByteArray) {
        if (protocol != EMULE) return
        when (opcode) {
            OP_CALLBACK -> if (c === buddy && payload.size >= 38) {
                val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                KadId().get(b) // buddy ID
                val file = KadId().apply { get(b) }
                val ip = Utils.ntohl(b.int)
                val port = b.short.toInt() and 0xFFFF
                if (ip != 0 && port != 0 && hasFile(Hash(file))) {
                    received++
                    session()?.connectForUpload(Endpoint(ip, port))
                    runCatching { onCallback(Endpoint(ip, port).toInetSocketAddress().address, port) }
                }
            }
            OP_BUDDYPING -> if (c === served) c.send(RawPacket(EMULE, OP_BUDDYPONG, ByteArray(0)))
            OP_REASKCALLBACKTCP -> if (c === buddy && payload.size >= 6 + 16) onRelayedReask(payload)
            else -> Unit
        }
    }

    /**
     * OP_REASKCALLBACKTCP from our buddy: [IPv4][port] of the downloader, then either an eMule
     * UDP reask (answered by UDP, as if it had reached us) or eMuleAI's rendezvous.
     */
    private fun onRelayedReask(p: ByteArray) {
        val r = relayed(p) ?: return
        if (r.rendezvous != null) {
            runCatching { onRendezvous(r.from, r.rendezvous) }
            return
        }
        // a plain reask (file hash, then OP_REASKFILEPING's content)
        runCatching { kad()?.clientUdpHandler?.onClientUdp(OP_REASKFILEPING, r.rest, r.from) }
    }

    /** OP_REASKCALLBACKTCP read: the downloader's address, the reask, eMuleAI's rendezvous body if any. */
    class Relayed(val from: InetSocketAddress, val rest: ByteArray, val rendezvous: ByteArray?)

    override fun onDisconnect(c: PeerConnection) {
        if (c === buddy) {
            buddy = null
            val t = now()
            // one that drops us at once would do it again
            if (t - buddySince < SHORT_LIVED) c.socketAddress()?.let { relays.aside(Endpoint.fromInet(it).ip, t) }
            Journal.i(TAG, "Kad : buddy perdu après ${(t - buddySince) / 60_000} min")
        }
        if (c === served) { served = null; servedId = null }
    }

    companion object {
        /** How long the sources that name our buddy stay in Kad. */
        private const val HOLD = 5 * 3_600_000L

        /** A new hunt at [now], the last search having left at [last]: from the start, or at the pace it had. */
        internal fun startsAfresh(last: Long, now: Long): Boolean = now - last >= SEARCH_EVERY

        /** A ping to our buddy is due at [now], the last one having left at [last]. */
        internal fun pingDue(last: Long, now: Long): Boolean = now - last >= PING_EVERY

        /** OP_REASKCALLBACKTCP's payload for an OP_REASKCALLBACKUDP [p] from [from] (eMule's layout). */
        fun reaskTcp(from: InetSocketAddress, p: ByteArray): ByteArray? {
            val ip4 = from.address.address.takeIf { it.size == 4 } ?: return null
            if (p.size < 17) return null
            val out = ByteBuffer.allocate(6 + p.size - 16).order(ByteOrder.LITTLE_ENDIAN)
            out.put(ip4).putShort(from.port.toShort()).put(p, 16, p.size - 16)
            return out.array()
        }

        fun relayed(p: ByteArray): Relayed? {
            if (p.size < 6 + 16) return null
            val ip = InetAddress.getByAddress(p.copyOfRange(0, 4))
            val port = ((p[4].toInt() and 0xFF) or ((p[5].toInt() and 0xFF) shl 8))
            if (port == 0) return null
            val rest = p.copyOfRange(6, p.size)
            val rdv = if (rest.size >= 17 && (0 until 16).all { rest[it] == 0.toByte() } && rest[16] == OP_RENDEZVOUS_UDP) rest.copyOfRange(17, rest.size) else null
            return Relayed(InetSocketAddress(ip, port), rest, rdv)
        }

        private const val TAG = "eMule Kad"
        const val EMULE: Byte = 0xC5.toByte()
        const val OP_CALLBACK: Byte = 0x99.toByte()
        const val OP_BUDDYPING: Byte = 0x9F.toByte()
        const val OP_BUDDYPONG: Byte = 0xA0.toByte()
        const val OP_REASKFILEPING: Byte = 0x90.toByte()
        const val OP_REASKCALLBACKUDP: Byte = 0x94.toByte()
        const val OP_REASKCALLBACKTCP: Byte = 0x9A.toByte()
        /** eMuleAI's UDP opcode (the same number as OP_BUDDYPONG over TCP). */
        const val OP_RENDEZVOUS_UDP: Byte = 0xA0.toByte()
        const val OP_HOLEPUNCH: Byte = 0xA1.toByte()
        const val OP_NATT_ENDPOINT_HINT: Byte = 0xAA.toByte()
        /** eMule looks for a buddy again 5 minutes after a failed try. */
        const val SEARCH_EVERY = 5 * 60_000L

        /**
         * eMule sends it every 10 minutes; mobile operators and boxes forget a silent connection
         * sooner, and the buddy was then lost at the first or second ping (DG-54). eMule's buddies
         * accept one every 3 minutes at most: 4 stays within that.
         */
        const val PING_EVERY = 4 * 60_000L
        const val CONNECT_WAIT = 60_000L

        /** TM-2: nodes tried at once, the wait between two, and how long an offer holds. */
        const val MAX_DIALS = 3
        const val DIAL_EVERY = 15_000L
        const val MAX_OFFERS = 8
        const val OFFER_WAIT = 90_000L
        /** A buddy kept this long is worth asking again; one lost sooner than [SHORT_LIVED] is not. */
        const val GOOD_AFTER = 10 * 60_000L
        const val SHORT_LIVED = 2 * 60_000L

        /** Wait before the search that follows [done] ones: quick at first, then eMule's 5 minutes ([every]). */
        internal fun searchWait(done: Int, every: Long): Long = when (done) {
            0 -> 0L
            1, 2 -> minOf(90_000L, every)
            3 -> minOf(180_000L, every)
            else -> every
        }
    }
}
