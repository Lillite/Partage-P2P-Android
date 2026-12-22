package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * PF-C11 (lot 2) : l'onglet touché est sélectionné dans la barre puis sa page affichée ; captures
 * claires et sombres de l'Accueil et du Flux après un changement d'onglet
 * (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class CapturesOngletsTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(FilsAuEchec())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun onglet(nom: String) = compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    @Test
    fun changementDOngletClairEtSombre() {
        val avant = app.prefs.settings.value.theme
        try {
            for (theme in listOf("light", "dark")) {
                app.prefs.update { it.copy(theme = theme) }
                val suffixe = if (theme == "light") "clair" else "sombre"
                onglet("Flux").performClick()
                onglet("Flux").assertIsSelected()
                capturer("onglet-flux-$suffixe")
                onglet("Accueil").performClick()
                onglet("Accueil").assertIsSelected()
                capturer("onglet-accueil-$suffixe")
            }
        } finally {
            app.prefs.update { it.copy(theme = avant) }
        }
    }
}
