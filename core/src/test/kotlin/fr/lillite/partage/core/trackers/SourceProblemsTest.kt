package fr.lillite.partage.core.trackers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceProblemsTest {
    private val closed = mapOf("fermee" to "HTTP 500 depuis le 11 déc.")

    private fun of(vararg s: SourceStatus, before: Map<String, Int> = emptyMap(), usable: Int = 100) =
        SourceProblems.of(s.toList(), before, usable) { closed[it] }

    @Test fun anUnreachableListIsAProblem() {
        val o = of(SourceStatus("ouverte", false, error = "HTTP 500 Internal Server Error"))
        assertEquals(listOf("La liste ouverte est injoignable (HTTP 500 Internal Server Error)."), o.problems)
        assertTrue(o.notes.isEmpty())
    }

    @Test fun aListNotedClosedThatStillFailsIsOnlyANote() {
        val o = of(SourceStatus("fermee", false, error = "HTTP 500 Internal Server Error"))
        assertTrue(o.problems.isEmpty())
        assertEquals(1, o.notes.size)
        assertTrue(o.notes.single().contains("HTTP 500 depuis le 11 déc."))
    }

    @Test fun aListNotedClosedThatAnswersAgainIsAProblem() {
        val o = of(SourceStatus("fermee", true, count = 40))
        assertEquals(1, o.problems.size)
        assertTrue(o.problems.single().contains("répond de nouveau (40 entrées)"))
    }

    @Test fun aListNotedClosedThatAnswersWithoutTrackersStaysANote() {
        val o = of(SourceStatus("fermee", true, count = 0))
        assertTrue(o.problems.isEmpty())
        assertTrue(o.notes.single().contains("sans aucun tracker"))
    }

    @Test fun aClosedListThatAnswersAgainAndShrankGivesBothProblems() {
        val o = of(SourceStatus("fermee", true, count = 4), before = mapOf("fermee" to 20))
        assertEquals(2, o.problems.size)
        assertTrue(o.problems[1].contains("(20 → 4)"))
    }

    @Test fun theDefaultReadsTheNoteOfTrackerSources() {
        val o = SourceProblems.of(listOf(SourceStatus("tinytorrent", false, error = "HTTP 500")), emptyMap(), 100)
        assertTrue(o.problems.isEmpty())
        assertEquals(1, o.notes.size)
    }

    @Test fun shrinkingAndTooFewUsableStayProblems() {
        val o = of(SourceStatus("ouverte", true, count = 4), before = mapOf("ouverte" to 20), usable = 12)
        assertEquals(
            listOf("La liste ouverte a perdu plus de la moitié de ses entrées (20 → 4).", "Seulement 12 trackers utilisables."),
            o.problems,
        )
    }

    @Test fun onlyTinytorrentIsNotedClosedAndItIsStillRead() {
        val notees = TrackerSources.all.filter { it.closed != null }
        assertEquals(listOf("tinytorrent"), notees.map { it.id })
        assertTrue("une liste fermée reste lue chaque jour", notees.single().mirrors.isNotEmpty())
    }
}
