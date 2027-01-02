package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.net.MobileBudget
import fr.lillite.partage.core.net.PathGain
import fr.lillite.partage.core.net.SecondPath
import fr.lillite.partage.core.net.SecondPathHold
import fr.lillite.partage.core.net.SecondPathState
import fr.lillite.partage.networks.WifiAndMobile
import fr.lillite.partage.ui.WifiAndMobilePage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** VT-T15 (E1 to E3, P1, P2) on a real Android: the page, its button, its limits, and its captures. */
@RunWith(AndroidJUnit4::class)
class WifiEtMobileEcranTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private var reglages by mutableStateOf(UserSettings())
    private var etat by mutableStateOf(SecondPathState())
    private var mesures = 0
    private var rendu = 0

    private fun montrer(sombre: Boolean) {
        val k = ++rendu
        compose.runOnUiThread {
            compose.activity.setContent {
                key(k) {
                    MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                        Surface { WifiAndMobilePage(reglages, etat, { f -> reglages = f(reglages) }, { mesures++ }, { mesures-- }) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capturer(nom: String) {
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun eteintAuDepartPuisAllumeAvecSesLimites() {
        montrer(false)
        compose.onNodeWithTag("wifi-et-mobile-etat").assertTextEquals(app.getString(R.string.mm_etat_eteint))
        compose.onNode(isToggleable()).performClick()
        assertTrue(reglages.wifiAndMobile)
        compose.onNode(hasTestTag("limite-jour") and hasSetTextAction()).performTextReplacement("12")
        compose.onNode(hasTestTag("limite-mois") and hasSetTextAction()).performTextReplacement("")
        // the first is taken on leaving it, the second changes nothing and shows its limit again
        compose.onNode(hasTestTag("limite-jour") and hasSetTextAction()).performImeAction()
        compose.waitUntil(5_000) { reglages.mobileBesideDayGo == 12 }
        compose.onNode(hasTestTag("limite-mois") and hasSetTextAction()).performImeAction()
        compose.waitForIdle()
        assertEquals(12 to 50, reglages.mobileBesideDayGo to reglages.mobileBesideMonthGo)
    }

    /** A limit lowered elsewhere (a rule, a backup) while the page is open: shown, and never put back. */
    @Test fun uneLimiteChangeeAilleursEstGardee() {
        montrer(false)
        compose.runOnIdle { reglages = reglages.copy(mobileBesideDayGo = 2) }
        compose.onNode(hasTestTag("limite-jour") and hasText("2")).assertExists()
        montrer(false)
        assertEquals(2, reglages.mobileBesideDayGo)
    }

    @Test fun lEtatLesDebitsEtLeGain() {
        reglages = UserSettings(wifiAndMobile = true)
        etat = SecondPathState(null, 6_000_000, 9_000_000, 40, used = MobileBudget.State("2026-12-31", 1_200_000_000, "2026-12", 8_000_000_000), gain = PathGain.State.Done(6_100_000, 15_000_000, 9_000_000))
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre)
            capturer("wifi-et-mobile-$nom")
        }
        compose.onNodeWithTag("wifi-et-mobile-etat").assertTextEquals(app.getString(R.string.mm_etat_actif))
        compose.onNodeWithTag("wifi-et-mobile-gain").assertExists()
        compose.onNode(hasText(app.getString(R.string.mm_gain)) and androidx.compose.ui.test.hasClickAction()).performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, mesures)
        etat = etat.copy(hold = SecondPathHold.VPN, gain = PathGain.State.Idle)
        compose.waitForIdle()
        compose.onNodeWithTag("wifi-et-mobile-etat").assertTextEquals(app.getString(R.string.mm_etat_vpn))
        compose.onNode(hasText(app.getString(R.string.mm_gain)) and androidx.compose.ui.test.hasClickAction()).assertIsNotEnabled()
    }

    /** P2: with a VPN on the phone, a step leaves the mobile data and says why; the VPN gone, that reason is gone. */
    @Test fun unVpnCoupeToutDeSuite() {
        var vpn = true
        val ici = WifiAndMobile(app, MutableStateFlow(UserSettings(wifiAndMobile = true)), app.engines.torrent, { null }, { true }, { false }) { vpn }
        app.engines.torrent.useSecondPath(SecondPath("1"))
        ici.step()
        assertNull(app.engines.torrent.secondPath)
        assertEquals(SecondPathHold.VPN, ici.state.value.hold)
        vpn = false
        ici.step()
        assertFalse(ici.state.value.hold == SecondPathHold.VPN)
    }

    /** The real parts on a real Android: reading the phone's networks and asking for the mobile one never crashes. */
    @Test fun allumeSurCetAppareilRienNeCasse() {
        app.prefs.update { it.copy(wifiAndMobile = true) }
        app.engines.wifiAndMobile.step()
        val hold = app.engines.wifiAndMobile.state.value.hold
        assertFalse("$hold", hold == SecondPathHold.OFF)
        assertTrue(app.engines.wifiAndMobile.report().isNotEmpty())
        app.prefs.update { it.copy(wifiAndMobile = false) }
        app.engines.wifiAndMobile.step()
        assertEquals(SecondPathHold.OFF, app.engines.wifiAndMobile.state.value.hold)
    }
}
