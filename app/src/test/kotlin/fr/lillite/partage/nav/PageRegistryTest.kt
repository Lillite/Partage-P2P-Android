package fr.lillite.partage.nav

import fr.lillite.partage.Tabs
import fr.lillite.partage.bittorrent.SettingItem
import fr.lillite.partage.core.normalize
import fr.lillite.partage.nav.PageRegistry.Host
import fr.lillite.partage.nav.PageRegistry.Kind
import fr.lillite.partage.ui.BT_TOOLS
import fr.lillite.partage.ui.BtAutomationPages
import fr.lillite.partage.ui.DIAGNOSTIC_TITLE
import fr.lillite.partage.ui.PAGES
import fr.lillite.partage.ui.SettingsPages
import fr.lillite.partage.ui.pageTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cahier OA, lot 1: the page register (OA-5) knows every page once, each page has one single
 * place (OA-2, OA-7), and every route used anywhere in the app still leads to a page (OA-1, OA-90).
 * The routes of the screens are Compose code: they are read from the sources, as the « rien
 * retiré » rule asks.
 */
class PageRegistryTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")
    private val constants = mapOf(
        "SettingsPages.PUBLIC_TRACKERS" to SettingsPages.PUBLIC_TRACKERS,
        "SettingsPages.PRIVATE_TRACKERS" to SettingsPages.PRIVATE_TRACKERS,
        "SettingsPages.QBT_PLUGINS" to SettingsPages.QBT_PLUGINS,
        "BtAutomationPages.AUTOMATION" to BtAutomationPages.AUTOMATION,
        "BtAutomationPages.RATES" to BtAutomationPages.RATES,
        "BtAutomationPages.SECURITY" to BtAutomationPages.SECURITY,
    )

    /** Keys of every branch of the routing `when` of Réglages, constants resolved to their value. */
    private fun settingsRoutes(): List<String> {
        // OA-19: the routing `when` is the page router shared by Réglages and the network sub-tabs
        val body = File(main, "ui/SettingsScreen.kt").readText().substringAfter("internal fun SettingsPage(").substringAfter("when (p) {").substringBefore("\n}\n")
        val branch = Regex("""^\s+((?:"[^"]+"|[A-Za-z]+\.[A-Z_]+)(?:,\s*(?:"[^"]+"|[A-Za-z]+\.[A-Z_]+))*) ->""", RegexOption.MULTILINE)
        return branch.findAll(body).flatMap { m ->
            m.groupValues[1].split(',').map { it.trim() }.map { k -> if (k.startsWith('"')) k.trim('"') else constants.getValue(k) }
        }.toList()
    }

    @Test fun oa5EachPageIsDeclaredOnce() {
        val keys = PageRegistry.pages.map { it.kind to it.id }
        assertEquals("pages en double", emptySet<Any>(), keys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys)
        // an alias never hides another page's own id
        val ids = PageRegistry.pages.filter { it.kind == Kind.SETTINGS_ROUTE }.map { it.id }.toSet()
        val aliases = PageRegistry.pages.flatMap { it.aliases }
        assertEquals(emptySet<String>(), aliases.filter { it in ids }.toSet())
        assertEquals(aliases.size, aliases.toSet().size)
    }

    @Test fun oa90EveryRouteOfReglagesIsInTheRegister() {
        val routes = settingsRoutes()
        assertTrue("routes lues : $routes", routes.size > 40)
        val missing = routes.filter { PageRegistry.resolve(it) == null }
        assertEquals("routes de Réglages absentes du registre", emptyList<String>(), missing)
    }

    @Test fun oa90EveryRouteOfTheRegisterOpensAPage() {
        val handled = settingsRoutes().toSet() + SettingItem.Section.entries.map { it.name }
        val orphans = PageRegistry.routes.filter { it !in handled }
        assertEquals("routes du registre sans page dans Réglages", emptyList<String>(), orphans)
    }

    @Test fun oa90TheEightBitTorrentSectionsAreKnown() {
        SettingItem.Section.entries.forEach { s ->
            val p = PageRegistry.resolve(s.name)
            assertNotNull(s.name, p)
            assertEquals(s.title, p!!.title)
            assertEquals(Host.BITTORRENT, p.target.host)
        }
    }

    @Test fun oa90EveryOpenSettingsCallOfTheAppIsKnown() {
        val call = Regex("""openSettings\("([^"]+)"""")
        val used = main.walkTopDown().filter { it.extension == "kt" }.flatMap { f -> call.findAll(f.readText()).map { it.groupValues[1] to f.name } }.toList()
        assertTrue("appels lus : $used", used.size >= 8)
        val unknown = used.filter { PageRegistry.resolve(it.first) == null }
        assertEquals(emptyList<Pair<String, String>>(), unknown)
        // routes reached through a list: the BitTorrent tools and the pages of the universal search
        BT_TOOLS.forEach { assertNotNull(it.page, PageRegistry.resolve(it.page)) }
        PAGES.forEach { (title, route) -> assertNotNull("$title → $route", PageRegistry.resolve(route)) }
        // the « Tous les réseaux » families (RX-12) and the pages of the generated settings index
        fr.lillite.partage.networks.Family.entries.mapNotNull { it.page }.forEach { assertNotNull(it, PageRegistry.resolve(it)) }
        val index = File("build.gradle.kts").readText().substringAfter("val pages = mapOf(").substringBefore(")\n")
        val indexPages = Regex(""""[A-Za-z]+\.kt" to "([^"]+)"""").findAll(index).map { it.groupValues[1] }.toList()
        assertTrue("pages de l'index lues : $indexPages", indexPages.size >= 5)
        indexPages.forEach { assertNotNull(it, PageRegistry.resolve(it)) }
    }

    @Test fun oa30TheUniversalSearchUsesTheWordsOfEveryPage() {
        // every page of the register is in the index of the universal search, with its words (lot 4: find/AppFind.kt)
        val ids = fr.lillite.partage.find.AppFind.pages().map { it.id }
        PageRegistry.searchable().forEach { assertTrue(it.id, "route:" + it.id in ids) }
        PageRegistry.searchable().filter { it.keywords.isNotEmpty() }.forEach { p ->
            assertTrue(p.id, fr.lillite.partage.find.AppFind.pages().single { it.id == "route:" + p.id }.words.containsAll(p.keywords))
        }
        // no page is left out because it is also in PAGES: one line per route
        assertTrue(File(main, "find/FindModel.kt").readText().contains("(AppFind.pages() + legacyPages()).distinctBy { it.id }"))
    }

    @Test fun oa90AnUnknownRouteNeverOpensAnEmptyPage() {
        assertEquals(null, PageRegistry.resolve("page-qui-n-existe-pas"))
        val vm = File(main, "MainViewModel.kt").readText().substringAfter("fun openSettings(").substringBefore("\n    }\n")
        assertTrue(vm, vm.contains("PageRegistry.resolve(page)") && vm.contains("if (known) page else null"))
    }

    @Test fun oa91EveryTabIsInTheRegister() {
        val tabs = PageRegistry.pages.filter { it.kind == Kind.TAB }.map { it.id }
        assertEquals(Tabs.ALL.toSet(), tabs.toSet())
        Tabs.ALL.forEach { assertNotNull(it, PageRegistry.tab(it)) }
    }

    @Test fun oa90TheTitlesAreTheOnesShownToday() {
        PageRegistry.pages.filter { it.kind == Kind.SETTINGS_ROUTE && it.aliases.isEmpty() && it.id != "emule" }.forEach { p ->
            assertEquals(p.id, pageTitle(p.id), p.title)
        }
        // the two pages whose list title differs from their page header
        assertEquals("eMule", pageTitle("emule"))
        val hub = PageRegistry.resolve("diagnostic")!!
        assertEquals(DIAGNOSTIC_TITLE, hub.title)
        (hub.aliases + "diagnostic").forEach { assertEquals(it, DIAGNOSTIC_TITLE, pageTitle(it)) }
    }

    @Test fun oa2OnePageHasOneSinglePlace() {
        // the same screen may be declared under two kinds (a tab and a settings route): one target only
        val byTitle = PageRegistry.pages.groupBy { it.title }
        byTitle.forEach { (title, same) -> assertEquals(title, 1, same.map { it.target }.toSet().size) }
        PageRegistry.pages.forEach { assertTrue(it.id, it.title.isNotBlank()) }
    }

    @Test fun oa7NoNetworkPageStaysInTheAppSettings() {
        val networkWords = listOf("bittorrent", "emule", "libtorrent", "torrent")
        val left = PageRegistry.pages.filter { p ->
            p.target.host == Host.SETTINGS && networkWords.any { normalize(p.title).contains(it) }
        }
        assertEquals(emptyList<PageRegistry.AppPage>(), left)
        assertEquals(Place(Host.EMULE, "Réglages"), PageRegistry.resolve("emule")!!.target)
        listOf("create", "trackers", "seedbox").forEach { assertEquals(it, Place(Host.BITTORRENT, "Outils"), PageRegistry.resolve(it)!!.target) }
    }

    @Test fun oa63TheAdvancedConnectionPagesTakeTheirReservedPlaces() {
        // lot 6f of the cahier CX filled the three places lot 1 reserved: now routes, with the same target
        assertEquals(emptyList<PageRegistry.AppPage>(), PageRegistry.pages.filter { it.kind == Kind.PLANNED })
        val bt = PageRegistry.resolve("bt-connexion-avancee")!!
        assertEquals(Place(Host.BITTORRENT, "Réglages › Connexion › Connexion avancée"), bt.target)
        assertEquals(Place(Host.EMULE, "Réglages › Connexion › Connexion avancée"), PageRegistry.resolve("emule-connexion-avancee")!!.target)
        assertEquals(Place(Host.SETTINGS, "Tous les réseaux › État des ports"), PageRegistry.resolve("ports-tous-les-reseaux")!!.target)
        // found by the words of the ports
        val found = PageRegistry.searchable().filter { PageRegistry.matches(it, normalize("upnp"), ::normalize) }.map { it.id }
        assertTrue(found.toString(), found.containsAll(listOf("bt-connexion-avancee", "emule-connexion-avancee", "ports-tous-les-reseaux")))
    }

    @Test fun oa30TheRegisterFindsPagesByTheirWords() {
        fun find(q: String) = PageRegistry.searchable().filter { PageRegistry.matches(it, normalize(q), ::normalize) }.map { it.id }
        assertTrue(find("tasker").contains("commands"))
        assertTrue(find("tortue").contains("schedule"))
        assertTrue(find("passkey").contains("privatetrackers"))
        assertEquals(emptyList<String>(), find("x"))
    }

    private fun Place(host: Host, path: String = "") = PageRegistry.Place(host, path)
}
