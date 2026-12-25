package fr.lillite.partage.nav

import fr.lillite.partage.bittorrent.SettingItem
import fr.lillite.partage.nav.PageRegistry.Host
import fr.lillite.partage.nav.PageRegistry.NetworkPlace
import fr.lillite.partage.ui.BT_SUB_TABS
import fr.lillite.partage.ui.BT_TOOLS
import fr.lillite.partage.ui.BT_TOOLS_MOVED
import fr.lillite.partage.ui.EMULE_FAMILIES
import fr.lillite.partage.ui.EMULE_PAGE_TABS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cahier OA, lot 3 (part a): the settings of each network live in its tab, sub-tab Réglages, by
 * family; its tools in its sub-tab Outils; Réglages keeps the app's own settings; every old route
 * still opens its page, at the new place. Screens are Compose code: read from the sources.
 */
class NetworkSettingsTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")
    private fun src(name: String) = fr.lillite.partage.i18n.SourceTexts.resolve(File(main, name).readText())

    @Test fun oa19BitTorrentHasAReglagesSubTabLastAfterOutils() {
        assertEquals(listOf("Outils", "Réglages"), BT_SUB_TABS.takeLast(2))
        val screen = src("ui/BitTorrentScreen.kt")
        assertTrue(screen.contains(""""Réglages" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.TORRENTS, "Réglages")"""))
        assertTrue(screen.contains("BtSettingsHome(vm,"))
        // the BitTorrent search of settings and the profile are in it
        val home = src("ui/SettingsScreen.kt").substringAfter("internal fun BtSettingsHome(").substringBefore("\n}\n")
        assertTrue(home.contains("BtSettingsCatalog.search(typed)") && home.contains("BtProfileDialog(vm, bt)"))
        assertTrue(home.contains("PageRegistry.families(fr.lillite.partage.nav.PageRegistry.Host.BITTORRENT)"))
    }

    @Test fun oa60EveryBitTorrentPageHasOneFamilyInTheOrderOfTheCahier() {
        val families = PageRegistry.families(Host.BITTORRENT)
        assertEquals(listOf("Connexion", "Débits", "Sécurité", "Automatisation", "Avancé"), families.map { it.first })
        val placed = families.flatMap { (_, pages) -> pages.map { it.id } }
        assertEquals("une page dans deux familles", placed.size, placed.toSet().size)
        // every section of the catalogue, every BitTorrent settings page of the register
        SettingItem.Section.entries.forEach { assertTrue(it.name, it.name in placed) }
        listOf("bt-security", "ipfilter", "schedule", "bt-automation", "organize", "bt-rates", "raw", "bt-connexion-avancee").forEach { assertTrue(it, it in placed) }
        // the table of the cahier: sections first in their family
        assertEquals(listOf("CONNECTION", "DISCOVERY", "bt-connexion-avancee"), families.first { it.first == "Connexion" }.second.map { it.id })
        assertEquals(listOf("SECURITY", "ipfilter", "bt-security").toSet(), families.first { it.first == "Sécurité" }.second.map { it.id }.toSet())
        assertEquals(listOf("ADVANCED", "raw"), families.first { it.first == "Avancé" }.second.map { it.id })
        assertEquals(listOf("Profil", "Connexion", "Débits", "Sécurité", "Automatisation", "Avancé"), PageRegistry.FAMILIES)
    }

    @Test fun oa19OutilsGivesOneLinkToTheSettingsInsteadOfTheEightSections() {
        val tools = src("ui/BtToolsTab.kt")
        assertFalse(tools.contains("SettingItem.Section.entries"))
        assertTrue(tools.contains("ToolEntry(shownPageTitle(\"bt-reglages\")"))
        // the pages that left the list are in Réglages, by family, and still open by their route
        val placed = PageRegistry.families(Host.BITTORRENT).flatMap { it.second }.map { it.id }
        BT_TOOLS_MOVED.forEach { assertTrue(it, it in placed && it !in BT_TOOLS.map { t -> t.page }) }
        BT_TOOLS.forEach { assertTrue(it.page, PageRegistry.resolve(it.page) != null) }
    }

    @Test fun oa20Oa62EmuleHasOutilsAndReglages() {
        assertEquals(listOf("Outils", "Réglages"), EMULE_PAGE_TABS)
        val screen = src("ui/EmuleScreen.kt")
        assertTrue(screen.contains("+ EMULE_PAGE_TABS"))
        assertTrue(screen.contains(""""Réglages" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.EMULE, "Réglages") { _, _ -> EmuleSettingsScreen(vm) }"""))
        assertTrue(screen.contains(""""Outils" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.EMULE, "Outils") { _, _ -> EmuleToolsTab(vm) }"""))
        // the two tools left the top of the settings page for Outils: one place each
        val tools = src("ui/NetworkPages.kt").substringAfter("internal fun EmuleToolsTab(")
        assertTrue(tools.contains("EmuleHealthScreen(vm)") && tools.contains("EmuleOnboardingDialog(vm)"))
        val settings = src("ui/EmuleSettingsScreen.kt")
        assertFalse(settings.contains("EmuleHealthScreen(vm)") || settings.contains("EmuleOnboardingDialog(vm)"))
        // the banner still opens « État d'eMule »
        assertTrue(screen.contains("EmuleHealthScreen(vm)"))
    }

    @Test fun oa60EmuleSettingsAreByFamilyInTheOrderOfTheCahier() {
        // the families of eMule › Réglages, Profil at the top then the others, in the order of PageRegistry.FAMILIES
        assertEquals(PageRegistry.FAMILIES.drop(1), EMULE_FAMILIES.map { it.first })
        val screen = src("ui/EmuleSettingsScreen.kt").substringAfter("fun EmuleSettingsScreen(").substringBefore("\n/** Simple mode")
        val titles = Regex("""FamilyTitle\("([^"]+)"\)""").findAll(screen).map { it.groupValues[1] }.toList()
        assertEquals(PageRegistry.FAMILIES, titles)
        // every section of the expert mode once, in its family, families in order (a section keeps its name)
        val expert = screen.substringAfter("Switch2(\"Mode expert\"").substringAfter("} else {")
        val sections = Regex("""Heading\("([^"]+)"\)""").findAll(expert).map { it.groupValues[1] }.toList()
        assertEquals(EMULE_FAMILIES.flatMap { it.second }, sections)
        EMULE_FAMILIES.forEach { (family, names) ->
            val at = expert.indexOf("FamilyTitle(\"$family\")")
            names.forEach { n -> assertTrue("$n dans $family", expert.indexOf("Heading(\"$n\")") > at) }
        }
        // the advanced connection of lot 6f: in Connexion, first of its lines; in simple mode, first of the page, which keeps its look
        val connexion = expert.substringAfter("FamilyTitle(\"Connexion\")").substringBefore("Heading(\"Connexion\")")
        assertTrue(connexion.contains("AdvancedConnectionEntry(vm)"))
        val top = screen.substringBefore("Switch2(")
        // (OA-42: the expert families also show when the simple mode is unfolded on the spot)
        assertTrue(top.contains("if (full) {") && top.contains("FamilyTitle(") && top.contains("// CX-43: in simple mode, first of the lines"))
        assertTrue(top.substringAfter("} else {").trimStart().substringAfter("\n").trimStart().startsWith("AdvancedConnectionEntry(vm)"))
    }

    @Test fun oa90TheOldRoutesOpenTheirPageAtItsNewPlace() {
        assertEquals(NetworkPlace("torrents", "Réglages", root = false), PageRegistry.networkPlace("CONNECTION"))
        assertEquals(NetworkPlace("torrents", "Réglages", root = false), PageRegistry.networkPlace("ipfilter"))
        assertEquals(NetworkPlace("torrents", "Réglages", root = true), PageRegistry.networkPlace("bt-reglages"))
        assertEquals(NetworkPlace("torrents", "Outils", root = false), PageRegistry.networkPlace("create"))
        assertEquals(NetworkPlace("emule", "Réglages", root = true), PageRegistry.networkPlace("emule"))
        assertEquals(NetworkPlace("emule", "Réglages", root = false), PageRegistry.networkPlace("emule-connexion-avancee"))
        // the app's own pages, and those that move in a later lot, stay in Réglages (lot 3b: see SpreadPagesTest)
        listOf("app", "display", "allnetworks", "networks", "protection", "diagnostic", "journal", "webui", "remote-notify").forEach {
            assertNull(it, PageRegistry.networkPlace(it))
        }
        assertNull(PageRegistry.networkPlace("inconnue"))
        // openSettings sends them there, with the query and the tab to go back to
        val vm = src("MainViewModel.kt").substringAfter("fun openSettings(page: String?, query: String = \"\") {")
        assertTrue(vm.substringBefore("val known").contains("openNetworkPage(np.tab, np.sub, if (np.root) null else page, query)"))
        assertTrue(src("ui/NetworkPages.kt").contains("if (stack.size == 1) origin?.let { vm.goBackTo(it) }"))
        // a page that moved is where the register says it is now
        PageRegistry.pages.filter { it.target.host in setOf(Host.BITTORRENT, Host.EMULE) && it.target.path.substringBefore(" › ") in PageRegistry.NETWORK_SUBS }
            .forEach { assertEquals(it.id, it.target, it.now) }
    }

    @Test fun oa23ReglagesNoLongerListsThePagesOfTheNetworks() {
        val home = src("ui/SettingsScreen.kt").substringAfter("private fun Home(").substringBefore("\n}\n")
        val gone = listOf(
            "open(s.name)", "open(\"create\")", "open(\"organize\")", "open(BtAutomationPages.AUTOMATION) }\n", "open(SettingsPages.PUBLIC_TRACKERS)", "open(\"ipfilter\")",
            "open(\"schedule\")", "open(\"seedbox\")", "open(\"library\")", "open(\"transfers\")", "open(\"emule\")", "open(\"raw\")",
        )
        gone.forEach { assertFalse(it, home.contains(it)) }
        // the app's own settings stay, Tous les réseaux first
        val kept = listOf(
            "open(\"allnetworks\")", "open(\"display\")", "open(\"app\")", "open(\"protection\")", "open(\"files\")", "open(\"trash\")", "open(\"backup\")", "open(\"help\")",
            "open(\"origins\")", "open(\"webui\")",
        )
        kept.forEach { assertTrue(it, home.contains(it)) }
        // in the list itself (the search results above it have their own order)
        val list = home.substringAfter("return@LazyColumn")
        assertTrue(list.indexOf("open(\"allnetworks\")") in 0 until list.indexOf("open(\"display\")"))
        // a network page found by the search of Réglages opens in its tab
        assertTrue(src("ui/SettingsScreen.kt").contains("if (fr.lillite.partage.nav.PageRegistry.networkPlace(r) != null) vm.openSettings(r) else page = r"))
    }

    @Test fun oa24EveryNetworkLineOfTousLesReseauxHasAReglagesButton() {
        assertEquals("bt-reglages", fr.lillite.partage.networks.Family.BITTORRENT.page)
        assertEquals("emule", fr.lillite.partage.networks.Family.EMULE.page)
        val header = src("ui/AllNetworksScreen.kt").substringAfter("private fun FamilyHeader(").substringBefore("if (expanded) FlowRow")
        assertTrue(header.contains("R.string.oa_reglages))"))
        // both lead to the network tab through the register
        assertEquals(NetworkPlace("torrents", "Réglages", root = true), PageRegistry.networkPlace(fr.lillite.partage.networks.Family.BITTORRENT.page!!))
        assertEquals(NetworkPlace("torrents", "Réglages", root = false), PageRegistry.networkPlace(fr.lillite.partage.networks.Family.I2P.page!!))
    }

    @Test fun oa90BackFromANetworkSubTabOpenedElsewhereReturnsThereWithoutPingPong() {
        val host = src("ui/NetworkPages.kt")
        // the sub-tab itself (Tous les réseaux › Réglages) keeps its origin too
        assertTrue(host.contains("origin = r.from\n"))
        assertTrue(host.contains("BackHandler(enabled = stack.isEmpty() && origin != null)"))
        // a page asked from the same sub-tab is added on top: the way back stays (CX-43)
        assertTrue(host.contains("if (r.from == null && stack.isNotEmpty())"))
        // going back does not record the page left as the one to come back to (MainActivity « before »)
        assertTrue(host.contains("vm.goBackTo(it)") && !host.contains("vm.goTo(it)"))
        assertTrue(src("MainActivity.kt").contains("LaunchedEffect(goBack)"))
    }

    @Test fun oa62Oa30TheToolsOfEmuleAndTheWordsOfTheRemovedEntriesAreStillFound() {
        assertEquals(NetworkPlace("emule", "Outils", root = true), PageRegistry.networkPlace("emule-outils"))
        val words = { id: String -> PageRegistry.resolve(id)!!.keywords }
        assertTrue(words("emule-outils").containsAll(listOf("état d'emule", "assistant emule")))
        assertTrue(words("seedbox").containsAll(listOf("flood", "aria2", "synology", "rtorrent")))
        assertTrue(words("create").contains("web seeds"))
        assertTrue(words("bt-security").containsAll(listOf("nat-pmp", "état d'i2p")))
        // the BitTorrent search finds every BitTorrent page, a BitTorrent setting of the universal search opens there
        assertTrue(src("ui/SettingsScreen.kt").contains("val pages = (BtAutomationPages.matches(typed) + btPages).distinct()"))
        val search = src("ui/UniversalSearch.kt")
        assertTrue(search.contains("""kind == "bt" -> {""") && search.substringAfter("""kind == "bt" -> {""").substringBefore("}").contains("""vm.openNetworkPage(Tabs.TORRENTS, "Réglages", null, e.title)"""))
    }

    @Test fun oa20TheEmuleSubTabIsKeptByNameWhenIrcComesOrGoes() {
        val screen = src("ui/EmuleScreen.kt")
        assertTrue(screen.contains("var shownName by rememberSaveable"))
        assertTrue(screen.contains("val tab = tabs.indexOf(shownName).takeIf { it >= 0 } ?: 0"))
    }
}
