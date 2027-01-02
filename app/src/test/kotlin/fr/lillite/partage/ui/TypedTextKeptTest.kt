package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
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
            "AutomationScreens.kt" to listOf("addName"),
            "BtAutomationParts.kt" to listOf("gw", "name", "cat", "tag", "down", "up"),
            "OrganizeLists.kt" to listOf("name"),
            "WebUiScreen.kt" to listOf("label"),
        ).forEach { (file, names) ->
            val found = states(file)
            names.forEach { assertTrue("$file : $it", "rememberSaveable" in found[it].orEmpty()) }
        }
    }

    /** An address typed is kept in memory only, whatever the field is called. */
    @Test fun anAddressIsKeptInMemoryOnly() {
        mapOf(
            "AutomationScreens.kt" to listOf("addUrl"), "BtAutomationScreen.kt" to listOf("from", "to"), "OrganizeParts.kt" to listOf("entry"),
            "ToolsScreens.kt" to listOf("trackers", "webSeeds", "url", "paste"), "FeedScreen.kt" to listOf("url"), "SearchScreen.kt" to listOf("link"),
        ).forEach { (file, names) ->
            val text = File(ui, file).readText()
            names.forEach { assertTrue("$file : $it", "var $it by rememberTypedAddress(" in text) }
        }
    }

    @Test fun anAddressLostIsCheckedBeforeAListIsLoaded() {
        assertTrue("enabled = !urlLost && url.startsWith(" in File(ui, "ToolsScreens.kt").readText())
    }

    /** « Save under » answers after the screen turned: the file to write is still there, and the window is still open. */
    @Test fun theEditedFileIsKeptWhenTheScreenTurns() {
        assertTrue("var bytes by opened.bytes" in File(ui, "BtEditScreen.kt").readText())
        assertTrue("s.value.takeIf { it == \"edit\" }" in File(ui, "TorrentDetailScreen.kt").readText())
    }

    /** « Save under » answered after the app was ended: nothing is written with the addresses of before. */
    @Test fun nothingIsSavedBeforeLostAddressesAreChecked() {
        assertTrue("if (uri == null || addressesLost) return@" in File(ui, "BtEditScreen.kt").readText())
    }

    @Test fun whatIsTypedStaysWithItsField() {
        val kept = TypedTexts()
        kept.of("a", "").value = "https://192.0.2.1/tape/announce"
        assertEquals("https://192.0.2.1/tape/announce", kept.of("a", "").value)
        assertEquals("départ", kept.of("b", "départ").value)
    }

    /** The app ended meanwhile: the address of before comes back, the page is told so. */
    @Test fun aLostAddressIsTold() {
        val kept = TypedTexts()
        kept.of("a", "avant")
        assertEquals("rien de tapé", "a", kept.saved("a"))
        kept.of("a", "avant").value = "https://192.0.2.1/tape/announce"
        val saved = kept.saved("a")
        assertTrue("l'adresse n'est pas dans l'état enregistré", "192" !in saved)
        assertTrue("écran tourné", !kept.lost(saved))
        assertTrue("appli fermée", TypedTexts().lost(saved))
        kept.of("a", "avant").value = "avant"
        assertTrue("remis comme avant, tapé quand même", TypedTexts().lost(kept.saved("a")))
        assertTrue("rien de tapé, rien de perdu", !TypedTexts().lost("a"))
    }

    @Test fun aSecretIsNeverInTheSavedState() {
        val secrets = Regex("pass|password|guest|confirm|restorePass|schedPass|token|pw|again|pasted")
        val files = ui.listFiles { f -> f.extension == "kt" }!!
        val saved = files.flatMap { f -> states(f.name).filter { (n, how) -> secrets.matches(n) && "rememberSaveable" in how }.keys.map { "${f.name} : $it" } }
        assertTrue("$saved", saved.isEmpty())
    }
}
