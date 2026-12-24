package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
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
 * AF-30 : la page « Apparence et affichage » s'ouvre sur un vrai Android et ses captures
 * (clair, sombre, très compact) sont jointes aux rapports de la CI
 * (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class AffichageCapturesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp

    private fun ouvrirApparence() {
        compose.onNode(hasText("Plus") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Réglages").onLast().performClick()
        compose.waitForIdle()
        // Le champ « Rechercher un réglage » de la page Réglages trouve la page par « police » (AF-1).
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).performTextInput("police")
        compose.waitForIdle()
        compose.onAllNodesWithText("Apparence et affichage").onLast().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Taille et densité").onFirst().assertExists()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun capturesClairSombreEtCompact() {
        app.prefs.update { it.copy(theme = "light") }
        ouvrirApparence()
        capturer("apparence-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("apparence-sombre")
        app.prefs.update { it.copy(display = Display.Preset.MINIMAL.settings(it.display)) }
        capturer("apparence-sombre-tres-compact")
        app.prefs.update { it.copy(theme = "light") }
        capturer("apparence-clair-tres-compact")
    }
}
