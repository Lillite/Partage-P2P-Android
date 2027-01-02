package fr.lillite.partage.ui

import fr.lillite.partage.core.FurtherState
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.SourceState
import fr.lillite.partage.i18n.SourceTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** RS-183, RS-192 to RS-194: when « Chercher encore plus » is offered, and what it says. */
class SearchFurtherUiTest {
    @Before fun french() = SourceTexts.useFrench()

    private fun snapshot(vararg states: SourceState, capped: Boolean = false, further: FurtherState? = null) =
        SearchSnapshot(SearchQuery("dvd"), emptyList(), states.withIndex().associate { "s${it.index}" to it.value }, capped, further)

    @Test fun offeredOnceTheSearchStopsOrWaits() {
        assertFalse(furtherOffered(snapshot()))
        assertFalse(furtherOffered(snapshot(SourceState.Running)))
        // no result at all, or a failure: still worth another try
        assertTrue(furtherOffered(snapshot(SourceState.Done(0))))
        assertTrue(furtherOffered(snapshot(SourceState.TimedOut)))
        // « 9642+ »: pages wait for the list to be read, whatever else still runs
        assertTrue(furtherOffered(snapshot(SourceState.Done(9642, more = true), SourceState.Running)))
        assertTrue(furtherOffered(snapshot(SourceState.Done(15000), capped = true)))
        assertFalse(furtherOffered(snapshot(SourceState.Done(3), further = FurtherState(1, running = true))))
        assertTrue(furtherOffered(snapshot(SourceState.Done(3), further = FurtherState(1, running = false))))
    }

    @Test fun theSummarySaysWhatTheRoundBrought() {
        fun text(f: FurtherState) = furtherText(f)
        assertTrue(text(FurtherState(1, running = true, found = 12)).contains("12"))
        assertEquals("1 résultat nouveau trouvé.", text(FurtherState(1, false, found = 1)))
        assertEquals("340 résultats nouveaux trouvés. Sources qui ne répondent pas : 2.", text(FurtherState(1, false, found = 340, failed = 2)))
        assertTrue(text(FurtherState(1, false, nothingLeft = true)).startsWith("Plus rien de nouveau"))
        assertTrue(text(FurtherState(1, false, failed = 4, noAnswer = true)).startsWith("Aucune source ne répond"))
        assertTrue(text(FurtherState(1, false, atLimit = true)).startsWith("Maximum"))
        assertTrue(text(FurtherState(1, false, found = 9, pagesLeft = true)).contains("pages à lire"))
        assertTrue(text(FurtherState(1, false)).contains("relancer"))
        assertTrue(text(FurtherState(1, false, memoryFull = true)).contains("mémoire"))
        assertTrue(text(FurtherState(1, false, stopped = true)).contains("arrêtée"))
    }

    /** The button stands above the list and below it, and « Tout charger » stays. */
    @Test fun aboveAndBelowTheList() {
        val screen = SourceTexts.resolve(File("src/main/kotlin/fr/lillite/partage/ui/SearchScreen.kt").readText())
        val top = screen.indexOf("SearchFurtherBar(s, \"haut\"")
        val sort = screen.indexOf("SortAndOwnedRow(vm)", top)
        val bottom = screen.indexOf("SearchFurtherBar(s, \"bas\"")
        assertTrue(top in 1 until sort && sort < bottom)
        assertTrue(screen.contains("\"Tout charger\""))
        assertTrue(screen.contains("FurtherQueriesSetting(settings.furtherQueries, vm::setFurtherQueries)"))
    }
}
