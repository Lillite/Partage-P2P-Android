package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** LF-16: matching a candidate's files against a finished torrent, the size filter and the kept list. */
class CrossSeedTest {
    private val owned = listOf(
        SeedEntry("Mon.Film.2024/Mon.Film.2024.mkv", 1_000_000),
        null,
        SeedEntry("Mon.Film.2024/Mon.Film.2024.nfo", 2_000),
        SeedEntry("Mon.Film.2024/Sample/sample.mkv", 50_000),
    )

    @Test fun everyFileFindsItsPartnerBySizeAndCloseName() {
        val cand = listOf(SeedEntry("Mon Film 2024 [VF]/Mon Film 2024.mkv", 1_000_000), SeedEntry("Mon Film 2024 [VF]/Mon Film 2024.nfo", 2_000))
        assertEquals(mapOf(0 to 0, 1 to 2), CrossSeed.match(owned, cand))
        // a single-file torrent of the film alone
        assertEquals(mapOf(0 to 0), CrossSeed.match(owned, listOf(SeedEntry("mon_film_2024.MKV", 1_000_000))))
        // padding files are left out on both sides
        assertEquals(mapOf(1 to 3), CrossSeed.match(owned, listOf(null, SeedEntry("x/sample.mkv", 50_000))))
    }

    @Test fun aSizeOffByOneByteAnotherExtensionOrAFarNameIsRefused() {
        assertNull(CrossSeed.match(owned, listOf(SeedEntry("Mon.Film.2024.mkv", 1_000_001))))
        assertNull(CrossSeed.match(owned, listOf(SeedEntry("Mon.Film.2024.mp4", 1_000_000))))
        assertNull(CrossSeed.match(owned, listOf(SeedEntry("Autre.Chose.Entiere.mkv", 1_000_000))))
        // one file without a partner refuses the whole candidate (a cross-seed never downloads)
        assertNull(CrossSeed.match(owned, listOf(SeedEntry("Mon.Film.2024.mkv", 1_000_000), SeedEntry("bonus.mkv", 7))))
        assertNull(CrossSeed.match(owned, emptyList()))
    }

    @Test fun eachFileServesOnceAndTheBestNameWins() {
        val twins = listOf(SeedEntry("d/Episode 1.mkv", 100), SeedEntry("d/Episode 2.mkv", 100))
        assertEquals(mapOf(0 to 1, 1 to 0), CrossSeed.match(twins, listOf(SeedEntry("e/Episode.2.mkv", 100), SeedEntry("e/Episode.1.mkv", 100))))
        assertNull(CrossSeed.match(twins.take(1), listOf(SeedEntry("Episode 1.mkv", 100), SeedEntry("Episode 1 copie.mkv", 100))))
    }

    @Test fun queryAndSizeFilter() {
        assertEquals("Mon Film 2024 1080p", CrossSeed.query("Mon.Film.2024.1080p.mkv"))
        assertEquals("Un dossier", CrossSeed.query("Un_dossier"))
        // a folder ending with a year or a part number keeps it: neither is a file type
        assertEquals("Mon Film 2024", CrossSeed.query("Mon.Film.2024"))
        assertEquals("archive 7z 001", CrossSeed.query("archive.7z.001"))
        // the files still match by their whole extension: two parts of one archive never pair
        assertFalse(CrossSeed.close("Film/archive.7z.001", "Film/archive.7z.002"))
        assertTrue(CrossSeed.close("Film/archive.7z.001", "Autre/archive.7z.001"))
        assertTrue(CrossSeed.sizeFits(1_400_000_000, 1_398_000_000))
        assertFalse(CrossSeed.sizeFits(1_500_000_000, 1_398_000_000))
        assertFalse(CrossSeed.sizeFits(0, 10))
    }

    @Test fun theListAndTheTorrentsAreKeptAcrossARestart() {
        val dir = Files.createTempDirectory("cross").toFile()
        try {
            var now = 1_000L
            val a = CrossSeedStore(dir) { now }
            assertEquals(0L, a.searchedAt("o"))
            a.searched("o")
            a.put(CrossSeedProposal("c1", "o", "Nom", "Indexeur", 10), byteArrayOf('d'.code.toByte(), 'e'.code.toByte()))
            now = 2_000L
            val b = CrossSeedStore(dir) { now }
            assertEquals(1_000L, b.searchedAt("o"))
            assertTrue(b.known("c1"))
            assertEquals(CrossSeedState.PROPOSED, b.proposals.value.single().state)
            assertEquals(2, b.torrent("c1")!!.size)
            b.state("c1", CrossSeedState.IGNORED)
            assertNull(b.torrent("c1"))
            assertEquals(CrossSeedState.IGNORED, CrossSeedStore(dir).proposals.value.single().state)
        } finally {
            dir.deleteTree()
        }
    }
}
