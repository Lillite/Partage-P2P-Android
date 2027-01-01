package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.NetGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

/** VP-2, VP-5: the IPv6 addresses eMule announces, and its own requests while everything is held. */
class AdressesEtCoupureTest {
    @After fun free() { NetGuard.blocked = null }

    private fun ip(a: String): InetAddress = InetAddress.getByName(a)

    @Test fun vp2OnlyTheTunnelsIpv6IsAnnounced() {
        val phone = { listOf(ip("2a01:e0a:1::5")) }
        assertEquals("sans VPN : comme avant", phone(), Ipv6Link.announceable(null, phone))
        assertEquals(listOf(ip("2a02:1::4")), Ipv6Link.announceable(listOf(ip("10.8.0.2"), ip("fd00::2"), ip("2a02:1::4")), phone))
        assertTrue(Ipv6Link.announceable(listOf(ip("10.8.0.2")), phone).isEmpty())
        assertTrue(Ipv6Link.announceable(emptyList(), phone).isEmpty())
    }

    /** VP-4, VP-8: muted, eMule leaves its server and does not come back to it; no start while held; then as usual. */
    @Test fun vp4MutedThenStartedAgain() {
        val root = java.nio.file.Files.createTempDirectory("coupure").toFile()
        val ahead = AtomicLong() // the engine keeps away from a server that fell for 2 minutes
        val e = FakeEd2kServer("S").use { server ->
            val list = ServerList(java.io.File(root, "server.met"), { emptyList() })
            list.add(ServerEntry("Sûr", "127.0.0.1", server.port))
            val e = Ed2kEngine(
                java.io.File(root, "data"), java.io.File(root, "dl"), serverList = list, bundledNodes = { null },
                options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
                serverPolicy = { ServerPolicy(secondary = 0, udpSources = false) }, serverClock = { System.currentTimeMillis() + ahead.get() },
            )
            fun waitFor(what: String, ok: () -> Boolean) {
                val end = System.currentTimeMillis() + 20_000
                while (!ok()) {
                    check(System.currentTimeMillis() < end) { "délai dépassé : $what" }
                    Thread.sleep(50)
                }
            }
            try {
                e.start()
                waitFor("connexion") { e.state.value.server != null }
                NetGuard.blocked = { "en attente" }
                e.mute()
                waitFor("déconnexion") { e.state.value.server == null }
                ahead.set(600_000)
                repeat(60) {
                    assertTrue("reconnecté", e.state.value.server == null)
                    Thread.sleep(50)
                }
                e.stop()
                assertThrows(NetGuard.Held::class.java) { e.start() }
                NetGuard.blocked = null
                e.start()
                waitFor("reconnexion") { e.state.value.server != null }
                e.stop()
                // held while it starts, once its session is open: muted by itself, no server asked
                val logins = server.logins.get()
                NetGuard.blocked = { if (e.sessionOpen) "en attente" else null }
                e.start()
                assertTrue(e.muted)
                repeat(40) {
                    assertTrue("connecté", e.state.value.server == null)
                    Thread.sleep(50)
                }
                assertEquals("connexions au serveur", logins, server.logins.get())
                e
            } finally { e.close() }
        }
        assertTrue(!e.sessionOpen)
        root.deleteTree()
    }

    /** VP-4: the questions asked to all the servers go by UDP: nothing leaves once held, and the cut closes the channel. */
    @Test fun vp4TheServersUdpIsCutToo() {
        DatagramSocket(0, ip("127.0.0.1")).use { server ->
            server.soTimeout = 500
            val entry = ServerEntry("Faux", "127.0.0.1", server.localPort - 4, udpFlags = 0x7BB)
            ServerUdp(0, object : ServerUdpListener {}).use { udp ->
                udp.ping(entry)
                server.receive(DatagramPacket(ByteArray(64), 64))
                NetGuard.blocked = { "en attente" }
                udp.ping(entry)
                udp.cryptPing(entry)
                udp.getSources(entry, listOf(ByteArray(16) to 5L))
                assertThrows(SocketTimeoutException::class.java) { server.receive(DatagramPacket(ByteArray(64), 64)) }
                NetGuard.blocked = null
            }
        }
        val root = java.nio.file.Files.createTempDirectory("coupure-udp").toFile()
        val tcp = ServerSocket(0).use { it.localPort }
        val e = Ed2kEngine(
            java.io.File(root, "data"), java.io.File(root, "dl"), serverList = ServerList(java.io.File(root, "server.met"), { emptyList() }), bundledNodes = { null },
            options = Ed2kOptions(tcpPort = tcp, kad = false, portMapping = false),
        )
        try {
            e.start()
            assertThrows(java.net.BindException::class.java) { DatagramSocket(tcp + 4).close() }
            e.mute()
            // the port is free once the thread that was reading it has left
            val end = System.currentTimeMillis() + 5_000
            while (runCatching { DatagramSocket(tcp + 4).close() }.isFailure) {
                assertTrue("le canal UDP des serveurs est resté ouvert", System.currentTimeMillis() < end)
                Thread.sleep(20)
            }
        } finally { e.close() }
        root.deleteTree()
    }

    @Test fun vp5HeldRequestsReachNoServer() {
        NetGuard.blocked = { "en attente" }
        ServerSocket(0, 5, ip("127.0.0.1")).use { web ->
            web.soTimeout = 500
            assertThrows(Exception::class.java) { ServerList.download("http://127.0.0.1:${web.localPort}/", 100) }
            assertThrows(SocketTimeoutException::class.java) { web.accept() }
        }
        DatagramSocket(0, ip("127.0.0.1")).use { stun ->
            stun.soTimeout = 500
            assertThrows(NetGuard.Held::class.java) { NatKindProbe.probe(listOf("127.0.0.1:${stun.localPort}"), emptySet(), 200) }
            assertThrows(SocketTimeoutException::class.java) { stun.receive(DatagramPacket(ByteArray(64), 64)) }
        }
    }
}
