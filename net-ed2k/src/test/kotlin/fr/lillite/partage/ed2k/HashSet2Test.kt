package fr.lillite.partage.ed2k

import org.dkf.jed2k.Session
import org.dkf.jed2k.hash.MD4
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.client.FileIdentifier
import org.dkf.jed2k.protocol.client.HashSetAnswer2
import org.dkf.jed2k.protocol.client.HashSetRequest2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/** RS-45: OP_HASHSETREQUEST2 / OP_HASHSETANSWER2 and the counts eMule expects in them. */
class HashSet2Test {
    private val part = Ed2kHasher.PART_SIZE

    /** Hashes of a file of [size] bytes: random data, or zeros (sparse, fast) for the large ones. */
    private fun hashes(size: Long, random: Boolean = true): FileHashes {
        val f = Files.createTempFile("hs2", ".bin").toFile()
        try {
            RandomAccessFile(f, "rw").use { raf ->
                if (random) {
                    val rnd = java.util.Random(size)
                    val buf = ByteArray(1 shl 20)
                    var left = size
                    while (left > 0) {
                        rnd.nextBytes(buf)
                        val n = minOf(left, buf.size.toLong()).toInt()
                        raf.write(buf, 0, n)
                        left -= n
                    }
                } else {
                    raf.setLength(size)
                }
            }
            return RandomAccessFile(f, "r").use { Ed2kHasher.hash(it.channel, size) }
        } finally { f.delete() }
    }

    private fun md4Of(parts: List<ByteArray>): ByteArray = MD4().apply { parts.forEach { update(it) } }.digest()

    @Test fun md4PartCountsLikeEmule() {
        // eMule's GetTheoreticalMD4PartHashCount: size / PART + 1 from one part on, 0 below
        assertTrue("moins d'une partie : pas de jeu MD4", hashes(part - 1).parts.isEmpty())
        val one = hashes(part)
        assertEquals(2, one.parts.size)
        assertArrayEquals("dernière partie vide", Hash.TERMINAL.getValue(), one.parts.last())
        assertArrayEquals(one.md4, md4Of(one.parts))
        val three = hashes(2 * part + 5)
        assertEquals(3, three.parts.size)
        assertArrayEquals(three.md4, md4Of(three.parts))
        val eight = hashes(8 * part, random = false)
        assertEquals(9, eight.parts.size)
        assertArrayEquals(Hash.TERMINAL.getValue(), eight.parts.last())
        assertArrayEquals(eight.md4, md4Of(eight.parts))
    }

    @Test fun aichPartHashesRebuildTheRoot() {
        val three = hashes(2 * part + 5)
        val p3 = Aich.partHashes(three.size, three.blocks)
        assertEquals(3, p3.size)
        assertArrayEquals(three.aich, Aich.rootFromParts(three.size, p3))
        // eMule's GetTheoreticalAICHPartHashCount: ceil(size / PART), not the ed2k count
        val eight = hashes(8 * part, random = false)
        val p8 = Aich.partHashes(eight.size, eight.blocks)
        assertEquals(8, p8.size)
        assertArrayEquals(eight.aich, Aich.rootFromParts(eight.size, p8))
        // a part's hash is its subtree: the root of a one-part file of the same data
        val first = three.blocks.take(Aich.blockCount(part))
        assertArrayEquals(Aich.root(part, first), p3[0])
        // a wrong part hash gives another root, a wrong count none
        val bad = p3.toMutableList().also { it[1] = ByteArray(20) }
        assertFalse(three.aich.contentEquals(Aich.rootFromParts(three.size, bad)))
        assertNull(Aich.rootFromParts(three.size, p3.take(2)))
        // one part or less: no AICH part hashes at all
        assertTrue(Aich.partHashes(part, hashes(part).blocks).isEmpty())
    }

    @Test fun partialShareGetsTheEmptyLastPartBack() {
        val h = List(8) { Hash.random(false) }
        val eight = Session.ed2kPartHashes(8 * part, h)
        assertEquals(9, eight.size)
        assertEquals(Hash.TERMINAL, eight.last())
        assertEquals(h, eight.take(8))
        assertEquals("déjà au compte d'eMule", 9, Session.ed2kPartHashes(8 * part, eight).size)
        assertEquals(2, Session.ed2kPartHashes(part, h.take(1)).size)
        assertEquals("pas un multiple exact", 3, Session.ed2kPartHashes(2 * part + 5, h.take(3)).size)
        assertEquals("une seule partie", 1, Session.ed2kPartHashes(part - 1, h.take(1)).size)
    }

    private fun bytesOf(s: org.dkf.jed2k.protocol.Serializable): ByteArray {
        val b = ByteBuffer.allocate(s.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        s.put(b)
        assertEquals("bytesCount exact", 0, b.remaining())
        return b.array()
    }

    private fun le(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    @Test fun answerLayoutLikeEmule() {
        val size = 8 * part
        val md4 = Hash.random(false)
        val root = ByteArray(20) { it.toByte() }
        val md4Parts = List(9) { Hash.random(false) }
        val aichParts = List(8) { i -> ByteArray(20) { (i * 20 + it).toByte() } }
        val b = bytesOf(HashSetAnswer2(FileIdentifier(md4, size, root), md4, md4Parts, root, aichParts))
        // identifier 45, options, MD4 16 + 2 + 9 x 16, AICH 20 + 2 + 8 x 20
        assertEquals(45 + 1 + 18 + 144 + 22 + 160, b.size)
        assertEquals(0x07, b[0].toInt())
        assertEquals(0x03, b[45].toInt())
        assertArrayEquals(md4.getValue(), b.copyOfRange(46, 62))
        assertEquals(9, le(b, 62))
        assertArrayEquals(root, b.copyOfRange(64 + 144, 64 + 144 + 20))
        assertEquals(8, le(b, 64 + 144 + 20))
        val back = HashSetAnswer2().apply { get(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)) }
        assertEquals(size, back.id.size)
        assertEquals(md4Parts, back.md4Parts)
        assertEquals(md4, back.md4Root)
        assertArrayEquals(root, back.aichRoot)
        assertEquals(8, back.aichParts!!.size)
        aichParts.indices.forEach { assertArrayEquals(aichParts[it], back.aichParts!![it]) }
    }

    @Test fun emptyAnswerIsValid() {
        val md4 = Hash.random(false)
        val b = bytesOf(HashSetAnswer2(FileIdentifier(md4, 1000, null), md4, null, null, null))
        assertEquals(26, b.size)
        assertEquals(0, b[25].toInt())
        val back = HashSetAnswer2().apply { get(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)) }
        assertNull(back.md4Parts)
        assertNull(back.aichParts)
        // an AICH set without root is not written
        assertEquals(0, HashSetAnswer2(FileIdentifier(md4, 1000, null), md4, null, null, listOf(ByteArray(20))).options)
    }

    @Test fun requestLayoutAndUnreadableIdentifier() {
        val md4 = Hash.random(false)
        val b = bytesOf(HashSetRequest2(FileIdentifier(md4, 0x1_2345_6789L, null), HashSetRequest2.MD4 or HashSetRequest2.AICH))
        assertEquals(26, b.size)
        assertEquals(0x03, b[25].toInt())
        val r = HashSetRequest2().apply { get(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)) }
        assertTrue(r.valid)
        assertEquals(0x1_2345_6789L, r.id.size)
        assertEquals(3, r.options)
        // mandatory option unknown: kept invalid, no exception (the connection is not dropped)
        val bad = b.copyOf().also { it[0] = 0x0B }
        assertFalse(HashSetRequest2().apply { get(ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN)) }.valid)
    }
}
