package fr.lillite.partage.networks

import fr.lillite.partage.bittorrent.BtInbound
import fr.lillite.partage.core.net.InboundLog
import fr.lillite.partage.core.net.MapProtocol
import fr.lillite.partage.core.net.PortChecks
import fr.lillite.partage.core.net.PortDecl
import fr.lillite.partage.core.net.Proof
import fr.lillite.partage.core.net.Refusal
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.i2p.I2pStatus

/**
 * CX-44 and CX-56: what each network says of its own ports right now, for « Tester mes ports
 * maintenant ». Plain values only, tested without Android.
 */
object PortSignals {
    /** eMule: the server's ID for TCP, Kad's own check for Kad's UDP port (the queue port has no check of its own). */
    fun emule(d: PortDecl, s: Ed2kState): PortChecks.Signals {
        val server = s.server
        val kad = s.kad
        return when {
            d.protocol == MapProtocol.TCP && server != null ->
                if (server.highId) PortChecks.Signals(proofs = setOf(Proof.SERVER_HIGH_ID)) else PortChecks.Signals(refusals = setOf(Refusal.SERVER_LOW_ID))

            d.protocol == MapProtocol.UDP && kad != null && d.port == (s.ports.kad ?: s.ports.udp) ->
                if (kad.firewalled) PortChecks.Signals(refusals = setOf(Refusal.KAD_FIREWALLED)) else PortChecks.Signals(proofs = setOf(Proof.KAD_OPEN))

            else -> PortChecks.Signals()
        }
    }

    /** I2P: the router's peer test runs over SSU2, so it speaks of the UDP port; NTCP2 is left to the test service. */
    fun i2p(d: PortDecl, st: I2pStatus?): PortChecks.Signals = when {
        st == null || d.protocol != MapProtocol.UDP -> PortChecks.Signals()
        st.firewalled -> PortChecks.Signals(refusals = setOf(Refusal.I2P_FIREWALLED))
        st.networkOk -> PortChecks.Signals(proofs = setOf(Proof.I2P_OK))
        else -> PortChecks.Signals()
    }

    /**
     * BitTorrent: what came in is kept in [log] until the network changes (a peer that left proved it
     * all the same). DHT queries count only when more came since [dhtBefore] (the counter runs since
     * the session started, so older ones may be from another network). Returns the count to keep.
     */
    fun recordBittorrent(log: InboundLog, port: Int, b: BtInbound, dhtBefore: Long): Long {
        if (port <= 0) return b.dhtQueries
        if (b.tcp) log.saw("BitTorrent", MapProtocol.TCP, port, Proof.INCOMING_TCP)
        if (b.utp) log.saw("BitTorrent", MapProtocol.UDP, port, Proof.INCOMING_UTP)
        if (b.dhtQueries > dhtBefore && dhtBefore >= 0) log.saw("BitTorrent", MapProtocol.UDP, port, Proof.DHT_QUERIES)
        return b.dhtQueries
    }
}
