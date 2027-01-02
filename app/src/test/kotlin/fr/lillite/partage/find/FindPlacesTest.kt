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
        // a title holding a value (« Thème : … » in the index) is matched by what comes before it
        FindMark.ask("Thème : …", "app")
        val theme = FindMark.target.value!!
        assertTrue(FindMark.matches("Thème : Clair", theme))
        assertFalse(FindMark.matches("Thèmes", theme))
        // a target no line took is forgotten after a while
        assertTrue(FindMark.fresh(theme, theme.at + 1_000))
        assertFalse(FindMark.fresh(theme, theme.at + FindMark.EXPIRE_MS))
        FindMark.done(theme)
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
        // the BitTorrent lines too, and a line only marks itself for a target of its own page
        assertTrue(settings.substringAfter("private fun ItemRow(").substringBefore("\n}\n").contains(".findMark(item.label)"))
        val mark = src("ui/FindMark.kt")
        assertTrue(mark.contains("(page == null || page == it.page) && FindMark.fresh(it) && FindMark.matches(title, it)"))
        assertTrue(settings.contains("CompositionLocalProvider(LocalFindPage provides (page ?: \"\"))"))
        assertTrue(src("ui/NetworkPages.kt").contains("CompositionLocalProvider(LocalFindPage provides page)"))
        // a list that never finds the line forgets the target
        assertTrue(mark.contains("if (FindMark.found.value != mine.serial) FindMark.done(mine)"))
        // a tap on a setting asks for its mark on its page
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("FindMark.ask(e.title, rest.substringBefore(':'))") && ui.contains("FindMark.ask(e.title, \"bt\")"))
    }

    @Test fun oa31BackComesBackToTheSearchWithTheSameInput() {
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("vm.findOpened(typed, limited, filters)"))
        assertTrue(ui.contains("var q by rememberSaveable { mutableStateOf(initial) }") && ui.contains("var filters by rememberSaveable { mutableStateOf(initialFilters) }"))
        val back = src("ui/FindMark.kt").substringAfter("fun FindBack(")
        assertTrue(back.contains("key(r.serial, page)") && back.contains("vm.findReturnUsed()\n                vm.openFind(r.query, r.scope, r.filters)"))
        // composed after the page, so its « Retour » is the one called
        val activity = src("MainActivity.kt")
        assertTrue(activity.indexOf("fr.lillite.partage.ui.FindBack(vm, page)") > activity.indexOf("fr.lillite.partage.ui.KeptPages(page)"))
        assertTrue(activity.contains("fr.lillite.partage.ui.FindHost(vm, started, ::show)"))
        // another tab shown, or a page opened by the user, forgets it
        assertTrue(activity.contains("fun pick(next: String) {\n        vm.findReturnUsed()\n        tab = next"))
        // the bar, the rail, the permanent drawer of very wide windows (GE-4) and « Plus » all go through pick
        assertEquals(4, Regex("""badge, ::pick""").findAll(activity).count())
        assertTrue(activity.contains("if (intent?.getBooleanExtra(Shortcuts.EXTRA_FIND, false) == true) {\n            vm.openFind()"))
        assertTrue(activity.contains("vm.findPageChanged(tab)"))
        val vm = src("MainViewModel.kt")
        assertTrue(vm.contains("fun findPageChanged(tab: String) { _findReturn.value?.tab?.let { if (it != tab) _findReturn.value = null } }"))
        assertTrue(src("ui/NetworkPages.kt").contains("root(pages.stack.query) {\n                    vm.findReturnUsed()\n                    pages.open(it)"))
        assertTrue(src("ui/SettingsScreen.kt").contains("SettingsPage(vm, bt, p) { vm.findReturnUsed(); go(it) }"))
    }

    @Test fun oa36FromANetworkAndFromTheIcon() {
        val pages = src("ui/NetworkPages.kt")
        assertTrue(pages.contains("""NETWORK_SCOPE[tab]?.takeIf { sub == "Réglages" }?.let { network ->""") && pages.contains("FindInNetwork(vm, network)"))
        assertTrue(pages.contains("vm.openFind(scope = network)"))
        assertEquals(mapOf(fr.lillite.partage.Tabs.TORRENTS to "BitTorrent", fr.lillite.partage.Tabs.EMULE to "eMule"), fr.lillite.partage.ui.NETWORK_SCOPE)
        // limited to the network's lines, until « Chercher dans toute l'appli »
        val ui = src("ui/UniversalSearch.kt")
        assertTrue(ui.contains("filter { limited == null || it.path.firstOrNull() == limited }"))
        assertTrue(ui.contains("TextButton({ limited = null }, Modifier.testTag(\"partout-toute-appli\"))"))
        // at the top of the Réglages, with what is typed in their own search
        val home = src("ui/SettingsScreen.kt").substringAfter("private fun Home(").substringBefore("\n}\n")
        assertTrue(home.contains("{ vm.openFind(query) }") && home.indexOf("reglages-partout") < home.indexOf("OutlinedTextField("))
        // the icon's shortcut, opened by the main activity
        val shortcuts = src("Shortcuts.kt")
        assertTrue(shortcuts.contains("ShortcutInfoCompat.Builder(context, \"rechercher-partout\")") && shortcuts.contains("putExtra(EXTRA_FIND, true)"))
        // after the existing ones (none of them pushed out where Android gives few places), before the BitTorrent actions
        assertTrue(shortcuts.indexOf("Builder(context, \"rechercher-partout\")") > shortcuts.indexOf("Builder(context, \"creer-torrent\")"))
        assertTrue(shortcuts.indexOf("Builder(context, \"rechercher-partout\")") < shortcuts.indexOf("add(btAction(context, \"bt-magnet\""))
        assertTrue(src("MainActivity.kt").contains("Shortcuts.EXTRA_FIND, false) == true) {\n            vm.openFind()\n            return"))
    }
}
