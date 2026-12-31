package fr.lillite.partage.networks

import fr.lillite.partage.bittorrent.BtInbound
import fr.lillite.partage.core.net.InboundLog
import fr.lillite.partage.core.net.MapProtocol
import fr.lillite.partage.core.net.PortChecks
import fr.lillite.partage.core.net.PortDecl
import fr.lillite.partage.core.net.Proof
import fr.lillite.partage.core.net.ReachCause
import fr.lillite.partage.core.net.Refusal
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.PortBlock
import fr.lillite.partage.i2p.I2pStatus

/**
 * CX-44 and CX-56: what each network says of its own ports right now, for « Tester mes ports
 * maintenant ». Plain values only, tested without Android.
 */
object PortSignals {
    /** What Kad has checked on the current network (forgotten at each network change, CX-56). */
    data class Kad(
        /** Kad's TCP check: true firewalled, false reached, null while not checked on this network. */
        val tcpFirewalled: Boolean?,
        /** Requests from at least two Kad nodes we never wrote to: our UDP port is reached. */
        val udpOpen: Boolean,
    )

    /**
     * eMule: the server's ID and Kad's TCP check for the TCP port, Kad's UDP check for Kad's port.
     * The queue port has no check of its own; no refusal comes from UDP (no reply proves nothing).
     */
    fun emule(d: PortDecl, s: Ed2kState, kad: Kad?): PortChecks.Signals {
        val proofs = HashSet<Proof>()
        val refusals = HashSet<Refusal>()
        if (d.protocol == MapProtocol.TCP) {
            s.server?.let { if (it.highId) proofs += Proof.SERVER_HIGH_ID else refusals += Refusal.SERVER_LOW_ID }
            when (kad?.tcpFirewalled) {
                false -> proofs += Proof.KAD_TCP_OPEN
                true -> refusals += Refusal.KAD_TCP_FIREWALLED
                null -> Unit
            }
        } else if (kad?.udpOpen == true && d.port == s.ports.kad) {
            proofs += Proof.KAD_UDP_OPEN
        }
        return PortChecks.Signals(proofs, refusals)
    }

    /**
     * I2P: the router's peer test runs over SSU2, so it speaks of the UDP port; NTCP2 is left to the
     * test service. IPv4 is the box's forwarding, IPv6 its firewall. [fresh] false right after a
     * network change: the router has not tested the new network yet.
     */
    fun i2p(d: PortDecl, st: I2pStatus?, fresh: Boolean): PortChecks.Signals {
        if (st == null || !fresh || d.protocol != MapProtocol.UDP) return PortChecks.Signals()
        return PortChecks.Signals(
            proofs = if (st.statusV4 == I2pStatus.OK) setOf(Proof.I2P_OK) else emptySet(),
            refusals = if (st.statusV4 == I2pStatus.FIREWALLED) setOf(Refusal.I2P_FIREWALLED) else emptySet(),
            ipv6Proofs = if (st.statusV6 == I2pStatus.OK) setOf(Proof.I2P_OK) else emptySet(),
        )
    }

    /** BD-8: the cause the port test found, in the words of the networks' summary. */
    fun cause(b: PortBlock): ReachCause = when (b) {
        PortBlock.VPN -> ReachCause.VPN
        PortBlock.CGNAT -> ReachCause.CGNAT
        PortBlock.DOUBLE_NAT, PortBlock.NOT_OUR_ADDRESS -> ReachCause.DOUBLE_NAT
        PortBlock.PORT_CHANGED -> ReachCause.UNKNOWN
        PortBlock.BOX_FILTERS -> ReachCause.BOX_FILTERS
    }

    /** BitTorrent: what came in is kept in [log] until the network changes (a peer that left proved it all the same). */
    fun recordBittorrent(log: InboundLog, port: Int, b: BtInbound) {
        if (port <= 0) return
        val tcp = MapProtocol.TCP
        val udp = MapProtocol.UDP
        if (b.tcpV4) log.saw("BitTorrent", tcp, port, Proof.INCOMING_TCP)
        if (b.utpV4) log.saw("BitTorrent", udp, port, Proof.INCOMING_UTP)
        if (b.tcpV6) log.saw("BitTorrent", tcp, port, Proof.INCOMING_TCP, ipv6 = true)
        if (b.utpV6) log.saw("BitTorrent", udp, port, Proof.INCOMING_UTP, ipv6 = true)
    }
}
