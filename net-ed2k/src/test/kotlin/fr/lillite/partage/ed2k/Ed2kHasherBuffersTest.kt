package fr.lillite.partage.ed2k

import org.dkf.jed2k.hash.MD4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** PF-D8: the read buffers of the eD2k hash are reused, the hashes stay the same. */
class Ed2kHasherBuffersTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun hashOf(f: java.io.File) = FileChannel.open(f.toPath()).use { Ed2kHasher.hash(it, f.length()) }

    /** Hashing 200 small files allocates a few MB, not one 180 KiB buffer per file (36 MB before). */
    @Test fun smallFilesReuseTheBuffer() {
        val files = (0 until 200).map { i -> tmp.newFile("f$i").apply { writeBytes(Random(i).nextBytes(50_000 + i)) } }
        files.forEach { hashOf(it) } // warm-up
        val mx = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = mx.getThreadAllocatedBytes(Thread.currentThread().id)
        files.forEach { hashOf(it) }
        val allocated = mx.getThreadAllocatedBytes(Thread.currentThread().id) - before
        assertTrue("alloué : ${allocated / 1024} Kio", allocated < 8L * 1024 * 1024)
    }

    /** A reused buffer never leaks bytes of the previous file into the next hash. */
    @Test fun reusedBufferGivesTheSameHashes() {
        val big = tmp.newFile("big").apply { writeBytes(Random(1).nextBytes(10_000_000)) }
        val small = tmp.newFile("small").apply { writeBytes(Random(2).nextBytes(1_000)) }
        val bytes = small.readBytes()
        // Computed without the hasher: one part, so the eD2k hash is the MD4 of the data, and one
        // 180 KiB block, so the AICH root is the SHA-1 of the data.
        val md4 = MD4().apply { update(bytes) }.digest()
        val sha1 = java.security.MessageDigest.getInstance("SHA-1").digest(bytes)
        hashOf(big) // leaves a buffer full of other bytes in the pool
        val after = hashOf(small)
        assertArrayEquals(md4, after.md4)
        assertArrayEquals(sha1, after.aich)
    }

    /** Parallel hashes all succeed, and at most two buffers stay kept afterwards. */
    @Test fun parallelHashesKeepAtMostTwoBuffers() {
        val f = tmp.newFile("p").apply { writeBytes(Random(3).nextBytes(400_000)) }
        val expected = hashOf(f).md4
        val pool = Executors.newFixedThreadPool(8)
        val results = (0 until 32).map { pool.submit<ByteArray> { hashOf(f).md4 } }
        results.forEach { assertArrayEquals(expected, it.get(30, TimeUnit.SECONDS)) }
        pool.shutdown()
        assertTrue("tampons gardés : ${Ed2kHasher.pooledBuffers}", Ed2kHasher.pooledBuffers in 1..2)
    }
}
