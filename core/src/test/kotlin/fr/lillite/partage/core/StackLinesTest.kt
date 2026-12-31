package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** JD-44 : une pile d'appels du journal Android forme un seul événement. */
class StackLinesTest {
    private val t = "12-31 08:00:00.000  123  456 E Tag     : "

    @Test fun aTraceIsOneEvent() {
        val pile = listOf(t + "java.lang.Error: x", "$t\tat a.b(C.kt:1)", t + "Caused by: java.io.IOException", "$t\t... 3 more")
        val lignes = listOf(t + "avant", "--------- beginning of main") + pile + listOf(t + "après")
        val g = StackLines.group(lignes.asSequence()).toList()
        assertEquals(listOf(lignes[0], lignes[1], pile.joinToString("\n"), lignes.last()), g)
        assertEquals("rien de perdu", lignes, g.flatMap { it.lines() })
        assertEquals(emptyList<String>(), StackLines.group(emptySequence()).toList())
    }

    @Test fun suppressedTracesStayInTheirEvent() {
        val pile = listOf("java.lang.Error: x", "\tat a.b(C.kt:1)", "\tSuppressed: java.lang.Error: y", "\t\tat d.e(F.kt:2)", "\t\t... 3 more", "\tCaused by: z", "\t\tat g.h(I.kt:3)").map { t + it }
        assertEquals(listOf(pile.joinToString("\n"), t + "at home"), StackLines.group((pile + (t + "at home")).asSequence()).toList())
    }

    @Test fun aTraceCutAtTheStartIsKept() {
        val lignes = listOf("$t\tat a.b(C.kt:1)", "$t\tat d.e(F.kt:2)")
        assertEquals(listOf(lignes.joinToString("\n")), StackLines.group(lignes.asSequence()).toList())
    }
}
