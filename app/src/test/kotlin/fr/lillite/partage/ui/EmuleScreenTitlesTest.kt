package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Lot L3 (CF-62, EM-34, EM-35): each French title of [EmuleScreenTitles] is the French text of its
 * key, so a line of Réglages › eMule shown in English still finds its help and its mark.
 */
class EmuleScreenTitlesTest {
    private fun french(): Map<String, String> = File("src/main/res/values").listFiles().orEmpty()
        .filter { it.name.matches(Regex("""strings(_\w+)?\.xml""")) }
        .flatMap { f ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
                .map { it.getAttribute("name") to it.textContent.replace("\\'", "'").replace("\\\"", "\"") }
        }.toMap()

    private val pair = Regex(""""((?:[^"\\]|\\.)*)" to R\.string\.(\w+),""")

    @Test
    fun eachFrenchTitleIsTheTextOfItsKey() {
        val texts = french()
        val pairs = pair.findAll(File("src/main/kotlin/fr/lillite/partage/ui/EmuleScreenTitles.kt").readText()).toList()
        assertTrue("titres de l'écran eMule", pairs.size > 150)
        for (m in pairs) {
            val title = m.groupValues[1].replace("\\\"", "\"")
            assertEquals(m.groupValues[2], title, texts[m.groupValues[2]])
        }
    }

    @Test
    fun everyTranslatedLineWithHelpIsInTheMap() {
        // every title of the eMule catalogue written in the screen with a key has its pair
        val screen = File("src/main/kotlin/fr/lillite/partage/ui/EmuleSettingsScreen.kt").readText()
        val mapped = pair.findAll(File("src/main/kotlin/fr/lillite/partage/ui/EmuleScreenTitles.kt").readText()).map { it.groupValues[2] }.toSet()
        val texts = french()
        val catalog = File("src/main/kotlin/fr/lillite/partage/EmuleSettingsCatalog.kt").readText()
        val used = Regex("""\b(?:Switch2|Clickable|Count|Toggle)\(\s*appText\(R\.string\.(\w+)""").findAll(screen).map { it.groupValues[1] }.toSet()
        for (key in used) {
            val title = texts.getValue(key)
            if (catalog.contains("\"" + title.replace("\"", "\\\"") + "\"")) assertTrue("$key ($title)", key in mapped)
        }
    }
}
