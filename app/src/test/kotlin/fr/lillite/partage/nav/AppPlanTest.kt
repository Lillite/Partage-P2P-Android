package fr.lillite.partage.nav

import fr.lillite.partage.nav.PageRegistry.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cahier OA, lot 7: the plan of the app (OA-80) holds every page once, at its single place, and
 * each node opens a real page; docs/PLAN.md and docs/PLAN.en.md (OA-81) are exactly what the
 * register gives. With PLAN_ECRIRE=1 the test writes them instead of checking them.
 */
class AppPlanTest {
    private val docs = File("../docs")
    private val all = AppPlan.flatten()

    @Test fun oa80EveryPageOnceAtItsPlace() {
        val routes = all.mapNotNull { it.second.open?.route }
        val tabs = all.mapNotNull { it.second.open?.tab }
        // each route and each tab opens from exactly one node
        assertEquals(routes.groupBy { it }.filterValues { it.size > 1 }.keys.toString(), routes.size, routes.toSet().size)
        assertEquals(tabs.size, tabs.toSet().size)
        // every settings page is reached: by its own node, or as an old route of the node that opens its place
        val aliases = all.flatMap { it.second.aliases + it.second.also }.toSet()
        PageRegistry.pages.filter { it.kind == Kind.SETTINGS_ROUTE }.forEach { p ->
            assertTrue("page absente du plan : ${p.id}", p.id in routes || p.id in aliases)
        }
        PageRegistry.pages.filter { it.kind == Kind.TAB }.forEach { assertTrue("onglet absent du plan : ${it.id}", it.id in tabs) }
        // every node that opens something opens a page the app knows
        routes.forEach { assertTrue(it, PageRegistry.resolve(it) != null) }
        tabs.forEach { assertTrue(it, PageRegistry.tab(it) != null) }
        // the keys of the page (the path of titles) are unique: two pages of one title at one place would be one line
        fun keys(nodes: List<AppPlan.Node>, parent: String): List<String> = nodes.flatMap { n -> listOf(n.key(parent)) + keys(n.children, n.key(parent)) }
        val k = keys(AppPlan.tree(), "")
        assertEquals(k.groupBy { it }.filterValues { it.size > 1 }.keys.toString(), k.size, k.toSet().size)
        // a node opens nothing only when it holds pages (a place)
        all.filter { it.second.open == null }.forEach { assertTrue(it.second.title, it.second.children.isNotEmpty()) }
    }

    @Test fun oa80ThePlaceOfEachPageIsItsTarget() {
        val tree = AppPlan.tree()
        fun path(route: String): List<String>? {
            fun walk(nodes: List<AppPlan.Node>, above: List<String>): List<String>? = nodes.firstNotNullOfOrNull { n ->
                if (n.open?.route == route) above + n.title else walk(n.children, above + n.title)
            }
            return walk(tree, emptyList())
        }
        assertEquals(listOf("BitTorrent", "Outils", "Créer un torrent"), path("create"))
        assertEquals(listOf("BitTorrent", "Réglages"), path("bt-reglages"))
        assertEquals(listOf("Réglages", "Centre de santé", "Diagnostic", "Journal, plantages et rapports"), path("diagnostic"))
        assertEquals(listOf("Recherche", "Sites", "Extensions qBittorrent", "Extensions de recherche qBittorrent"), path("qbt-plugins"))
        // a page named like its place opens it, not a second line (Tous les réseaux and its ports)
        assertEquals(listOf("Réglages", "Tous les réseaux"), path("allnetworks"))
        assertEquals(1, tree.first { it.title == "Réglages" }.children.count { it.title == "Tous les réseaux" })
        // the families of a network's Réglages in their order (OA-60)
        val families = tree.first { it.title == "BitTorrent" }.children.first { it.title == "Réglages" }.children.map { it.title }
        assertEquals(PageRegistry.FAMILIES.filter { it in families }, families.filter { it in PageRegistry.FAMILIES })
        // the plan opens from Réglages, next to the help, and the screen opens through the view model
        assertEquals(listOf("Réglages", "Plan de l'appli"), path("plan"))
        val screen = File("src/main/kotlin/fr/lillite/partage/ui/AppPlanScreen.kt").readText()
        assertTrue(screen.contains("AppPlan.tree()") && screen.contains("vm.openSettings(it)") && screen.contains("vm.goTo(it)"))
        assertTrue(File("src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt").readText().contains("\"plan\" -> AppPlanScreen(vm)"))
    }

    @Test fun oa81TheTwoDocumentsAreTheRegister() {
        listOf(false to "PLAN.md", true to "PLAN.en.md").forEach { (en, name) ->
            val file = File(docs, name)
            val want = AppPlan.markdown(en)
            if (System.getenv("PLAN_ECRIRE") == "1") file.writeText(want)
            assertEquals(
                "docs/$name n'est plus à jour : PLAN_ECRIRE=1 ./gradlew :app:testDebugUnitTest --tests '*AppPlanTest*'",
                want, file.readText(),
            )
        }
        // linked both ways
        assertTrue(File(docs, "PLAN.md").readText().contains("(PLAN.en.md)") && File(docs, "PLAN.en.md").readText().contains("(PLAN.md)"))
    }

    /** In the app's language, a page shows its own title, and every place has a translated name. */
    @Test fun everyPlaceHasAName() {
        val untranslated = AppPlan.flatten().map { it.second }.filter { it.open?.route == null && it.title !in AppPlan.PLACES }.map { it.title }.distinct()
        assertEquals(listOf("BitTorrent", "eMule"), untranslated.sorted())
        val page = AppPlan.flatten().map { it.second }.first { it.open?.route != null }
        assertEquals("titre de " + page.open!!.route, AppPlan.shownTitle(page, { "titre de $it" }) { "lieu" })
    }
}
