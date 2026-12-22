package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Réglages › Outils: « Trackers privés » opened the public trackers page, because both entries
 * used the same page key and the first branch of the `when` won. Each key now leads to one page.
 */
class SettingsPagesTest {
    private val source = File("src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt").readText()

    /** OA-19: the routing `when` lives in the page router shared by Réglages and the network sub-tabs. */
    private val router = "internal fun SettingsPage("

    private fun block(start: String) = source.substringAfter(start).substringBefore("\n}\n")

    /** The page keys of the `when` that starts at [start], constants resolved to their value. */
    private fun labels(start: String): List<String> {
        val body = block(start)
        val constants = mapOf(
            "SettingsPages.PUBLIC_TRACKERS" to SettingsPages.PUBLIC_TRACKERS,
            "SettingsPages.PRIVATE_TRACKERS" to SettingsPages.PRIVATE_TRACKERS,
        )
        return Regex("""^\s+("([^"]+)"|SettingsPages\.\w+) ->""", RegexOption.MULTILINE).findAll(body).map { m ->
            // any other SettingsPages constant (QBT_PLUGINS…) is read from the object itself
            m.groupValues[2].ifEmpty { constants[m.groupValues[1]] ?: constant(m.groupValues[1].removePrefix("SettingsPages.")) }
        }.toList()
    }

    private fun constant(name: String): String = SettingsPages::class.java.getDeclaredField(name).apply { isAccessible = true }.get(null) as String

    private fun duplicates(list: List<String>) = list.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    @Test fun publicAndPrivateTrackersHaveTwoDifferentKeys() {
        assertNotEquals(SettingsPages.PUBLIC_TRACKERS, SettingsPages.PRIVATE_TRACKERS)
    }

    @Test fun eachPageTitleMatchesItsPage() {
        assertEquals("Trackers privés", pageTitle(SettingsPages.PRIVATE_TRACKERS))
        assertEquals("Trackers publics", pageTitle(SettingsPages.PUBLIC_TRACKERS))
    }

    @Test fun noPageKeyIsRoutedTwice() {
        val routes = labels(router)
        assertTrue("routes lues : $routes", routes.size > 20)
        assertEquals(emptySet<String>(), duplicates(routes))
        assertTrue(SettingsPages.PRIVATE_TRACKERS in routes)
        assertTrue(SettingsPages.PUBLIC_TRACKERS in routes)
    }

    @Test fun noPageKeyHasTwoTitles() {
        val titles = labels("internal fun pageTitle(p: String) = when (p) {")
        assertTrue("titres lus : $titles", titles.size > 20)
        assertEquals(emptySet<String>(), duplicates(titles))
    }

    @Test fun theOutilsEntriesOpenTheirOwnPage() {
        // OA-23: the private trackers are in Recherche › Sites › Comptes, no longer an entry of Réglages
        assertFalse(source.contains("open(SettingsPages.PRIVATE_TRACKERS)"))
        val search = File("src/main/kotlin/fr/lillite/partage/ui/SearchScreen.kt").readText()
        assertTrue(search.contains("if (showAccounts) SitesDialog(vm, accountsFirst = true) { showAccounts = false; askedDone() }"))
        // OA-19: the public trackers are a BitTorrent tool, listed once in BitTorrent › Outils
        assertEquals("Trackers publics", BT_TOOLS.single { it.page == SettingsPages.PUBLIC_TRACKERS }.title)
        // the private trackers page is the sites window, accounts first
        val routes = block(router).lines()
        val route = routes.single { it.trim().startsWith("SettingsPages.PRIVATE_TRACKERS ->") }
        assertTrue(route, route.contains("SitesDialog(vm, accountsFirst = true)"))
        val publicRoute = routes.single { it.trim().startsWith("SettingsPages.PUBLIC_TRACKERS ->") }
        assertTrue(publicRoute, publicRoute.contains("PublicTrackersScreen(vm)"))
    }

    @Test fun theUniversalSearchFindsBothTrackerPages() {
        assertEquals(SettingsPages.PRIVATE_TRACKERS, PAGES.single { it.first == "Trackers privés" }.second)
        assertEquals(SettingsPages.PUBLIC_TRACKERS, PAGES.single { it.first == "Trackers publics" }.second)
        assertEquals(emptySet<String>(), duplicates(PAGES.map { it.second }))
    }
}
