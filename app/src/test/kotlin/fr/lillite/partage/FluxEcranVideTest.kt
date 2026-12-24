package fr.lillite.partage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Cahier DG-19 à DG-22 et DG-24 : contrôles sur le code de l'appli (écrans Compose et service). */
class FluxEcranVideTest {
    private fun src(p: String) = File("src/main/kotlin/fr/lillite/partage/$p").readText()

    /** The French text [name] of the Flux screens (lot L3). */
    private fun text(name: String): String =
        Regex("""<string name="$name"[^>]*>(.*)</string>""").find(File("src/main/res/values/strings_flux.xml").readText())!!.groupValues[1].trim('"').replace("\\'", "'")

    @Test fun anEmptyFluxOffersTheReadyMadeFeeds() {
        val s = src("ui/FeedScreen.kt")
        val empty = s.substringAfter("private fun EmptyFlux(").substringBefore("\nprivate fun ")
        // CF-62 (lot L3): the words are in res/values*/strings_flux.xml, the screen names them by key.
        assertTrue(empty.contains("R.string.flux_ecran_ajouter_flux_recommandes") && empty.contains("model.addRecommended(emptyList())"))
        assertTrue(empty.contains("R.string.flux_ecran_choisir_flux") && empty.contains("showSources"))
        assertTrue(text("flux_ecran_ajouter_flux_recommandes").contains("Ajouter les flux recommandés"))
        assertTrue(text("flux_ecran_choisir_flux") == "Choisir des flux")
        assertTrue(s.contains("0 -> FeedList(vm, model) { tab = 2 }"))
    }

    @Test fun theOldMisleadingTextsAreCorrected() {
        val s = src("ui/FeedScreen.kt")
        val words = File("src/main/res/values/strings_flux.xml").readText().replace("\\'", "'")
        for (where in listOf(s, words)) {
            assertFalse("bouton qui n'existe pas", where.contains("« Ajouter ou gérer les flux » en ajoute un"))
            assertFalse("renvoi vers l'onglet où l'on est déjà", where.contains("Ajoutez des flux dans l'onglet « Flux »"))
        }
    }

    @Test fun theSourcesTabListsTheCatalogByTheme() {
        val s = src("ui/FeedScreen.kt")
        assertTrue(s.contains("item(key = \"recommandes\") { RecommendedFeeds("))
        val r = s.substringAfter("private fun RecommendedFeeds(")
        assertTrue(r.contains("groupBy { it.theme }") && r.contains("R.string.flux_ecran_tout_ajouter") && r.contains("R.string.flux_ecran_ajoute"))
        assertTrue(text("flux_ecran_tout_ajouter").startsWith("Tout ajouter") && text("flux_ecran_ajoute") == "Ajouté")
        assertTrue("catalogue lu hors du fil principal", src("FeedModel.kt").substringAfter("fun loadRecommended()").substringBefore("\n    }").contains("Dispatchers.IO"))
    }

    @Test fun theFirstRunHappensInTheRssPassOffTheMainThread() {
        val e = src("Engines.kt")
        val pass = e.substringAfter("private suspend fun checkRssNow(").substringBefore("rss.refresh(")
        assertTrue(pass.contains("FluxDefaults.firstRun(this@Engines)") && pass.contains("Dispatchers.IO"))
        val recent = e.substringAfter("suspend fun siteRecent(").substringBefore("\n    }")
        assertTrue("Internet Archive en flux prêt à l'emploi", recent.contains("FluxRecommandes.ARCHIVE") && recent.contains("InternetArchiveSource()"))
        assertTrue("seulement s'il est activé", recent.contains("if (archive && !prefs.settings.value.internetArchive) return null"))
    }

    @Test fun theDiagnosticHasAFluxSectionWithNumbersOnly() {
        // JD-6: the Flux part of the diagnostic file is written by DiagnosticSections.writeFlux
        val d = src("diag/DiagnosticSections.kt")
        val flux = d.substringAfter("private fun writeFlux(").substringBefore("private fun writeSettings(")
        assertTrue(flux.contains("Flux suivis") && flux.contains("Dernière lecture"))
        assertFalse("ni adresse ni nom de flux", flux.contains(".name") || flux.contains("realUrl"))
    }

    @Test fun spaceIsReadOffTheMainThread() {
        val h = src("ui/HomeScreen.kt")
        assertTrue(h.contains("withContext(kotlinx.coroutines.Dispatchers.IO) { vm.freeSpace() to vm.totalSpace() }"))
    }

    @Test fun dg31TheLiveSitesAreReadInTheBackgroundWithOneSharedPace() {
        val e = src("Engines.kt")
        val bg = e.substringAfter("DG-31: the « En direct » sites").substringBefore("/** Takes what the feeds hold")
        assertTrue(bg.contains("FeedBackground.wanted(s.fluxLiveMode, flux.book.settings.liveOrigins)"))
        assertTrue("hors ligne, transferts en pause, écran ouvert", bg.contains("online = link != Link.NONE") && bg.contains("held = held.value != null && !holdOverridden") && bg.contains("screenOpen = liveScreenOpen"))
        assertTrue("même LiveFeed, donc même rythme partagé", bg.contains("feed.poll(sources, active, everyMillis") && bg.contains("STAGGER_MS"))
        val vm = src("MainViewModel.kt").substringAfter("fun setFeedOpen(").substringBefore("\n    }")
        assertTrue("le mode « écran ouvert » reste", vm.contains("engines.liveScreenOpen = open") && vm.contains("engines.feed.poll(sources, active, staggerMillis = SCREEN_STAGGER_MS)"))
        assertTrue(vm.contains("FeedBackground.screenSources(settings.value.fluxLiveMode"))
    }

    @Test fun dg31TheModeAndRhythmAreSettingsContinuousByDefault() {
        val p = src("Prefs.kt")
        assertTrue(p.contains("val fluxLiveMode: String = \"continu\"") && p.contains("val fluxLiveMinutes: Int = 15"))
        val ui = src("ui/FeedScreen.kt")
        assertTrue(ui.contains("it.copy(fluxLiveMode = value)") && ui.contains("it.copy(fluxLiveMinutes = m)"))
        assertTrue("DG-33 : une ligne d'état sous chaque source", ui.contains("FeedBackground.status(o, received[o] ?: 0L"))
    }

    @Test fun dg32PeerTubeHasAFeedWithoutAServerAdded() {
        val f = src("Engines.kt").substringAfter("fun feedSources()").substringBefore("\n    }")
        assertTrue(f.contains("if (tubes.isEmpty() && s.peertube)") && f.contains("FluxRecommandes.PEERTUBE_URL"))
    }

    @Test fun dg29PublicSitesCatchUpPageAfterPage() {
        val r = src("Engines.kt").substringAfter("suspend fun siteRecent(").substringBefore("\n    }")
        assertTrue(r.contains("SiteCatchUp.read(") && r.contains("FeedOrigin.SITES"))
    }
}
