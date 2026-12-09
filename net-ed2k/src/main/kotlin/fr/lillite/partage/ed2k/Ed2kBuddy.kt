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
)

/**
 * eMule's Kad buddies. Firewalled, we look for a buddy (FINDBUDDY search toward our inverted
 * Kad ID), keep a TCP connection to it (OP_BUDDYPING every 10 min), publish it in our source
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
) : ClientExtension, KadBuddyListener {

    private class Pending(val userHash: Hash, val ip: Int, val kadPort: Int, val until: Long)

    @Volatile private var buddy: PeerConnection? = null
    @Volatile private var buddyKadPort = 0
    @Volatile private var pending: Pending? = null
    @Volatile private var served: PeerConnection? = null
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

    fun state() = BuddyState(
        ourBuddy = where(buddy),
        servedClient = where(served),
        callbacksRelayed = relayed,
        callbacksReceived = received,
    )

    /** About every second, from the engine loop. */
    fun tick() {
        val t = now()
        val s = session() ?: return
        val b = buddy
        if (b != null && b.isClosed) buddy = null
        served?.let { if (it.isClosed) served = null }
        if (!enabled) return
        if (needBuddy()) {
            val k = kad()
            val contacts = k?.let { runCatching { it.routingTableSize.left }.getOrDefault(0) } ?: 0
            if (k != null && contacts > 0 && buddy == null && (pending?.until ?: 0) < t && t - lastSearch > searchEvery) {
                lastSearch = t
                k.findBuddy()
                Journal.debug(TAG) { "Kad : recherche d'un buddy" }
            }
            val cur = buddy
            if (cur != null && t - lastPing > PING_EVERY) {
                lastPing = t
                s.post { if (!cur.isClosed) cur.send(RawPacket(EMULE, OP_BUDDYPING, ByteArray(0))) }
            }
        } else {
            // Reachable again: no need for a buddy any more.
            buddy?.let { c -> buddy = null; s.post { c.keepAlive = false; c.closeUpload() } }
        }
    }

    // ---- Kad side (Kad thread) ----

    override fun onFindBuddyRequest(req: Kad2FindBuddyReq, from: InetSocketAddress): Boolean {
        if (!enabled || !serve || !open()) return false
        if (served?.isClosed == false) return false
        if ((expected?.until ?: 0) > now()) return false
        val ip = Endpoint.fromInet(from).ip
        expected = Pending(Hash(req.userId), ip, from.port, now() + CONNECT_WAIT)
        Journal.debug(TAG) { "Kad : un client derrière un pare-feu nous demande d'être son buddy (${from.address.hostAddress})" }
        return true
    }

    override fun onFindBuddyResponse(res: Kad2FindBuddyRes, from: InetSocketAddress) {
        if (!enabled || buddy != null || (pending?.until ?: 0) > now() || !needBuddy()) return
        val s = session() ?: return
        val ip = Endpoint.fromInet(from).ip
        val hash = Hash(res.userId)
        pending = Pending(hash, ip, from.port, now() + CONNECT_WAIT)
        val crypt = res.options >= 0 && (res.options and 0x01) != 0
        s.post { s.connectForUpload(Endpoint(ip, res.tcpPort), if (crypt) hash.value else null) }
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

    // ---- TCP side (session thread) ----

    override fun onHelloDone(c: PeerConnection) {
        val hash = c.remote().userHash
        pending?.let { p ->
            if (p.userHash == hash) {
                pending = null
                buddy = c
                buddyKadPort = p.kadPort
                c.keepAlive = true
                lastPing = now()
                Journal.i(TAG, "Kad : buddy trouvé (${where(c)})")
                return
            }
        }
        expected?.let { e ->
            if (e.userHash == hash) {
                expected = null
                served = c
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
            else -> Unit
        }
    }

    override fun onDisconnect(c: PeerConnection) {
        if (c === buddy) { buddy = null; Journal.i(TAG, "Kad : buddy perdu") }
        if (c === served) served = null
    }

    companion object {
        private const val TAG = "eMule Kad"
        const val EMULE: Byte = 0xC5.toByte()
        const val OP_CALLBACK: Byte = 0x99.toByte()
        const val OP_BUDDYPING: Byte = 0x9F.toByte()
        const val OP_BUDDYPONG: Byte = 0xA0.toByte()
        /** eMule looks for a buddy again 5 minutes after a failed try. */
        const val SEARCH_EVERY = 5 * 60_000L
        const val PING_EVERY = 10 * 60_000L
        const val CONNECT_WAIT = 60_000L
    }
}
