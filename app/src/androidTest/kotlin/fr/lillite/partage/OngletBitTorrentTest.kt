package fr.lillite.partage

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.ui.BT_SUB_TABS
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Lot 1a : l'onglet BitTorrent à sous-onglets s'ouvre sur un vrai Android, chaque sous-onglet
 * s'affiche (captures clair et sombre jointes aux rapports de la CI), la fenêtre « Affichage de
 * la liste » s'ouvre et les raccourcis BitTorrent de l'icône existent et fonctionnent.
 */
@RunWith(AndroidJUnit4::class)
class OngletBitTorrentTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp

    private fun onglet(nom: String): SemanticsNodeInteraction =
        compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("navigation")))

    private fun sousOnglet(nom: String): SemanticsNodeInteraction =
        compose.onNode(hasText(nom) and isSelectable() and hasAnyAncestor(hasTestTag("sous-onglets-bittorrent")))

    private fun ouvrir() {
        onglet("Torrents").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("bandeau-bittorrent").assertIsDisplayed()
        compose.onNodeWithTag("sous-onglets-bittorrent").assertIsDisplayed()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun la1ChaqueSousOngletSOuvreClairEtSombre() {
        ouvrir()
        listOf("light" to "clair", "dark" to "sombre").forEach { (theme, nom) ->
            app.prefs.update { it.copy(theme = theme) }
            BT_SUB_TABS.forEachIndexed { i, sous ->
                sousOnglet(sous).performClick()
                compose.waitForIdle()
                sousOnglet(sous).assertIsSelected()
                capturer("bittorrent-${i + 1}-$nom")
            }
        }
        // retour sur la liste : elle est toujours le premier sous-onglet
        sousOnglet("Torrents").performClick()
        compose.waitForIdle()
        sousOnglet("Torrents").assertIsSelected()
        compose.onAllNodes(hasContentDescription("Ajouter un torrent")).onFirst().assertExists()
    }

    @Test
    fun la14FenetreAffichageDeLaListe() {
        ouvrir()
        sousOnglet("Outils").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Affichage de la liste").onFirst().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("affichage-liste-bt").assertExists()
        capturer("bittorrent-affichage-liste")
    }

    @Test
    fun la2FenetreDeConnexion() {
        ouvrir()
        compose.onNodeWithTag("bandeau-bittorrent").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Tester le port").onFirst().assertExists()
        capturer("bittorrent-connexion")
    }

    @Test
    fun la20RaccourcisDeLIcone() {
        Shortcuts.update(app, emptyList(), false)
        val ids = ShortcutManagerCompat.getDynamicShortcuts(app).map { it.id }
        assertTrue(ids.toString(), ids.containsAll(listOf("bt-magnet", "bt-pause", "bt-reprendre")))
        // « Ajouter un magnet » ouvre la liste avec la fenêtre de collage
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ctx.startActivity(Intent(ctx, BtShortcutActivity::class.java).setAction(BtShortcutActivity.ACTION_MAGNET).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Ajouter des liens").fetchSemanticsNodes().isNotEmpty() }
        onglet("Torrents").assertIsSelected()
    }
}
