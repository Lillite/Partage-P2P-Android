package fr.lillite.partage.networks

import fr.lillite.partage.bittorrent.BtInbound
import fr.lillite.partage.core.net.InboundLog
import fr.lillite.partage.core.net.MapProtocol
import fr.lillite.partage.core.net.PortDecl
import fr.lillite.partage.core.net.Proof
import fr.lillite.partage.core.net.Refusal
import fr.lillite.partage.ed2k.Ed2kPorts
import fr.lillite.partage.ed2k.Ed2kServer
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.KadInfo
import fr.lillite.partage.ed2k.ServerLink
import fr.lillite.partage.i2p.I2pStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CX-44 and CX-56: what each network says of its own ports, from fake states and fake incoming traffic. */
class PortSignalsTest {
    private val tcp = MapProtocol.TCP
    private val udp = MapProtocol.UDP
    private fun decl(owner: String, p: MapProtocol, port: Int) = PortDecl(owner, p, port, "test")
    private val ports = Ed2kPorts(4662, 4672, 4673)
    private val server = Ed2kServer("Serveur", "203.0.113.5", 4661)

    @Test fun emuleServerIdAndKad() {
        // a high ID is a number above 16 777 216 (our IP), a low ID one below
        val open = Ed2kState(running = true, server = ServerLink(server, 0x05_71_00_CB, 1, 1), kad = KadInfo(50, firewalled = false), ports = ports)
        assertEquals(setOf(Proof.SERVER_HIGH_ID), PortSignals.emule(decl("eMule", tcp, 4662), open).proofs)
        assertEquals(setOf(Proof.KAD_OPEN), PortSignals.emule(decl("eMule", udp, 4673), open).proofs)
        // the queue port has no check of its own
        assertTrue(PortSignals.emule(decl("eMule", udp, 4672), open).let { it.proofs.isEmpty() && it.refusals.isEmpty() })
        val closed = open.copy(server = ServerLink(server, 12_345, 1, 1), kad = KadInfo(50, firewalled = true))
        assertEquals(setOf(Refusal.SERVER_LOW_ID), PortSignals.emule(decl("eMule", tcp, 4662), closed).refusals)
        assertEquals(setOf(Refusal.KAD_FIREWALLED), PortSignals.emule(decl("eMule", udp, 4673), closed).refusals)
        // not logged on, Kad off: nothing said
        val none = Ed2kState(running = true, ports = ports)
        listOf(decl("eMule", tcp, 4662), decl("eMule", udp, 4673)).forEach { d ->
            val s = PortSignals.emule(d, none)
            assertTrue(s.proofs.isEmpty() && s.refusals.isEmpty())
        }
    }

    @Test fun kadOnTheQueuePortWhenItHasNoPortOfItsOwn() {
        val st = Ed2kState(running = true, kad = KadInfo(10, firewalled = false), ports = Ed2kPorts(4662, 4672, null))
        assertEquals(setOf(Proof.KAD_OPEN), PortSignals.emule(decl("eMule", udp, 4672), st).proofs)
    }

    @Test fun i2pPeerTestSpeaksOfUdpOnly() {
        val ok = I2pStatus(true, 600, 1, 1, 2, 2, 0, 50, 900, true, 0, 0)
        assertEquals(setOf(Proof.I2P_OK), PortSignals.i2p(decl("I2P", udp, 20000), ok).proofs)
        assertTrue(PortSignals.i2p(decl("I2P", tcp, 20000), ok).proofs.isEmpty())
        val walled = ok.copy(networkOk = false, firewalled = true)
        assertEquals(setOf(Refusal.I2P_FIREWALLED), PortSignals.i2p(decl("I2P", udp, 20000), walled).refusals)
        // still testing: no verdict
        val testing = ok.copy(networkOk = false)
        assertTrue(PortSignals.i2p(decl("I2P", udp, 20000), testing).let { it.proofs.isEmpty() && it.refusals.isEmpty() })
        assertTrue(PortSignals.i2p(decl("I2P", udp, 20000), null).proofs.isEmpty())
    }

    @Test fun bittorrentTrafficIsKeptAndDhtCountsOnlyWhenNew() {
        val log = InboundLog()
        // first look: sets the DHT mark only
        var mark = PortSignals.recordBittorrent(log, 6881, BtInbound(tcp = true, utp = false, dhtQueries = 40), -1)
        assertEquals(setOf(Proof.INCOMING_TCP), log.proofs("BitTorrent", tcp, 6881))
        assertTrue(log.proofs("BitTorrent", udp, 6881).isEmpty())
        // the peer left, a µTP peer came, more DHT queries
        mark = PortSignals.recordBittorrent(log, 6881, BtInbound(tcp = false, utp = true, dhtQueries = 45), mark)
        assertEquals(45, mark)
        assertEquals(setOf(Proof.INCOMING_TCP), log.proofs("BitTorrent", tcp, 6881))
        assertEquals(setOf(Proof.INCOMING_UTP, Proof.DHT_QUERIES), log.proofs("BitTorrent", udp, 6881))
        // not listening: nothing recorded
        PortSignals.recordBittorrent(log, 0, BtInbound(tcp = true, utp = true, dhtQueries = 99), mark)
        assertTrue(log.proofs("BitTorrent", tcp, 0).isEmpty())
    }
}
