package fr.lillite.partage.nav

import fr.lillite.partage.Tabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OA-93: « Retour » leads to the page shown just before, at the same place of that page. The whole
 * register is walked, from every page to every other: a new page is checked as soon as it is added.
 */
class BackHistoryTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")
    private fun src(name: String) = File(main, name).readText()

    /** The app reduced to its history: [open] is `MainViewModel.openSettings`, [back] the gesture on the page shown. */
    private class App(start: String = Tabs.HOME) {
        val nav = Navigator(start)
        private val stacks = HashMap<String, PageStack>()
        private val subs = hashMapOf(Tabs.TORRENTS to "Torrents", Tabs.EMULE to "Transferts")

        init { subs.forEach { (t, s) -> nav.subShown(t, s) } }

        private fun place() = Navigator.place(nav.tab, subs[nav.tab])
        private fun stack() = stacks[place()] ?: PageStack()

        /** What is on screen: the place, its page, and the key its scroll position is kept under. */
        fun screen() = Triple(place(), stack().shown, stack().keys.last())

        private fun ask(tab: String, sub: String?, page: String) {
            val jump = nav.leave(tab, sub)
            if (sub != null) subs[tab] = sub
            stacks[place()] = stack().asked(page, jump.from, jump.keep)
        }

        fun open(route: String) {
            val np = PageRegistry.networkPlace(route)
            when {
                np == null -> ask(Tabs.SETTINGS, null, route)
                np.tab in subs -> ask(np.tab, np.sub, if (np.root) "" else route)
                else -> ask(np.tab, null, route)
            }
        }

        fun tab(tab: String) {
            val jump = nav.leave(tab)
            jump.from?.let { from -> stacks[place()] = if (tab == Tabs.SETTINGS) stack().asked("", from, jump.keep) else stack().arrived(from, jump.keep) }
        }

        fun pick(tab: String) = nav.pick(tab)
        fun sub(sub: String) {
            subs[nav.tab] = sub
            nav.subShown(nav.tab, sub)
        }

        fun back() {
            val trail = nav.trail.value
            val to = if (stack().canBack(trail)) stack().back(trail).also { stacks[place()] = it.stack }.to else trail.lastOrNull()
            if (to != null && nav.backTo(to)) nav.subAsked.value?.let { sub(Navigator.subOf(it)) }
        }
    }

    private val routes = PageRegistry.pages.filter { it.kind == PageRegistry.Kind.SETTINGS_ROUTE }.map { it.id }

    @Test fun oa93FromEveryPageToEveryOtherAndBack() {
        assertTrue(routes.size > 50)
        routes.forEach { a ->
            routes.filter { it != a }.forEach { b ->
                val app = App()
                val home = app.screen()
                app.open(a)
                val first = app.screen()
                app.open(b)
                assertFalse("$a → $b n'ouvre rien", app.screen() == first)
                app.back()
                assertEquals("$a → $b → retour", first, app.screen())
                app.back()
                assertEquals("accueil → $a → retour", home, app.screen())
                assertEquals(emptyList<String>(), app.nav.trail.value)
            }
        }
    }

    @Test fun oa93EveryPageOpensFromEveryTabAndComesBackThere() {
        Tabs.ALL.forEach { t ->
            routes.forEach { r ->
                val app = App()
                app.pick(t)
                val before = app.screen()
                app.open(r)
                if (app.screen() == before) return@forEach
                app.back()
                assertEquals("$t → $r → retour", before, app.screen())
            }
        }
    }

    @Test fun oa93ALongWalkComesBackStepByStep() {
        val app = App()
        val walk = listOf("sante", "diagnostic", "SECURITY", "protection", "allnetworks", "emule", "emule-connexion-avancee", "emule", "where", "search-sources", "sante", "create", "seedbox", "bt-reglages", "app", "display", "rss", "sante")
        val seen = mutableListOf(app.screen())
        walk.forEach {
            app.open(it)
            seen += app.screen()
        }
        assertEquals(seen.size, seen.zipWithNext().count { (a, b) -> a != b } + 1)
        seen.dropLast(1).reversed().forEach {
            app.back()
            assertEquals(it, app.screen())
        }
    }

    @Test fun oa93TheCaseReported() {
        val app = App()
        app.pick(Tabs.SETTINGS)
        app.open("sante")
        val health = app.screen()
        app.open("diagnostic")
        app.back()
        assertEquals(health, app.screen())
        app.back()
        assertEquals(Triple(Tabs.SETTINGS, "", ""), app.screen())
    }

    @Test fun oa93ASubTabLeftByALinkIsShownAgain() {
        val app = App()
        app.pick(Tabs.EMULE)
        app.sub("Clients")
        app.open("bt-annuaire-torrents")
        app.open("emule")
        assertEquals(Triple("emule/Réglages", "", ""), app.screen())
        app.back()
        assertEquals("bt-annuaire-torrents", app.screen().second)
        app.back()
        assertEquals("emule/Clients", app.screen().first)
    }

    @Test fun oa93AHistoryEndsWithAPageChosenInTheBar() {
        val app = App()
        app.open("sante")
        app.open("SECURITY")
        app.pick(Tabs.SETTINGS)
        assertEquals("sante", app.screen().second)
        // no link leads here any more: the page over the list closes on the list
        app.back()
        assertEquals(Triple(Tabs.SETTINGS, "", ""), app.screen())
        assertFalse(PageStack().asked("", "home", keep = false).canBack(emptyList()))
        // a page of a past visit is not under the page a new link opens
        app.pick(Tabs.HOME)
        app.open("IPFILTER".lowercase())
        app.back()
        assertEquals(Tabs.HOME, app.screen().first)
    }

    @Test fun oa93ATabShownByALinkWithAPageLeftOpenGoesStraightBack() {
        val app = App()
        app.pick(Tabs.TORRENTS)
        app.open("create")
        app.pick(Tabs.HOME)
        app.tab(Tabs.TORRENTS)
        assertEquals("create", app.screen().second)
        app.back()
        assertEquals(Tabs.HOME, app.screen().first)
        // Réglages opens at its list
        app.open("display")
        app.pick(Tabs.HOME)
        app.tab(Tabs.SETTINGS)
        assertEquals("", app.screen().second)
        app.back()
        assertEquals(Tabs.HOME, app.screen().first)
    }

    @Test fun oa93ASubTabChosenByHandIsNotGoneBackTo() {
        val app = App()
        app.pick(Tabs.TORRENTS)
        app.sub("Outils")
        app.open("bt-reglages")
        app.sub("Outils")
        assertEquals("« Retour » ne redemande pas le sous-onglet déjà affiché", emptyList<String>(), app.nav.trail.value)
        // a page of a sub-tab shown again by hand does not skip the places left since
        val other = App()
        other.open("SECURITY")
        other.open("sante")
        other.open("create")
        other.sub("Réglages")
        other.back()
        other.back()
        assertEquals("sante", other.screen().second)
    }

    @Test fun oa93ATabComingBackOnItsOldSubTabForgetsNothing() {
        val nav = Navigator(Tabs.TORRENTS)
        nav.subShown(Tabs.TORRENTS, "Outils")
        nav.leave(Tabs.TORRENTS, "Réglages")
        nav.leave(Tabs.SETTINGS)
        nav.leave(Tabs.TORRENTS, "Outils")
        nav.backTo("settings")
        nav.backTo("torrents/Réglages")
        // the tab says the sub-tab it was left on, then the one asked
        nav.subShown(Tabs.TORRENTS, "Outils")
        assertEquals(listOf("torrents/Outils"), nav.trail.value)
        nav.subShown(Tabs.TORRENTS, "Réglages")
        assertEquals(listOf("torrents/Outils"), nav.trail.value)
        assertNull(nav.subAsked.value)
    }

    @Test fun oa93TheHistoryIsTakenBackBeforeANotificationOpensAPage() {
        val before = Navigator(Tabs.HOME)
        before.leave(Tabs.EMULE, "Réglages")
        val after = Navigator(Tabs.HOME)
        after.restore(before.save())
        assertEquals("emule/Réglages", after.leave(Tabs.SETTINGS).from)
        assertEquals(listOf("home", "emule/Réglages"), after.trail.value)
        // a rotation keeps the history in memory: nothing is taken back over it
        after.restore(listOf("feed"))
        assertEquals(Tabs.SETTINGS, after.tab)
    }

    @Test fun oa93ThePagesOpenAreKeptAsText() {
        val s = PageStack().asked("sante", "torrents/Outils", keep = false).open("diagnostic").asked("", "emule", keep = true, query = "a\tb")
        assertEquals(s, PageStack.decode(s.encode()))
        assertEquals(PageStack(), PageStack.decode(PageStack().encode()))
        assertEquals(s.keys.size, s.keys.toSet().size)
        assertNull(PageStack.decode("x\nabc").entries.firstOrNull())
    }

    @Test fun oa93EveryWayToAnotherTabGoesThroughTheHistory() {
        // a tab is asked by the view model only after [Navigator.leave], and set in the main screen only by the history
        val vm = src("MainViewModel.kt")
        Regex("""_goTab\.value = (?!null)""").findAll(vm).forEach { m ->
            val before = vm.substring(0, m.range.first).substringAfterLast("\n    fun ")
            assertTrue(before, "nav.leave(" in before || "jumpTo(tab)" in before)
        }
        val root = src("MainActivity.kt").substringAfter("internal fun Root(")
        val sets = root.lines().filter { Regex("""(^|[\s{])tab = """).containsMatchIn(it) && "remember" !in it && "val " !in it && "page = tab" !in it }.map { it.trim() }
        assertEquals(listOf("if (place != null) vm.goBackTo(place) else tab = back ?: Tabs.HOME", "tab = next", "tab = next", "tab = it", "tab = it"), sets)
        // a place that shows pages one over the other keeps them in a PageStack; the arrow is the gesture
        listOf("ui/SettingsScreen.kt", "ui/NetworkPages.kt", "ui/HomeScreen.kt").forEach { assertTrue(it, "rememberOpenPages(vm, " in src(it) && "KeptStack(pages.stack)" in src(it)) }
        listOf("MainActivity.kt", "ui/SettingsScreen.kt", "ui/NetworkPages.kt", "ui/FilesScreens.kt").forEach { assertTrue(it, "IconButton(arrow" in src(it)) }
    }

    @Test fun oa93ASubPageWithItsOwnReturnButtonAnswersTheGesture() {
        // each « Retour » of a page inside a page, and the gesture that closes it in the same way
        mapOf(
            "ui/IrcAnnouncesScreen.kt" to "BackHandler(enabled = e != null || l != null)", "ui/ReviewsScreen.kt" to "BackHandler(enabled = t != null) { chosen = null }",
            "ui/BtChat.kt" to "BackHandler(enabled = current != null) { open = null }", "ui/FilesScreens.kt" to "BackHandler(onBack = close)",
        ).forEach { (file, handler) -> assertTrue(file, handler in src(file)) }
        // a new file with such a button and nothing that answers the gesture
        val button = Regex("""(ArrowBack,|R\.string\.\w*_retour\)|chat-bt-retour)""")
        val answered = Regex("""BackHandler|rememberBackPress|\bDialog\(|ListDetail""")
        val silent = File(main, "ui").listFiles { f -> f.extension == "kt" }.orEmpty().filter { button.containsMatchIn(it.readText()) && !answered.containsMatchIn(it.readText()) }
        assertEquals(emptyList<String>(), silent.map { it.name })
    }
}
