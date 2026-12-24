package fr.lillite.partage

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Un lien ed2k ouvert depuis une autre appli ne démarre jamais rien tout seul :
 * l'appli demande d'abord, et « Annuler » ne télécharge rien.
 */
@RunWith(AndroidJUnit4::class)
class LiensTest {
    private val compose = createEmptyComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    @Test
    fun unLienEd2kDemandeConfirmation() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val lien = "ed2k://|file|essai-partage.bin|1048576|0123456789ABCDEF0123456789ABCDEF|/"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(lien)).setClass(ctx, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(intent).use {
            // La fenêtre de confirmation attend la fin du démarrage de l'appli (startupDone).
            compose.waitUntil(ATTENTE_MS) { compose.onAllNodesWithText("Ajouter ce téléchargement ?").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Ajouter ce téléchargement ?").assertIsDisplayed()
            compose.onNodeWithText("essai-partage.bin").assertIsDisplayed()
            compose.onNodeWithText("Annuler").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Ajouter ce téléchargement ?").assertDoesNotExist()
        }
    }

    private companion object {
        const val ATTENTE_MS = 10_000L
    }
}
