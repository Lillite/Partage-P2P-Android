package fr.lillite.partage.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** CF-62 (LG-2, LG-11): every French text of the app has its English translation, with the same values. */
class StringsTest {
    private fun texts(folder: String): Map<String, String> {
        val file = File("src/main/res/$folder/strings.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { it.getAttribute("name") to it.textContent }
    }

    private fun values(text: String): Set<String> = Regex("""%(\d+\$)?[sdf]""").findAll(text).map { it.value }.toSet()

    @Test
    fun englishHasEveryFrenchTextWithTheSameValues() {
        val fr = texts("values")
        val en = texts("values-en")
        assertTrue(fr.isNotEmpty())
        assertEquals("textes sans traduction anglaise, ou en trop", fr.keys, en.keys)
        for ((name, text) in fr) assertEquals("valeurs de $name", values(text), values(en.getValue(name)))
    }

    @Test
    fun automaticStaysFrenchUntilATranslationIsComplete() {
        assertEquals("fr", AppLanguage.resolve("", Locale.FRANCE).language)
        // English is not complete yet: an English phone keeps the app in French rather than mixing both.
        assertEquals("fr", AppLanguage.resolve("", Locale.US).language)
        // An explicit choice is always followed.
        assertEquals("en", AppLanguage.resolve("en", Locale.FRANCE).language)
    }
}
