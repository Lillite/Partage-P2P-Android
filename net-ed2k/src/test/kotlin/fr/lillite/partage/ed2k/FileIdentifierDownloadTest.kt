package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.ed2k.EmuleWire.Companion.EDONKEY
import fr.lillite.partage.ed2k.EmuleWire.Companion.EMULE
import fr.lillite.partage.ed2k.EmuleWire.Companion.ident
import org.dkf.jed2k.hash.MD4
import org.dkf.jed2k.protocol.client.HashSetRequest2
import org.dkf.jed2k.protocol.client.MultiPacketExt2
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * RS-45, download side: our engine asks a source announcing file identifiers with
 * OP_MULTIPACKET_EXT2 and OP_HASHSETREQUEST2, takes the AICH root of its answer as a vote and
 * its part hashes after the usual MD4 check; a source without the bit gets the old requests.
 */
class FileIdentifierDownloadTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()
    private val closers = mutableListOf<AutoCloseable>()

    private val part = Ed2kHasher.PART_SIZE
    private val size = 2 * part + 5
    private val parts = List(3) { i -> ByteArray(16) { (i * 31 + it).toByte() } }
    private val md4 = MD4().apply { parts.forEach { update(it) } }.digest()
    private val md4Hex = md4.joinToString("") { "%02x".format(it) }
    private val aich = ByteArray(20) { (0x40 + it).toByte() }

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess

    @Before fun setUp() {
        assumeTrue("adresses $SOURCE et $US absentes : test ignoré", listOf(SOURCE, US).all { bindable(it) })
        root = Files.createTempDirectory("rs45-reception").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(): Ed2kEngine {
        val e = Ed2kEngine(
            dataDir = File(root, "data"),
            downloadDir = File(root, "recus").apply { mkdirs() },
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(
                tcpPort = ServerSocket().use {
                    it.bind(InetSocketAddress(US, 0))
                    it.localPort
                },
                kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort },
                kad = false, portMapping = false,
            ),
            bindAddress = { InetAddress.getByName(US) },
        )
        engines += e
        e.start()
        return e
    }

    private fun session(e: Ed2kEngine): org.dkf.jed2k.Session =
        Ed2kEngine::class.java.getDeclaredField("session").apply { isAccessible = true }.get(e) as org.dkf.jed2k.Session

    /** The first connection to [server], past the Hello: the fake answers it announcing [misc2]. */
    private fun accept(server: ServerSocket, misc2: Int): EmuleWire {
        server.soTimeout = 30_000
        val w = EmuleWire(server.accept()).also { closers += it }
        w.expect(EDONKEY, 0x01)
        w.send(EDONKEY, 0x4C, EmuleWire.hello(true, ByteArray(16) { (0x70 + it).toByte() }, SOURCE, server.localPort, misc2))
        return w
    }

    private fun download(e: Ed2kEngine, server: ServerSocket, withAich: Boolean = true) {
        val h = if (withAich) "h=${Base32.encode(aich)}|" else ""
        val link = Links.parse("ed2k://|file|rs45.bin|$size|$md4Hex|$h/|sources,$SOURCE:${server.localPort}|/")!!
        kotlinx.coroutines.runBlocking { e.add(link) }
    }

    private fun hashSet(): ByteArray {
        val b = ByteBuffer.allocate(1 + 16 + 2 + 16 * parts.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0x01).put(md4).putShort(parts.size.toShort())
        parts.forEach { b.put(it) }
        return b.array()
    }

    @Suppress("UNCHECKED_CAST")
    private fun votes(e: Ed2kEngine): Map<String, Map<String, Set<String>>> =
        Ed2kAich::class.java.getDeclaredField("votes").apply { isAccessible = true }.get(e.aich) as Map<String, Map<String, Set<String>>>

    @Test fun aSourceWithFileIdentifiersIsAskedWithExt2() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val e = engine()
        download(e, server)
        val w = accept(server, EmuleWire.MISC2_EXT2)
        val req = MultiPacketExt2().apply { get(ByteBuffer.wrap(w.expect(EMULE, 0xA9).body).order(ByteOrder.LITTLE_ENDIAN)) }
        assertTrue(req.valid)
        assertArrayEquals(md4, req.id.md4.getValue())
        assertEquals(size, req.id.size)
        assertArrayEquals("racine AICH du lien dans notre identifiant", aich, req.id.aich)
        assertTrue("nom demandé avec nos parties (rien encore)", req.nameRequest!!.hasNothing)
        assertTrue("état demandé (plus d'une partie)", req.wantStatus)
        // eMule's answer: its identifier with the root, name, complete status
        w.send(EMULE, 0xB0, ident(md4, size, aich) + byteArrayOf(0x59, 8, 0) + "rs45.bin".toByteArray() + byteArrayOf(0x50, 0, 0))
        val hs = HashSetRequest2().apply { get(ByteBuffer.wrap(w.expect(EMULE, 0xB1).body).order(ByteOrder.LITTLE_ENDIAN)) }
        assertEquals(HashSetRequest2.MD4, hs.options)
        assertEquals(size, hs.id.size)
        w.send(EMULE, 0xB2, ident(md4, size, aich) + hashSet())
        // the part hashes passed the MD4 check: we ask for a slot
        w.expect(EDONKEY, 0x54)
        assertTrue("pas d'anciennes demandes", w.seen.none { it.key in setOf(0xE358, 0xE34F, 0xE351) })
        val roots = votes(e)[md4Hex].orEmpty()
        assertTrue("racine AICH comptée comme un vote : $roots", roots[aich.joinToString("") { "%02x".format(it) }]?.contains(SOURCE) == true)
    }

    @Test fun aWrongHashSet2DropsTheSource() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val e = engine()
        download(e, server, withAich = false)
        val w = accept(server, EmuleWire.MISC2_EXT2)
        assertNull("sans lien h=, aucune racine AICH", MultiPacketExt2().apply { get(ByteBuffer.wrap(w.expect(EMULE, 0xA9).body).order(ByteOrder.LITTLE_ENDIAN)) }.id.aich)
        w.send(EMULE, 0xB0, ident(md4, size) + byteArrayOf(0x59, 1, 0, 0x61, 0x50, 0, 0))
        w.expect(EMULE, 0xB1)
        val bad = hashSet().also { it[20] = (it[20] + 1).toByte() }
        w.send(EMULE, 0xB2, ident(md4, size) + bad)
        val until = System.currentTimeMillis() + 10_000
        while (!w.closed && System.currentTimeMillis() < until) Thread.sleep(100)
        assertTrue("source au jeu de hachages faux fermée", w.closed)
        assertTrue(w.seen.none { it.key == 0xE354 })
    }

    /** Up to the OP_HASHSETREQUEST2 of a source with file identifiers, its OP_HASHSETANSWER2 carrying no hash set (options 0). */
    private fun emptyHashSet2(e: Ed2kEngine, server: ServerSocket): EmuleWire {
        download(e, server, withAich = false)
        val w = accept(server, EmuleWire.MISC2_EXT2)
        w.expect(EMULE, 0xA9)
        w.send(EMULE, 0xB0, ident(md4, size) + byteArrayOf(0x59, 1, 0, 0x61, 0x50, 0, 0))
        w.expect(EMULE, 0xB1)
        w.send(EMULE, 0xB2, ident(md4, size) + byteArrayOf(0x00))
        return w
    }

    @Test fun anEmptyHashSet2FallsBackToTheOldRequest() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val w = emptyHashSet2(engine(), server)
        // eMule keeps the client: we ask once more, the old way, which it still answers
        assertArrayEquals(md4, w.expect(EDONKEY, 0x51).body)
        assertFalse("connexion gardée", w.closed)
        w.send(EDONKEY, 0x52, hashSet().copyOfRange(1, hashSet().size))
        w.expect(EDONKEY, 0x54)
        assertEquals("une seule OP_HASHSETREQUEST2", 1, w.seen.count { it.key == 0xC5B1 })
    }

    @Test fun aWrongHashSetAfterTheFallbackDropsTheSource() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val w = emptyHashSet2(engine(), server)
        w.expect(EDONKEY, 0x51)
        val bad = hashSet().copyOfRange(1, hashSet().size).also { it[19] = (it[19] + 1).toByte() }
        w.send(EDONKEY, 0x52, bad)
        val until = System.currentTimeMillis() + 10_000
        while (!w.closed && System.currentTimeMillis() < until) Thread.sleep(100)
        assertTrue("source au jeu de hachages faux fermée", w.closed)
        assertTrue(w.seen.none { it.key == 0xE354 })
    }

    @Test fun aLegacyAichAnswerInTheMultiPacketIsAVote() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val e = engine()
        download(e, server, withAich = false)
        val w = accept(server, EmuleWire.MISC2_EXT2)
        w.expect(EMULE, 0xA9)
        // as eMule's ProcessAICHFileHash: a 0x9D root inside OP_MULTIPACKETANSWER_EXT2 counts like the identifier's
        w.send(EMULE, 0xB0, ident(md4, size) + byteArrayOf(0x59, 1, 0, 0x61, 0x50, 0, 0, 0x9D.toByte()) + aich)
        w.expect(EMULE, 0xB1)
        val roots = votes(e)[md4Hex].orEmpty()
        assertEquals("un vote, de cette adresse : $roots", setOf(SOURCE), roots.values.flatten().toSet())
        assertTrue(roots[aich.joinToString("") { "%02x".format(it) }]?.contains(SOURCE) == true)
    }

    @Test fun aLegacyAichAnswerOtherThanTheLinksDropsTheSource() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val e = engine()
        download(e, server, withAich = true)
        val w = accept(server, EmuleWire.MISC2_EXT2)
        w.expect(EMULE, 0xA9)
        w.send(EMULE, 0xB0, ident(md4, size) + byteArrayOf(0x50, 0, 0, 0x9D.toByte()) + ByteArray(20) { 1 })
        val until = System.currentTimeMillis() + 10_000
        while (!w.closed && System.currentTimeMillis() < until) Thread.sleep(100)
        assertTrue("autre racine AICH que celle du lien : autre fichier", w.closed)
        assertTrue(w.seen.none { it.key == 0xC5B1 })
        assertTrue(votes(e)[md4Hex].orEmpty().isEmpty())
    }

    @Test fun aSourceWithoutBit13GetsTheOldRequests() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val e = engine()
        download(e, server)
        val w = accept(server, EmuleWire.MISC2_OLD)
        val fr = w.expect(EDONKEY, 0x58)
        assertArrayEquals(md4, fr.body.copyOf(16))
        w.send(EDONKEY, 0x59, md4 + byteArrayOf(8, 0) + "rs45.bin".toByteArray())
        w.expect(EDONKEY, 0x4F)
        w.send(EDONKEY, 0x50, md4 + byteArrayOf(0, 0))
        w.expect(EDONKEY, 0x51)
        w.send(EDONKEY, 0x52, hashSet().copyOfRange(1, hashSet().size))
        w.expect(EDONKEY, 0x54)
        assertTrue("rien de RS-45", w.seen.none { it.proto == EMULE && it.op in setOf(0xA9, 0xB1) })
    }

    @Test fun theSettingOffKeepsTheOldRequests() {
        val server = ServerSocket().apply { bind(InetSocketAddress(SOURCE, 0)) }.also { closers += it }
        val e = engine()
        session(e).settings.fileIdentifiers = false
        download(e, server)
        val w = accept(server, EmuleWire.MISC2_EXT2)
        w.expect(EDONKEY, 0x58)
        assertTrue(w.seen.none { it.proto == EMULE && it.op == 0xA9 })
        val hello = EmuleWire.helloTags(w.seen.first { it.key == 0xE301 }.body, answer = false)
        assertEquals("bit 13 non annoncé", 0L, (hello[0xFE]!! shr 13) and 1)
    }

    private companion object {
        val SOURCE: String = System.getProperty("vf.a", "10.77.0.1")
        val US: String = System.getProperty("vf.c", "10.77.0.4")
    }
}
