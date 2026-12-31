package fr.lillite.partage.ui

import fr.lillite.partage.ed2k.ServerYields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** RS-145, RS-150: the « Index eMule » page is in eMule › Outils, every text translated, every refusal said. */
class Ed2kIndexPageTest {
    private fun source(name: String) = listOf(File("src/main/kotlin/fr/lillite/partage/ui/$name"), File("app/src/main/kotlin/fr/lillite/partage/ui/$name")).first { it.isFile }.readText()

    @Test fun rs145ThePageOpensFromTheEmuleTools() {
        val tools = source("NetworkPages.kt")
        assertTrue(tools.contains("R.string.outils_emule_index"))
        assertTrue(tools.contains("Ed2kIndexScreen(vm)"))
    }

    @Test fun rs145EveryTextOfThePageIsTranslated() {
        val used = Regex("""R\.(?:string|plurals)\.(\w+)""").findAll(source("Ed2kIndexScreen.kt")).map { it.groupValues[1] }.toSet() +
            setOf("outils_emule_index", "outils_emule_index_resume")
        assertTrue(used.size > 20)
        listOf("values", "values-en").forEach { folder ->
            val res = listOf(File("src/main/res/$folder"), File("app/src/main/res/$folder")).first { it.isDirectory }
            val xml = res.listFiles { f -> f.name.startsWith("strings") }!!.joinToString("") { it.readText() }
            used.forEach { assertTrue("$folder : $it", xml.contains("name=\"$it\"")) }
        }
    }

    @Test fun rs150EveryRefusalHasItsOwnWords() {
        val texts = ServerYields.Refusal.entries.map { refusalText(it) }
        assertEquals(ServerYields.Refusal.entries.size, texts.toSet().size)
    }
}
