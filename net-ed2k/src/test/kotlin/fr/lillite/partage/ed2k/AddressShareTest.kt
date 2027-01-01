package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ed2k.EmuleWire.Companion.EDONKEY
import fr.lillite.partage.ed2k.EmuleWire.Companion.EMULE
import org.dkf.jed2k.protocol.Endpoint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/** ED-96: one address, however many identities it makes up, leaves room for the others. */
class AddressShareTest {
    private val root = Files.createTempDirectory("adresse").toFile()
    private val wires = mutableListOf<EmuleWire>()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        wires.forEach { it.close() }
        engine?.close()
        root.deleteTree()
    }

    private fun free(a: String) = ServerSocket(0, 1, InetAddress.getByName(a)).use { it.localPort }

    /** An engine sharing one file with [slots] upload slots; a local address counts here only when [localToo]. */
    private fun start(slots: Int, localToo: Boolean): Pair<KnownFile, Int> {
        assumeTrue("adresses 10.77.0.x absentes : test ignoré", listOf(US, MANY, ALONE).all { runCatching { free(it) }.isSuccess })
        val share = File(root, "partage").apply { mkdirs() }
        File(share, "film.bin").writeBytes(ByteArray(300_000) { it.toByte() })
        val port = free(US)
        val e = Ed2kEngine(
            dataDir = File(root, "data").apply { mkdirs() },
            downloadDir = share,
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort }, kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(US) },
            uploadConfig = { UploadConfig(slots = slots, recycleSlowSlots = false) },
        ).also { engine = it }
        if (localToo) uploads(e).addressOf = { it }
        e.start()
        waitFor("fichier haché") { e.shared.files.value.isNotEmpty() && e.state.value.running }
        return e.shared.files.value.single().known to port
    }

    private fun uploads(e: Ed2kEngine) = Ed2kEngine::class.java.getDeclaredField("uploads").apply { isAccessible = true }.get(e) as Ed2kUploads

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what : délai dépassé")
            Thread.sleep(50)
        }
    }

    /** A client with the identity [user] at [address] asks for a slot. */
    private fun ask(k: KnownFile, port: Int, address: String, user: Int): EmuleWire {
        val s = Socket()
        s.bind(InetSocketAddress(address, 0))
        s.connect(InetSocketAddress(US, port), 10_000)
        val w = EmuleWire(s).also { wires += it }
        w.send(EDONKEY, 0x01, EmuleWire.hello(false, identity(user), address, 4662, EmuleWire.MISC2_OLD))
        w.expect(EDONKEY, 0x4C)
        w.send(EDONKEY, 0x58, k.md4 + byteArrayOf(0, 0))
        w.expect(EDONKEY, 0x59)
        w.send(EDONKEY, 0x54, k.md4)
        return w
    }

    private fun identity(user: Int) = ByteArray(16) { (it * 3 + user * 11 + 1).toByte() }

    private fun accepted(w: EmuleWire) = w.seen.any { it.proto == EDONKEY && it.op == 0x55 }
    private fun ranked(w: EmuleWire) = w.seen.any { it.proto == EMULE && it.op == 0x60 }

    @Test fun tenIdentitiesAtOneAddressTakeThreePlacesAndHalfTheSlots() {
        val (k, port) = start(slots = 2, localToo = true)
        // the first two are alone: nobody else waits, both slots are theirs
        val first = ask(k, port, MANY, 1)
        waitFor("premier servi") { accepted(first) }
        val many = (2..10).map { ask(k, port, MANY, it) }
        Thread.sleep(2_500)
        assertEquals("trois clients au plus à cette adresse", 3, 1 + many.count { accepted(it) || ranked(it) })
        // one slot ends; the newcomer from elsewhere passes before the one who has waited longer
        val alone = ask(k, port, ALONE, 20)
        waitFor("l'autre adresse est en file") { ranked(alone) || accepted(alone) }
        (listOf(first) + many).first { accepted(it) }.close()
        waitFor("l'autre adresse est servie") { accepted(alone) }
    }

    @Test fun aFriendWithASlotTakesNobodysPlace() {
        val (k, port) = start(slots = 1, localToo = true)
        val friend = EmuleWire.hello(false, identity(1), MANY, 4662, 0).copyOfRange(1, 17).joinToString("") { "%02x".format(it) }
        uploads(engine!!).friendSlot = { it == friend }
        val all = (1..4).map { ask(k, port, MANY, it) }
        waitFor("l'ami et trois autres clients") { all.all { accepted(it) || ranked(it) } }
        val fifth = ask(k, port, MANY, 5)
        Thread.sleep(1_500)
        assertFalse(accepted(fifth) || ranked(fifth))
    }

    @Test fun theLocalNetworkIsNotLimited() {
        val (k, port) = start(slots = 1, localToo = false)
        val all = (1..6).map { ask(k, port, MANY, it) }
        waitFor("six clients du réseau local servis ou en file") { all.all { accepted(it) || ranked(it) } }
    }

    /** ED-99: the same nickname for all, as most users keep the default one; a score of zero says why. */
    @Test fun clientsWithOneNicknameStayApartAndAZeroScoreSaysWhy() {
        val (k, port) = start(slots = 1, localToo = false)
        (1..4).forEach { ask(k, port, MANY, it) }
        waitFor("un servi, trois en file") { engine!!.uploadState.value.let { it.uploads.size == 1 && it.queue.size == 3 } }
        val up = engine!!.uploadState.value
        assertEquals(1, (up.uploads.map { it.client } + up.queue.map { it.client }).toSet().size)
        assertEquals(4, (up.uploads.map { it.user } + up.queue.map { it.user }).filter { it.length == 32 }.toSet().size)
        up.queue.forEach { w -> assertEquals("${w.score} ${w.note}", w.score == 0L, w.note.orEmpty().startsWith("score nul")) }
        assertTrue(up.queue.any { it.score == 0L })
        waitFor("la raison part quand le score monte") { engine!!.uploadState.value.queue.all { it.score == 0L || !it.note.orEmpty().startsWith("score nul") } && engine!!.uploadState.value.queue.any { it.score > 0 } }
    }

    @Test fun onlyPublicAddressesCount() {
        fun ip(a: String) = Endpoint.fromInet(InetSocketAddress(InetAddress.getByName(a), 1)).ip
        listOf("127.0.0.1", "10.1.2.3", "192.168.1.4", "172.20.0.1", "169.254.3.3", "100.64.0.1", "100.127.255.1", "0.0.0.0").forEach { assertFalse(it, AddressShare.counts(ip(it))) }
        listOf("100.63.0.1", "100.128.0.1", "9.9.9.9", "172.32.0.1").forEach { assertTrue(it, AddressShare.counts(ip(it))) }
    }

    @Test fun halfOfTheSlotsAtLeastOne() {
        assertFalse(AddressShare.served(0, 1))
        assertTrue(AddressShare.served(1, 3))
        assertFalse(AddressShare.served(2, 6))
        assertTrue(AddressShare.served(3, 6))
    }

    private companion object {
        val MANY: String = System.getProperty("vf.a", "10.77.0.1")
        val ALONE: String = System.getProperty("vf.b", "10.77.0.2")
        val US: String = System.getProperty("vf.c", "10.77.0.4")
    }
}
