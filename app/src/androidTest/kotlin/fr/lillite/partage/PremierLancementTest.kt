package fr.lillite.partage

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Premier lancement : l'assistant s'affiche, chaque étape avance, et « Passer » rend l'appli utilisable. */
@RunWith(AndroidJUnit4::class)
class PremierLancementTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(PremierLancement())
        .around(compose)

    /** Remet l'appli dans l'état d'un premier lancement, même si les données n'ont pas été effacées. */
    private class PremierLancement : org.junit.rules.ExternalResource() {
        override fun before() {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
            app.prefs.update { it.copy(onboardingDone = false, newsSeen = emptyList()) }
        }
    }

    private val prefs get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp).prefs

    @Test
    fun lAssistantSAfficheEtPasserLeFerme() {
        compose.onNodeWithText("Passer").assertIsDisplayed()
        compose.onNodeWithText("Passer").performClick()
        compose.waitForIdle()
        assertTrue("« Passer » doit marquer l'assistant comme vu", prefs.settings.value.onboardingDone)
        compose.onNode(hasText("Recherche") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).assertIsDisplayed()
    }

    @Test
    fun uneToucheDuClavierNeFaitPasPlanterLAssistant() {
        // Le singe (graine 20, Android 9) a fait planter l'appli d'une touche au premier lancement :
        // « Cannot obtain node coordinator » en quittant le mode tactile. Clavier, manette, télécommande :
        // les touches de direction et Entrée doivent marcher dès l'assistant.
        compose.onNodeWithText("Passer").assertIsDisplayed()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_A).forEach {
            instrumentation.sendKeyDownUpSync(it)
            compose.waitForIdle()
        }
        compose.onNodeWithText("Passer").assertIsDisplayed()
    }

    @Test
    fun chaqueEtapeSOuvreJusquAuBout() {
        // « Suivant » sur chaque étape (réseaux, dossier, autorisations, port), puis « Commencer ».
        repeat(4) {
            compose.onNodeWithText("Suivant").performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Commencer").performClick()
        compose.waitForIdle()
        assertTrue("« Commencer » doit marquer l'assistant comme vu", prefs.settings.value.onboardingDone)
    }
}
