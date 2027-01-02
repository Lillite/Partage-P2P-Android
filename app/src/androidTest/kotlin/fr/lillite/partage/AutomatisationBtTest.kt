package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.AutoRemove
import fr.lillite.partage.bittorrent.BtAutomationSettings
import fr.lillite.partage.bittorrent.RateGroup
import fr.lillite.partage.bittorrent.TrackerRule
import fr.lillite.partage.ui.BtAutomationPages
import fr.lillite.partage.ui.BtAutomationScreen
import fr.lillite.partage.ui.BtRatesScreen
import fr.lillite.partage.ui.BtSecurityScreen
import fr.lillite.partage.ui.KeptPages
import fr.lillite.partage.ui.SettingsPage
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
    private val ctx get() = compose.activity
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

    /** Une valeur de passage (« 3 » avant « 30 ») n'est jamais enregistrée ; l'interrupteur et le départ de la page enregistrent la valeur entière. */
    @Test
    fun unNombreEstEnregistreALaFinDeLaSaisie() {
        regler(BtAutomationSettings())
        val visible = mutableStateOf(true)
        theme(sombre = false) {
            KeptPages(if (visible.value) "page" else "ailleurs") { p -> if (p == "page") vm.settings.collectAsState().value.let { BtAutomationScreen(vm, it.bt ?: vm.btSettings()) } }
        }
        fun regle() = vm.btSettings().automation.autoRemove
        fun jours() = compose.onNode(hasSetTextAction() and hasText(ctx.getString(R.string.bt_btautomationscreen_termines_depuis_jours)))
        val retirer = ctx.getString(R.string.bt_btautomationscreen_retirer_torrents_termines)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(retirer))
        jours().performScrollTo().performTextClearance()
        jours().performTextInput("3")
        compose.waitForIdle()
        assertEquals(AutoRemove(), regle())
        jours().performTextInput("0")
        compose.waitForIdle()
        assertEquals(AutoRemove(), regle())
        compose.onNodeWithText(retirer).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(AutoRemove(enabled = true, ageDays = 30), regle())
        jours().performScrollTo().performTextReplacement("45")
        compose.waitForIdle()
        assertEquals(30, regle().ageDays)
        visible.value = false
        compose.waitUntil(10_000) { regle().ageDays == 45 }
        // remis à zéro ailleurs (« Tout rétablir ») : l'ancienne saisie ne revient pas avec la page
        regler(BtAutomationSettings())
        visible.value = true
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(retirer))
        compose.onNodeWithText(retirer).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(AutoRemove(enabled = true), regle())
    }

    /** « Tout rétablir » demande d'abord, et garde le proxy et l'interface. */
    @Test
    fun toutRetablirDemandeDAbord() {
        val avantTout = vm.btSettings()
        try {
            val change = avantTout.copy(uploadSlots = 3, anonymousMode = true, networkInterface = "lo")
            vm.updateBt { change }
            theme(sombre = false) { SettingsPage(vm, vm.settings.collectAsState().value.bt ?: vm.btSettings(), "backup") {} }
            val bouton = ctx.getString(R.string.zf_reg_tout_retablir_valeurs, change.profile.label)
            compose.onNodeWithText(bouton).performScrollTo().performClick()
            capturer("bt-retablir-clair")
            compose.onNodeWithText(ctx.getString(R.string.zf_reg_annuler)).performClick()
            compose.waitForIdle()
            assertEquals(change, vm.btSettings())
            compose.onNodeWithText(bouton).performClick()
            compose.onNodeWithText(ctx.getString(R.string.zf_reg_retablir_oui)).performClick()
            compose.waitUntil(10_000) { vm.btSettings().uploadSlots != 3 }
            assertTrue(vm.btSettings().anonymousMode)
            assertEquals("lo", vm.btSettings().networkInterface)
            theme(sombre = true) { SettingsPage(vm, vm.btSettings(), "backup") {} }
            compose.onNodeWithText(bouton).performScrollTo().performClick()
            capturer("bt-retablir-sombre")
        } finally {
            vm.updateBt { avantTout }
        }
    }

    @Test
    fun ld35RechercheDesReglages() {
        assertEquals(listOf(BtAutomationPages.RATES), BtAutomationPages.matches("quota"))
        assertTrue(BtAutomationPages.SECURITY in BtAutomationPages.matches("vpn"))
        assertTrue(BtAutomationPages.matches("zz").isEmpty())
    }
}
