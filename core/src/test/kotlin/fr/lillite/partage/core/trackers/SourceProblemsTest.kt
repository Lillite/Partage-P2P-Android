package fr.lillite.partage.core.trackers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
        assertTrue(notees.single().mirrors.isNotEmpty(), "une liste fermée reste lue chaque jour")
    }
}
