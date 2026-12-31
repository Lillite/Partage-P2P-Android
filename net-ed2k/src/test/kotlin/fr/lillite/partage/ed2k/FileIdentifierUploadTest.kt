package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ed2k.EmuleWire.Companion.EDONKEY
import fr.lillite.partage.ed2k.EmuleWire.Companion.EMULE
import fr.lillite.partage.ed2k.EmuleWire.Companion.ident
import org.dkf.jed2k.hash.MD4
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.client.HashSetAnswer2
import org.dkf.jed2k.protocol.client.HashSetRequest2
import org.dkf.jed2k.protocol.client.MultiPacketAnswerExt2
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * RS-45, upload side: a fake eMule 0.50+ downloader (CT_EMULE_MISCOPTIONS2 bit 13) asks our
 * engine for a shared file only with OP_MULTIPACKET_EXT2 and OP_HASHSETREQUEST2, as eMule does
 * once we announce file identifiers; a client without the bit still gets the old answers.
 */
class FileIdentifierUploadTest {
    private val wires = mutableListOf<EmuleWire>()

    @org.junit.After fun closeWires() { wires.forEach { it.close() } }

    /** Connected and past the Hello exchange; [misc2] says what the fake announces. */
    private fun connect(misc2: Int = EmuleWire.MISC2_EXT2, user: Int = 1): Pair<EmuleWire, Map<Int, Long>> {
        val s = Socket()
        s.bind(InetSocketAddress(FAKE, 0))
        s.connect(InetSocketAddress(US, port), 10_000)
        val w = EmuleWire(s).also { wires += it }
        w.send(EDONKEY, 0x01, EmuleWire.hello(false, ByteArray(16) { (it + 16 * user).toByte() }, FAKE, 4662, misc2))
        val answer = w.expect(EDONKEY, 0x4C)
        return w to EmuleWire.helloTags(answer.body, answer = true)
    }

    private fun answerOf(p: EmuleWire.Packet) = MultiPacketAnswerExt2().apply { get(ByteBuffer.wrap(p.body).order(ByteOrder.LITTLE_ENDIAN)) }
    private fun hashSetOf(p: EmuleWire.Packet) = HashSetAnswer2().apply { get(ByteBuffer.wrap(p.body).order(ByteOrder.LITTLE_ENDIAN)) }
    private fun md4Of(parts: List<Hash>): Hash = Hash.fromBytes(MD4().apply { parts.forEach { update(it.getValue()) } }.digest())

    @Test fun ourHelloAnnouncesFileIdentifiersAndLargeFiles() {
        val (_, tags) = connect()
        val misc2 = tags[0xFE]!!
        assertTrue("bit 13 (file identifiers) annoncé", (misc2 shr 13) and 1 == 1L)
        assertTrue("bit 4 (gros fichiers) annoncé", (misc2 shr 4) and 1 == 1L)
    }

    @Test fun multiPacketGetsNameStatusAndOurAichRootInOneAnswer() {
        val (w, _) = connect()
        val asked = sx()
        // as eMule's SendFileRequest: identifier, 58 + our ext v1 info (nothing yet), 4F, 83 v4
        w.send(EMULE, 0xA9, ident(multi.md4, multi.size) + byteArrayOf(0x58, 0, 0, 0x4F, 0x83.toByte(), 4, 0, 0))
        val a = answerOf(w.expect(EMULE, 0xB0))
        assertEquals(Hash.fromBytes(multi.md4), a.id.md4)
        assertEquals(multi.size, a.id.size)
        assertArrayEquals("racine AICH du fichier complet", multi.aich, a.id.aich)
        assertEquals(MULTI_NAME, a.name)
        assertEquals("fichier complet : compte 0", 0, a.status!!.bitfield.size())
        // the old answers are not sent besides
        assertNull(w.next(EDONKEY, 0x59, 1_000))
        assertTrue("demande de sources transmise", sx() > asked)
    }

    @Test fun multiPacketWithoutAichRootStillMatches() {
        val (w, _) = connect()
        w.send(EMULE, 0xA9, ident(multi.md4, 0, desc = 0x01) + byteArrayOf(0x58, 0, 0))
        assertEquals(MULTI_NAME, answerOf(w.expect(EMULE, 0xB0)).name)
    }

    @Test fun mismatchedIdentifierGetsNoFileWithThePlainHash() {
        val (w, _) = connect()
        w.send(EMULE, 0xA9, ident(multi.md4, multi.size + 1) + byteArrayOf(0x58, 0, 0))
        assertArrayEquals("taille différente", multi.md4, w.expect(EDONKEY, 0x48).body)
        w.send(EMULE, 0xA9, ident(multi.md4, multi.size, ByteArray(20) { 7 }) + byteArrayOf(0x58, 0, 0))
        assertArrayEquals("autre racine AICH", multi.md4, w.expect(EDONKEY, 0x48).body)
        // eMule's ProcessExtendedInfo: another part count is another file
        w.send(EMULE, 0xA9, ident(multi.md4, multi.size) + byteArrayOf(0x58, 9, 0, 0, 0))
        assertArrayEquals("autre nombre de parties", multi.md4, w.expect(EDONKEY, 0x48).body)
        val unknown = ByteArray(16) { 0x5A }
        w.send(EMULE, 0xA9, ident(unknown, 1000) + byteArrayOf(0x58, 0, 0))
        assertArrayEquals("fichier inconnu", unknown, w.expect(EDONKEY, 0x48).body)
    }

    @Test fun hashSetRequest2GetsValidMd4AndAichSets() {
        val (w, _) = connect()
        var a: HashSetAnswer2
        // the block hashes may still be computed in the background: eMule's "possibly empty" answer meanwhile
        val until = System.currentTimeMillis() + 30_000
        do {
            w.send(EMULE, 0xB1, ident(multi.md4, multi.size) + byteArrayOf(0x03))
            a = hashSetOf(w.expect(EMULE, 0xB2))
            if (a.aichParts == null) Thread.sleep(300)
        } while (a.aichParts == null && System.currentTimeMillis() < until)
        assertArrayEquals(multi.aich, a.id.aich)
        assertEquals(3, a.md4Parts!!.size)
        assertEquals(Hash.fromBytes(multi.md4), a.md4Root)
        assertEquals(Hash.fromBytes(multi.md4), md4Of(a.md4Parts!!))
        assertEquals("AICH : ceil(taille / partie)", 3, a.aichParts!!.size)
        assertArrayEquals(multi.aich, a.aichRoot)
        assertArrayEquals(multi.aich, Aich.rootFromParts(multi.size, a.aichParts!!))
    }

    @Test fun exactMultipleOfThePartSizeGetsTheEmptyLastHash() {
        val (w, _) = connect()
        w.send(EMULE, 0xB1, ident(exact.md4, exact.size) + byteArrayOf(0x01))
        val a = hashSetOf(w.expect(EMULE, 0xB2))
        assertEquals(2, a.md4Parts!!.size)
        assertEquals(Hash.TERMINAL, a.md4Parts!![1])
        assertEquals(Hash.fromBytes(exact.md4), md4Of(a.md4Parts!!))
        assertNull("MD4 seul demandé", a.aichParts)
    }

    @Test fun badOrUnknownHashSetRequestKeepsTheConnection() {
        val (w, _) = connect()
        w.send(EMULE, 0xB1, ident(ByteArray(16) { 0x33 }, 1000) + byteArrayOf(0x01))
        // unknown mandatory option in the identifier
        w.send(EMULE, 0xB1, ident(multi.md4, multi.size, desc = 0x1B) + byteArrayOf(0x01))
        w.send(EMULE, 0xA9, ident(multi.md4, multi.size, desc = 0x0B) + byteArrayOf(0x58, 0, 0))
        // an unknown sub-op: what comes before is answered
        w.send(EMULE, 0xA9, ident(multi.md4, multi.size) + byteArrayOf(0x4F, 0x77, 0x58, 0, 0))
        val a = answerOf(w.expect(EMULE, 0xB0))
        assertNull(a.name)
        assertNotNull(a.status)
        assertTrue("rien d'autre en réponse", w.seen.none { it.op == 0xB2 || it.op == 0x48 })
        assertFalse("connexion gardée", w.closed)
        w.send(EMULE, 0xB1, ident(multi.md4, multi.size) + byteArrayOf(0x01))
        assertEquals(3, hashSetOf(w.expect(EMULE, 0xB2)).md4Parts!!.size)
    }

    @Test fun aClientWithoutBit13GetsTheOldAnswers() {
        val (w, _) = connect(EmuleWire.MISC2_OLD, user = 2)
        w.send(EDONKEY, 0x58, multi.md4 + byteArrayOf(0, 0))
        val name = w.expect(EDONKEY, 0x59).body
        assertArrayEquals(multi.md4, name.copyOf(16))
        w.send(EDONKEY, 0x4F, multi.md4)
        assertArrayEquals(multi.md4 + byteArrayOf(0, 0), w.expect(EDONKEY, 0x50).body)
        w.send(EDONKEY, 0x51, multi.md4)
        val hs = w.expect(EDONKEY, 0x52).body
        assertEquals(3, (hs[16].toInt() and 0xFF) or (hs[17].toInt() shl 8))
        assertTrue(w.seen.none { it.op == 0xB0 || it.op == 0xB2 })
    }

    @Test fun aLargeFileNeedsTheLargeFileBit() {
        // eMule: a file above OLD_MAX_EMULE_FILE_SIZE is "not found" for a client without misc options 2 bit 4
        val (old, _) = connect((1 shl 10) or (1 shl 13), user = 3)
        old.send(EMULE, 0xA9, ident(large.md4, large.size) + byteArrayOf(0x58, 0, 0))
        assertArrayEquals(large.md4, old.expect(EDONKEY, 0x48).body)
        val (w, _) = connect(user = 4)
        w.send(EMULE, 0xA9, ident(large.md4, large.size) + byteArrayOf(0x58, 0, 0, 0x4F))
        val a = answerOf(w.expect(EMULE, 0xB0))
        assertEquals("taille sur 64 bits au-delà de 4 Gio", LARGE_SIZE, a.id.size)
        assertEquals("large.bin", a.name)
        w.send(EMULE, 0xB1, ident(large.md4, large.size) + byteArrayOf(0x01))
        val hs = hashSetOf(w.expect(EMULE, 0xB2))
        assertEquals((LARGE_SIZE / Ed2kHasher.PART_SIZE + 1).toInt(), hs.md4Parts!!.size)
        assertEquals(Hash.fromBytes(large.md4), md4Of(hs.md4Parts!!))
    }

    private fun aichFile(k: KnownFile) = File(root, "data/aich/${k.md4Hex}.aich")

    @Test fun anUnverifiedAichRootStaysOutOfOurIdentifier() {
        // block hashes not on disk (yet): no 0x9E answer, so no root in the identifier either
        assertTrue(aichFile(unverified).delete())
        val (w, _) = connect(user = 5)
        w.send(EMULE, 0xA9, ident(unverified.md4, unverified.size) + byteArrayOf(0x58, 0, 0))
        val first = answerOf(w.expect(EMULE, 0xB0))
        assertNull("racine non vérifiée absente", first.id.aich)
        assertEquals(unverified.name, first.name)
        // the background rehash verifies them: then the root is given
        var a: MultiPacketAnswerExt2
        val until = System.currentTimeMillis() + 30_000
        do {
            Thread.sleep(200)
            w.send(EMULE, 0xA9, ident(unverified.md4, unverified.size) + byteArrayOf(0x58, 0, 0))
            a = answerOf(w.expect(EMULE, 0xB0))
        } while (a.id.aich == null && System.currentTimeMillis() < until)
        assertArrayEquals(unverified.aich, a.id.aich)
    }

    @Test fun aichOffGivesNoRootNoAichSetAndNoRehash() {
        assertTrue(aichFile(off).delete())
        val rehashes = engine.aich.rehashes.get()
        val computed = engine.aich.partHashComputations.get()
        engine.aich.enabled = false
        try {
            val (w, _) = connect(user = 6)
            w.send(EMULE, 0xA9, ident(off.md4, off.size) + byteArrayOf(0x58, 0, 0))
            assertNull(answerOf(w.expect(EMULE, 0xB0)).id.aich)
            w.send(EMULE, 0xB1, ident(off.md4, off.size) + byteArrayOf(0x03))
            val a = hashSetOf(w.expect(EMULE, 0xB2))
            assertNull(a.id.aich)
            assertEquals("bit AICH absent", HashSetRequest2.MD4, a.options)
            assertEquals(3, a.md4Parts!!.size)
            Thread.sleep(500)
            assertEquals("aucun rehachage", rehashes, engine.aich.rehashes.get())
            assertEquals(computed, engine.aich.partHashComputations.get())
            assertFalse(aichFile(off).exists())
        } finally {
            engine.aich.enabled = true
        }
    }

    @Test fun aichPartHashesAreComputedOnce() {
        val (w, _) = connect(user = 7)
        val before = engine.aich.partHashComputations.get()
        repeat(2) {
            w.send(EMULE, 0xB1, ident(twice.md4, twice.size) + byteArrayOf(0x03))
            val a = hashSetOf(w.expect(EMULE, 0xB2))
            assertArrayEquals(twice.aich, a.aichRoot)
            assertArrayEquals(twice.aich, Aich.rootFromParts(twice.size, a.aichParts!!))
        }
        assertEquals("calculés une fois, puis en cache", before + 1, engine.aich.partHashComputations.get())
    }

    /** CM-3: a file made private while a client downloads it: its turn ends, nothing more leaves. */
    @Test fun aFileTakenOutOfTheSharesStopsLeaving() {
        val file = File(root, "partage/$MADE_PRIVATE")
        val k = engine.shared.files.value.first { it.known.name == MADE_PRIVATE }.known
        val (w, _) = connect(user = 8)
        w.send(EDONKEY, 0x58, k.md4 + byteArrayOf(0, 0))
        w.expect(EDONKEY, 0x59)
        w.send(EDONKEY, 0x54, k.md4)
        w.expect(EDONKEY, 0x55)
        fun ask(from: Int) = w.send(EDONKEY, 0x47, k.md4 + ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(from).putInt(0).putInt(0).putInt(from + 1000).putInt(0).putInt(0).array())
        ask(0)
        assertNotNull(w.next(EDONKEY, 0x46, 10_000) ?: w.next(EMULE, 0x40, 1_000))
        assertTrue(file.delete())
        engine.shared.rescan()
        w.expect(EDONKEY, 0x57)
        w.seen.clear()
        ask(5000)
        assertNull(w.next(EDONKEY, 0x46, 2_000))
        assertTrue(w.seen.none { it.op == 0x40 })
    }

    private fun sx(): Long = session().sourceExchange.requestsReceived

    private companion object {
        val FAKE: String = System.getProperty("vf.a", "10.77.0.1")
        val US: String = System.getProperty("vf.c", "10.77.0.4")
        const val MULTI_NAME = "trois-parties.bin"
        const val MADE_PRIVATE = "prive.bin"
        lateinit var root: File
        lateinit var engine: Ed2kEngine
        var port = 0
        lateinit var multi: KnownFile
        lateinit var exact: KnownFile
        lateinit var large: KnownFile
        lateinit var unverified: KnownFile
        lateinit var off: KnownFile
        lateinit var twice: KnownFile

        /** Just above eMule's OLD_MAX_EMULE_FILE_SIZE (4 290 048 000), a sparse file of zeros. */
        const val LARGE_SIZE = 4_290_048_001L

        var ready = false

        fun session(): org.dkf.jed2k.Session =
            Ed2kEngine::class.java.getDeclaredField("session").apply { isAccessible = true }.get(engine) as org.dkf.jed2k.Session

        private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess

        /** Sparse files of zeros; those of other sizes (other MD4s) each serve one test only (the AICH cache). */
        private fun zeros(share: File) {
            val part = Ed2kHasher.PART_SIZE
            val sizes = mapOf("exact.bin" to part, "large.bin" to LARGE_SIZE, "unverified.bin" to part + 1000, "off.bin" to 2 * part + 7, "twice.bin" to 2 * part + 9, MADE_PRIVATE to 3_000_000L)
            sizes.forEach { (name, size) -> RandomAccessFile(File(share, name), "rw").use { it.setLength(size) } }
        }

        @BeforeClass
        @JvmStatic
        fun share() {
            assumeTrue("adresses $FAKE et $US absentes : test ignoré", listOf(FAKE, US).all { bindable(it) })
            root = Files.createTempDirectory("rs45-envoi").toFile()
            val share = File(root, "partage").apply { mkdirs() }
            val part = Ed2kHasher.PART_SIZE
            RandomAccessFile(File(share, MULTI_NAME), "rw").use { raf ->
                val rnd = java.util.Random(45)
                val buf = ByteArray(1 shl 20)
                var left = 2 * part + 5
                while (left > 0) {
                    rnd.nextBytes(buf)
                    val n = minOf(left, buf.size.toLong()).toInt()
                    raf.write(buf, 0, n)
                    left -= n
                }
            }
            zeros(share)
            port = ServerSocket().use {
                it.bind(InetSocketAddress(US, 0))
                it.localPort
            }
            val kad = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort }
            engine = Ed2kEngine(
                dataDir = File(root, "data"),
                downloadDir = share,
                serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
                bundledNodes = { null },
                options = Ed2kOptions(tcpPort = port, kadPort = kad, kad = false, portMapping = false),
                bindAddress = { InetAddress.getByName(US) },
            )
            engine.start()
            val until = System.currentTimeMillis() + 300_000
            while (System.currentTimeMillis() < until) {
                val files = engine.shared.files.value.map { it.known }.associateBy { it.name }
                if (files.keys.containsAll(NAMES) && engine.shared.hashing.value == null) {
                    pick(files)
                    break
                }
                Thread.sleep(200)
            }
            check(ready) { "fichiers partagés non hachés" }
        }

        private val NAMES = listOf(MULTI_NAME, "exact.bin", "large.bin", "unverified.bin", "off.bin", "twice.bin", MADE_PRIVATE)

        private fun pick(files: Map<String, KnownFile>) {
            multi = files.getValue(MULTI_NAME)
            exact = files.getValue("exact.bin")
            large = files.getValue("large.bin")
            unverified = files.getValue("unverified.bin")
            off = files.getValue("off.bin")
            twice = files.getValue("twice.bin")
            ready = true
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            if (::engine.isInitialized) runCatching { engine.close() }
            if (::root.isInitialized) root.deleteTree()
        }
    }
}
