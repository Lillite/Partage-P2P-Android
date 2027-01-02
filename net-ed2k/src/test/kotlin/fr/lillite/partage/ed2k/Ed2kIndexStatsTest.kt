package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.index.Ed2kStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-145: what the eMule index on disk holds, for its page and the diagnostic. */
class Ed2kIndexStatsTest {
    private fun hit(name: String, n: Int) = "%032x".format(n).let { md4 ->
        SearchHit(title = name, size = 1_000, link = "ed2k://|file|x|1000|$md4|/", network = NetworkId.ED2K, origin = "t", id = ContentId.Ed2kHash(md4))
    }

    @Test fun rs145FilesPerOriginPerHourAndTheBytesTaken() {
        val idx = Ed2kIndex(File(Files.createTempDirectory("rs145").toFile(), "index-emule.tsv"))
        (1..5).forEach { idx.harvested(hit("Kad $it.mkv", it), Ed2kStore.Origin.KAD) }
        (6..8).forEach { idx.harvested(hit("Serveur $it.mkv", it), Ed2kStore.Origin.SERVER) }
        // seen by Kad then by a server: one file, counted for both ways
        idx.harvested(hit("Serveur 1.mkv", 1), Ed2kStore.Origin.SERVER)
        idx.add(listOf(hit("Ma recherche.avi", 9)))
        val now = System.currentTimeMillis()
        val s = idx.stats(now)!!
        assertEquals(9, s.files)
        assertEquals(5, s.byOrigin[Ed2kStore.Origin.KAD])
        assertEquals(4, s.byOrigin[Ed2kStore.Origin.SERVER])
        assertEquals(1, s.byOrigin[Ed2kStore.Origin.USER])
        assertEquals(0, s.byOrigin[Ed2kStore.Origin.PUBLISHED])
        // everything came in the last hour
        assertEquals(9, s.lastHour)
        assertEquals(9, s.lastDay)
        assertEquals(4, s.perHour[0][Ed2kStore.Origin.SERVER])
        assertEquals(Ed2kStore.HOURS, s.hourTotals.size)
        assertTrue(s.bytes > 0)
        assertTrue(s.capacity > 0)
        // two hours later: all in the hour 2 to 3, none in the last hour
        val two = idx.stats(now + 2 * 3_600_000L + 1)!!
        assertEquals(9, two.hourTotals[2])
        assertEquals(0, two.lastHour)
        assertEquals(9, two.lastDay)
        // the clock set back an hour: the files dated after it are in no hour
        assertEquals(0, idx.stats(now - 3_600_000L)!!.lastDay)
        // a day later, nothing in the last 24 hours, every file still there
        val later = idx.stats(now + 25 * 3_600_000L)!!
        assertEquals(0, later.lastDay)
        assertEquals(9, later.files)
    }

    @Test fun rs145NoFiguresForTheIndexOffOrInMemory() {
        val dir = Files.createTempDirectory("rs145").toFile()
        assertNull(Ed2kIndex(File(dir, "a.tsv")).apply { enabled = false }.stats())
        assertNull(Ed2kIndex(File(dir, "b.tsv"), inMemory = true).stats())
    }
}
