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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * CX-43, CX-55 (lot 6f): the « Connexion avancée » pages of BitTorrent and eMule and the state of
 * the ports on « Tous les réseaux » open on a real Android, with their test button, and
 * « Remettre au maximum » writes the settings; captures light and dark go with the CI reports
 * (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class ConnexionAvanceeCapturesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    // the screen's own words: the app speaks its own language (AppLanguage, French on the CI emulators, set to French by attendre-android.sh)
    private val ctx get() = compose.activity

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * The page comes through a StateFlow, the settings tab and a LaunchedEffect: on a slow emulator
     * (Android 17) it may not be on screen yet when Compose says it is idle, so each step waits for
     * what it needs and says which step it was.
     */
    private fun ouvrir(route: String, attendu: SemanticsMatcher) {
        compose.runOnUiThread { vm.openSettings(route) }
        attendre(route, attendu)
    }

    private fun attendre(etape: String, attendu: SemanticsMatcher) {
        runCatching { compose.waitUntil(15_000) { compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après 15 s", it) }
        compose.waitForIdle()
    }

    private fun deuxThemes(nom: String) {
        app.prefs.update { it.copy(theme = "light") }
        capturer("$nom-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("$nom-sombre")
    }

    @Test
    fun pagesEtCaptures() {
        val avant = app.prefs.settings.value
        try {
            ouvrir("bt-connexion-avancee", hasTestTag("connexion-avancee"))
            attendre("bouton de test BitTorrent", hasText(ctx.getString(R.string.cx_test_button)))
            deuxThemes("connexion-avancee-bittorrent")

            ouvrir("emule-connexion-avancee", hasText(ctx.getString(R.string.cx_advanced_intro_emule)))
            deuxThemes("connexion-avancee-emule")

            // CX-55: the section of every port on « Tous les réseaux », opened by its own route
            ouvrir("ports-tous-les-reseaux", hasTestTag("tous-les-reseaux"))
            compose.onNode(hasTestTag("tous-les-reseaux")).performScrollToNode(hasTestTag("etat-des-ports"))
            attendre("état des ports sur Tous les réseaux", hasText(ctx.getString(R.string.cx_ports_title)))
            deuxThemes("tous-les-reseaux-ports")
        } finally {
            app.prefs.update { avant }
        }
    }

    @Test
    fun remettreAuMaximumEcritLesReglages() {
        val avant = app.prefs.settings.value
        try {
            app.prefs.update { it.copy(emule = it.emule.copy(maxConnections = 50, portCheck = false)) }
            ouvrir("emule-connexion-avancee", hasTestTag("remettre-au-maximum"))
            // by tag: the section's title, the button and the dialog's button carry the same words
            compose.onNode(hasTestTag("connexion-avancee")).performScrollToNode(hasTestTag("remettre-au-maximum"))
            compose.onNodeWithTag("remettre-au-maximum").performClick()
            attendre("fenêtre de confirmation", hasTestTag("remettre-au-maximum-oui"))
            compose.onNodeWithTag("remettre-au-maximum-oui").performClick()
            compose.waitUntil(5_000) { app.prefs.settings.value.emule.portCheck }
            assertEquals(EmuleSettings().maxConnections, app.prefs.settings.value.emule.maxConnections)
        } finally {
            app.prefs.update { avant }
        }
    }
}
