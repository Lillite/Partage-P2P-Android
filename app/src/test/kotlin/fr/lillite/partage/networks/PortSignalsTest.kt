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
    private val ports = Ed2kPorts(4662, 4672, 4665)
    private val server = Ed2kServer("Serveur", "203.0.113.5", 4661)

    // a high ID is a number from 16 777 216 up (our IP), a low ID one below
    private val highId = ServerLink(server, 0x05_71_00_CB, 1, 1)
    private val lowId = ServerLink(server, 12_345, 1, 1)

    @Test fun emuleOpen() {
        val st = Ed2kState(running = true, server = highId, kad = KadInfo(50, firewalled = false), ports = ports)
        val kad = PortSignals.Kad(tcpFirewalled = false, udpOpen = true)
        assertEquals(setOf(Proof.SERVER_HIGH_ID, Proof.KAD_TCP_OPEN), PortSignals.emule(decl("eMule", tcp, 4662), st, kad).proofs)
        assertEquals(setOf(Proof.KAD_UDP_OPEN), PortSignals.emule(decl("eMule", udp, 4665), st, kad).proofs)
        // the queue port has no check of its own
        PortSignals.emule(decl("eMule", udp, 4672), st, kad).let { assertTrue(it.proofs.isEmpty() && it.refusals.isEmpty()) }
    }

    @Test fun emuleClosed() {
        val st = Ed2kState(running = true, server = lowId, kad = KadInfo(50, firewalled = true), ports = ports)
        val kad = PortSignals.Kad(tcpFirewalled = true, udpOpen = false)
        assertEquals(setOf(Refusal.SERVER_LOW_ID, Refusal.KAD_TCP_FIREWALLED), PortSignals.emule(decl("eMule", tcp, 4662), st, kad).refusals)
        // Kad's TCP check says nothing of its UDP port, and silence on UDP is no refusal
        PortSignals.emule(decl("eMule", udp, 4665), st, kad).let { assertTrue(it.proofs.isEmpty() && it.refusals.isEmpty()) }
    }

    @Test fun emuleNotCheckedYet() {
        // not logged on, Kad's check not run on this network (null): nothing said, never « closed »
        val st = Ed2kState(running = true, kad = KadInfo(5, firewalled = true), ports = ports)
        val kad = PortSignals.Kad(tcpFirewalled = null, udpOpen = false)
        listOf(decl("eMule", tcp, 4662), decl("eMule", udp, 4665)).forEach { d ->
            PortSignals.emule(d, st, kad).let { assertTrue(it.proofs.isEmpty() && it.refusals.isEmpty()) }
        }
    }

    @Test fun i2pPeerTestPerFamily() {
        val base = I2pStatus(true, 600, 1, 1, 2, 2, 0, 50, 900, true, 0, 0)
        val ok = base.copy(statusV4 = I2pStatus.OK, statusV6 = I2pStatus.UNKNOWN)
        assertEquals(setOf(Proof.I2P_OK), PortSignals.i2p(decl("I2P", udp, 20000), ok, fresh = true).proofs)
        assertTrue(PortSignals.i2p(decl("I2P", tcp, 20000), ok, fresh = true).proofs.isEmpty())
        // reached over IPv6 only: the box's IPv4 forwarding is closed
        val v6 = base.copy(statusV4 = I2pStatus.FIREWALLED, statusV6 = I2pStatus.OK)
        PortSignals.i2p(decl("I2P", udp, 20000), v6, fresh = true).let {
            assertEquals(setOf(Refusal.I2P_FIREWALLED), it.refusals)
            assertTrue(it.proofs.isEmpty())
            assertEquals(setOf(Proof.I2P_OK), it.ipv6Proofs)
        }
        // still testing, the previous network's answer, or no router: nothing
        val testing = base.copy(statusV4 = I2pStatus.UNKNOWN, statusV6 = I2pStatus.UNKNOWN)
        listOf(PortSignals.i2p(decl("I2P", udp, 20000), testing, fresh = true), PortSignals.i2p(decl("I2P", udp, 20000), ok, fresh = false), PortSignals.i2p(decl("I2P", udp, 20000), null, fresh = true))
            .forEach { assertTrue(it.proofs.isEmpty() && it.refusals.isEmpty() && it.ipv6Proofs.isEmpty()) }
    }

    @Test fun bittorrentTrafficIsKeptPerFamily() {
        val log = InboundLog()
        PortSignals.recordBittorrent(log, 6881, BtInbound(tcpV4 = true, utpV6 = true))
        // the peer left: what it proved stays until the network changes
        PortSignals.recordBittorrent(log, 6881, BtInbound())
        assertEquals(setOf(Proof.INCOMING_TCP), log.proofs("BitTorrent", tcp, 6881))
        assertTrue(log.proofs("BitTorrent", udp, 6881).isEmpty())
        assertEquals(setOf(Proof.INCOMING_UTP), log.proofs("BitTorrent", udp, 6881, ipv6 = true))
        // not listening: nothing recorded
        PortSignals.recordBittorrent(log, 0, BtInbound(true, true, true, true))
        assertTrue(log.proofs("BitTorrent", tcp, 0).isEmpty())
    }
}
