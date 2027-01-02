package fr.lillite.partage.nav

import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.nav.PageRegistry.Host
import fr.lillite.partage.nav.PageRegistry.NetworkPlace
import fr.lillite.partage.networks.Family
import fr.lillite.partage.networks.NetworkCatalog
import fr.lillite.partage.ui.BT_TOOLS
import fr.lillite.partage.ui.BT_TOOLS_ELSEWHERE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Lot 3b of the cahier OA: « Réseaux et sources » spread over its single places, nothing lost
 * (OA-23), the wish list and the private trackers' accounts in Recherche, the RSS feeds in Flux,
 * the statistics in BitTorrent, the files settings in Mes fichiers (OA-26) and the rule of the
 * register for every network (OA-22).
 */
class SpreadPagesTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")

    // CF-62 (lot L3): the texts moved to the strings files are read back in place, in French
    private fun src(name: String) = fr.lillite.partage.i18n.SourceTexts.resolve(File(main, name).readText())
    private val home = src("ui/SettingsScreen.kt").substringAfter("private fun Home(").substringBefore("\n}\n")

    @Test fun oa23TheOldRouteOfReseauxEtSourcesOpensTousLesReseaux() {
        assertEquals("allnetworks", PageRegistry.resolve("networks")!!.id)
        assertTrue(src("ui/SettingsScreen.kt").contains(""""allnetworks", "networks" -> AllNetworksScreen(vm)"""))
        // the page itself is gone, its entry too; every one of its parts is somewhere else
        assertFalse(src("ui/NetworksScreen.kt").contains("fun NetworksScreen("))
        assertFalse(home.contains("open(\"networks\")"))
        // its words still find the page that holds its lines
        val words = PageRegistry.resolve("allnetworks")!!.keywords
        listOf("réseaux et sources", "wi-fi uniquement", "connexion instable", "ipv6").forEach { assertTrue(it, it in words) }
    }

    @Test fun oa23EverySwitchOfReseauxEtSourcesExistsAtItsNewPlace() {
        // the networks, Wi-Fi uniquement, connexion instable, IPv6 firewall: lines of Tous les réseaux
        val keys = NetworkCatalog.items.flatMap { it.keys }.toSet()
        listOf("bittorrent", "ed2k", "kad", "wifiOnly", "poorLink", "ipv6Firewall").forEach { assertTrue(it, it in keys) }
        listOf("link.wifiOnly", "link.poor", "link.ipv6Firewall").forEach { assertEquals(it, Family.CONNECTION, NetworkCatalog.item(it)!!.family) }
        assertEquals("Commun à tous les réseaux", Family.CONNECTION.title)
        // the encryption and the anonymous mode of BitTorrent: BitTorrent › Réglages › Sécurité
        listOf("encryption", "anonymousMode").forEach { k ->
            assertEquals(k, "SECURITY", BtSettingsCatalog.items.single { it.key == k }.section.name)
        }
        // the search sources, one by one, and the indexers: Recherche › Réglages de la recherche › Sources
        val sources = src("ui/NetworksScreen.kt").substringAfter("fun SearchSourcesSection(")
        listOf("settings.internetArchive", "settings.peertube", "vm.engines.publicSources().forEach", "settings.indexers.forEachIndexed", "addIndexer = true", "Indexer(name.trim(), url, key, kind = kind)").forEach {
            assertTrue(it, sources.contains(it))
        }
        val options = src("ui/SearchScreen.kt").substringAfter("private fun SearchOptionsDialog(")
        // at the top when they were asked, at the end otherwise (the other search settings stay first)
        assertTrue(options.contains("if (sourcesFirst) SearchSourcesSection(vm)") && options.contains("if (!sourcesFirst) SearchSourcesSection(vm)"))
        assertTrue(File(main, "ui/NetworksScreen.kt").readText().contains("R.string.up_networksscreen_bittorrent_votre_adresse"))
        // the choice of an eD2k server: eMule › Serveurs; the state of the engines: Tous les réseaux
        assertTrue(src("ui/EmuleServersTab.kt").contains("vm.connectEd2k("))
        assertTrue(src("ui/AllNetworksScreen.kt").contains("item(key = \"moteurs\") { EnginesStatus(vm) }"))
        listOf("StatusCard(\"BitTorrent\", bt)", "StatusCard(\"eMule (eD2k + Kad)\", ed2k)", "askLocalNetwork()", "ACTION_APPLICATION_DETAILS_SETTINGS").forEach {
            assertTrue(it, src("ui/NetworksScreen.kt").substringAfter("fun EnginesStatus(").substringBefore("fun SearchSourcesPage(").contains(it))
        }
        // the lines of Tous les réseaux lead there: the search family to its sources, the common lines have no other page
        assertEquals("search-sources", Family.SEARCH.page)
        assertNull(Family.CONNECTION.page)
        assertEquals(NetworkPlace("search", "Réglages de la recherche › Sources", root = false), PageRegistry.networkPlace("search-sources"))
        // the settings index of the universal search sends these lines to the sources, not to a page that is gone
        val index = File("build.gradle.kts").readText().substringAfter("val pages = mapOf(").substringBefore(")\n")
        assertTrue(index.contains(""""NetworksScreen.kt" to "search-sources""""))
        assertTrue(index.contains(""""SitesScreen.kt" to "privatetrackers""""))
    }

    @Test fun oa23TheMovedPagesOpenAtTheirSinglePlace() {
        assertEquals(NetworkPlace("search", "Liste de souhaits", root = false), PageRegistry.networkPlace("wishes"))
        assertEquals(NetworkPlace("search", "Sites › Comptes", root = false), PageRegistry.networkPlace("privatetrackers"))
        assertEquals(NetworkPlace("feed", "Gestion des flux et règles", root = false), PageRegistry.networkPlace("rss"))
        assertEquals(NetworkPlace("torrents", "Statistiques", root = true), PageRegistry.networkPlace("stats"))
        // a tool of Outils opens itself, not the list of the sub-tab
        listOf("create", "trackers", "seedbox").forEach { assertEquals(it, NetworkPlace("torrents", "Outils", root = false), PageRegistry.networkPlace(it)) }
        PageRegistry.SUB_TAB_ROOTS.forEach { assertTrue(it, PageRegistry.networkPlace(it)!!.root) }
        // the qBittorrent extensions: Recherche › Sites, since the BitTorrent work on them is merged
        assertEquals(NetworkPlace("search", "Sites › Extensions qBittorrent", root = false), PageRegistry.networkPlace("qbt-plugins"))
        // only BitTorrent hosts the statistics as a page place: eMule's own Statistiques sub-tab takes no request
        assertTrue("Statistiques" !in PageRegistry.NETWORK_SUBS)
        // each page moved is where the register says it is now
        listOf("wishes", "privatetrackers", "rss", "stats", "search-sources", "qbt-plugins").forEach { id ->
            val p = PageRegistry.resolve(id)!!
            assertEquals(id, p.target, p.now)
        }
        // and none of them is listed in Réglages any more
        listOf("open(\"rss\")", "open(\"wishes\")", "open(\"stats\")", "open(SettingsPages.PRIVATE_TRACKERS)", "open(SettingsPages.QBT_PLUGINS)").forEach { assertFalse(it, home.contains(it)) }
    }

    @Test fun oa23oa90RechercheAndFluxOpenWhatTheOldRoutesAsk() {
        val search = src("ui/SearchScreen.kt")
        listOf(
            "asked?.takeIf { it.tab == fr.lillite.partage.Tabs.SEARCH }", "\"wishes\" -> showWishes = true",
            "SettingsPages.PRIVATE_TRACKERS -> showAccounts = true", "sourcesFirst = true\n                showOptions = true", "vm.networkPageShown(r.serial)",
            "askedFrom?.let { vm.goBackTo(it) }", "SearchOptionsDialog(vm, sourcesFirst) { showOptions = false; sourcesFirst = false; askedDone() }",
        ).forEach { assertTrue(it, search.contains(it)) }
        // the wish list: its page here, and its button among the other lists, in the chip row that scrolls
        assertTrue(search.contains("{ showWishes = false; askedDone() }) { WishlistScreen(vm) }"))
        // drawn over the results, not instead of them: the results keep their state
        assertFalse(search.substringAfter("fun SearchScreen(").substringBefore("Box(modifier.fillMaxSize()) {").contains("if (showWishes)"))
        val saved = search.indexOf("Icons.Default.Bookmarks, \"Recherches enregistrées\"")
        val open = search.indexOf("Modifier.testTag(\"ouvrir-souhaits\")")
        assertTrue(saved > 0 && open > saved && open - saved < 300)
        // the field's row keeps its three buttons, so the field stays wide enough on a small screen, and its label stays on one line
        val fieldRow = search.substringAfter("OutlinedTextField(").substringBefore("val pastShown")
        assertEquals(3, Regex("IconButton\\(").findAll(fieldRow.substringAfter("keyboardActions")).count())
        assertTrue(fieldRow.contains("\"Mots-clés, empreinte ou lien ed2k\", maxLines = 1"))
        // the qBittorrent extensions: their page here, opened from the window of the sites (and from its old route);
        // closed, it goes back to that window, or to the tab the old route was asked from
        listOf(
            "SettingsPages.QBT_PLUGINS -> showQbt = true", "QbtPluginsScreen(", "qbtFromSites = true", "showSearchSites = true", "askedDone()",
            "SearchSitesButton(vm, s.sources, showSearchSites, { showSearchSites = it }, openQbt)", "SearchSitesButton(vm, null, showSearchSites, { showSearchSites = it }, openQbt)",
        ).forEach { assertTrue(it, search.contains(it)) }
        val sites = src("ui/SearchSitesDialog.kt").substringAfter("fun SearchSitesDialog(")
        assertTrue(sites.contains("if (onExtensions != null && tab != SitesTab.OTHER)") && sites.contains("Modifier.testTag(\"sites-extensions-qbt\")"))
        // one place: not in the other window of the sites (Réglages de la recherche › Sites de recherche)
        assertFalse(src("ui/SitesScreen.kt").contains("qbt_titre"))
        val feed = src("ui/FeedScreen.kt")
        listOf("asked?.takeIf { it.tab == fr.lillite.partage.Tabs.FEED }", "manage = true", "vm.networkPageShown(r.serial)", "askedFrom?.let { vm.goBackTo(it) }").forEach {
            assertTrue(it, feed.contains(it))
        }
    }

    @Test fun oa23TheStatisticsAreWholeInBitTorrent() {
        assertTrue(src("ui/BitTorrentScreen.kt").contains(""""Statistiques" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.TORRENTS, "Statistiques") { _, _ -> BtStatsTab(vm) }"""))
        val stats = src("ui/BtStatsTab.kt")
        assertTrue(stats.contains("Title(\"Depuis toujours\")"))
        assertTrue(stats.indexOf("Title(\"Depuis toujours\")") < stats.indexOf("Title(\"Cette session\")"))
        // the local DHT index in detail and the data sets of the old page came with it
        assertTrue(stats.contains("DhtIndexDetails(vm)"))
        val details = src("ui/ToolsScreens.kt").substringAfter("internal fun DhtIndexDetails(")
        listOf("Entonnoir de l'index", "Torrents indexés", "DataSetImport(vm)").forEach { assertTrue(it, details.contains(it)) }
        assertTrue(src("ui/ToolsScreens.kt").substringAfter("fun StatsScreen(").substringBefore("internal fun DhtIndexDetails(").contains("DhtIndexDetails(vm)"))
    }

    @Test fun oa23TheBitTorrentToolsNoLongerListThePagesThatLeft() {
        assertEquals(listOf("rss", "stats"), BT_TOOLS_ELSEWHERE)
        BT_TOOLS_ELSEWHERE.forEach { id ->
            assertFalse(id, id in BT_TOOLS.map { it.page })
            val p = PageRegistry.resolve(id)!!
            assertFalse(id, p.target.host == Host.BITTORRENT && p.target.path.startsWith("Outils"))
        }
    }

    @Test fun oa26MesFichiersHasTheSettingsAndToolsOfTheFiles() {
        val library = src("ui/FilesScreens.kt").substringAfter("fun LibraryScreen(").substringBefore("internal fun FailedCopyLine(")
        assertTrue(library.contains("Modifier.testTag(\"fichiers-outils\")"))
        listOf(""""fichiers" to "Fichiers terminés"""", """"empreintes" to "Empreintes d'un fichier"""", """"espace" to "Place occupée"""", """"corbeille" to "Corbeille"""").forEach {
            assertTrue(it, library.contains(it))
        }
        listOf("FilesSettingsScreen(vm)", "FingerprintScreen(vm)", "SpaceScreen(vm)", "TrashScreen(vm)").forEach { assertTrue(it, library.contains(it)) }
        // they stay settings of the app, in Réglages › Fichiers too (OA-7)
        listOf("open(\"files\")", "open(\"fingerprint\")", "open(\"space\")", "open(\"trash\")").forEach { assertTrue(it, home.contains(it)) }
    }

    @Test fun oa22EveryNetworkHasItsReglagesSubTab() {
        assertEquals(emptyList<Host>(), PageRegistry.networksWithoutSettings())
        // and the tabs really show them
        assertTrue("Réglages" in fr.lillite.partage.ui.BT_SUB_TABS && "Outils" in fr.lillite.partage.ui.BT_SUB_TABS)
        assertTrue("Réglages" in fr.lillite.partage.ui.EMULE_PAGE_TABS && "Outils" in fr.lillite.partage.ui.EMULE_PAGE_TABS)
        PageRegistry.NETWORK_HOSTS.forEach { h ->
            assertTrue(h.label, PageRegistry.pages.any { it.target == PageRegistry.Place(h, "Réglages") })
            assertTrue(h.label, PageRegistry.pages.any { it.target.host == h && it.target.path.startsWith("Outils") })
        }
    }
}
