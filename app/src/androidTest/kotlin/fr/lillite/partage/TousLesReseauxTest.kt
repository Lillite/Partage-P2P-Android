package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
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
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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
 * RX-1, RX-3, RX-9, RX-20: Réglages › Tous les réseaux opens from the settings search on a real
 * Android, a switch there writes the setting, every switch row is a « bascule » for TalkBack, and
 * its captures (light and dark) go with the CI reports (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class TousLesReseauxTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp

    private fun ouvrir() {
        compose.onNode(hasText("Plus") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Réglages").onLast().performClick()
        compose.waitForIdle()
        // RX-1: « i2pd » in the settings search leads to the page
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).performTextInput("i2pd")
        compose.waitForIdle()
        compose.onAllNodesWithText("Tous les réseaux").onLast().performClick()
        compose.waitForIdle()
        // the I2P family sits below BitTorrent's rows: the lazy list builds it once scrolled to
        compose.onNode(hasTestTag("tous-les-reseaux")).performScrollToNode(hasText("Routeur I2P intégré (i2pd)"))
        compose.onAllNodesWithText("Routeur I2P intégré (i2pd)").onFirst().assertExists()
        compose.onNode(hasTestTag("tous-les-reseaux")).performScrollToIndex(0)
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun pageCapturesEtInterrupteur() {
        val avant = app.prefs.settings.value
        try {
            app.prefs.update { it.copy(theme = "light") }
            ouvrir()
            capturer("tous-les-reseaux-clair")
            app.prefs.update { it.copy(theme = "dark") }
            capturer("tous-les-reseaux-sombre")

            // RX-20: the row of a switch is one « bascule » for TalkBack: its texts are merged into
            // the row itself (not descendants in the merged tree)
            val list = compose.onNode(hasTestTag("tous-les-reseaux"))
            list.performScrollToNode(hasText("PEX"))
            val pex = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch) and hasText("PEX"))
            pex.assertExists()

            // RX-9: the switch writes BtSettings.pex, as Réglages › Découverte de pairs does
            val pexAvant = (app.prefs.settings.value.bt ?: app.engines.btSettings()).pex
            pex.performClick()
            compose.waitUntil(5_000) { app.prefs.settings.value.bt?.pex == !pexAvant }
            assertEquals(!pexAvant, app.prefs.settings.value.bt!!.pex)

            // TM-11: the switch of the port opened without the box, in both themes
            list.performScrollToNode(hasText("Commun à tous les réseaux"))
            compose.onAllNodesWithText("Commun à tous les réseaux").onFirst().performClick()
            compose.waitForIdle()
            list.performScrollToNode(hasText("Ouvrir le port sans la box"))
            capturer("tous-les-reseaux-port-sans-box-sombre")
            app.prefs.update { it.copy(theme = "light") }
            capturer("tous-les-reseaux-port-sans-box-clair")
            app.prefs.update { it.copy(theme = "dark") }

            // RX-3: a family folds and unfolds
            list.performScrollToNode(hasText("Communauté"))
            compose.onAllNodesWithText("Communauté").onFirst().performClick()
            compose.waitForIdle()
            list.performScrollToNode(hasText("IRC"))
            capturer("tous-les-reseaux-communaute-sombre")
        } finally {
            app.prefs.update { avant }
        }
    }
}
