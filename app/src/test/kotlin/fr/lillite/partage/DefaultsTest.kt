package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Idriss's rule (9 Dec. 2026): every default at its useful maximum, nothing for him to touch. */
class DefaultsTest {
    @Test fun newInstallIsAtFull() {
        val s = UserSettings()
        assertEquals(0, s.lowBatteryPercent)
        assertTrue(s.startOnBoot)
        val e = s.emule
        assertTrue(e.onMobile)
        assertTrue(e.uploadOnMobile)
        assertEquals(0, e.uploadLimitMobile)
        assertEquals(0, e.mobileQuotaMb)
        assertFalse(e.crossLimits)
        assertEquals(0, e.maxSourcesPerFile)
        assertEquals(0, e.maxSourcesTotal)
        assertEquals(0, e.kadMaxResults)
        // Roaming abroad stays held back (bill), as Idriss chose.
        assertTrue(e.uploadLimitRoaming > 0)
        assertEquals(3, EmuleProfile.MAX_SPEED.applyTo(e).secondaryMobile)
    }

    @Test fun savedSettingsMoveToTheNewDefaults() {
        val old = UserSettings(
            lowBatteryPercent = 15, startOnBoot = false,
            bt = BtSettings.preset(BtProfile.MAX_SPEED).copy(connectionsLimit = 1500, multipleConnectionsPerIp = false, encryption = fr.lillite.partage.bittorrent.Encryption.REQUIRED),
            emule = EmuleSettings(onMobile = false, uploadOnMobile = false, uploadLimitMobile = 50, mobileQuotaMb = 5_120, crossLimits = true, limitsRev = 1),
        )
        val s = old.copy(emule = old.emule.unlimited()).maxed()
        assertEquals(0, s.lowBatteryPercent)
        assertTrue(s.startOnBoot)
        assertEquals(2000, s.bt!!.connectionsLimit)
        assertTrue(s.bt!!.multipleConnectionsPerIp)
        // The user's own choices outside the profile stay.
        assertEquals(fr.lillite.partage.bittorrent.Encryption.REQUIRED, s.bt!!.encryption)
        assertTrue(s.emule.onMobile)
        assertEquals(0, s.emule.uploadLimitMobile)
        assertEquals(0, s.emule.mobileQuotaMb)
        assertFalse(s.emule.crossLimits)
        // Done once: a later choice of the user is kept.
        val mine = s.copy(lowBatteryPercent = 20, emule = s.emule.copy(uploadLimitMobile = 50)).let { it.copy(emule = it.emule.unlimited()).maxed() }
        assertEquals(20, mine.lowBatteryPercent)
        assertEquals(50, mine.emule.uploadLimitMobile)
    }
}
