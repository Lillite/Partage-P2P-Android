package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bottom bar and the « Plus » pages (cahier BB, then cahier OA lot 2) built from the saved
 * order and the saved bar size: one test per line.
 */
class TabsTest {
    @Test fun bb1PlusBadgeAddsUpTheBadgesOfItsPages() {
        val badges = mapOf("emule" to 3, "torrents" to 2, "settings" to 1, "search" to 7)
        // default bar: Réglages is behind « Plus »; Recherche is outside too, but on the Accueil
        assertEquals(1, Tabs.moreBadge(Tabs.ALL, { badges[it] ?: 0 }))
        // eMule moved behind « Plus »: its unread messages show on « Plus »
        val order = listOf("home", "feed", "torrents", "settings", "emule")
        assertEquals(3, Tabs.moreBadge(order, { badges[it] ?: 0 }))
    }

    @Test fun bb2EveryPageOutsideTheBarIsBehindPlusOrOnTheAccueil() {
        assertEquals(listOf("settings"), Tabs.more(Tabs.ALL))
        // an order saved before « Mes fichiers » and « Transferts » existed still lists every page
        val saved = listOf("home", "search", "feed", "torrents", "emule", "settings")
        assertEquals(Tabs.ALL.toSet(), (Tabs.bar(saved, 5) + Tabs.outside(saved, 5)).toSet())
        assertEquals(listOf("settings"), Tabs.more(saved, 5))
    }

    @Test fun bb3MovingAPageChangesTheBar() {
        val moved = Tabs.move(Tabs.ALL, Tabs.ALL.indexOf("settings"), 0)
        assertEquals(listOf("settings", "home", "feed", "torrents"), Tabs.bar(moved))
        assertEquals(listOf("emule"), Tabs.more(moved))
        // a move outside the list (first page « up », last page « down ») changes nothing
        assertEquals(Tabs.ALL, Tabs.move(Tabs.ALL, 0, -1))
        assertEquals(Tabs.ALL, Tabs.move(Tabs.ALL, Tabs.ALL.size - 1, Tabs.ALL.size))
    }

    @Test fun oa10TheBarHoldsOneToFivePages() {
        listOf(emptyList(), listOf("feed"), listOf("gone", "unknown"), Tabs.ALL, Tabs.ALL.reversed()).forEach { o ->
            assertEquals(Tabs.ALL.size, Tabs.order(o).size)
            (-3..9).forEach { n ->
                assertEquals(n.coerceIn(1, 5), Tabs.bar(o, n).size)
                // nothing lost: bar + outside is always every page, once
                assertEquals(Tabs.order(o), Tabs.bar(o, n) + Tabs.outside(o, n))
            }
        }
        assertEquals(5, Tabs.BAR)
        // the size travels with the order between synced devices (CF-90)
        val common = fr.lillite.partage.automation.Syncs.COMMON
        assertEquals(common.indexOf("tabOrder") + 1, common.indexOf("barSize"))
    }

    @Test fun oa11DefaultBarIsAccueilFluxTorrentsEmule() {
        assertEquals(4, Tabs.DEFAULT_BAR)
        assertEquals(listOf("home", "feed", "torrents", "emule"), Tabs.bar(Tabs.ALL, UserSettings().barSize))
        assertEquals("home", UserSettings().startTab)
        // a first launch keeps the new default after its single migration
        val fresh = migrate(UserSettings())
        assertEquals(Tabs.ALL, fresh.tabOrder)
        assertEquals(4, fresh.barSize)
        assertEquals(2, fresh.barVersion)
    }

    @Test fun oa12TheOldDefaultBarBecomesTheNewOneAndRechercheOpensFromTheAccueil() {
        val old = UserSettings(tabOrder = Tabs.BB_DEFAULT, barVersion = 1, startTab = "search")
        val now = migrate(old)
        assertEquals(listOf("home", "feed", "torrents", "emule"), Tabs.bar(now.tabOrder, now.barSize))
        assertEquals("home", now.startTab)
        // another opening page is kept
        assertEquals("emule", migrate(old.copy(startTab = "emule")).startTab)
        // the default of before the « Flux » page goes the same way
        val older = migrate(UserSettings(tabOrder = listOf("home", "search", "torrents", "emule", "settings")))
        assertEquals(listOf("home", "feed", "torrents", "emule"), Tabs.bar(older.tabOrder, older.barSize))
    }

    @Test fun oa12ABarTheUserChoseIsKeptExactly() {
        val mine = listOf("settings", "search", "home", "torrents", "emule", "feed", "files", "transfers")
        val s = migrate(UserSettings(tabOrder = mine, barVersion = 1, startTab = "search"))
        assertEquals(listOf("settings", "search", "home", "torrents", "emule"), Tabs.bar(s.tabOrder, s.barSize))
        assertEquals("search", s.startTab)
        // a saved bar in today's default order had five pages: it keeps them
        val same = migrate(UserSettings(tabOrder = Tabs.ALL, barVersion = 1))
        assertEquals(5, same.barSize)
        // a bar saved before the « Flux » page that becomes today's default order keeps its five pages
        val beforeFeed = migrate(UserSettings(tabOrder = listOf("home", "settings", "torrents", "emule", "search")))
        assertEquals(Tabs.ALL, beforeFeed.tabOrder)
        assertEquals(5, beforeFeed.barSize)
        // the migration runs once: a later choice of three pages stays
        val three = s.copy(barSize = 3)
        assertEquals(three, migrate(three))
    }

    @Test fun bb4AnOrderSavedBeforeTheFeedIsKeptTheFeedTakingTheSettingsPlace() {
        val old = Tabs.migrate(listOf("emule", "settings", "search", "home", "torrents"))
        assertEquals(listOf("emule", "feed", "search", "home", "torrents"), Tabs.bar(old, 5))
        assertEquals(listOf("settings"), Tabs.more(old, 5))
        val s = migrate(UserSettings(tabOrder = listOf("emule", "settings", "search", "home", "torrents")))
        assertEquals(listOf("emule", "feed", "search", "home", "torrents"), Tabs.bar(s.tabOrder, s.barSize))
    }

    @Test fun oa13ThePagesOfTheAccueilOpenAsideWithABackWay() {
        assertTrue(Tabs.isAside("search", Tabs.ALL))
        assertTrue(Tabs.isAside("files", Tabs.ALL))
        assertTrue(Tabs.isAside("transfers", Tabs.ALL))
        assertFalse(Tabs.isAside("settings", Tabs.ALL))
        assertFalse(Tabs.isAside("feed", Tabs.ALL))
        // a page of the Accueil put in the bar is a normal page again
        assertFalse(Tabs.isAside("search", listOf("search") + Tabs.ALL))
        val main = java.io.File("src/main/kotlin/fr/lillite/partage/MainActivity.kt").readText()
        assertTrue(main.contains("Tabs.isAside(id, prefs.tabOrder, prefs.barSize)") && main.contains("val aside = asideNow(tab)"))
        assertTrue(main.contains("Tabs.back(tab, before, prefs.startTab, aside, asideNow(prefs.startTab))"))
        assertTrue(main.contains("BackHandler(enabled = back != null)") && main.contains("R.string.oa_retour"))
    }

    @Test fun oa13BackFromAPageAsideNeverDoesNothingAndNeverLoops() {
        // opened from Torrents: back to Torrents
        assertEquals("torrents", Tabs.back("search", "torrents", "home", aside = true, startAside = false))
        // opened directly (opening page or a chain of Accueil pages): opening page, else Accueil
        assertEquals("home", Tabs.back("search", null, "search", aside = true, startAside = true))
        assertEquals("home", Tabs.back("search", "search", "search", aside = true, startAside = true))
        assertEquals("emule", Tabs.back("files", null, "emule", aside = true, startAside = false))
        // another page goes back to the opening page; the opening page itself leaves the app
        assertEquals("home", Tabs.back("feed", null, "home", aside = false, startAside = false))
        assertEquals(null, Tabs.back("home", null, "home", aside = false, startAside = false))
        // opening page aside: the Accueil leaves the app instead of sending back to it forever
        assertEquals("search", Tabs.back("feed", null, "search", aside = false, startAside = true))
        assertEquals(null, Tabs.back("home", null, "search", aside = false, startAside = true))
        val main = java.io.File("src/main/kotlin/fr/lillite/partage/MainActivity.kt").readText()
        // the rail listing every page shows no « Retour » header (OA-15)
        assertTrue(main.contains("!(wide && prefs.railAll) && Tabs.isAside("))
        assertTrue(main.contains("tab = back ?: Tabs.HOME"))
    }

    @Test fun oa14TheAccueilBadgeCarriesItsPagesOutsideTheBar() {
        val badges = mapOf("home" to 1, "transfers" to 2, "files" to 4, "settings" to 8)
        assertEquals(7, Tabs.homeBadge(Tabs.ALL, { badges[it] ?: 0 }))
        // Transferts put in the bar shows its own badge: the Accueil no longer carries it
        assertEquals(5, Tabs.homeBadge(listOf("home", "transfers") + Tabs.ALL, { badges[it] ?: 0 }, 2))
        // the Accueil itself behind « Plus »: « Plus » carries the badges of its pages too
        val noHome = listOf("feed", "torrents", "emule", "settings", "home")
        assertEquals(1 + 2 + 4 + 8, Tabs.moreBadge(noHome, { badges[it] ?: 0 }, 3))
    }

    @Test fun oa25PlusNoLongerRepeatsThePagesOfTheAccueilButTheyStayChoosable() {
        assertFalse(Tabs.more(Tabs.ALL).any { it in Tabs.ON_HOME })
        assertEquals(setOf("search", "files", "transfers"), Tabs.ON_HOME)
        // every page can still be put in the bar, Recherche, Mes fichiers and Transferts included
        Tabs.ALL.forEach { id -> assertEquals(id, Tabs.bar(Tabs.move(Tabs.ALL, Tabs.ALL.indexOf(id), 0), 1).single()) }
    }

    @Test fun oa92NoPageIsLost() {
        assertEquals(listOf("home", "feed", "torrents", "emule", "search", "settings", "files", "transfers").toSet(), Tabs.ALL.toSet())
        (1..5).forEach { n ->
            val reach = Tabs.bar(Tabs.ALL, n) + Tabs.more(Tabs.ALL, n) + Tabs.ON_HOME
            assertEquals(Tabs.ALL.toSet(), reach.toSet())
        }
    }

    @Test fun oa92BackupsAndSyncsFromBeforeTheReorganisationLoseNothing() {
        // a synced order from an older version (no bar size) is read as that version saved it
        val synced = Tabs.organize(UserSettings(tabOrder = Tabs.BB_DEFAULT, barVersion = 2, barSize = 4))
        assertEquals(listOf("home", "feed", "torrents", "emule"), Tabs.bar(synced.tabOrder, synced.barSize))
        val mine = listOf("emule", "torrents", "search", "home", "feed")
        val chosen = Tabs.organize(UserSettings(tabOrder = mine, barVersion = 2, barSize = 4))
        assertEquals(mine, Tabs.bar(chosen.tabOrder, chosen.barSize))
        val src = { n: String -> java.io.File("src/main/kotlin/fr/lillite/partage/automation/$n").readText() }
        assertTrue(src("Restores.kt").contains("fr.lillite.partage.migrate(prefs.fromJson("))
        val sync = src("Handovers.kt")
        assertTrue(sync.contains("common[\"barSize\"] == null"))
        assertTrue(sync.contains("Tabs.organize(s.copy(tabOrder = fr.lillite.partage.Tabs.migrate(s.tabOrder)))"))
        assertTrue(sync.contains("if (\"startTab\" in newer) o else o.copy(startTab = cur.startTab)"))
    }

    @Test fun bb5EveryPageHasItsOwnIdForTheKeptState() {
        // KeptPages keeps one state per page id: ids must be distinct, labels too
        assertEquals(Tabs.ALL.size, Tabs.ALL.toSet().size)
        assertEquals(Tabs.ALL.size, Tabs.ALL.map(Tabs::label).toSet().size)
    }

    @Test fun bb6TheOpeningPageCanBeAnyPage() {
        // the « Onglet d'ouverture » choice lists Tabs.order: bar, « Plus » and Accueil pages alike
        assertTrue(Tabs.order(Tabs.ALL).containsAll(Tabs.outside(Tabs.ALL)))
    }

    @Test fun bb7WideScreensUseTheRail() {
        assertFalse(Tabs.useRail(411))
        assertTrue(Tabs.useRail(600))
        assertTrue(Tabs.useRail(840))
        assertFalse(UserSettings().railAll)
    }

    @Test fun ge4VeryWideScreensUseAPermanentDrawer() {
        // a phone, a tablet in portrait and a tablet in landscape keep the bar or the rail
        assertFalse(Tabs.useDrawer(411))
        assertFalse(Tabs.useDrawer(840))
        assertFalse(Tabs.useDrawer(1199))
        // a large tablet in landscape, a desktop window: the drawer, which is still « wide » for the rest
        assertTrue(Tabs.useDrawer(1200) && Tabs.useRail(1200))
        val main = java.io.File("src/main/kotlin/fr/lillite/partage/MainActivity.kt").readText()
        assertTrue(main.contains("if (drawer) {\n            fr.lillite.partage.ui.PageDrawer("))
        val bar = java.io.File("src/main/kotlin/fr/lillite/partage/ui/PageBar.kt").readText()
        // same test tag as the bar and the rail: the tests that find a page by its name keep working
        assertTrue(bar.contains("PermanentDrawerSheet(Modifier.width(240.dp).testTag(\"navigation\")"))
    }

    @Test fun l9PageNamesAreShownInTheAppsLanguage() {
        // the French text of each page's resource is its journal name, and English has every one
        fun texts(folder: String): Map<String, String> {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(java.io.File("src/main/res/$folder/strings_grands_ecrans.xml"))
            val nodes = doc.getElementsByTagName("string")
            return (0 until nodes.length).associate { i -> nodes.item(i).attributes.getNamedItem("name").nodeValue to nodes.item(i).textContent }
        }
        val fr = texts("values")
        val en = texts("values-en")
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        val keys = Tabs.ALL.map { id -> names.getValue(Tabs.labelRes(id)) }
        assertEquals("one name per page", Tabs.ALL.size, keys.toSet().size)
        Tabs.ALL.zip(keys).forEach { (id, key) ->
            assertEquals(id, Tabs.label(id), fr[key])
            assertTrue("$key in English", !en[key].isNullOrBlank())
        }
        assertEquals("Home", en["ge_page_accueil"])
        assertEquals("Settings", en["ge_page_reglages"])
        // the bar, the rail, the drawer, « Plus » and its order dialog show the translated name, the journal keeps French
        val bar = java.io.File("src/main/kotlin/fr/lillite/partage/ui/PageBar.kt").readText()
        assertFalse(bar.contains("Tabs.label("))
        assertEquals(7, Regex("""shownTabLabel\(id\)""").findAll(bar).count())
        val main = java.io.File("src/main/kotlin/fr/lillite/partage/MainActivity.kt").readText()
        assertTrue(main.contains("Journal.action(\"onglet \" + Tabs.label(tab))"))
        assertFalse(java.io.File("src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt").readText().contains("Tabs.label("))
    }

    @Test fun aChosenOrderIsKeptAndUnknownPagesDropped() {
        val mine = listOf("settings", "feed", "gone", "home", "search", "emule", "torrents")
        assertEquals(listOf("settings", "feed", "home", "search", "emule"), Tabs.bar(mine, 5))
        assertEquals(listOf("torrents"), Tabs.more(mine, 5))
    }
}
