package fr.lillite.partage.nav

import fr.lillite.partage.WhatsNew
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Cahier OA, lot 7: « Y aller » in « Quoi de neuf » (OA-75) and the guided tour (OA-76). */
class NewsAndTourTest {
    private val main = File("src/main")
    private fun src(name: String) = File(main, "kotlin/fr/lillite/partage/$name").readText()
    private val titles = WhatsNew.parse(WhatsNew.assembled(File(main, "assets"))).map { it.title }

    @Test fun oa75EveryLinkIsASectionAndOpensAPage() {
        NewsLinks.GO.forEach { (title, target) ->
            assertTrue("section absente de nouveautes.txt : $title", title in titles)
            assertTrue("« Y aller » ne mène nulle part : $title -> $target", NewsLinks.valid(target))
        }
        // the sections of the reorganisation all have their button
        listOf("Rechercher partout", "Réglages essentiels ou tous", "Centre de santé", "Épingles, récents et plan de l'appli")
            .forEach { assertTrue(it, NewsLinks.target(it) != null) }
        // the window keeps its history (Toutes les versions) and gets the button, once seen
        val socle = src("ui/Socle.kt")
        val dialog = socle.substringAfter("fun WhatsNewDialog(").substringBefore("\n}\n")
        assertTrue(dialog.contains("NewsLinks.target(s.title)") && dialog.contains("vm.goToTarget(target)") && dialog.contains("vm.newsShown(sections.map { it.title })"))
        assertTrue(dialog.contains("vm.openSettings(\"news\")"))
        // the file keeps its format: the release notes are made from it
        assertTrue(WhatsNew.assembled(File(main, "assets")).lines().none { it.startsWith("> ") })
        assertTrue(WhatsNew.assembled(File(main, "assets"), english = true).lines().none { it.startsWith("> ") })
    }

    @Test fun oa76OnceForAPhoneThatHadTheAppAndAgainFromReglages() {
        assertEquals(4, AppTour.STEPS.size)
        AppTour.STEPS.forEach { assertTrue(it, NewsLinks.valid(it)) }
        val vm = src("MainViewModel.kt")
        // a new installation has nothing to discover: the tour is marked seen with the assistant
        assertTrue(vm.substringAfter("fun finishOnboarding()").substringBefore("\n    }\n").contains("tourSeen = it.tourSeen + fr.lillite.partage.nav.AppTour.ID"))
        // shown after « Quoi de neuf », until seen or skipped
        val root = src("MainActivity.kt")
        assertTrue(root.contains("val touring = !newsPending && fr.lillite.partage.nav.AppTour.ID !in prefs.tourSeen"))
        assertTrue(root.contains("UpdateDialog(vm, blocked = newsPending || touring)") && root.contains("if (touring) fr.lillite.partage.ui.AppTourDialog(vm)"))
        val dialog = src("ui/AppTourDialog.kt")
        assertTrue(dialog.contains("onDismissRequest = vm::tourDone") && dialog.contains("vm.goToTarget(AppTour.STEPS[step])"))
        // seen again from Réglages, next to the help
        val settings = src("ui/SettingsScreen.kt")
        assertTrue(settings.indexOf("{ vm.tourAgain() }") > settings.indexOf("{ open(\"help\") }"))
        // every step has its texts, in French and in English
        listOf("values", "values-en").forEach { dir ->
            val xml = File(main, "res/$dir/strings_oa_visite.xml").readText()
            (1..AppTour.STEPS.size).forEach { n -> assertTrue("$dir $n", xml.contains("oa_visite_${n}_titre") && xml.contains("oa_visite_${n}_texte")) }
        }
    }

    @Test fun oa70oa71PinsAndRecentsInTheirPlaces() {
        val search = src("ui/UniversalSearch.kt")
        // a long press pins a page or a setting; the empty search starts with the pins and the recent lines
        assertTrue(search.contains("combinedClickable(onLongClick = if (pinnable) ({ vm.togglePin(r.entry) }) else null"))
        assertTrue(search.contains("PinsBlock(vm, limited, recents = limited == null, open = ::go)"))
        assertTrue(search.contains("if (e.kind == FindKind.SETTING) vm.addRecentPage(e)"))
        // the top of Réglages and of a network's Réglages; the star in the title of each page
        assertTrue(src("ui/SettingsScreen.kt").contains("if (query.isBlank()) item(key = \"epingles\") { PinsBlock(vm, null, recents = true) }"))
        val host = src("ui/NetworkPages.kt")
        assertTrue(host.contains("PinsBlock(vm, network, recents = false)") && host.contains("PinStar(vm, page)") && host.contains("vm.pageShown(page)"))
        assertTrue(src("ui/SettingsScreen.kt").contains("PinStar(vm, page!!)") && src("ui/SettingsScreen.kt").contains("vm.pageShown(it)"))
        // kept in private files (in the full backup, not in the settings history); the recent ones cleared with the traces
        val engines = src("Engines.kt")
        assertTrue(engines.contains("\"epingles.txt\"") && engines.contains("\"pages-recentes.txt\""))
        assertTrue(src("MainViewModel.kt").substringAfter("fun wipeTraces(").contains("engines.recentPages.clear()"))
        // a setting opened, then its page shown: one recent line, the setting
        assertTrue(src("MainViewModel.kt").substringAfter("fun pageShown(").substringBefore("\n    }\n").contains("""head.startsWith("set:" + e.id.removePrefix("route:") + ":")"""))
        // not remembered when turned off
        assertTrue(src("MainViewModel.kt").contains("if (!settings.value.openedPagesOff) engines.recentPages.pushFront(e)"))
    }
}
