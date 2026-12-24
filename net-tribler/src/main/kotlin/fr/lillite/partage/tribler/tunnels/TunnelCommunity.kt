package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.tribler.Bootstrap
import fr.lillite.partage.tribler.Community
import fr.lillite.partage.tribler.Ipv8Node
import fr.lillite.partage.tribler.Ipv8Peer
import fr.lillite.partage.tribler.WireException
import fr.lillite.partage.tribler.WireReader
import fr.lillite.partage.tribler.WireWriter
import fr.lillite.partage.tribler.isNone
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/** LH-14: the flags a tunnel peer announces (py-ipv8 PeerFlag, values as on the wire). */
object TunnelFlags {
    const val RELAY = 1
    const val EXIT_BT = 2
    const val EXIT_IPV8 = 4
    const val SPEED_TEST = 8
    const val EXIT_BACKUP = 16_384
    const val EXIT_HTTP = 32_768

    /** py-ipv8's ExtraIntroductionPayload: the flags OR-ed in one big-endian u16. */
    fun encode(flags: Int): ByteArray = WireWriter().u16(flags and 0xFFFF).toByteArray()

    /** What a peer put after its introduction: no bytes means no flag; a short field is refused. */
    fun decode(extra: ByteArray): Int? = when {
        extra.isEmpty() -> 0
        extra.size < 2 -> null
        else -> try {
            WireReader(extra).u16()
        } catch (_: WireException) {
            null
        }
    }
}

/**
 * LH-14: Tribler's tunnel community (TriblerTunnelCommunity, its own id), walked by us: the engine
 * handles the circuits on this prefix, the walk finds its peers and their flags, and every
 * [PUSH_MS] the engine gets them (py-ipv8's set_tunnel_peers). The list is kept near Tribler's
 * golden ratio (GoldenRatioStrategy: 9 normal peers for 16, from 23 peers on), so that circuits
 * always find exits.
 */
class TunnelCommunity(
    node: Ipv8Node,
    private val transport: () -> TunnelTransport?,
    /** What we announce: 0 by default (we use the tunnels, we neither relay nor exit for others). */
    private val ourFlags: () -> Int = { 0 },
    bootstrap: () -> List<InetSocketAddress> = { Bootstrap.resolve() },
    maxPeers: Int = MAX_PEERS,
) : Community(node, COMMUNITY_ID, bootstrap, maxPeers) {
    private val flags = ConcurrentHashMap<InetSocketAddress, Int>()

    @Volatile private var lastPushed: List<TunnelCandidate> = emptyList()

    @Volatile private var lastWan: InetSocketAddress? = null

    @Volatile private var pushed = 0L

    /** The flags the engine has now (-1: not told yet): a change of [ourFlags] is given to it at the next tick. */
    @Volatile private var engineFlags = -1

    override fun introExtra(): ByteArray = TunnelFlags.encode(ourFlags())

    override fun onIntroExtra(peer: Ipv8Peer, extra: ByteArray) {
        // a field we cannot read gives no flag: the peer is never taken for a relay or an exit on a guess
        flags[peer.address] = TunnelFlags.decode(extra) ?: 0
    }

    /** The engine reads the tunnel messages itself; whatever reaches us on this prefix is not ours to answer. */
    override fun onMessage(id: Int, peer: Ipv8Peer, body: WireReader) = Unit

    /** The peers we know with the flags they announced (only peers still in the walk). */
    fun candidates(): List<TunnelCandidate> {
        val live = peers()
        val here = live.mapTo(HashSet()) { it.address }
        flags.keys.retainAll(here)
        return live.mapNotNull { p -> flags[p.address]?.let { TunnelCandidate(p.address, p.key.bin, it) } }
    }

    /** Runs with the walk: trims the list as Tribler does, then hands the peers to the engine. */
    fun tick(now: Long = System.currentTimeMillis()) {
        trim()
        // LH-16: the engine takes circuits for others only with flags: told at once when they change
        val f = ourFlags()
        if (f != engineFlags) transport()?.let { it.setFlags(f); engineFlags = f }
        if (now - pushed < PUSH_MS) return
        pushed = now
        val t = transport() ?: return
        val list = candidates()
        if (list != lastPushed && t.setPeers(list) >= 0) lastPushed = list
        val wan = estimatedWan
        if (!wan.isNone() && wan != lastWan) {
            t.setWan(wan)
            lastWan = wan
        }
    }

    private fun trim() {
        val live = peers()
        if (live.size <= TARGET_PEERS) return
        val exits = live.filter { (flags[it.address] ?: 0) and TunnelFlags.EXIT_BT != 0 }
        val ratio = 1.0 - exits.size.toDouble() / live.size
        val pick = when {
            ratio < GOLDEN_RATIO -> exits.randomOrNull()
            ratio > GOLDEN_RATIO -> (live - exits.toSet()).randomOrNull()
            else -> null
        } ?: return
        forget(pick.address)
        flags.remove(pick.address)
    }

    companion object {
        /** TriblerTunnelCommunity.community_id (Tribler 8.4, tunnel/community.py). */
        val COMMUNITY_ID: ByteArray = "a3591a6bd89bbaca0974062a1287afcfbc6fd6bc".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        const val MAX_PEERS = 30
        const val TARGET_PEERS = 23
        const val GOLDEN_RATIO = 9.0 / 16.0
        const val PUSH_MS = 5_000L
    }
}
