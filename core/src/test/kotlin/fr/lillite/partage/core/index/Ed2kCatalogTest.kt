package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-105: the eMule catalogue: imported, found offline, merged by MD4, removed list by list. */
class Ed2kCatalogTest {
    private lateinit var dir: File
    private lateinit var catalog: Ed2kCatalog

    private fun md4(i: Int) = "%032x".format(i)

    @Before fun open() {
        dir = Files.createTempDirectory("catalogue-emule").toFile()
        catalog = Ed2kCatalog.open(File(dir, "c.db")) ?: error("SQLite intégré introuvable")
    }

    @After fun close() {
        runCatching { catalog.close() }
        dir.deleteTree()
    }

    @Test fun rs105ImportedFilesAreFoundByTheirWordsEvenWithAccents() {
        val r = catalog.importAll(
            "Mes liens.txt",
            sequenceOf(
                Ed2kCatalogEntry(md4(1), "Vacances à la plage.avi", 700_000_000),
                Ed2kCatalogEntry(md4(2), "Concert Été 2003.mp3", 9_000_000),
                Ed2kCatalogEntry(md4(3), "Documentaire nature.mkv", 1_400_000_000),
            ),
        )
        assertEquals(3, r.added)
        assertEquals(3, catalog.count)
        assertEquals(listOf(md4(1)), catalog.search("plage", 10).map { it.md4 })
        assertEquals(listOf(md4(2)), catalog.search("ete", 10).map { it.md4 })
        // eMule's words: a word left out
        assertEquals(setOf(md4(1)), catalog.search("avi NOT nature", 10).map { it.md4 }.toSet())
        assertTrue(catalog.search("introuvable", 10).isEmpty())
    }

    @Test fun rs105AFileOfSeveralListsIsOneRowWithTheBestOfEach() {
        catalog.importAll("Liste A", sequenceOf(Ed2kCatalogEntry(md4(7), "Film.avi", 1_000, sources = listOf("1.2.3.4:4662"))))
        val r = catalog.importAll(
            "Liste B",
            sequenceOf(Ed2kCatalogEntry(md4(7).uppercase(), "Film complet en VO.avi", 1_000, aich = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", sources = listOf("5.6.7.8:4672", "1.2.3.4:4662"))),
        )
        assertEquals(0, r.added)
        assertEquals(1, r.merged)
        assertEquals(1, catalog.count)
        val e = catalog.search("film", 10).single()
        assertEquals("Film complet en VO.avi", e.name)
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", e.aich)
        assertEquals(listOf("1.2.3.4:4662", "5.6.7.8:4672"), e.sources)
        // the new name is searchable, and the list of each origin known
        assertEquals(1, catalog.search("complet", 10).size)
        assertEquals(listOf("Liste A", "Liste B"), catalog.originsOf(md4(7)))
    }

    @Test fun rs105ARemovedListTakesOnlyWhatNoOtherListGives() {
        catalog.importAll("A", sequenceOf(Ed2kCatalogEntry(md4(1), "Commun.avi", 10), Ed2kCatalogEntry(md4(2), "Seul dans A.avi", 10)))
        catalog.importAll("B", sequenceOf(Ed2kCatalogEntry(md4(1), "Commun.avi", 10)))
        assertEquals(listOf("A" to 2, "B" to 1), catalog.origins().map { it.name to it.files })
        assertEquals(1, catalog.removeOrigin("A"))
        assertEquals(1, catalog.count)
        assertTrue(catalog.search("seul", 10).isEmpty())
        assertEquals(listOf("B"), catalog.originsOf(md4(1)))
        assertEquals(listOf("B"), catalog.origins().map { it.name })
        assertEquals(0, catalog.removeOrigin("absente"))
    }

    @Test fun rs105RowsThatAreNoFileAreCountedAndLeftOut() {
        val r = catalog.importAll(
            "L",
            sequenceOf(
                Ed2kCatalogEntry("pas-un-md4", "X.avi", 10),
                Ed2kCatalogEntry(md4(1), "   ", 10),
                Ed2kCatalogEntry(md4(2), "Vide.avi", 0),
                Ed2kCatalogEntry(md4(3), "Bon.avi", 10, aich = "mauvais", sources = listOf("pas une source", "9.9.9.9:4662")),
            ),
        )
        assertEquals(1, r.added)
        assertEquals(3, r.unreadable)
        val e = catalog.search("bon", 10).single()
        assertNull(e.aich)
        assertEquals(listOf("9.9.9.9:4662"), e.sources)
    }

    @Test fun aNameRefusedByTheProtectionFilterIsNeverWrittenToTheDisk() {
        // the same name of the list of banned words as the tests of the Flux and of the classifier
        val r = catalog.importAll("L", sequenceOf(Ed2kCatalogEntry(md4(1), "something pthc something.avi", 10), Ed2kCatalogEntry(md4(2), "Bon.avi", 10)))
        assertEquals(1, r.added)
        assertEquals(1, r.unreadable)
        assertNull(catalog.byMd4(md4(1)))
        assertEquals(0, catalog.search("something", 10).size)
        catalog.close()
        // nor anywhere in the file of the base
        val bytes = File(dir, "c.db").readBytes().toString(Charsets.ISO_8859_1)
        assertTrue("le fichier de la base n'a pas été lu", "Bon.avi" in bytes)
        assertTrue("le nom refusé est sur le disque", "pthc" !in bytes)
        catalog = Ed2kCatalog.open(File(dir, "c.db")) ?: error("SQLite intégré introuvable")
    }

    @Test fun aRefusedNameLeftUndecodedInALinkOrAsAListNameIsRefusedToo() {
        val r = catalog.importAll("something pthc something.emulecollection", sequenceOf(Ed2kCatalogEntry(md4(1), "a%20pthc%20b.avi", 10), Ed2kCatalogEntry(md4(2), "Bon.avi", 10)))
        assertEquals(1, r.added)
        assertNull(catalog.byMd4(md4(1)))
        assertTrue(catalog.origins().none { "pthc" in it.name })
        assertEquals(false, Ed2kCatalog.refused("100%20pour%20cent.avi"))
    }

    @Test fun rs105ALongListIsWrittenChunkByChunkAndPagesAreServed() {
        var calls = 0
        val r = catalog.importAll("Grande", (1..5_000).asSequence().map { Ed2kCatalogEntry(md4(it), "Episode $it serie.mkv", 1_000L + it) }) { calls++ }
        assertEquals(5_000, r.added)
        assertEquals(3, calls)
        val first = catalog.search("serie", 500, 0)
        val second = catalog.search("serie", 500, 500)
        assertEquals(500, first.size)
        assertEquals(500, second.size)
        assertTrue(first.map { it.md4 }.intersect(second.map { it.md4 }.toSet()).isEmpty())
    }

    @Test fun rs105TheCatalogueIsKeptAcrossOpenings() {
        catalog.importAll("Gardée", sequenceOf(Ed2kCatalogEntry(md4(1), "Toujours là.avi", 10)))
        catalog.close()
        catalog = Ed2kCatalog.open(File(dir, "c.db"))!!
        assertEquals(1, catalog.search("toujours", 10).size)
    }

    @Test fun rs105AFileIsFoundByItsHashAndAListOfBadLinesMakesNoEmptyList() {
        catalog.importAll("Bonne", sequenceOf(Ed2kCatalogEntry(md4(4), "Par empreinte.avi", 10)))
        assertEquals("Par empreinte.avi", catalog.byMd4(md4(4).uppercase())?.name)
        assertNull(catalog.byMd4(md4(5)))
        val r = catalog.importAll("Mauvaise", sequenceOf(Ed2kCatalogEntry("x", "y", 1)))
        assertEquals(1, r.unreadable)
        assertEquals(listOf("Bonne"), catalog.origins().map { it.name })
    }
}
