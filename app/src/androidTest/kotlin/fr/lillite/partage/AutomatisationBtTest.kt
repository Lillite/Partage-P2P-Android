package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.BtAutomationSettings
import fr.lillite.partage.bittorrent.RateGroup
import fr.lillite.partage.bittorrent.TrackerRule
import fr.lillite.partage.ui.BtAutomationPages
import fr.lillite.partage.ui.BtAutomationScreen
import fr.lillite.partage.ui.BtRatesScreen
import fr.lillite.partage.ui.BtSecurityScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Lot 3b : les pages Automatisation, Débits avancés et Sécurité BitTorrent en clair et en sombre (LD-37), et la recherche des réglages (LD-35). */
@RunWith(AndroidJUnit4::class)
class AutomatisationBtTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private var avant: BtAutomationSettings? = null

    private fun regler(a: BtAutomationSettings) {
        if (avant == null) avant = vm.btSettings().automation
        vm.updateBt { it.copy(automation = a) }
        compose.waitUntil(10_000) { vm.btSettings().automation == a }
    }

    @After fun remettre() { avant?.let { a -> vm.updateBt { it.copy(automation = a) } } }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun theme(sombre: Boolean, contenu: @androidx.compose.runtime.Composable () -> Unit) {
        compose.runOnUiThread {
            compose.activity.setContent { MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) { contenu() } }
        }
    }

    private fun page(nom: String, premier: String, titres: List<String>, sombre: Boolean, contenu: @androidx.compose.runtime.Composable () -> Unit) {
        val suffixe = if (sombre) "sombre" else "clair"
        theme(sombre, contenu)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(premier, substring = true).fetchSemanticsNodes().isNotEmpty() }
        capturer("$nom-1-$suffixe")
        titres.forEachIndexed { i, t ->
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(t))
            capturer("$nom-${i + 2}-$suffixe")
        }
    }

    @Test
    fun ld37TroisPagesClairEtSombre() {
        regler(
            BtAutomationSettings(
                trackerRules = listOf(TrackerRule("tracker.example.org", category = "Films")),
                rateGroups = listOf(RateGroup("Séries", category = "Séries", downloadLimit = 1024 * 1024)),
                userTrackers = listOf("udp://tracker.example.org:6969/announce"),
            ),
        )
        listOf(false, true).forEach { sombre ->
            page("bt-automatisation", "Planificateur de la semaine", listOf("File et torrents bloqués", "Extraction des archives (LD-25)", "Remplacer un tracker partout (LD-3)"), sombre) {
                BtAutomationScreen(vm, vm.btSettings())
            }
            page("bt-debits", "Priorités et groupes de débit", listOf("Réseau local et µTP (LD-11)", "Données mobiles, chargeur, itinérance, appels", "Quota mensuel de données mobiles (LD-16)"), sombre) {
                BtRatesScreen(vm, vm.btSettings())
            }
            page("bt-securite", "Pairs qui ne font que prendre", listOf("Listes de blocage (LD-29)", "VPN", "Routeur I2P intégré (LD-32)"), sombre) {
                BtSecurityScreen(vm, vm.btSettings())
            }
        }
    }

    @Test
    fun ld35RechercheDesReglages() {
        assertEquals(listOf(BtAutomationPages.RATES), BtAutomationPages.matches("quota"))
        assertTrue(BtAutomationPages.SECURITY in BtAutomationPages.matches("vpn"))
        assertTrue(BtAutomationPages.matches("zz").isEmpty())
    }
}
