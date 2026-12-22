package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.ui.Communaute
import fr.lillite.partage.ui.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * SI-64 : Réglages › Application montre « Communauté », qui ouvre la page Communauté du site du
 * projet dans le navigateur. Le navigateur est remplacé par un faux qui note l'adresse demandée.
 * Captures clair et sombre dans captures/ de l'artefact des tests (TestStorage).
 */
@RunWith(AndroidJUnit4::class)
class CommunauteLienTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val ouvertes = mutableListOf<String>()

    private fun afficher(sombre: Boolean) {
        val faux = object : UriHandler {
            override fun openUri(uri: String) {
                ouvertes += uri
            }
        }
        compose.activityRule.scenario.onActivity {
            val vm = ViewModelProvider(it)[MainViewModel::class.java]
            it.setContent {
                MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                    CompositionLocalProvider(LocalUriHandler provides faux) {
                        Surface(Modifier.fillMaxSize()) { SettingsScreen(vm, Modifier.safeDrawingPadding()) }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("accueil-reglages").performScrollToNode(hasText(Communaute.TITRE))
        compose.waitForIdle()
    }

    @Test
    fun leLienOuvreLaPageCommunauteDuSite() {
        afficher(sombre = false)
        compose.onNodeWithText(Communaute.TITRE).assertIsDisplayed()
        compose.onNodeWithText(Communaute.RESUME).assertIsDisplayed()
        // Sous l'en-tête « Application » (SI-64) : l'en-tête est au-dessus de l'entrée.
        compose.onNodeWithTag("accueil-reglages").performScrollToNode(hasText("Application"))
        val enTete = compose.onNodeWithText("Application").fetchSemanticsNode().boundsInRoot.top
        val entree = compose.onNodeWithText(Communaute.TITRE).fetchSemanticsNode().boundsInRoot.top
        assertTrue("« Application » doit précéder « Communauté »", enTete < entree)
        // L'en-tête et l'entrée sont dans le même élément de la liste, loin l'un de l'autre :
        // revenir sur l'entrée avant de toucher l'écran.
        compose.onNodeWithTag("accueil-reglages").performScrollToNode(hasText(Communaute.TITRE))
        compose.onNodeWithText(Communaute.TITRE).performClick()
        compose.waitForIdle()
        assertEquals(listOf(Communaute.adresse()), ouvertes)
    }

    @Test
    fun laRechercheDiscordTrouveLeLien() {
        afficher(sombre = false)
        compose.onNodeWithTag("accueil-reglages").performScrollToIndex(0)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("discord")
        compose.waitForIdle()
        compose.onNodeWithText(Communaute.TITRE).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf(Communaute.adresse()), ouvertes)
    }

    @Test
    fun capturesThemeClair() = capture(sombre = false)

    @Test
    fun capturesThemeSombre() = capture(sombre = true)

    private fun capture(sombre: Boolean) {
        afficher(sombre)
        compose.onNodeWithText(Communaute.TITRE).assertIsDisplayed()
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val nom = "communaute-reglages-" + if (sombre) "sombre" else "clair"
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
