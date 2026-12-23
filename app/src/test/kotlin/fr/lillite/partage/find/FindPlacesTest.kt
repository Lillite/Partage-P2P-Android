package fr.lillite.partage.find

import fr.lillite.partage.ui.FindMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Cahier OA, lot 4b: where a line of « Rechercher partout » leads, and the ways to it (OA-31, OA-36). */
class FindPlacesTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")
    private fun src(name: String) = File(main, name).readText()

    @Test fun oa31TheMarkFindsItsLineWhateverAccentsAndCase() {
        FindMark.ask("Noir pur en mode sombre", "display")
        val t = FindMark.target.value!!
        assertTrue(FindMark.matches("noir pur en mode SOMBRE ", t))
        assertTrue(FindMark.matches("Noir pur en mode sombre", t))
        assertFalse(FindMark.matches("Noir pur", t))
        FindMark.seen(t)
        assertEquals(t.serial, FindMark.found.value)
        // a newer target is not taken away by the end of an older one
        FindMark.ask("Port TCP", "emule")
        val next = FindMark.target.value!!
        FindMark.done(t)
        assertEquals(next, FindMark.target.value)
        FindMark.done(next)
        assertNull(FindMark.target.value)
        assertEquals(2_000L, FindMark.SHOW_MS)
    }

    @Test fun oa31TheLinesOfTheSettingsCarryTheMark() {
        val emule = src("ui/EmuleSettingsScreen.kt")
        listOf("private fun Switch2(", "private fun Clickable(", "private fun Count(").forEach { f ->
            assertTrue(f, emule.substringAfter(f).substringBefore("\n}\n").contains(".findMark(title)"))
        }
        val display = src("ui/AppearanceScreen.kt")
        listOf("private fun Toggle(", "private fun Entry(").forEach { f ->
            assertTrue(f, display.substringAfter(f).substringBefore("\n}\n").contains(".findMark(title)"))
        }
        // a long list scrolls until the line is built
        assertTrue(display.contains("FindSeek(list, \"display\")") && display.contains("LazyColumn(Modifier.weight(1f), state = list)"))
        val settings = src("ui/SettingsScreen.kt")
        listOf("private fun Toggle(", "private fun Entry(").forEach { f ->
            assertTrue(f, settings.substringAfter(f).substringBefore("\n}\n").contains(".findMark(title)"))
        }
        assertTrue(src("ui/NetworksScreen.kt").substringAfter("private fun Toggle(").substringBefore("\n}\n").contains(".findMark(label)"))
        // a tap on a setting asks for its mark on its page
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("FindMark.ask(e.title, rest.substringBefore(':'))") && ui.contains("FindMark.ask(e.title, \"bt\")"))
    }

    @Test fun oa31BackComesBackToTheSearchWithTheSameInput() {
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("vm.findOpened(typed, limited)"))
        assertTrue(ui.contains("var q by rememberSaveable { mutableStateOf(initial) }"))
        val host = src("ui/FindMark.kt").substringAfter("fun FindHost(")
        assertTrue(host.contains("vm.findReturnUsed()\n                vm.openFind(r.query, r.scope)"))
        assertTrue(host.contains("dispatcher.addCallback(owner, callback)") && host.contains("callback.remove()"))
        // changing page by the bar or the rail forgets it
        val activity = src("MainActivity.kt")
        assertEquals(2, Regex("""\{ vm\.findReturnUsed\(\); tab = it }""").findAll(activity).count())
        assertTrue(activity.contains("fr.lillite.partage.ui.FindHost(vm, ::show)"))
    }

    @Test fun oa36FromANetworkAndFromTheIcon() {
        val pages = src("ui/NetworkPages.kt")
        assertTrue(pages.contains("""NETWORK_SCOPE[tab]?.takeIf { sub == "Réglages" }?.let { network -> FindInNetwork(vm, network) }"""))
        assertTrue(pages.contains("vm.openFind(scope = network)"))
        assertEquals(mapOf(fr.lillite.partage.Tabs.TORRENTS to "BitTorrent", fr.lillite.partage.Tabs.EMULE to "eMule"), fr.lillite.partage.ui.NETWORK_SCOPE)
        // limited to the network's lines, until « Chercher dans toute l'appli »
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("filter { limited == null || it.entry.path.firstOrNull() == limited }"))
        assertTrue(ui.contains("TextButton({ limited = null }, Modifier.testTag(\"partout-toute-appli\"))"))
        // at the top of the Réglages, with what is typed in their own search
        val home = src("ui/SettingsScreen.kt").substringAfter("private fun Home(").substringBefore("\n}\n")
        assertTrue(home.contains("{ vm.openFind(query) }") && home.indexOf("reglages-partout") < home.indexOf("OutlinedTextField("))
        // the icon's shortcut, opened by the main activity
        val shortcuts = src("Shortcuts.kt")
        assertTrue(shortcuts.contains("ShortcutInfoCompat.Builder(context, \"rechercher-partout\")") && shortcuts.contains("putExtra(EXTRA_FIND, true)"))
        assertTrue(shortcuts.indexOf("\"rechercher-partout\"") < shortcuts.indexOf("add(tab(context, Tabs.SEARCH"))
        assertTrue(src("MainActivity.kt").contains("if (intent?.getBooleanExtra(Shortcuts.EXTRA_FIND, false) == true) { vm.openFind(); return }"))
    }
}
