package fr.lillite.partage

import fr.lillite.partage.core.files.deleteTree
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
        val fr = WhatsNew.parse(WhatsNew.assembled(File("src/main/assets")))
        val shown = WhatsNew.translated(fr, WhatsNew.parse(WhatsNew.assembled(File("src/main/assets"), english = true)))
        val untranslated = shown.filter { (it.date ?: LocalDate.MIN) <= LocalDate.of(2026, 12, 23) && it.shownTitle == it.title }
        assertEquals("sections sans traduction anglaise", emptyList<String>(), untranslated.map { it.title })
    }

    /** The shipped file: every section dated, titled once, with at least one line. */
    @Test fun shippedFile() {
        val s = WhatsNew.parse(WhatsNew.assembled(File("src/main/assets")))
        assertTrue(s.isNotEmpty())
        s.forEach { assertTrue("${it.title} sans date (ligne « ## AAAA-MM-JJ » au-dessus)", it.date != null) }
        s.forEach { assertTrue("${it.title} vide", it.lines.isNotEmpty()) }
        assertEquals("titres en double", s.size, s.map { it.title }.toSet().size)
    }

    /** Conflicts between changes made side by side: with no fragment the text is the base itself, byte for byte. */
    @Test fun withoutFragmentTheTextIsTheBaseByteForByte() {
        listOf(false, true).forEach { english ->
            val base = File("src/main/assets/" + if (english) "nouveautes-en.txt" else "nouveautes.txt").readText()
            assertEquals(base, WhatsNew.assemble(base, emptyList()))
        }
        assertEquals("", WhatsNew.assemble("", emptyList()))
        assertEquals("# A\n- a", WhatsNew.assemble("# A\n- a", emptyList()))
    }

    /** Each fragment comes after the base, in the order of the file names, and nothing of the base is lost. */
    @Test fun fragmentsComeAfterTheBaseInNameOrder() {
        val base = lines("## 2026-12-24", "# Base", "- une ligne")
        val text = WhatsNew.assemble(
            base,
            listOf(
                "2026-12-26-b.txt" to lines("## 2026-12-26", "# Deux", "- d", ""),
                "2026-12-25-a.txt" to joined("## 2026-12-25", "# Un", "- u"),
            ),
        )
        assertTrue(text.startsWith(base))
        val s = WhatsNew.parse(text)
        assertEquals(listOf("Base", "Un", "Deux"), s.map { it.title })
        assertEquals(listOf(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 26)), s.map { it.date })
        assertEquals(listOf("une ligne", "u", "d"), s.map { it.lines.single() })
        // a base without its last line break keeps its last line whole
        assertEquals(listOf("Base", "Un"), WhatsNew.parse(WhatsNew.assemble("# Base\n- x", listOf("2026-12-25-a.txt" to joined("## 2026-12-25", "# Un", "- u")))).map { it.title })
    }

    /** A fragment of a day already in the base joins that day, in French and in English at the same place. */
    @Test fun aFragmentOfTheSameDayIsTranslatedInPlace() {
        val fr = WhatsNew.assemble(lines("## 2026-12-24", "# Base", "- b"), listOf("2026-12-24-x.txt" to lines("## 2026-12-24", "# Neuf", "- n")))
        val en = WhatsNew.assemble(lines("## 2026-12-24", "# Base EN", "- b"), listOf("2026-12-24-x.txt" to lines("## 2026-12-24", "# New", "- n")))
        val shown = WhatsNew.translated(WhatsNew.parse(fr), WhatsNew.parse(en))
        assertEquals(listOf("Base EN", "New"), shown.map { it.shownTitle })
        assertEquals(listOf(listOf("Base", "Neuf")), WhatsNew.history(WhatsNew.parse(fr)).map { d -> d.sections.map { it.title }.reversed() })
    }

    /** The folder on disk is read like the assets: fragments of the right language, in name order, other files left out. */
    @Test fun assembledReadsTheFragmentsOfEachLanguage() {
        val dir = kotlin.io.path.createTempDirectory("nouveautes").toFile()
        try {
            File(dir, "nouveautes.txt").writeText(lines("## 2026-12-24", "# Base", "- b"))
            File(dir, "nouveautes-en.txt").writeText(lines("## 2026-12-24", "# Base EN", "- b"))
            assertEquals(lines("## 2026-12-24", "# Base", "- b"), WhatsNew.assembled(dir))
            File(dir, "nouveautes/fr").mkdirs()
            File(dir, "nouveautes/en").mkdirs()
            File(dir, "nouveautes/fr/2026-12-25-b.txt").writeText(lines("## 2026-12-25", "# B", "- b"))
            File(dir, "nouveautes/fr/2026-12-25-a.txt").writeText(lines("## 2026-12-25", "# A", "- a"))
            File(dir, "nouveautes/fr/LISEZMOI.md").writeText("# pas une nouveauté\n")
            File(dir, "nouveautes/en/2026-12-25-a.txt").writeText(lines("## 2026-12-25", "# A EN", "- a"))
            assertEquals(listOf("Base", "A", "B"), WhatsNew.parse(WhatsNew.assembled(dir)).map { it.title })
            assertEquals(listOf("Base EN", "A EN"), WhatsNew.parse(WhatsNew.assembled(dir, english = true)).map { it.title })
        } finally {
            dir.deleteTree()
        }
    }

    /**
     * The shipped fragments: a name « AAAA-MM-JJ-sujet.txt », a first line « ## » of that same day, at least one
     * section with lines; an English file always has its French one (the French text is the reference).
     */
    @Test fun shippedFragments() {
        val fr = File("src/main/assets/${WhatsNew.FRAGMENTS}/fr").listFiles().orEmpty().sortedBy { it.name }
        val en = File("src/main/assets/${WhatsNew.FRAGMENTS}/en").listFiles().orEmpty().sortedBy { it.name }
        (fr + en).forEach { f ->
            assertTrue("${f.path} : nom « AAAA-MM-JJ-sujet.txt » attendu", WhatsNew.FRAGMENT_NAME.matches(f.name))
            val first = f.readLines().firstOrNull { it.isNotBlank() }?.trim()
            assertEquals("${f.path} : première ligne", "## " + f.name.take(10), first)
            assertTrue("${f.path} : date impossible", runCatching { LocalDate.parse(f.name.take(10)) }.isSuccess)
            val s = WhatsNew.parse(f.readText())
            assertTrue("${f.path} : aucune section « # titre »", s.isNotEmpty())
            s.forEach { assertTrue("${f.path} : ${it.title} vide", it.lines.isNotEmpty()) }
        }
        val french = fr.map { it.name }.toSet()
        en.forEach { assertTrue("${it.path} sans fichier français du même nom", it.name in french) }
    }
}

/** Lines of a text, each ended by a line break (the files are written that way). */
private fun lines(vararg l: String) = l.joinToString("\n", postfix = "\n")

/** Lines of a text, the last one without its line break. */
private fun joined(vararg l: String) = l.joinToString("\n")
