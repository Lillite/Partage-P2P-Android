package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class WhatsNewTest {
    private val text = """
        ## 2026-12-08
        # Ancienne
        - a
        ## 2026-12-09
        # Premiere du jour
        - b
        - c
        # Seconde du jour
        - d
    """.trimIndent()

    @Test fun datesAndLines() {
        val s = WhatsNew.parse(text)
        assertEquals(listOf("Ancienne", "Premiere du jour", "Seconde du jour"), s.map { it.title })
        assertEquals(listOf("b", "c"), s[1].lines)
        assertEquals(LocalDate.of(2026, 12, 8), s[0].date)
        assertEquals(LocalDate.of(2026, 12, 9), s[2].date)
    }

    @Test fun historyNewestFirst() {
        val h = WhatsNew.history(WhatsNew.parse(text))
        assertEquals(listOf(LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 8)), h.map { it.date })
        assertEquals(listOf("Seconde du jour", "Premiere du jour"), h[0].sections.map { it.title })
    }

    @Test fun freshOnlyAfterAnUpdate() {
        assertEquals(setOf("B"), WhatsNew.freshTitles(listOf("A", "B"), listOf("A"), onboarded = true))
        assertEquals(emptySet<String>(), WhatsNew.freshTitles(listOf("A", "B"), emptyList(), onboarded = false))
    }

    @Test fun frenchLabel() = assertEquals("9 décembre 2026", WhatsNew.label(LocalDate.of(2026, 12, 9)))

    /** The shipped file: every section dated, titled once, with at least one line. */
    @Test fun shippedFile() {
        val s = WhatsNew.parse(File("src/main/assets/nouveautes.txt").readText())
        assertTrue(s.isNotEmpty())
        s.forEach { assertTrue("${it.title} sans date (ligne « ## AAAA-MM-JJ » au-dessus)", it.date != null) }
        s.forEach { assertTrue("${it.title} vide", it.lines.isNotEmpty()) }
        assertEquals("titres en double", s.size, s.map { it.title }.toSet().size)
    }
}
