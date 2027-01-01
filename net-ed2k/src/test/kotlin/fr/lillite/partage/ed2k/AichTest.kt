package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AichTest {
    private val part = Ed2kHasher.PART_SIZE
    private val block = Ed2kHasher.EMBLOCK_SIZE

    private fun hashes(size: Long, seed: Long): FileHashes {
        val f = Files.createTempFile("aich", ".bin").toFile()
        try {
            val rnd = java.util.Random(seed)
            RandomAccessFile(f, "rw").use { raf ->
                val buf = ByteArray(1 shl 20)
                var left = size
                while (left > 0) { rnd.nextBytes(buf); val n = minOf(left, buf.size.toLong()).toInt(); raf.write(buf, 0, n); left -= n }
            }
            return RandomAccessFile(f, "r").use { Ed2kHasher.hash(it.channel, size) }
        } finally { f.delete() }
    }

    /** Recovery data of every part checks out against the root and gives back the part's blocks. */
    @Test fun recoveryDataRoundTrip() {
        for (size in listOf(3 * block + 7, part, part + 2 * block, 2 * part + 5 * block + 11, 3 * part)) {
            val h = hashes(size, size)
            assertEquals("blocs de $size", Aich.blockCount(size), h.blocks.size)
            assertArrayEquals("racine de $size", h.aich, Aich.root(size, h.blocks))
            for (p in 0 until Aich.partCount(size)) {
                val partSize = minOf(part, size - p * part)
                val data = Aich.recoveryData(size, h.blocks, p)
                if (partSize <= block) { assertNull(data); continue }
                assertNotNull("données de la partie $p ($size)", data)
                val leaves = Aich.verifyRecovery(size, h.aich, p, ByteBuffer.wrap(data!!))
                assertNotNull("vérification de la partie $p ($size)", leaves)
                val first = Aich.blockIndex(p * part)
                assertEquals(h.blocks.subList(first, first + leaves!!.size).map { it.toList() }, leaves.map { it.toList() })
                // One flipped bit anywhere and the data is refused.
                val bad = data.clone().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
                assertNull(Aich.verifyRecovery(size, h.aich, p, ByteBuffer.wrap(bad)))
                // Another root: refused.
                assertNull(Aich.verifyRecovery(size, ByteArray(20), p, ByteBuffer.wrap(data)))
            }
        }
    }

    /** Count of hashes per part as eMule computes it: (depth - 1) + blocks of the part. */
    @Test fun recoveryDataSizeMatchesEmule() {
        val size = 2 * part + 5 * block + 11
        val h = hashes(size, 1)
        val d = ByteBuffer.wrap(Aich.recoveryData(size, h.blocks, 0)!!).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val n = d.short.toInt()
        // Root splits into [part0+part1 | part2]; [part0 | part1]: two siblings, then 53 blocks.
        assertEquals(2 + 53, n)
        assertEquals(4 + n * 22, d.capacity())
    }

    @Test fun storeKeepsBlocks() {
        val dir = Files.createTempDirectory("aichstore").toFile()
        try {
            val size = part + 3 * block
            val h = hashes(size, 9)
            val s = AichStore(dir)
            s.save(h.md4Hex, h.blocks)
            assertEquals(h.blocks.map { it.toList() }, s.load(h.md4Hex, size)!!.map { it.toList() })
            assertNull(s.load(h.md4Hex, size + block)) // wrong size: ignored
            s.retain(emptySet())
            assertNull(s.load(h.md4Hex, size))
        } finally { dir.deleteTree() }
    }
}
