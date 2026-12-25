package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.origins.Origins
import fr.lillite.partage.ui.OriginsScreen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * DOC-16 : la page « Origines, projets et licences » s'ouvre depuis les réglages, lit les documents
 * copiés dans l'appli, et ses trois onglets sont photographiés en thème clair et sombre (DOC-16.17).
 * Les captures vont dans captures/ de l'artefact des tests (TestStorage).
 */
@RunWith(AndroidJUnit4::class)
class OriginesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private fun attendreChargement() {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("comptes-origines").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun origines(): Origins {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun read(name: String) = ctx.assets.open("documentation/$name").bufferedReader().use { it.readText() }
        return Origins.parse(Origins.assemble(read("ORIGINES.md")) { code -> runCatching { read("origines/$code.md") }.getOrNull() })
    }

    @Test
    fun laPageSOuvreDepuisLesReglagesEtCompteJuste() { // DOC-16.6, DOC-16.10
        compose.activityRule.scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].openSettings("origins") }
        compose.waitForIdle()
        attendreChargement()
        compose.onNodeWithTag("origines").assertIsDisplayed()
        val c = origines().counts
        assertTrue(c.total > 700)
        compose.onNode(hasTestTag("comptes-origines") and hasText("${c.total} fonctions", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("${c.done} faites", substring = true)).assertIsDisplayed()
    }

    @Test
    fun laRechercheTrouveUneFonction() { // DOC-16.8
        afficher(sombre = false)
        compose.onNodeWithTag("recherche-origines").performTextInput("ED-01")
        compose.waitForIdle()
        // Le clavier peut couvrir la liste : on fait défiler jusqu'à la ligne avant de la regarder.
        compose.onNodeWithTag("liste-fonctions").performScrollToNode(hasText("ED-01 ·", substring = true))
        compose.onNode(hasText("ED-01 ·", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("ED-02 ·", substring = true)).assertDoesNotExist()
    }

    @Test
    fun capturesThemeClair() = captures(sombre = false) // DOC-16.16, DOC-16.17

    @Test
    fun capturesThemeSombre() = captures(sombre = true) // DOC-16.16, DOC-16.17

    private fun afficher(sombre: Boolean) {
        compose.activityRule.scenario.onActivity {
            it.setContent {
                MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                    Surface(Modifier.fillMaxSize()) { OriginsScreen(Modifier.safeDrawingPadding()) }
                }
            }
        }
        compose.waitForIdle()
        attendreChargement()
    }

    private fun captures(sombre: Boolean) {
        afficher(sombre)
        val theme = if (sombre) "sombre" else "clair"
        enregistrer("origines-fonctions-$theme")
        compose.onNodeWithText("Projets").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("liste-projets").assertIsDisplayed()
        enregistrer("origines-projets-$theme")
        compose.onNodeWithText("Licences").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("liste-licences").assertIsDisplayed()
        enregistrer("origines-licences-$theme")
    }

    private fun enregistrer(nom: String) {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
