package fr.lillite.partage.ed2k

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveRecoveryTest {
    private val dir = Files.createTempDirectory("arch").toFile()

    /**
     * Ten random entries of 200 KiB, entry i at about i x 200 KiB; even ones stored, odd ones
     * deflated with the sizes after the data (bit 3), as ZipOutputStream writes them.
     */
    private fun build(): Pair<File, Map<String, ByteArray>> {
        val rnd = Random(7)
        val content = (0 until 10).associate { i ->
            "dossier/fichier-$i.bin" to rnd.nextBytes(200 * 1024)
        }
        val f = File(dir, "a.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            for ((i, pair) in content.entries.withIndex()) {
                val (name, data) = pair
                val e = ZipEntry(name)
                if (i % 2 == 0) {
                    e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    e.crc = java.util.zip.CRC32().apply { update(data) }.value
                }
                z.putNextEntry(e); z.write(data); z.closeEntry()
            }
        }
        return f to content
    }

    @Test
    fun recoversEntriesOutsideTheHole() {
        val (f, content) = build()
        val size = f.length()
        val holeFrom = 650L * 1024; val holeTo = 750L * 1024 // inside entry 3
        // an unfinished download: the hole is zeroes, the directory at the end is missing
        RandomAccessFile(f, "rw").use { r ->
            r.seek(holeFrom); r.write(ByteArray((holeTo - holeFrom).toInt()))
        }
        val have = { a: Long, b: Long -> b <= size - 300 && (b <= holeFrom || a >= holeTo) }
        val out = File(dir, "out.zip")
        val r = ArchiveRecovery.recoverZip(f, size, have, out)
        assertEquals("récupérés : ${r.names}", 9, r.recovered)
        ZipFile(out).use { z ->
            for (e in z.entries()) {
                assertTrue(e.name, z.getInputStream(e).readBytes().contentEquals(content.getValue(e.name)))
            }
        }
        assertTrue("dossier/fichier-3.bin" !in r.names)
    }

    @Test
    fun nothingWhenOnlyHoles() {
        val (f, _) = build()
        val r = ArchiveRecovery.recoverZip(f, f.length(), { _, _ -> false }, File(dir, "vide.zip"))
        assertEquals(0, r.recovered)
        assertNull(r.output)
    }
}
