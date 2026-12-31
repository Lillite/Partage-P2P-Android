package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.PortMapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files

class VpnForwardTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val closers = mutableListOf<AutoCloseable>()

    @After fun tearDown() { closers.forEach { runCatching { it.close() } } }

    /** A Proton-like NAT-PMP gateway: whatever is asked, TCP gets 51234 and UDP 51240. */
    private fun protonLike(): Int {
        val s = DatagramSocket(0, lo); closers += s
        Thread {
            val buf = ByteArray(64)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { s.receive(p) }.onFailure { return@Thread }
                val req = buf.copyOf(p.length)
                val out = if (req.size == 2) {
                    ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(1).put(byteArrayOf(185.toByte(), 159.toByte(), 157.toByte(), 1)).array()
                } else {
                    val b = ByteBuffer.wrap(req)
                    val ext = if (req[1].toInt() == 2) 51234 else 51240
                    ByteBuffer.allocate(16).put(0).put((128 + req[1]).toByte()).putShort(0).putInt(1)
                        .putShort(b.getShort(4)).putShort(ext.toShort()).putInt(60).array()
                }
                runCatching { s.send(DatagramPacket(out, out.size, p.socketAddress)) }
            }
        }.apply { isDaemon = true; start() }
        return s.localPort
    }

    @Test fun natPmpGivesThePortsToListenOn() {
        val nat = protonLike()
        val f = VpnForward { gw -> PortMapper(gateway = { gw }, natPort = nat) }
        val ports = f.step(VpnForwardConfig(VpnForwardMode.NAT_PMP, gateway = "127.0.0.1"), null)
        assertEquals(51234 to 51240, ports)
        assertTrue(f.status.ok)
        assertEquals("185.159.157.1", f.status.publicAddress)
        // No answer: no ports, and a message that says why.
        val silent = DatagramSocket(0, lo).also { closers += it }.localPort
        val g = VpnForward { gw -> PortMapper(gateway = { gw }, natPort = silent) }
        assertNull(g.step(VpnForwardConfig(VpnForwardMode.NAT_PMP, gateway = "127.0.0.1"), null))
        assertFalse(g.status.ok)
        assertTrue(g.status.message, g.status.message.contains("redirection"))
        // Fixed port: UDP defaults to the TCP number.
        assertEquals(40000 to 40000, VpnForward().step(VpnForwardConfig(VpnForwardMode.FIXED, fixedTcp = 40000), null))
        assertNull(VpnForward().step(VpnForwardConfig(VpnForwardMode.NONE), null))
    }

    /** CX-60: the VPN's single port goes to the chosen network only, and nobody gets one without it. */
    @Test fun cx60ForwardedPortGoesToTheChosenNetwork() {
        val nat = protonLike()
        val f = VpnForward { gw -> PortMapper(gateway = { gw }, natPort = nat) }
        val ports = f.step(VpnForwardConfig(VpnForwardMode.NAT_PMP, gateway = "127.0.0.1"), null)
        assertEquals(VpnPorts(emule = 51234 to 51240), VpnPorts.of(VpnPortFor.EMULE, ports))
        // two different numbers for TCP and UDP: BitTorrent and I2P need one, so eMule keeps them
        assertEquals(VpnPorts(emule = 51234 to 51240), VpnPorts.of(VpnPortFor.BITTORRENT, ports))
        assertEquals(VpnPorts(emule = 51234 to 51240), VpnPorts.of(VpnPortFor.I2P, ports))
        // one port for both (Proton, a fixed port): it goes to the chosen network
        val one = VpnForward().step(VpnForwardConfig(VpnForwardMode.FIXED, fixedTcp = 40000), null)
        assertEquals(VpnPorts(emule = 40000 to 40000), VpnPorts.of(VpnPortFor.EMULE, one))
        assertEquals(VpnPorts(bittorrent = 40000), VpnPorts.of(VpnPortFor.BITTORRENT, one))
        assertEquals(VpnPorts(i2p = 40000), VpnPorts.of(VpnPortFor.I2P, one))
        for (t in VpnPortFor.entries) assertEquals(VpnPorts(), VpnPorts.of(t, null))
        // the order is the one stored in the settings (0 = eMule, as before CX-60)
        assertEquals(listOf(VpnPortFor.EMULE, VpnPortFor.BITTORRENT, VpnPortFor.I2P), VpnPortFor.entries.toList())
    }

    @Test fun engineMovesToTheForwardedPorts() {
        val root = Files.createTempDirectory("vpn-ports").toFile()
        fun free() = ServerSocket(0).use { it.localPort }
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), ServerList(File(root, "data/server.met"), { emptyList() }), { null },
            options = Ed2kOptions(tcpPort = free(), kadPort = DatagramSocket(0).use { it.localPort }, kad = true, portMapping = false),
        )
        closers += AutoCloseable { e.close()
            root.deleteTree() }
        e.start()
        val tcp = free()
        val udp = DatagramSocket(0).use { it.localPort }
        e.restartOnPorts(tcp, udp)
        assertEquals(tcp, e.currentOptions.tcpPort)
        val until = System.currentTimeMillis() + 10_000
        var ok = false
        while (!ok && System.currentTimeMillis() < until) {
            ok = runCatching { Socket().use { it.connect(InetSocketAddress(lo, tcp), 500) } }.isSuccess
            if (!ok) Thread.sleep(200)
        }
        assertTrue("eMule n'écoute pas sur le nouveau port $tcp", ok)
        assertEquals(udp, e.kadUdpPort)
        // The status is refreshed by the engine loop (once a second): it may lag the restart a little.
        val until2 = System.currentTimeMillis() + 10_000
        while (!e.state.value.running && System.currentTimeMillis() < until2) Thread.sleep(100)
        assertTrue("état « en marche » après le redémarrage", e.state.value.running)
    }
}
