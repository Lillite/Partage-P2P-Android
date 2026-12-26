package fr.lillite.partage.core.files

import fr.lillite.partage.core.readInto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class FingerprintTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sha256(vararg b: ByteArray) = MessageDigest.getInstance("SHA-256").run { b.forEach { update(it) }; digest() }

    @Test fun knownDigests() {
        val f = tmp.newFile("abc.txt").apply { writeText("abc") }
        val r = Fingerprint.of(f)
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", r.sha1)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", r.sha256)
        // One block: the root is the block's hash.
        assertEquals(r.sha256, r.btV2Root)
        assertEquals("SHA-1", Fingerprint.matches("A9993E364706816ABA3E25717850C26C9CD0D89D", r, null))
        assertEquals("SHA-256", Fingerprint.matches("sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", r, null))
        assertEquals("eD2k", Fingerprint.matches("ABCDEF", r, "abcdef"))
        assertNull(Fingerprint.matches("1234", r, null))
    }

    @Test fun merkleRootOfThreeBlocksIsPaddedWithZeros() {
        val blocks = List(3) { i -> ByteArray(16 * 1024) { i.toByte() } }
        val data = blocks.reduce { a, b -> a + b } + ByteArray(10) { 9 }
        val f = tmp.newFile("x.bin").apply { writeBytes(data) }
        val h = blocks.map { sha256(it) } + listOf(sha256(ByteArray(10) { 9 }))
        val expected = sha256(sha256(h[0], h[1]), sha256(h[2], h[3]))
        assertEquals(Fingerprint.hex(expected), Fingerprint.of(f).btV2Root)
        val three = sha256(sha256(h[0], h[1]), sha256(h[2], ByteArray(32)))
        assertEquals(Fingerprint.hex(three), Fingerprint.hex(Fingerprint.merkleRoot(h.take(3))))
    }

    @Test fun emptyFile() {
        val r = Fingerprint.of(tmp.newFile("vide"))
        assertEquals(0L, r.size)
        assertNull(r.btV2Root)
    }

    /** A document provider may give a few bytes per read: the 16 KiB blocks stay whole. */
    @Test fun shortReadsGiveTheSameFingerprints() {
        val data = ByteArray(50_000) { (it * 7).toByte() }
        val slow = object : java.io.InputStream() {
            private val inner = data.inputStream()
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 1_000))
        }
        assertEquals(Fingerprint.of(data.inputStream()), Fingerprint.of(slow))
        val buf = ByteArray(8)
        assertEquals(3, byteArrayOf(1, 2, 3).inputStream().readInto(buf))
        assertEquals(0, ByteArray(0).inputStream().readInto(buf))
    }
}
