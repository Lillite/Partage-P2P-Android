package fr.lillite.partage.automation

import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/** CF-86 : « vitesse réduite » agit sur les deux réseaux, même sans réglages BitTorrent enregistrés. */
class SlowedTest {
    @Test fun bothNetworksEvenWithoutSavedSettings() {
        val phone = BtSettings.preset(BtProfile.MAX_SPEED)
        val slow = UserSettings(bt = null).slowed(true, phone)
        assertEquals(phone.copy(altSpeed = true), slow.bt)
        assertEquals(true, slow.emule.altRates)
        val own = BtSettings(listenPort = 1234, altSpeed = true)
        assertEquals(own.copy(altSpeed = false), UserSettings(bt = own).slowed(false, phone).bt)
    }
}
