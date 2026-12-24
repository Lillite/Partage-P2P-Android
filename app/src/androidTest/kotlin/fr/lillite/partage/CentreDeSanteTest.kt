package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Cahier OA, lot 6 (OA-18, OA-50 to OA-53) on a real Android: the Accueil's « Réseaux » card opens
 * the Centre de santé; its table has a line for each part, its « Diagnostic » part opens the single
 * diagnostic page; « Tout réparer » shows its list first, and « Annuler » does nothing. Captures
 * light and dark go with the CI reports (captures/).
 */
@RunWith(AndroidJUnit4::class)
class CentreDeSanteTest {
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
    fun carteReseauxTableauEtToutReparer() {
        val avant = app.prefs.settings.value
        try {
            // OA-18: the « Réseaux » card of the Accueil opens the Centre
            compose.runOnUiThread { vm.goTo(Tabs.HOME) }
            attendre("carte Réseaux de l'Accueil", hasText("Réseaux"))
            compose.onAllNodes(hasText("Réseaux")).onFirst().performScrollTo().performClick()
            attendre("Centre de santé", hasTestTag("centre-sante"))
            // OA-50: one line per part, each in words
            listOf("networks", "bittorrent", "emule", "vpn", "app", "crashes").forEach { id ->
                compose.onNodeWithTag("centre-sante").performScrollToNode(hasTestTag("sante-$id"))
                attendre("ligne $id", hasTestTag("sante-$id"))
            }
            compose.onNodeWithTag("centre-sante").performScrollToNode(hasTestTag("tout-reparer"))
            deuxThemes("centre-de-sante")
            // OA-51: the list first, « Annuler » does nothing
            if (compose.onAllNodes(hasTestTag("tout-reparer") and isEnabled()).fetchSemanticsNodes().isNotEmpty()) {
                compose.onNodeWithTag("tout-reparer").performClick()
                attendre("liste de Tout réparer", hasTestTag("tout-reparer-oui"))
                capturer("centre-de-sante-tout-reparer")
                compose.onNode(hasText(compose.activity.getString(R.string.oa_sante_annuler))).performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("tout-reparer-oui")).fetchSemanticsNodes().isEmpty() }
            }
            // OA-52: the Diagnostic part opens the single page of the log, crashes and reports
            compose.onNodeWithTag("centre-sante").performScrollToNode(hasText("Journal, plantages et rapports"))
            compose.onNode(hasText("Journal, plantages et rapports")).performClick()
            attendre("page Journal, plantages et rapports", hasTestTag("diagnostic"))
            // OA-53: the summary reached the view model, for the Accueil and the mark on Réglages
            assertTrue(vm.health.value != null)
        } finally {
            app.prefs.update { avant }
        }
    }
}
