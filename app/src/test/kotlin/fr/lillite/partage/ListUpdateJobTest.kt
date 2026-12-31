package fr.lillite.partage

import fr.lillite.partage.core.index.ListCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-103: which lists the update looks at again, and the gate shared with the screen. */
class ListUpdateJobTest {
    private val catalog = ListCatalog(
        lists = listOf(
            ListCatalog.Entry("a", "A", ListCatalog.PUBLIC, ListCatalog.HTTP, "https://a/l.csv"),
            ListCatalog.Entry("b", "B", ListCatalog.PUBLIC, ListCatalog.HTTP, "https://b/l.csv"),
            ListCatalog.Entry("c", "C", ListCatalog.CLOSED, ListCatalog.MAGNET, "magnet:?xt=urn:btih:" + "c".repeat(40)),
        ),
    )

    @Test fun rs103OnlyListsReadLiveImportedOnceAndDue() {
        assertEquals(listOf("A"), ListUpdateJob.dueLists(catalog, setOf("A", "C", "fichier.csv")) { true }.map { it.id.uppercase() })
        assertEquals(emptyList<ListCatalog.Entry>(), ListUpdateJob.dueLists(catalog, setOf("A")) { it != "https://a/l.csv" })
        assertEquals("rien d'importé, rien de relu", emptyList<ListCatalog.Entry>(), ListUpdateJob.dueLists(catalog, emptySet()) { true })
    }

    @Test fun rs103OneImportAtATime() {
        assertTrue(ImportGate.enter())
        assertFalse("une mise à jour en cours bloque l'écran, et l'inverse", ImportGate.enter())
        ImportGate.leave()
        assertTrue(ImportGate.enter())
        ImportGate.leave()
    }

    @Test fun rs103MonthlyByDefault() {
        assertEquals(30, UserSettings().listUpdateDays)
    }
}
