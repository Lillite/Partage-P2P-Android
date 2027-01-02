package fr.lillite.partage.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What is typed on a page stays when the screen turns, except a password, never written in the saved state. */
class TypedTextKeptTest {
    private val ui = File("src/main/kotlin/fr/lillite/partage/ui")

    private fun states(file: String): Map<String, List<String>> =
        Regex("""var (\w+) by (remember\w*)(?:\([^)]*\))? \{ mutableStateOf\(""").findAll(File(ui, file).readText())
            .groupBy({ it.groupValues[1] }, { it.groupValues[2] })

    @Test fun theTypedTextIsSaved() {
        mapOf(
            "AutomationScreens.kt" to listOf("addName", "addUrl"),
            "BtAutomationParts.kt" to listOf("gw", "name", "cat", "tag", "down", "up"),
            "BtAutomationScreen.kt" to listOf("from", "to"),
            "OrganizeLists.kt" to listOf("name"),
            "OrganizeParts.kt" to listOf("entry"),
            "WebUiScreen.kt" to listOf("label"),
        ).forEach { (file, names) ->
            val found = states(file)
            names.forEach { assertTrue("$file : $it", "rememberSaveable" in found[it].orEmpty()) }
        }
    }

    @Test fun aSecretIsNeverInTheSavedState() {
        val secrets = Regex("pass|password|guest|confirm|restorePass|schedPass|token|pw|again|pasted")
        val files = ui.listFiles { f -> f.extension == "kt" }!!
        val saved = files.flatMap { f -> states(f.name).filter { (n, how) -> secrets.matches(n) && "rememberSaveable" in how }.keys.map { "${f.name} : $it" } }
        assertTrue("$saved", saved.isEmpty())
    }
}
