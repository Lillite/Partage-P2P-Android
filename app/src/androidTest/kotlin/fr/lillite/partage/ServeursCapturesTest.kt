package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Cahier SV (SV-12, SV-18, SV-24, SV-25, SV-28) : l'onglet Serveurs d'eMule montre le tableau,
 * l'avertissement des serveurs moins sûrs et la confirmation « à mes risques et périls » sur un
 * vrai Android ; captures claires et sombres jointes aux rapports de la CI
 * (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class ServeursCapturesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp

    private fun ouvrirServeurs() {
        // La liste contient l'appli et le catalogue des serveurs moins sûrs (SV-8).
        app.engines.ed2kServers.ensureLoaded()
        compose.onNode(hasText("eMule") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Serveurs").onFirst().performClick()
        compose.waitForIdle()
    }

    /** The screen is one LazyColumn: an item below the fold is only composed once scrolled to. */
    private fun allerA(cible: SemanticsMatcher) {
        compose.onNodeWithTag("liste-serveurs").performScrollToNode(cible)
        compose.waitForIdle()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun tableauAvertissementEtConfirmation() {
        app.prefs.update { it.copy(theme = "light", emule = it.emule.copy(serversTable = true, showRiskyServers = true)) }
        ouvrirServeurs()
        // SV-18 : le tableau, son en-tête et ses totaux ; SV-24 : l'avertissement.
        allerA(hasTestTag("avertissement-moins-surs"))
        compose.onNodeWithTag("avertissement-moins-surs").assertExists()
        allerA(hasTestTag("entete-tableau-serveurs"))
        compose.onNodeWithTag("entete-tableau-serveurs").assertExists()
        capturer("serveurs-tableau-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("serveurs-tableau-sombre")

        // SV-12 : la fiche d'un serveur du catalogue, puis l'avertissement avec la case obligatoire.
        // Filtré par nom : une seule ligne, juste sous l'en-tête (pas de défilement, rien ne la cache).
        allerA(hasSetTextAction())
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Razorback 2.1")
        compose.waitForIdle()
        val ligne = hasText("Razorback 2.1", substring = true) and !hasSetTextAction()
        allerA(ligne)
        compose.onAllNodes(ligne).onFirst().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Se connecter à mes risques et périls").onFirst().performClick()
        compose.waitForIdle()
        val bouton = compose.onNode(hasText("Me connecter à mes risques et périls") and hasClickAction())
        bouton.assertIsNotEnabled()
        capturer("serveurs-avertissement-sombre")
        compose.onNodeWithTag("case-risques-compris").performClick()
        compose.waitForIdle()
        bouton.assertIsEnabled()
        app.prefs.update { it.copy(theme = "light") }
        capturer("serveurs-avertissement-clair")
        compose.onAllNodesWithText("Annuler").onFirst().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Fermer").onFirst().performClick()
        compose.waitForIdle()

        // SV-26 : le mode liste reste, avec le niveau de chaque serveur.
        app.prefs.update { it.copy(emule = it.emule.copy(serversTable = false)) }
        compose.waitForIdle()
        allerA(hasText("Moins sûr"))
        compose.onAllNodesWithText("Moins sûr").onFirst().assertExists()
        capturer("serveurs-liste-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("serveurs-liste-sombre")
    }
}
