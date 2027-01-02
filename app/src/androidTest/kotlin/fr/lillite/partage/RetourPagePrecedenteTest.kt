package fr.lillite.partage

import android.view.KeyEvent
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.nav.PageRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** OA-93 : « Retour » (geste ou flèche) ramène à la page d'avant, au même endroit de cette page. */
@RunWith(AndroidJUnit4::class)
class RetourPagePrecedenteTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun attendre(etape: String, attendu: SemanticsMatcher) {
        runCatching { compose.waitUntil(15_000) { compose.onAllNodes(attendu).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après 15 s", it) }
        compose.waitForIdle()
    }

    private fun retour() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun centreDeSanteEnBas(depuis: String) {
        attendre("Centre de santé $depuis", hasTestTag("centre-sante"))
        // la dernière ligne, hors de l'écran quand la page s'ouvre en haut
        attendre("bas du Centre de santé $depuis", hasText(JOURNAL))
        compose.onNode(hasText(JOURNAL)).assertIsDisplayed()
    }

    @Test
    fun santeJournauxRetourParLeGesteEtParLaFleche() {
        compose.runOnUiThread { vm.openSettings("sante") }
        attendre("Centre de santé", hasTestTag("centre-sante"))
        // en haut de la page, la ligne n'est pas à l'écran : sinon le test ne prouverait pas que la position est gardée
        val horsEcran = compose.onAllNodes(hasText(JOURNAL)).fetchSemanticsNodes().isEmpty()
        assertTrue("écran trop grand pour ce test", horsEcran)
        compose.onNodeWithTag("centre-sante").performScrollToNode(hasText(JOURNAL))
        compose.onNode(hasText(JOURNAL)).performClick()
        attendre("page des journaux", hasTestTag("diagnostic"))
        retour()
        centreDeSanteEnBas("après le geste")

        compose.onNode(hasText(JOURNAL)).performClick()
        attendre("page des journaux", hasTestTag("diagnostic"))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.zf_reg_retour)).performClick()
        centreDeSanteEnBas("après la flèche")

        // puis l'onglet d'où le Centre de santé a été ouvert
        retour()
        attendre("Accueil", hasTestTag("accueil-partout"))
        assertEquals(Tabs.HOME, vm.tabNow)
    }

    @Test
    fun chaquePageDuRegistreRameneAuCentreDeSante() {
        compose.runOnUiThread { vm.openSettings("sante") }
        attendre("Centre de santé", hasTestTag("centre-sante"))
        val avant = vm.nav.trail.value
        PageRegistry.pages.filter { it.kind == PageRegistry.Kind.SETTINGS_ROUTE && it.id != "sante" }.forEach { p ->
            val pas = vm.nav.steps
            compose.runOnUiThread { vm.openSettings(p.id) }
            compose.waitUntil(15_000) { vm.nav.steps != pas && vm.settingsPage.value == null && vm.networkPage.value == null && vm.goTab.value == null }
            compose.waitForIdle()
            // une fenêtre se ferme par son propre retour : la touche va à la fenêtre qui a le focus
            if (p.id in FENETRES) compose.waitUntil(15_000) { !compose.activity.hasWindowFocus() }
            if (p.id in FENETRES) InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) else retour()
            attendre("retour depuis « ${p.title} »", hasTestTag("centre-sante"))
            compose.waitUntil(5_000) { vm.tabNow == Tabs.SETTINGS }
            assertEquals(p.title, avant, vm.nav.trail.value)
        }
    }

    private companion object {
        /** Les pages qui sont une fenêtre de la Recherche : comptes des trackers privés, sources. */
        val FENETRES = setOf("privatetrackers", "search-sources")
        const val JOURNAL = "Journal, plantages et rapports"
    }
}
