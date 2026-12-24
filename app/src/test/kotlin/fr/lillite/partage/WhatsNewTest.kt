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

    /** LG-6: each French section shows the English one at the same place of its day, its French title kept as key. */
    @Test fun englishSectionsByDayAndPlace() {
        val english = WhatsNew.parse(
            """
            ## 2026-12-08
            # Old
            - a
            ## 2026-12-09
            # First of the day
            - b
            - c
            # Second of the day
            - d
            """.trimIndent(),
        )
        val s = WhatsNew.translated(WhatsNew.parse(text), english)
        assertEquals(listOf("Ancienne", "Premiere du jour", "Seconde du jour"), s.map { it.title })
        assertEquals(listOf("Old", "First of the day", "Second of the day"), s.map { it.shownTitle })
        assertEquals(listOf("b", "c"), s[1].shownLines)
    }

    /** LG-6: never a wrong translation: a day with another number of sections, or a section with other lines, stays French. */
    @Test fun anIncompleteTranslationStaysFrench() {
        val missingSection = WhatsNew.parse(
            """
            ## 2026-12-08
            # Old
            - a
            ## 2026-12-09
            # Second of the day
            - d
            """.trimIndent(),
        )
        val s = WhatsNew.translated(WhatsNew.parse(text), missingSection)
        assertEquals(listOf("Old", "Premiere du jour", "Seconde du jour"), s.map { it.shownTitle })
        val missingLine = WhatsNew.parse(
            """
            ## 2026-12-08
            # Old
            - a
            ## 2026-12-09
            # First
            - b
            # Second
            - d
            """.trimIndent(),
        )
        val t = WhatsNew.translated(WhatsNew.parse(text), missingLine)
        assertEquals(listOf("Old", "Premiere du jour", "Second"), t.map { it.shownTitle })
        assertEquals(listOf("b", "c"), t[1].shownLines)
        // no English file: everything in French
        assertEquals(WhatsNew.parse(text).map { it.title }, WhatsNew.translated(WhatsNew.parse(text), emptyList()).map { it.shownTitle })
    }

    @Test fun englishLabel() {
        assertEquals("9 December 2026", WhatsNew.label(LocalDate.of(2026, 12, 9), java.util.Locale.ENGLISH, "First versions"))
        assertEquals("First versions", WhatsNew.label(null, java.util.Locale.ENGLISH, "First versions"))
    }

    /** LG-6: the shipped English file translates every section up to the 23rd of December (later days: robot RL-24). */
    @Test fun shippedEnglishFile() {
        val fr = WhatsNew.parse(File("src/main/assets/nouveautes.txt").readText())
        val shown = WhatsNew.translated(fr, WhatsNew.parse(File("src/main/assets/nouveautes-en.txt").readText()))
        val untranslated = shown.filter { (it.date ?: LocalDate.MIN) <= LocalDate.of(2026, 12, 23) && it.shownTitle == it.title }
        assertEquals("sections sans traduction anglaise", emptyList<String>(), untranslated.map { it.title })
    }

    /** The shipped file: every section dated, titled once, with at least one line. */
    @Test fun shippedFile() {
        val s = WhatsNew.parse(File("src/main/assets/nouveautes.txt").readText())
        assertTrue(s.isNotEmpty())
        s.forEach { assertTrue("${it.title} sans date (ligne « ## AAAA-MM-JJ » au-dessus)", it.date != null) }
        s.forEach { assertTrue("${it.title} vide", it.lines.isNotEmpty()) }
        assertEquals("titres en double", s.size, s.map { it.title }.toSet().size)
    }
}
