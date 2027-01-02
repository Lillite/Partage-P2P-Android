package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.nav.AppTour
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Cahier OA, lot 7 on the emulator: the plan of the app opens a page (OA-80); the star of a page
 * pins it at the top of Réglages (OA-70) and the page shown is the first recent one (OA-71); the
 * guided tour shows its steps and « Y aller » opens the place (OA-76). Captures light and dark go
 * with the CI reports (captures/).
 */
@RunWith(AndroidJUnit4::class)
class PlanEpinglesVisiteTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun deuxThemes(nom: String) {
        app.prefs.update { it.copy(theme = "light") }
        capturer("$nom-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("$nom-sombre")
    }

    private fun attendre(etape: String, attendu: SemanticsMatcher) {
        runCatching { compose.waitUntil(15_000) { compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après 15 s", it) }
        compose.waitForIdle()
    }

    @Test
    fun planEpinglesEtVisite() {
        val avant = app.prefs.settings.value
        try {
            // OA-80: the plan, every place folded under the top; « BitTorrent › Outils » unfolds, a tap opens « Créer un torrent »
            compose.runOnUiThread { vm.openSettings("plan") }
            attendre("plan de l'appli", hasTestTag("plan-appli"))
            compose.onNodeWithTag("plan-appli").performScrollToNode(hasTestTag("plan-BitTorrent › Outils"))
            deuxThemes("plan-appli")
            compose.onNodeWithTag("plan-BitTorrent › Outils").performClick()
            compose.onNodeWithTag("plan-appli").performScrollToNode(hasTestTag("plan-BitTorrent › Outils › Créer un torrent"))
            compose.onNodeWithTag("plan-BitTorrent › Outils › Créer un torrent").performClick()
            // the tool opened in its tab (a page shown is the first recent one)
            compose.waitUntil(10_000) { vm.recentPages.value.firstOrNull()?.id == "route:create" }

            // OA-70, OA-71: the star pins the page shown; it is at the top of Réglages and is the first recent one
            compose.runOnUiThread {
                vm.goTo(Tabs.SETTINGS)
                vm.openSettings("display")
            }
            attendre("étoile de la page", hasTestTag("epingler-page"))
            compose.waitUntil(10_000) { vm.recentPages.value.firstOrNull()?.id == "route:display" }
            compose.onNodeWithTag("epingler-page").performClick()
            compose.waitUntil(10_000) { vm.pins.value.any { it.id == "route:display" } }
            // (OA-93: « Retour » would lead to the page before it)
            compose.runOnUiThread { vm.openSettings(null) }
            attendre("épinglés en tête des Réglages", hasTestTag("epingle-route:display"))
            deuxThemes("epingles")
            compose.onNodeWithTag("epingles-gerer").performClick()
            attendre("ordre des épinglés", hasTestTag("epingles-ordre"))
            compose.onNode(hasText(compose.activity.getString(R.string.oa_epingles_fermer))).performClick()

            // OA-76: the tour, seen again from Réglages: four steps, « Y aller » opens the last place (the plan)
            compose.runOnUiThread { vm.tourAgain() }
            attendre("visite guidée", hasTestTag("visite"))
            deuxThemes("visite")
            repeat(AppTour.STEPS.size - 1) {
                compose.onNodeWithTag("visite-suivant").performClick()
                compose.waitForIdle()
            }
            compose.onNodeWithTag("visite-y-aller").performClick()
            compose.waitUntil(10_000) { AppTour.ID in app.prefs.settings.value.tourSeen }
            attendre("le plan ouvert par « Y aller »", hasTestTag("plan-appli"))
        } finally {
            if (vm.pins.value.any { it.id == "route:display" }) compose.runOnUiThread { vm.togglePin(fr.lillite.partage.find.findPageEntry("display")!!) }
            vm.clearRecentPages()
            app.prefs.update { avant }
        }
    }
}
