package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ed2k.EmuleWire.Companion.EDONKEY
import fr.lillite.partage.ed2k.EmuleWire.Companion.EMULE
import org.dkf.jed2k.DhtInitialData
import org.dkf.jed2k.crypt.UdpObfuscation
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.protocol.Endpoint
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * RS-44, TCP side of Kad 0x0a against a fake eMule client: our hello announces the Kad version
 * (CT_EMULE_MISCOPTIONS2 bits 0-3), OP_FWCHECKUDPREQ (0xA7) is answered with KADEMLIA2_FIREWALLUDP
 * on both ports, OP_KAD_FWTCPCHECK_ACK (0xA8) counts only from a node we asked; the verify-key
 * secret survives a restart; the 0x05 fallback announces no Kad version and ignores 0xA7.
 */
class KadTcpOpcodesTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closing = mutableListOf<AutoCloseable>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess

    @Before fun setUp() {
        assumeTrue("adresses 10.77.0.1 à 3 absentes : test ignoré", listOf(US, FAKE, STRANGER).all { bindable(it) })
        root = Files.createTempDirectory("rs44-tcp").toFile()
    }

    @After fun tearDown() {
        closing.forEach { runCatching { it.close() } }
        engines.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun freeTcp(): Int = ServerSocket().use { s -> s.bind(InetSocketAddress(US, 0)).let { s.localPort } }
    private fun freeUdp(): Int = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort }

    private class Running(val engine: Ed2kEngine, val tcpPort: Int, val kad: DhtTracker)

    private fun engine(name: String = "moteur", legacy: Boolean = false, tcpPort: Int = freeTcp(), kadPort: Int = freeUdp()): Running {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = tcpPort, kadPort = kadPort, kad = true, portMapping = false, kadLan = true),
            bindAddress = { InetAddress.getByName(US) },
            kadConfig = { KadConfig(legacyKad05 = legacy, nodesUrls = emptyList()) },
        )
        engines += e
        e.start()
        val until = System.currentTimeMillis() + 30_000
        while (e.kadTracker == null && System.currentTimeMillis() < until) Thread.sleep(100)
        val t = e.kadTracker ?: throw AssertionError("Kad n'a pas démarré")
        Thread.sleep(500)
        return Running(e, tcpPort, t)
    }

    /** A fake eMule client connected from [from], past the hello; the misc options 2 of our answer. */
    private fun connect(r: Running, from: String = FAKE, kadVersion: Int = 0x0a): Pair<EmuleWire, Long> {
        val s = Socket()
        s.bind(InetSocketAddress(from, 0))
        s.connect(InetSocketAddress(US, r.tcpPort), 10_000)
        val w = EmuleWire(s).also { closing += it }
        // a Kad-only eMule announces a low ID in its hello: the connection's address is what counts
        w.send(EDONKEY, 0x01, EmuleWire.hello(false, ByteArray(16) { (it + 0x40).toByte() }, LOW_ID, 4662, EmuleWire.MISC2_EXT2 or kadVersion))
        val answer = w.expect(EDONKEY, 0x4C)
        return w to EmuleWire.helloTags(answer.body, answer = true).getValue(0xFE)
    }

    private fun udp(address: String = FAKE) = DatagramSocket(InetSocketAddress(address, 0)).apply { soTimeout = 500 }.also { closing += it }

    private fun receive(s: DatagramSocket, timeoutMs: Long): ByteArray? {
        val until = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(2048)
        while (System.currentTimeMillis() < until) {
            val p = java.net.DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
            } catch (_: java.net.SocketTimeoutException) {
                continue
            }
            return buf.copyOf(p.length)
        }
        return null
    }

    private fun fwCheckUdpReq(intern: Int, extern: Int, key: Int) =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(intern.toShort()).putShort(extern.toShort()).putInt(key).array()

    @Test fun helloAnnouncesKadVersion() {
        val r = engine()
        val (_, misc2) = connect(r)
        assertEquals("bits 0-3 : Kad 0x0a", 0x0a, (misc2 and 0x0F).toInt())
    }

    /** eMule's ProcessFirewallCheckUDPRequest: KADEMLIA2_FIREWALLUDP <0><port> to each port, keyed with the sender key. */
    @Test fun udpFirewallCheckRequestIsAnsweredOnBothPorts() {
        val r = engine()
        val intern = udp()
        val extern = udp()
        val (w, _) = connect(r)
        val key = 0x55667788
        w.send(EMULE, 0xA7, fwCheckUdpReq(intern.localPort, extern.localPort, key))
        for (s in listOf(intern, extern)) {
            val raw = receive(s, 10_000)
            assertNotNull("KADEMLIA2_FIREWALLUDP sur ${s.localPort}", raw)
            assertEquals("forme clé du destinataire", 2, raw!![0].toInt() and 3)
            val p = EmuleKadCrypt.decrypt(raw, null, key)
            assertNotNull("chiffré avec la clé de la demande", p)
            val port = s.localPort
            assertArrayEquals(byteArrayOf(0xE4.toByte(), 0x62, 0, port.toByte(), (port ushr 8).toByte()), p!!.packet)
            assertEquals(key, p.receiverKey)
            assertEquals(r.kad.ourVerifyKey(Endpoint.fromInet(InetSocketAddress(FAKE, 1)).ip), p.senderKey)
        }
    }

    /** OP_KAD_FWTCPCHECK_ACK: our TCP port is open once a node we asked (KADEMLIA_FIREWALLED2_REQ) acks it over TCP. */
    @Test fun tcpFirewallAckCountsOnlyFromAskedNode() {
        val r = engine()
        val f = FakeKadNode(FAKE).also { closing += it }
        // into our table: it answers our hello
        r.engine.kadBootstrap(FAKE, f.port)
        val req = f.expect(0x11)
        assertNotNull(req)
        val us = InetSocketAddress(US, r.engine.kadDetails()!!.udpPort)
        f.send(FakeKadNode.hello(0x19, f.idWire, 4662, 9), us)
        val until = System.currentTimeMillis() + 10_000
        while (r.kad.routingTableSize.left == 0 && System.currentTimeMillis() < until) Thread.sleep(100)
        assertEquals(1, r.kad.routingTableSize.left)
        r.kad.checkFirewall()
        assertNotNull("KADEMLIA_FIREWALLED2_REQ", f.expect(0x53))
        assertNull(r.kad.tcpFirewalled)
        // from an IP we did not ask: nothing
        val (stranger, _) = connect(r, STRANGER)
        stranger.send(EMULE, 0xA8, ByteArray(0))
        Thread.sleep(2_500)
        assertNull("ack d'une IP non sollicitée ignoré", r.kad.tcpFirewalled)
        val (w, _) = connect(r)
        w.send(EMULE, 0xA8, ByteArray(0))
        val until2 = System.currentTimeMillis() + 10_000
        while (r.kad.tcpFirewalled == null && System.currentTimeMillis() < until2) Thread.sleep(100)
        assertEquals("port TCP ouvert", false, r.kad.tcpFirewalled)
    }

    /** The secret as it lies in the file: right after the contacts, before what ED-86 adds (ports and versions). */
    private fun savedSecret(state: ByteArray): Int {
        val read = DhtInitialData().apply { get(ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN)) }
        val at = read.target.bytesCount() + read.entries.bytesCount()
        return ByteBuffer.wrap(state, at, 4).order(ByteOrder.LITTLE_ENDIAN).int
    }

    /** eMule's KadUDPKey lives in preferences.ini: ours in kad.state, so each IP keeps its key across restarts. */
    @Test fun verifySecretSurvivesRestart() {
        val tcp = freeTcp()
        val kad = freeUdp()
        val first = engine("persistant", tcpPort = tcp, kadPort = kad)
        val secret = first.kad.udpKeySecret
        val ip = Endpoint.fromInet(InetSocketAddress(FAKE, 1)).ip
        val key = first.kad.ourVerifyKey(ip)
        first.engine.saveKadNow()
        first.engine.close()
        engines.remove(first.engine)
        val state = File(root, "persistant/data/kad.state").readBytes()
        assertEquals("le secret après les contacts dans kad.state (LE)", secret, savedSecret(state))
        val second = engine("persistant", tcpPort = tcp, kadPort = kad)
        assertEquals(secret, second.kad.udpKeySecret)
        assertEquals(key, second.kad.ourVerifyKey(ip))
        assertEquals(UdpObfuscation.verifyKey(secret, ip), key)
    }

    /** The 0x05 fallback: no Kad version in the hello, no answer to OP_FWCHECKUDPREQ. */
    @Test fun legacyFallbackAnnouncesNoKadVersionAndIgnoresUdpCheck() {
        val r = engine("ancien", legacy = true)
        val intern = udp()
        val (w, misc2) = connect(r)
        assertEquals("pas de version Kad", 0, (misc2 and 0x0F).toInt())
        w.send(EMULE, 0xA7, fwCheckUdpReq(intern.localPort, 0, 0x01020304))
        assertNull("pas de KADEMLIA2_FIREWALLUDP", receive(intern, 3_000))
    }

    /** A new verify secret is in kad.state as soon as it is drawn, before any periodic save. */
    @Test fun newVerifySecretIsWrittenAtOnce() {
        val dir = File(root, "neuf").apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(), kadPort = freeUdp(), kad = true, portMapping = false, kadLan = true),
            bindAddress = { InetAddress.getByName(US) },
            kadConfig = { KadConfig(nodesUrls = emptyList()) },
        )
        engines += e
        val state = File(dir, "data/kad.state")
        assertFalse(state.exists())
        e.start()
        val until = System.currentTimeMillis() + 30_000
        while (e.kadTracker == null && System.currentTimeMillis() < until) Thread.sleep(10)
        val t = e.kadTracker ?: throw AssertionError("Kad n'a pas démarré")
        // read at once: the periodic save comes only 2.6 s into the loop
        val bytes = state.readBytes()
        val secret = t.udpKeySecret
        assertNotEquals(0, secret)
        assertEquals("le secret tiré est déjà écrit", secret, savedSecret(bytes))
    }

    /** The 0x05 fallback ignores OP_KAD_FWTCPCHECK_ACK (0xA8), even from a node we asked. */
    @Test fun legacyFallbackIgnoresTcpFirewallAck() {
        val r = engine("ancien-a8", legacy = true)
        val f = FakeKadNode(FAKE).also { closing += it }
        r.engine.kadBootstrap(FAKE, f.port)
        assertNotNull(f.expect(0x11))
        val us = InetSocketAddress(US, r.engine.kadDetails()!!.udpPort)
        f.send(FakeKadNode.hello(0x19, f.idWire, 4662, 9), us)
        val until = System.currentTimeMillis() + 10_000
        while (r.kad.routingTableSize.left == 0 && System.currentTimeMillis() < until) Thread.sleep(100)
        assertEquals(1, r.kad.routingTableSize.left)
        r.kad.checkFirewall()
        assertNotNull("KADEMLIA_FIREWALLED2_REQ", f.expect(0x53))
        val (w, _) = connect(r)
        w.send(EMULE, 0xA8, ByteArray(0))
        Thread.sleep(2_500)
        assertNull("0xA8 ignoré en 0x05", r.kad.tcpFirewalled)
    }

    private companion object {
        const val US = "10.77.0.1"
        const val FAKE = "10.77.0.2"
        const val STRANGER = "10.77.0.3"
        const val LOW_ID = "0.0.0.7"
    }
}
