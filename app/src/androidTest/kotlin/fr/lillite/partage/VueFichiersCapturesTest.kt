package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Cahier VF : la fenêtre « Fichiers de… » (VF-14, VF-15) et l'onglet Clients avec l'annuaire
 * (VF-24, VF-25) s'ouvrent sur un vrai Android ; leurs captures claires et sombres sont jointes
 * aux rapports de la CI (captures/).
 */
@RunWith(AndroidJUnit4::class)
class VueFichiersCapturesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun fenetreDesFichiersEtAnnuaire() {
        app.prefs.update { it.copy(theme = "light") }
        compose.onNode(hasText("eMule") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).performClick()
        compose.waitForIdle()
        // « Clients » is the 6th sub-tab: off screen on a phone, scrolled into view before the tap
        val clients = hasText("Clients") and isSelectable()
        compose.onNode(clients).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(clients and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        capturer("vf-clients-annuaire-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("vf-clients-annuaire-sombre")

        // a request to an address of the test network that nobody serves: the window shows its step,
        // then (eMule stopped or nobody answering) the reason and « Réessayer »
        Thread { app.engines.ed2k.community.askShared("10.0.2.250", 4662, "Exemple") }.start()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Fichiers de Exemple").fetchSemanticsNodes().isNotEmpty() }
        capturer("vf-fichiers-demande-sombre")
        app.prefs.update { it.copy(theme = "light") }
        capturer("vf-fichiers-demande-clair")
        compose.waitUntil(60_000) { compose.onAllNodesWithText("Réessayer").fetchSemanticsNodes().isNotEmpty() }
        capturer("vf-fichiers-echec-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("vf-fichiers-echec-sombre")
        compose.onAllNodesWithText("Fermer").onFirst().performClick()
        compose.waitForIdle()
        app.prefs.update { it.copy(theme = "system") }
    }
}
