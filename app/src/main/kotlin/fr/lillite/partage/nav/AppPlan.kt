package fr.lillite.partage.nav

import fr.lillite.partage.R
import fr.lillite.partage.nav.PageRegistry.AppPage
import fr.lillite.partage.nav.PageRegistry.Host
import fr.lillite.partage.nav.PageRegistry.Kind

/**
 * Cahier OA, lot 7 (OA-80, OA-81): the plan of the app, computed from the register of the pages
 * ([PageRegistry]), never written by hand. The same tree feeds the « Plan de l'appli » page and
 * docs/PLAN.md and docs/PLAN.en.md, so the three always say the same and follow every move.
 *
 * Pure Kotlin, like the register: the JVM test that checks the two documents builds them from here.
 */
object AppPlan {

    /** What a node opens: a page of the bar ([tab], a `Tabs` id) or a settings route ([route]). */
    data class Open(val tab: String? = null, val route: String? = null)

    /** One node of the plan: a place (a tab, a sub-tab, a family…) or a page, with what it opens. */
    data class Node(
        val title: String,
        val open: Open?,
        val children: List<Node> = emptyList(),
        val aliases: Set<String> = emptySet(),
        /** Other routes of today that open the same place (a page named like it, merged into its node). */
        val also: Set<String> = emptySet(),
    ) {
        /** A stable key for the page's folded state: the path of titles from the root. */
        fun key(parent: String) = if (parent.isEmpty()) title else "$parent › $title"
    }

    /** The order of the top of the plan: the pages of the bar first, then Réglages (the Centre de santé inside it). */
    private val ORDER = listOf(Host.HOME, Host.SEARCH, Host.FEED, Host.BITTORRENT, Host.EMULE, Host.SETTINGS)

    /** The tree of every page, by the single place the register gives it (its target). */
    fun tree(pages: List<AppPage> = PageRegistry.pages): List<Node> {
        val routes = pages.filter { it.kind == Kind.SETTINGS_ROUTE }
        return ORDER.map { host ->
            val tab = pages.firstOrNull { it.kind == Kind.TAB && it.now.host == host && it.now.path.isEmpty() }
            val mine = routes.filter { it.target.host == host }
            val tabsInside = pages.filter { it.kind == Kind.TAB && it.now.host == host && it.now.path.isNotEmpty() }
            val inside = place(mine, tabsInside)
            val children = if (host == Host.SETTINGS) withHealth(inside, routes) else inside
            Node(tab?.title ?: host.label, tab?.let { Open(tab = it.id) }, children)
        }
    }

    /** The Centre de santé is a page of Réglages that holds pages of its own (OA-52): its node gets them. */
    private fun withHealth(inside: List<Node>, routes: List<AppPage>): List<Node> {
        val health = place(routes.filter { it.target.host == Host.HEALTH }, emptyList())
        return inside.map { n -> if (n.open?.route == "sante") n.copy(children = health) else n }
    }

    /**
     * The nodes of one host: each page under the path of its place (« Réglages › Connexion » makes
     * two levels). The page that is the root of a sub-place (a sub-tab root of
     * [PageRegistry.SUB_TAB_ROOTS], a page of the bar, or a page named like the place) opens that
     * place's node itself instead of being a leaf in it; another such page adds its route to the
     * node's old routes, since it opens the same place.
     */
    private fun place(routes: List<AppPage>, tabs: List<AppPage>): List<Node> = build(
        routes.map { p ->
            val path = p.target.path.split(" › ").filter { it.isNotEmpty() }
            Item(path, Node(p.title, Open(route = p.id), aliases = p.aliases), p.id in PageRegistry.SUB_TAB_ROOTS)
        } + tabs.map { t -> Item(t.now.path.split(" › ").filter { it.isNotEmpty() }, Node(t.title, Open(tab = t.id)), root = true) },
    )

    private data class Item(val path: List<String>, val node: Node, val root: Boolean)

    private fun build(items: List<Item>): List<Node> {
        val groups = items.filter { it.path.isNotEmpty() }.groupBy { it.path.first() }
        // a page of this level named like a place below it opens that place (« Tous les réseaux » and its ports)
        val leaves = items.filter { it.path.isEmpty() && it.node.title !in groups.keys }.map { it.node }
        val named = items.filter { it.path.isEmpty() && it.node.title in groups.keys }.associateBy { it.node.title }
        val folders = groups.map { (title, list) ->
            val roots = (listOfNotNull(named[title]?.copy(path = listOf(title))) + list.filter { it.path.size == 1 && (it.root || it.node.title == title) })
                .sortedBy { if (it.node.open?.tab != null) 0 else 1 }
            val first = roots.firstOrNull()?.node
            val rest = (list - roots.toSet()).map { it.copy(path = it.path.drop(1)) }
            Node(
                title, first?.open, build(rest), first?.aliases.orEmpty() + roots.drop(1).flatMap { it.node.aliases },
                roots.drop(1).mapNotNull { it.node.open?.route }.toSet(),
            )
        }
        // the leaves first, then the places: the families of a network in their order (OA-60), the others as in the register
        return leaves + folders.sortedBy { f -> PageRegistry.FAMILIES.indexOf(f.title).let { if (it < 0) PageRegistry.FAMILIES.size else it } }
    }

    /** Every node of the tree, depth first, with its depth (0 for the top). */
    fun flatten(nodes: List<Node> = tree(), depth: Int = 0): List<Pair<Int, Node>> =
        nodes.flatMap { n -> listOf(depth to n) + flatten(n.children, depth + 1) }

    /** The English names of the hosts, for docs/PLAN.en.md (the pages keep the app's own titles). */
    private val HOST_EN = mapOf(
        "Accueil" to "Home", "Recherche" to "Search", "Flux" to "Feed", "Réglages" to "Settings",
        "Mes fichiers" to "My files", "Tous les transferts" to "All transfers", "Outils" to "Tools",
        "Statistiques" to "Statistics", "Centre de santé" to "Health centre",
    )

    /** What a node shows in the app, in its language: a page its own title, a place its name; a name with no translation stays. */
    fun shownTitle(n: Node, page: (String) -> String, text: (Int) -> String): String =
        n.open?.route?.let(page) ?: PLACES[n.title]?.let(text) ?: n.title

    /** The places, whose French name is also their key in the register. */
    internal val PLACES: Map<String, Int> = mapOf(
        "Accueil" to R.string.ge_page_accueil, "Recherche" to R.string.ge_page_recherche, "Flux" to R.string.find_group_flux,
        "Réglages" to R.string.oa_reglages, "Outils" to R.string.zf_reg_outils, "Statistiques" to R.string.zf_reg_statistiques,
        "Mes fichiers" to R.string.zf_reg_mes_fichiers, "Tous les transferts" to R.string.zf_reg_tous_transferts,
        "Centre de santé" to R.string.zf_reg_centre_sante, "Connexion" to R.string.emr_connexion,
        "Tous les réseaux" to R.string.zf_reg_tous_reseaux, "Profil" to R.string.sv_plan_profil, "Débits" to R.string.sv_plan_debits,
        "Sécurité" to R.string.sv_plan_securite, "Automatisation" to R.string.sv_automatisation, "Avancé" to R.string.sv_plan_avance,
        "Fichiers" to R.string.sv_plan_fichiers, "État des ports" to R.string.sv_plan_ports, "Connexion avancée" to R.string.sv_plan_connexion,
        "Comptes" to R.string.sv_plan_comptes,
        "Diagnostic" to R.string.sv_plan_diagnostic,
        "Extensions qBittorrent" to R.string.sv_plan_extensions,
        "Gestion des flux et règles" to R.string.sv_plan_flux,
        "Liste de souhaits" to R.string.sv_plan_souhaits,
        "Réglages de la recherche" to R.string.sv_plan_recherche,
        "Sites" to R.string.sv_plan_sites,
        "Sources" to R.string.sv_plan_sources,
    )

    private const val PARA = "\n\n"

    /** OA-81: docs/PLAN.md ([english] false) or docs/PLAN.en.md, generated from [tree]. */
    fun markdown(english: Boolean, nodes: List<Node> = tree()): String = buildString {
        if (english) {
            append("# Map of the app").append(PARA).append("*Version française : [PLAN.md](PLAN.md).*").append(PARA)
            append("Every page of the app, at its single place, **generated from the code** (the page register, ")
            append("`app/src/main/kotlin/fr/lillite/partage/nav/PageRegistry.kt`). The app shows the same tree in ")
            append("Settings › Map of the app. Page titles are the app's own (French today; the app's translation is planned). ")
            append("Each page gives the route that opens it (`openSettings`) or its tab, and its old routes, which keep working.\n\n")
            append("A JVM test (`AppPlanTest`) fails when this file no longer matches the register. To regenerate it: ")
        } else {
            append("# Plan de l'appli").append(PARA).append("*English: [PLAN.en.md](PLAN.en.md).*").append(PARA)
            append("Toutes les pages de l'appli, chacune à sa place unique, **générées depuis le code** (le registre des pages, ")
            append("`app/src/main/kotlin/fr/lillite/partage/nav/PageRegistry.kt`). L'appli montre le même arbre dans ")
            append("Réglages › Plan de l'appli. Chaque page donne la route qui l'ouvre (`openSettings`) ou son onglet, et ses ")
            append("anciennes routes, qui marchent toujours.\n\n")
            append("Un test JVM (`AppPlanTest`) échoue quand ce fichier ne correspond plus au registre. Pour le régénérer : ")
        }
        append("`PLAN_ECRIRE=1 ./gradlew :app:testDebugUnitTest --tests '*AppPlanTest*'`.\n\n")
        flatten(nodes).forEach { (depth, n) ->
            // the places get their English name; the pages keep the app's own titles
            val title = if (english && n.open?.route == null) HOST_EN[n.title] ?: n.title else n.title
            append("  ".repeat(depth)).append("- ")
            append(if (depth == 0) "**$title**" else title)
            n.open?.tab?.let { append(if (english) " (tab `$it`)" else " (onglet `$it`)") }
            n.open?.route?.let { append(" (`$it`)") }
            if (n.also.isNotEmpty()) {
                append(if (english) ", also: " else ", aussi : ")
                append(n.also.sorted().joinToString { "`$it`" })
            }
            if (n.aliases.isNotEmpty()) {
                append(if (english) ", old routes: " else ", anciennes routes : ")
                append(n.aliases.sorted().joinToString { "`$it`" })
            }
            append('\n')
        }
    }
}
