package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.ui.FindMarked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Cahier OA, lot 4b : un résultat de « Rechercher partout » ouvre sa page, va jusqu'au réglage et le
 * met en évidence (OA-31) ; « Retour » ramène à la recherche avec la même saisie ; la recherche
 * limitée à un réseau s'élargit à toute l'appli (OA-36).
 */
@RunWith(AndroidJUnit4::class)
class RechercherPartoutTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private val marque = SemanticsMatcher.keyIsDefined(FindMarked)

    private fun textesDe(tag: String): List<String> = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    private fun lignes(): List<String> = compose.onAllNodesWithTag("partout-ligne").fetchSemanticsNodes().map { n ->
        buildList {
            fun lire(s: androidx.compose.ui.semantics.SemanticsNode) {
                s.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
                s.children.forEach(::lire)
            }
            lire(n)
        }.joinToString(" | ")
    }

    private fun capturer(nom: String, attendre: Boolean = true) {
        if (attendre) compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun ouvrir(scope: String? = null) {
        compose.runOnUiThread { vm.openFind(scope = scope) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("partout-champ").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun oa31UnReglageTrouveEstMisEnEvidenceEtRetourRameneALaRecherche() {
        ouvrir()
        compose.onNodeWithTag("partout-champ").performTextInput("noir pur")
        // OA-31: the line says where the setting is
        compose.waitUntil(15_000) { lignes().any { it.contains("Noir pur en mode sombre") && it.contains("Apparence et affichage") } }
        capturer("rechercher-partout-resultats")
        compose.onNode(hasTestTag("partout-ligne") and hasText("Noir pur en mode sombre")).performClick()
        // the page opens at its single place, scrolled to the line, which is highlighted
        compose.waitUntil(15_000) { compose.onAllNodes(marque).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(marque).assertExists()
        assertTrue(compose.onAllNodes(marque and hasText("Noir pur en mode sombre")).fetchSemanticsNodes().isNotEmpty())
        // at once: waiting for the app to be idle would let the two seconds of the mark go by
        capturer("rechercher-partout-mise-en-evidence", attendre = false)
        // two seconds later the mark goes away
        compose.waitUntil(10_000) { compose.onAllNodes(marque).fetchSemanticsNodes().isEmpty() }
        // « Retour »: the search again, with the same input
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("partout-champ").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(textesDe("partout-champ").joinToString(), textesDe("partout-champ").any { it.contains("noir pur") })
        compose.waitUntil(15_000) { lignes().any { it.contains("Noir pur en mode sombre") } }
    }

    @Test
    fun oa36LimiteeAUnReseauPuisToutLAppli() {
        ouvrir(scope = "eMule")
        compose.onNodeWithTag("partout-toute-appli").assertExists()
        compose.onNodeWithTag("partout-champ").performTextInput("port")
        compose.waitUntil(15_000) { lignes().isNotEmpty() }
        // only eMule's lines
        lignes().forEach { assertTrue(it, it.contains("eMule")) }
        capturer("rechercher-partout-limitee-emule")
        compose.onNodeWithTag("partout-toute-appli").performClick()
        // the BitTorrent lines may be further down the list, built as it scrolls
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithTag("partout-resultats").performScrollToNode(hasText("BitTorrent", substring = true)) }.isSuccess
        }
        assertTrue(lignes().any { it.contains("BitTorrent") })
        assertEquals(0, compose.onAllNodesWithTag("partout-toute-appli").fetchSemanticsNodes().size)
    }
}
