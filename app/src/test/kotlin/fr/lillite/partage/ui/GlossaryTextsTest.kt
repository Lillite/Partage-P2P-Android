package fr.lillite.partage.ui

import fr.lillite.partage.core.i18n.Texts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Lot L3: the glossary in English, the French kept as the reference. */
class GlossaryTextsTest {
    private val en = GlossaryTexts.table("en")

    private fun <T> inEnglish(block: () -> T): T {
        val before = Texts.locale
        Texts.locale = Locale.ENGLISH
        try {
            return block()
        } finally {
            Texts.locale = before
        }
    }

    /** Every entry has its English word and text, the keys are unique, and no key is left over. */
    @Test fun everyEntryIsTranslated() {
        val keys = Glossary.terms.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        val expected = keys.flatMap { listOf("$it.word", "$it.text") }.toSet()
        val missing = expected - en.keys
        assertTrue("textes anglais manquants : $missing", missing.isEmpty())
        val extra = en.keys.filterNot { it in expected || it.removeSuffix(".also") in keys }
        assertTrue("clés anglaises sans entrée : $extra", extra.isEmpty())
        assertEquals("tracker-prive", Glossary.slug("Tracker privé"))
    }

    /** In French nothing changes: the words and texts are the ones written in Glossary. */
    @Test fun frenchShowsTheGlossaryAsWritten() {
        assertNull(GlossaryTexts.of("port.word"))
        Glossary.terms.forEach {
            assertEquals(it.word, it.shownWord)
            assertEquals(it.text, it.shownText)
        }
        assertTrue(Glossary.forText("Activer la DHT et le PEX (échange de pairs)").any { it.word == "PEX" })
        // the English spellings never match in French: « part » (share), « torrents », « server.met » stay plain words
        assertTrue(Glossary.forText("Part des débits alternatifs").isEmpty())
        assertTrue(Glossary.forText("Limite le nombre de torrents actifs").none { it.word == "Torrent" })
        assertTrue(Glossary.forText("Annuaires de serveurs (server.met)").none { it.word == "Serveur eD2k" })
    }

    /** In English the dialog shows the English, and the « ? » finds the words of an English setting. */
    @Test fun englishShowsTheTranslation() = inEnglish {
        val queue = Glossary.terms.first { it.word == "File d'attente" }
        assertEquals("Queue", queue.shownWord)
        assertTrue(queue.shownText.startsWith("On eMule"))
        val found = Glossary.forText("Upload slots and queue rank").map { it.word }
        assertTrue(found.toString(), "Slot" in found && "File d'attente" in found)
        assertTrue(Glossary.search("peer exchange").any { it.word == "PEX" })
    }
}
