package fr.lillite.partage.bittorrent.importer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** LF-5: the exported .zip reads back as the same folder; an archive cannot climb out nor fill the memory. */
class ZipImportFolderTest {
    @Test fun anExportReadsBackAndHostileNamesAreLeftOut() {
        val out = ByteArrayOutputStream()
        ZipImportFolder.write(mapOf("a.torrent" to byteArrayOf(1), "a.fastresume" to byteArrayOf(2), "queue" to byteArrayOf(3)), out)
        val f = ZipImportFolder.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(listOf("a.fastresume", "a.torrent", "queue"), f.list())
        assertArrayEquals(byteArrayOf(2), f.read("a.fastresume", 10))
        assertNull(f.read("a.fastresume", 0))

        val bad = ByteArrayOutputStream()
        ZipOutputStream(bad).use { z ->
            listOf("../evil", "/abs", "ok/x.torrent", "ok/y.torrent").forEach { n ->
                z.putNextEntry(ZipEntry(n))
                z.write(1)
                z.closeEntry()
            }
        }
        val g = ZipImportFolder.read(ByteArrayInputStream(bad.toByteArray()))
        assertEquals(listOf("x.torrent", "y.torrent"), g.list())
        assertTrue(g.list("..").isEmpty())
    }
}
