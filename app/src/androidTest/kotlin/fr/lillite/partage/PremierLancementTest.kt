package fr.lillite.partage

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
            app.prefs.update { it.copy(onboardingDone = false, newsSeen = emptyList(), tourSeen = it.tourSeen - fr.lillite.partage.nav.AppTour.ID) }
        }
    }

    private val prefs get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp).prefs

    @Test
    fun lAssistantSAfficheEtPasserLeFerme() {
        compose.onNodeWithText("Passer").assertIsDisplayed()
        compose.onNodeWithText("Passer").performClick()
        compose.waitForIdle()
        assertTrue("« Passer » doit marquer l'assistant comme vu", prefs.settings.value.onboardingDone)
        compose.onNode(hasText("Accueil") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).assertIsDisplayed()
    }

    @Test
    fun passerDemarreLesReseaux() {
        // AL-1 : avant, les réseaux restaient arrêtés jusqu'à ce que l'appli soit quittée puis rouverte
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
        val avant = prefs.settings.value
        app.stopService(android.content.Intent(app, TransferService::class.java))
        compose.waitUntil(30_000) { !app.engines.started }
        prefs.update { it.copy(startOnOpen = true, bittorrent = true, ed2k = false, kad = false) }
        try {
            compose.onNodeWithText("Passer").performClick()
            compose.waitUntil(30_000) { app.engines.started }
        } finally {
            prefs.update { it.copy(startOnOpen = avant.startOnOpen, bittorrent = avant.bittorrent, ed2k = avant.ed2k, kad = avant.kad) }
        }
    }

    @Test
    fun revoirLAssistantNeRelanceRien() {
        // Appli déjà utilisée, réseaux arrêtés exprès : « Revoir l'assistant » puis « Passer » ne change rien
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
        prefs.update { it.copy(tourSeen = it.tourSeen + fr.lillite.partage.nav.AppTour.ID) }
        app.stopService(android.content.Intent(app, TransferService::class.java))
        compose.waitUntil(30_000) { !app.engines.started }
        val avant = prefs.settings.value
        compose.onNodeWithText("Passer").performClick()
        compose.waitUntil(ATTENTE_MS) { prefs.settings.value.onboardingDone }
        Thread.sleep(3_000)
        compose.waitForIdle()
        assertTrue("les réseaux restent arrêtés", !app.engines.started)
        val apres = prefs.settings.value
        assertTrue("aucun réglage changé", apres.copy(onboardingDone = avant.onboardingDone, newsSeen = avant.newsSeen, tourSeen = avant.tourSeen) == avant)
    }

    @Test
    fun leRetourNeFermePasLAssistant() {
        // Comme avant (fenêtre non fermable par « Retour ») : l'assistant se quitte par « Passer »
        // ou « Commencer », jamais par erreur avec le bouton Retour.
        compose.onNodeWithText("Passer").assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Passer").assertIsDisplayed()
        assertTrue("« Retour » ne doit pas marquer l'assistant comme vu", !prefs.settings.value.onboardingDone)
    }

    @Test
    fun uneToucheDuClavierNeFaitPasPlanterLAssistant() {
        // Le singe (graines 20 et 22, Android 9) a fait planter l'appli au premier lancement : un doigt
        // sur l'écran puis une touche (clavier, manette, boule de commande) qui fait quitter le mode
        // tactile → « Cannot obtain node coordinator » dans Compose.
        compose.onNodeWithText("Passer").assertIsDisplayed()
        Clavier.quitterLeModeTactile(compose)
        compose.onNodeWithText("Passer").assertIsDisplayed()
    }

    @Test
    fun uneToucheDuClavierNeFaitPasPlanterLesNouveautes() {
        // Même geste sur la fenêtre « Nouveautés de la version … » (AlertDialog), montrée après une mise à jour.
        prefs.update { it.copy(onboardingDone = true, newsSeen = emptyList()) }
        compose.waitUntil(ATTENTE_MS) { compose.onAllNodesWithText("Nouveautés de la version", substring = true).fetchSemanticsNodes().isNotEmpty() }
        Clavier.quitterLeModeTactile(compose)
        // Le titre de la fenêtre elle-même (un autre écran peut contenir le mot « Nouveautés »).
        compose.onAllNodesWithText("Nouveautés de la version", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun chaqueEtapeSOuvreJusquAuBout() {
        // « Suivant » sur chaque étape (réseaux, dossier, autorisations, port, puis eMule quand eMule
        // est activé : EM-20), puis « Commencer ». L'étape eMule démarre eMule : on attend le bouton.
        var etapes = 0
        while (compose.onAllNodesWithText("Commencer").fetchSemanticsNodes().isEmpty()) {
            assertTrue("trop d'étapes dans l'assistant", etapes++ < 8)
            compose.waitUntil(ATTENTE_MS) { compose.onAllNodesWithText("Suivant").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Suivant").performClick()
            compose.waitForIdle()
        }
        assertTrue("au moins les 4 étapes de base", etapes >= 4)
        // AL-8 : la place de l'étape est dite
        compose.onNode(hasContentDescription("Étape ${etapes + 1} sur ${etapes + 1}")).assertIsDisplayed()
        compose.onNodeWithText("Commencer").performClick()
        compose.waitForIdle()
        assertTrue("« Commencer » doit marquer l'assistant comme vu", prefs.settings.value.onboardingDone)
    }

    private companion object {
        const val ATTENTE_MS = 10_000L
    }
}
