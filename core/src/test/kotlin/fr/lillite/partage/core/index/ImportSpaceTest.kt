package fr.lillite.partage.core.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-99: the room an import leaves, its estimate, its count of bytes and where it resumes. */
class ImportSpaceTest {
    private val gb = 1L shl 30

    @Test fun rs99TheFloorIsOneGigabyteOrFivePercentWhicheverIsBigger() {
        assertEquals(gb, ImportSpace({ 0 }, { 10 * gb }).floor)
        assertEquals(256 * gb / 100 * 5, ImportSpace({ 0 }, { 256 * gb }).floor)
        // the threshold is a setting
        assertEquals(256 * gb / 100 * 10, ImportSpace({ 0 }, { 256 * gb }, percent = 10).floor)
        assertEquals(3 * gb, ImportSpace({ 0 }, { 10 * gb }, minFree = 3 * gb).floor)
    }

    @Test fun rs99ShortOnlyBelowTheFloorAndNeverWhenTheSpaceCannotBeRead() {
        assertFalse(ImportSpace({ 2 * gb }, { 10 * gb }).short())
        assertTrue(ImportSpace({ gb - 1 }, { 10 * gb }).short())
        assertTrue("avec ce qui reste à écrire", ImportSpace({ 2 * gb }, { 10 * gb }).short(extra = gb + 1))
        assertFalse(ImportSpace({ error("illisible") }, { 10 * gb }).short())
    }

    @Test fun rs99TheEstimateScalesWhatTheFirstRowsTook() {
        val space = ImportSpace({ 20 * gb }, { 100 * gb })
        assertNull("trop peu lu", space.estimate(10, 1_000, 1_000_000))
        val e = space.estimate(2_000, 100_000, 100_000_000)!!
        assertEquals(2_000_000, e.torrents)
        assertEquals(2_000_000 * ImportSpace.BYTES_PER_TORRENT, e.bytes)
        assertTrue(e.fits)
        assertFalse("ne tient pas", ImportSpace({ 6 * gb }, { 100 * gb }).estimate(2_000, 1_000, 10_000_000)!!.fits)
    }

    @Test fun rs99CountingStreamCountsEveryByteOnce() {
        val c = CountingInputStream(ByteArray(10_000) { it.toByte() }.inputStream())
        c.read()
        c.read(ByteArray(999))
        c.skip(1_000)
        c.readBytes()
        assertEquals(10_000, c.count)
        assertFalse(c.markSupported())
    }

    @Test fun rs99AResumeBelongsToItsFileAndKeepsAMargin() {
        val dir = Files.createTempDirectory("reprise").toFile()
        try {
            val r = ImportResume(File(dir, "r.txt"))
            val key = ImportResume.keyOf("liste.csv", 123, 456)
            assertEquals(0, r.skipFor(key))
            r.save(key, 50_000)
            assertEquals(50_000 - ImportResume.MARGIN, r.skipFor(key))
            assertEquals("autre fichier", 0, r.skipFor(ImportResume.keyOf("liste.csv", 124, 456)))
            r.save(key, 5)
            assertEquals("jamais négatif", 0, r.skipFor(key))
            r.clear()
            assertEquals(0, r.skipFor(key))
            // a broken file is no resume
            File(dir, "r.txt").writeText("$key\nabc\n")
            assertEquals(0, r.skipFor(key))
        } finally {
            dir.deleteRecursively()
        }
    }
}
