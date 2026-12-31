package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.index.Ed2kStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-137, RS-138: the local eMule index on disk, the old text file taken in, the harvest kept. */
class Ed2kIndexDiskTest {
    private fun md4(i: Int) = "%032x".format(i)

    private fun hit(name: String, md4: String, sources: Int = 1, complete: Int = 0) = SearchHit(
        title = name, size = 1_000, link = "ed2k://|file|x|1000|$md4|/", network = NetworkId.KAD, origin = "t",
        id = ContentId.Ed2kHash(md4), sources = sources, completeSources = complete,
    )

    private fun dir() = Files.createTempDirectory("rs137").toFile()

    @Test fun rs137TheOldTextFileIsTakenInWholeAndKeptAside() {
        val d = dir()
        val tsv = File(d, "index-emule.tsv")

        // the old index's own lines, a file seen twice (its latest line wins)
        fun line(vararg f: Any) = f.joinToString(9.toChar().toString()) + 10.toChar()
        tsv.writeText(
            (1..3000).joinToString("") { line(md4(it), 1000 + it, it, 0, 1_700_000_000_000 + it, "Vieux fichier $it.avi") } +
                line(md4(5), 1005, 99, 7, 1_800_000_000_000, "Vieux fichier 5 renommé.avi"),
        )
        val idx = Ed2kIndex(tsv)
        assertTrue(idx.onDisk)
        assertEquals(3000, idx.size)
        val five = idx.search("renomme").single()
        assertEquals(md4(5), five.md4)
        assertEquals(99, five.sources)
        assertEquals(7, five.complete)
        assertFalse(tsv.exists())
        assertTrue(File(d, "index-emule.tsv.repris").isFile)
        // read once only: a new start does not take it twice, and finds the same
        assertEquals(3000, Ed2kIndex(tsv).size)
    }

    @Test fun rs137SearchStillFindsAWordInsideANameAndShortTerms() {
        val idx = Ed2kIndex(File(dir(), "index-emule.tsv"))
        idx.add(listOf(hit("Batman.Begins.2005.mkv", md4(1), 3), hit("Superman (1978) VF.avi", md4(2), 9), hit("Été indien.mp3", md4(3))))
        // inside a word, as the old index (every term contained in the name)
        assertEquals(listOf(md4(2), md4(1)), idx.search("man").map { it.md4 })
        assertEquals(listOf(md4(2)), idx.search("superman vf").map { it.md4 })
        assertEquals(listOf(md4(3)), idx.search("ETE").map { it.md4 })
        assertEquals(listOf(md4(1)), idx.search("begins 2005").map { it.md4 })
        // « % » and « _ » are letters to find, never wildcards
        assertTrue(idx.search("100%").isEmpty())
        // pages
        assertEquals(listOf(md4(1)), idx.search("man", limit = 1, offset = 1).map { it.md4 })
    }

    @Test fun rs138TheHarvestIsKeptWithTheWayItCameAndNeverFeedsTheWords() {
        val idx = Ed2kIndex(File(dir(), "index-emule.tsv"))
        idx.add(listOf(hit("Documentaire nature sauvage.mkv", md4(1))))
        idx.harvested(hit("Concert orchestre symphonique.flac", md4(2)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Concert orchestre symphonique.flac", md4(2)), Ed2kStore.Origin.KAD)
        idx.harvested(hit("Documentaire nature sauvage.mkv", md4(1)), Ed2kStore.Origin.PUBLISHED)
        // queued only, written by flush
        assertEquals(1, idx.size)
        assertEquals(1, idx.flush())
        assertEquals(2, idx.size)
        assertEquals(listOf(md4(2)), idx.search("orchestre").map { it.md4 })
        val by = idx.countsByOrigin()
        assertEquals(1, by[Ed2kStore.Origin.USER])
        assertEquals(1, by[Ed2kStore.Origin.SERVER])
        assertEquals(1, by[Ed2kStore.Origin.KAD])
        assertEquals(1, by[Ed2kStore.Origin.PUBLISHED])
        // the harvest's words come from what the user's searches brought only
        val words = idx.frequentWords()
        assertTrue(words.toString(), "documentaire" in words)
        assertFalse(words.toString(), "orchestre" in words)
        // off: nothing more is kept
        idx.enabled = false
        idx.harvested(hit("Ignoré.avi", md4(3)), Ed2kStore.Origin.SERVER)
        assertEquals(0, idx.flush())
    }

    @Test fun rs137PastItsCapacityTheUsersFilesAndTheBestSourcedStay() {
        val idx = Ed2kIndex(File(dir(), "index-emule.tsv"), capacity = { 100 })
        idx.add((1..20).map { hit("Cherché par moi $it", md4(it)) })
        (100..400).forEach { i -> idx.harvested(hit("Moisson $i", md4(i), sources = if (i % 50 == 0) 500 else 1, complete = 0), Ed2kStore.Origin.SERVER) }
        idx.flush()
        assertTrue("${idx.size}", idx.size in 90..100)
        // every file the user's searches brought is kept, and the well sourced harvest too
        assertEquals(20, idx.search("cherche par moi", limit = 100).size)
        assertEquals((100..400).filter { it % 50 == 0 }.map { md4(it) }.toSet(), idx.search("moisson", limit = 200).filter { it.sources == 500 }.map { it.md4 }.toSet())
    }
}
