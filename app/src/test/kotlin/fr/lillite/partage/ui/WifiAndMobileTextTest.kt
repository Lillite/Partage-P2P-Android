package fr.lillite.partage.ui

import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.net.PathGain
import fr.lillite.partage.core.net.SecondPathHold
import fr.lillite.partage.networks.NetworkCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** VT-T15 (P1, E1, E3, E4): what the page « Wi-Fi et données mobiles ensemble » says, and where it is found. */
class WifiAndMobileTextTest {
    @Before fun french() = fr.lillite.partage.i18n.SourceTexts.useFrench()

    @After fun done() {
        fr.lillite.partage.i18n.AppText.forTests = null
    }

    @Test fun offForEveryoneWithLimitsReady() {
        val s = UserSettings()
        assertFalse(s.wifiAndMobile)
        assertTrue(s.mobileBesideDayGo > 0 && s.mobileBesideMonthGo > s.mobileBesideDayGo)
    }

    @Test fun eachReasonHasItsOwnSentence() {
        val said = SecondPathHold.entries.map { holdText(it) } + holdText(null)
        assertEquals(said.size, said.toSet().size)
        assertEquals("Coupé : un VPN est actif", holdText(SecondPathHold.VPN))
    }

    @Test fun theGainIsSaidAsItIs() {
        assertNull(gainText(PathGain.State.Idle))
        assertTrue(gainText(PathGain.State.Done(1_000_000, 1_500_000, 500_000))!!.endsWith("Gain net : +50 %."))
        listOf(1_050_000L, 900_000L).forEach { both ->
            assertTrue(gainText(PathGain.State.Done(1_000_000, both, 200_000))!!.endsWith("Pas de gain net : autant laisser la fonction éteinte."))
        }
        assertTrue(gainText(PathGain.State.Stopped(SecondPathHold.VPN))!!.endsWith("Coupé : un VPN est actif"))
        assertTrue(gainText(PathGain.State.Stopped(null, fewMobile = true)) != gainText(PathGain.State.Stopped(null)))
        assertTrue(gainText(PathGain.State.Running(true, 41_200))!!.contains("42 s"))
    }

    @Test fun itsSwitchIsOnTousLesReseauxToo() {
        val item = NetworkCatalog.items.single { it.id == "link.wifiAndMobile" }
        assertFalse(item.isOn(UserSettings()))
        assertTrue(item.isOn(UserSettings(wifiAndMobile = true)))
    }

    /** P2: a step is taken as soon as a VPN changes, first of all (Android calls this: read from the source). What a step then does: WifiEtMobileEcranTest. */
    @Test fun aVpnIsLookedAtBeforeAnythingElse() {
        val main = File("src/main/kotlin/fr/lillite/partage")
        val changed = File(main, "Engines.kt").readText().substringAfter("private fun vpnChanged(why: String) {\n").trimStart()
        assertTrue(changed.startsWith("wifiAndMobile.step()"))
    }
}
