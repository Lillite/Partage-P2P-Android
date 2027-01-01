package fr.lillite.partage.core.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-100, RS-108: the catalogue of lists offered in one button. */
class ListCatalogTest {
    @Test fun rs100TheCatalogueIsReadAndSound() {
        val c = ListCatalog.bundled()
        assertEquals(emptyList<String>(), c.problems())
        assertTrue(c.public.any { it.id == "torrents-csv" && it.direct })
        assertTrue(c.public.any { it.id == "academic-torrents" })
        assertTrue(c.public.none { it.closed })
    }

    @Test fun rs108ClosedSitesAreApart() {
        val c = ListCatalog.bundled()
        assertEquals(setOf("rarbg", "the-pirate-bay"), c.closed.map { it.id }.toSet())
        assertTrue(c.closed.all { !it.direct })
    }

    @Test fun rs100AWrongEntryIsTold() {
        val c = ListCatalog.parse(
            """{"lists":[{"id":"a","name":"A","section":"autre","get":"http","url":"http://x","about":"a","aboutEn":"a"},""" +
                """{"id":"a","name":"B","section":"public","get":"magnet","url":"magnet:?dn=x","about":"b"}]}""",
        )
        assertEquals(listOf("identifiant en double", "a : section inconnue « autre »", "a : adresse sans https", "a : magnet sans empreinte", "a : description française ou anglaise absente"), c.problems())
    }
}
