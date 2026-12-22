package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsNotSelected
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
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * LD-41 et LD-43 (lot 3c) : la puce « I2P » du sélecteur de réseaux de la recherche, et l'avis
 * quand des sites de recherche I2P sont ajoutés sans routeur I2P pour les joindre ; captures
 * claires et sombres (connected_android_test_additional_output/…/captures/).
 */
@RunWith(AndroidJUnit4::class)
class RechercheI2pTest {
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

    private fun attendre(quoi: String, condition: () -> Boolean) {
        runCatching { compose.waitUntil(10_000) { condition() } }.onFailure { throw AssertionError("attente expirée : $quoi", it) }
    }

    private val avis = hasText("site de recherche I2P", substring = true)
    private val puce = hasTestTag("puce-i2p")

    @Test
    fun puceI2pEtAvisSansRouteur() {
        val avant = app.prefs.settings.value
        try { parcours() } finally {
            app.prefs.update { it.copy(theme = avant.theme, searchI2p = avant.searchI2p, i2pHttpProxy = avant.i2pHttpProxy, indexers = avant.indexers) }
        }
    }

    private fun parcours() {
        // Un site de recherche sur I2P, aucun routeur (I2P intégré coupé, pas de proxy donné).
        app.prefs.update {
            it.copy(
                theme = "light", searchI2p = true, i2pHttpProxy = "",
                indexers = it.indexers.filterNot { i -> i.name == "Site I2P de test" } + Indexer("Site I2P de test", "http://recherche.i2p/?q={q}", "", kind = "page"),
            )
        }
        // OA-16 : la page Recherche s'ouvre depuis l'Accueil (« Recherche de fichiers »)
        compose.onNode(hasText("Accueil") and isSelectable() and hasAnyAncestor(hasTestTag("navigation"))).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("accueil-fichiers")).performClick()
        compose.waitForIdle()
        compose.onNode(puce).assertIsSelected()
        attendre("avis sans routeur affiché") { compose.onAllNodes(avis).fetchSemanticsNodes().isNotEmpty() }
        capturer("recherche-i2p-avis-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("recherche-i2p-avis-sombre")

        // La puce décoche les sites I2P (réglage gardé), et l'avis disparaît avec elle.
        // la puce est loin à droite d'une rangée qui défile : amenée à l'écran avant le clic
        compose.onNode(puce).performScrollTo().performClick()
        attendre("réglage searchI2p coupé") { !app.prefs.settings.value.searchI2p }
        compose.onNode(puce).assertIsNotSelected()
        attendre("avis retiré") { compose.onAllNodes(avis).fetchSemanticsNodes().isEmpty() }
        assertFalse(app.engines.searchSources().any { it.name == "Site I2P de test" })

        // « Tout » coche de nouveau eMule, BitTorrent et I2P ; le site I2P revient dans la recherche.
        compose.onNode(hasTestTag("puce-tout")).performScrollTo().performClick()
        attendre("réglage searchI2p rétabli") { app.prefs.settings.value.searchI2p }
        assertTrue(app.engines.searchSources().any { it.name == "Site I2P de test" })
        capturer("recherche-i2p-tout-sombre")
        app.prefs.update { it.copy(theme = "light") }
        capturer("recherche-i2p-tout-clair")
    }
}
