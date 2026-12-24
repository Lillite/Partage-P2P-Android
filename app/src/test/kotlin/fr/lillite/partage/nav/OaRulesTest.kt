package fr.lillite.partage.nav

import fr.lillite.partage.Tabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cahier OA, the rules of every lot: the entries of Android keep their exact ids and effect
 * (OA-91), and every text the lots added is in French and in English (OA-9).
 */
class OaRulesTest {
    private val main = File("src/main")
    private fun src(name: String) = File(main, "kotlin/fr/lillite/partage/$name").readText()

    @Test fun oa91TheIdsOfTheAndroidEntriesStay() {
        assertEquals(listOf("home", "feed", "torrents", "emule", "search", "settings", "files", "transfers"), Tabs.ALL)
        listOf(
            "TransferNotifications.kt" to """const val EXTRA_TAB = "onglet"""",
            "Shortcuts.kt" to """const val EXTRA_FIND = "rechercher-partout"""",
            "Shortcuts.kt" to """const val EXTRA_CREATE = "creer-torrent"""",
            "SavedSearches.kt" to """const val EXTRA_SAVED = "recherche_enregistree"""",
            "FeedAlerts.kt" to """const val EXTRA_ALERT = "flux_alerte"""",
            "files/FilePipeline.kt" to """const val EXTRA_LIBRARY = "mes-fichiers"""",
            "update/Updater.kt" to """const val EXTRA_UPDATE = "mise-a-jour"""",
        ).forEach { (file, line) -> assertTrue("$file : $line", src(file).contains(line)) }
        assertTrue(src("Shortcuts.kt").contains("ShortcutInfoCompat.Builder(context, \"onglet-\$id\")"))
        // each one still has its effect in the app
        val activity = src("MainActivity.kt")
        listOf(
            "TransferNotifications.EXTRA_TAB)?.let { vm.goTo(it)", "Shortcuts.EXTRA_FIND", "Shortcuts.EXTRA_CREATE, false) == true) { vm.goTo(Tabs.TORRENTS); vm.openCreateTorrent()",
            "SavedSearches.EXTRA_SAVED", "FeedAlerts.EXTRA_ALERT", "Updater.EXTRA_UPDATE, false) == true) { vm.updateLater(); vm.openSettings(\"update\")",
            "FilePipeline.EXTRA_LIBRARY",
        ).forEach { assertTrue(it, activity.contains(it)) }
    }

    @Test fun oa9EveryTextOfTheLotsIsInFrenchAndEnglish() {
        val name = Regex("""<(?:string|plurals) name="([^"]+)"""")
        val files = File(main, "res/values").listFiles { f -> f.name.startsWith("strings_oa") }.orEmpty()
        assertTrue(files.size >= 5)
        files.forEach { fr ->
            val en = File(main, "res/values-en/" + fr.name)
            assertTrue("traduction absente : ${fr.name}", en.isFile)
            assertEquals(fr.name, name.findAll(fr.readText()).map { it.groupValues[1] }.toSet(), name.findAll(en.readText()).map { it.groupValues[1] }.toSet())
        }
    }
}
