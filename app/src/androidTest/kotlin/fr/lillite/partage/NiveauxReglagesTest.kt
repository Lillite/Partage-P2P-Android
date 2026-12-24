package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Cahier OA, lot 5 (OA-41, OA-42) on a real Android: in « Essentiels » mode a BitTorrent section
 * shows its essential settings and « Afficher les N réglages avancés », which unfolds the others on
 * the spot; a changed advanced setting stays in sight; eMule's simple page ends with the same line.
 * Captures light and dark go with the CI reports (captures/).
 */
@RunWith(AndroidJUnit4::class)
class NiveauxReglagesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun deuxThemes(nom: String) {
        app.prefs.update { it.copy(theme = "light") }
        capturer("$nom-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("$nom-sombre")
    }

    private fun attendre(etape: String, attendu: SemanticsMatcher) {
        runCatching { compose.waitUntil(15_000) { compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après 15 s", it) }
        compose.waitForIdle()
    }

    private fun absent(texte: String) = compose.onAllNodes(hasText(texte), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()

    @Test
    fun essentielsPuisDepliesEtModifieToujoursVisible() {
        val avant = app.prefs.settings.value
        try {
            compose.runOnUiThread { vm.setAllSettings(false) }
            // BitTorrent › Réglages › Connexion: the essential lines and the folding line
            compose.runOnUiThread { vm.openSettings("CONNECTION") }
            attendre("Connexion de BitTorrent", hasText("Port d'écoute"))
            // the folding line ends the list: built once scrolled to
            compose.onNodeWithTag("reglages-section").performScrollToNode(hasTestTag("niveaux-deplier"))
            attendre("ligne « Afficher les réglages avancés »", hasTestTag("niveaux-deplier"))
            assertTrue("un réglage avancé est replié", absent("Port aléatoire à chaque démarrage"))
            deuxThemes("niveaux-bittorrent-essentiels")
            // unfolded on the spot
            compose.onNodeWithTag("niveaux-deplier").performClick()
            compose.onNodeWithTag("reglages-section").performScrollToNode(hasText("Port aléatoire à chaque démarrage"))
            attendre("réglage avancé déplié", hasText("Port aléatoire à chaque démarrage"))
            deuxThemes("niveaux-bittorrent-deplies")
            // folded again from the top of the section, an advanced setting changed stays in sight with its mark
            compose.onNodeWithTag("reglages-section").performScrollToNode(hasTestTag("niveaux-replier-haut"))
            compose.onNodeWithTag("niveaux-replier-haut").performClick()
            compose.waitUntil(10_000) { absent("Port aléatoire à chaque démarrage") }
            compose.runOnUiThread { vm.updateBt { it.copy(randomPortOnStart = !it.randomPortOnStart) } }
            compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("reglages-section").performScrollToNode(hasText("Port aléatoire à chaque démarrage")) }.isSuccess }
            attendre("réglage avancé modifié", hasText("Port aléatoire à chaque démarrage"))
            attendre("marque « modifié »", hasText(compose.activity.getString(R.string.oa_niveaux_modifie)))
            // eMule's simple page ends with the same line
            compose.runOnUiThread { vm.openSettings("emule") }
            attendre("page eMule simple", hasText("Mode expert"))
            assertTrue(!app.prefs.settings.value.emule.expert)
            compose.onAllNodes(hasScrollAction() and hasAnyDescendant(hasText("Mode expert"))).onLast().performScrollToNode(hasTestTag("niveaux-deplier"))
            deuxThemes("niveaux-emule-simple")
            compose.onNodeWithTag("niveaux-deplier").performClick()
            // unfolded on the spot: the expert families, the eMule switch unchanged
            attendre("eMule déplié", hasTestTag("niveaux-replier-haut"))
            assertTrue(!app.prefs.settings.value.emule.expert)
        } finally {
            app.prefs.update { avant }
        }
    }
}
