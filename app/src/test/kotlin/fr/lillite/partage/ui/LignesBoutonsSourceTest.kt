package fr.lillite.partage.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RS-210 : les onze lignes relevées par RS-209 passent par TextAndButtons (texte sur toute la
 * largeur, boutons dessous). Si l'une revenait à une seule Row, ses boutons écraseraient de
 * nouveau le texte en grande police.
 */
class LignesBoutonsSourceTest {
    private val ui = File("src/main/kotlin/fr/lillite/partage/ui")

    private fun body(file: String, function: String): String {
        val text = File(ui, file).readText()
        val start = text.indexOf("fun $function(")
        assertTrue("$function absent de $file", start >= 0)
        val next = Regex("""\n(@Composable|(private |internal )?fun )""").find(text, start + 1)?.range?.first ?: text.length
        return text.substring(start, next)
    }

    @Test fun rs210LesOnzeLignesGardentLeTexteSurTouteLaLargeur() {
        val lignes = listOf(
            Triple("SettingsScreen.kt", "QuietHoursDialog", 2),
            Triple("AutomationScreens.kt", "NetworkProfilesScreen", 1),
            Triple("AutomationScreens.kt", "RemoteDevicesScreen", 1),
            Triple("SearchScreen.kt", "SearchOptionsDialog", 1),
            Triple("SearchScreen.kt", "SearchHistoryDialog", 1),
            Triple("FilesScreens.kt", "TrashScreen", 1),
            Triple("SearchExtras.kt", "SelectionBar", 1),
            Triple("DiagnosticPeriodUi.kt", "PiecesList", 1),
            Triple("ToolsScreens.kt", "TimeRow", 1),
            Triple("AddTorrentScreen.kt", "AddTorrentScreen", 1),
            Triple("EmuleSchedule.kt", "ScheduleDialog", 1),
        )
        lignes.forEach { (file, function, count) ->
            val n = Regex("""\bTextAndButtons\(""").findAll(body(file, function)).count()
            assertTrue("$function ($file) : $n TextAndButtons au lieu d'au moins $count", n >= count)
        }
        assertTrue(lignes.sumOf { it.third } == 12)
    }
}
