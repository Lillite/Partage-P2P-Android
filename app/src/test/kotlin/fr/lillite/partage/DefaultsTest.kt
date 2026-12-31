package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The maintainer's rule (9 Dec. 2026): every default at its useful maximum, nothing for the user to touch. */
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
        // Roaming abroad stays held back (bill), as the maintainer chose.
        assertTrue(e.uploadLimitRoaming > 0)
        assertEquals(3, EmuleProfile.MAX_SPEED.applyTo(e).secondaryMobile)
    }

    /** RS-74: the Kad harvest of the Flux stays off until a bench shows 10 % (PR 220: +7 %); the server harvest stays on. */
    @Test fun theKadHarvestIsOffUntilItsBenchShows10Percent() {
        val e = UserSettings().emule
        assertFalse(e.kadHarvest)
        assertTrue(e.serverHarvest)
        assertTrue(e.harvestMobile)
        assertFalse(EmuleProfile.MAX_SPEED.applyTo(e).kadHarvest)
    }

    @Test fun savedSettingsMoveToTheNewDefaults() {
        val old = UserSettings(
            lowBatteryPercent = 15, startOnBoot = false,
            bt = BtSettings.MAX_SPEED_BEFORE_DEC_2026.first().copy(numWant = 123, encryption = fr.lillite.partage.bittorrent.Encryption.REQUIRED),
            emule = EmuleSettings(onMobile = false, uploadOnMobile = false, uploadLimitMobile = 50, mobileQuotaMb = 5_120, crossLimits = true,
                secondaryMobile = 1, savedSourcesPerFile = 1_000, limitsRev = 1),
        )
        val s = old.copy(emule = old.emule.unlimited()).maxed()
        assertEquals(0, s.lowBatteryPercent)
        assertTrue(s.startOnBoot)
        assertEquals(2000, s.bt!!.connectionsLimit)
        assertTrue(s.bt.multipleConnectionsPerIp)
        // The user's own choices stay, in the profile (a field set by hand) and outside it.
        assertEquals(123, s.bt.numWant)
        assertEquals(fr.lillite.partage.bittorrent.Encryption.REQUIRED, s.bt.encryption)
        assertEquals(1, s.emule.secondaryMobile)
        assertEquals(1_000, s.emule.savedSourcesPerFile)
        assertTrue(s.emule.onMobile)
        assertEquals(0, s.emule.uploadLimitMobile)
        assertEquals(0, s.emule.mobileQuotaMb)
        assertFalse(s.emule.crossLimits)
        // Done once: a later choice of the user is kept.
        val mine = s.copy(lowBatteryPercent = 20, emule = s.emule.copy(uploadLimitMobile = 50)).let { it.copy(emule = it.emule.unlimited()).maxed() }
        assertEquals(20, mine.lowBatteryPercent)
        assertEquals(50, mine.emule.uploadLimitMobile)
    }

    /** A setting written by a newer version survives a write by this one, at every level. */
    @Test fun unknownSettingsAreKept() {
        val old = """{"theme":"dark","futur":1,"emule":{"nickname":"x","futur2":[1,2]}}"""
        val merged = kotlinx.serialization.json.Json.parseToJsonElement(keepUnknownKeys(old, """{"theme":"light","emule":{"nickname":"y"}}"""))
        assertEquals("""{"theme":"light","emule":{"nickname":"y","futur2":[1,2]},"futur":1}""", merged.toString())
        assertEquals("{}", keepUnknownKeys(null, "{}"))
        assertEquals("{}", keepUnknownKeys("pas du json", "{}"))
    }
}

/**
 * Settings saved by build 296 on a real device (diagnostic of 9 Dec. 2026, port, dates and every
 * personal value neutralised): after the move to the new defaults, every value is at its useful maximum.
 */
class SavedSettingsOfBuild296Test {
    private val saved: UserSettings = lenient.decodeFromString(UserSettings.serializer(), javaClass.getResource("/reglages-build-296.json")!!.readText())

    @Test fun everythingAtFullAfterTheMove() {
        assertEquals(0, saved.defaultsRev)
        assertEquals(1, saved.emule.limitsRev)
        val s = migrate(saved)
        assertEquals(2, s.defaultsRev)
        assertEquals(2, s.emule.limitsRev)
        assertEquals(0, s.lowBatteryPercent)
        assertFalse(s.chargingOnly)
        assertTrue(s.startOnBoot)
        val bt = s.bt!!
        val max = BtSettings.preset(BtProfile.MAX_SPEED)
        assertEquals(BtProfile.MAX_SPEED, bt.profile)
        assertEquals(max.connectionsLimit, bt.connectionsLimit)
        assertEquals(max.connectionsPerTorrent, bt.connectionsPerTorrent)
        assertEquals(max.activeDownloads, bt.activeDownloads)
        assertEquals(max.activeSeeds, bt.activeSeeds)
        assertEquals(max.activeLimit, bt.activeLimit)
        assertEquals(max.maxPeerlistSize, bt.maxPeerlistSize)
        assertEquals(0, bt.hashingThreads)
        assertTrue(bt.dhtBootstrapNodes.containsAll(BtSettings.DHT_ROUTERS))
        assertTrue(bt.addFallbackTrackers)
        assertTrue(bt.multipleConnectionsPerIp)
        assertTrue(bt.dhtIndexerOnMobile)
        assertEquals(0, bt.downloadLimit)
        assertEquals(0, bt.uploadLimit)
        val e = s.emule
        assertTrue(e.onMobile)
        assertTrue(e.uploadOnMobile)
        assertEquals(0, e.uploadLimitMobile)
        assertEquals(0, e.downloadLimitMobile)
        assertEquals(0, e.mobileQuotaMb)
        assertFalse(e.crossLimits)
        assertFalse(e.hashOnlyCharging)
        assertEquals(3, e.secondaryMobile)
        assertEquals(5_000, e.savedSourcesPerFile)
        assertEquals(0, e.maxSourcesPerFile)
        assertEquals(0, e.maxSourcesTotal)
        assertEquals(0, e.kadMaxResults)
        // A second launch changes nothing.
        assertEquals(s, migrate(s))
    }

    @Test fun mobileDataIsAtFullExceptTheCarrierPortLimit() {
        val max = BtSettings.preset(BtProfile.MAX_SPEED)
        val mobile = migrate(saved).bt!!.withProfile(BtProfile.MOBILE_DATA)
        assertEquals(BtSettings.MOBILE_CONNECTIONS, mobile.connectionsLimit)
        assertEquals(BtSettings.MOBILE_CONNECTIONS_PER_TORRENT, mobile.connectionsPerTorrent)
        // OPT-17: peers called and still silent take a carrier port too, so no burst and none on top.
        assertEquals(mobile.connectionsPerSecond, mobile.connectBurstPerSecond)
        assertEquals(0, mobile.unansweredPerTorrent)
        assertEquals(
            max.copy(profile = BtProfile.MOBILE_DATA),
            BtSettings.preset(BtProfile.MOBILE_DATA).copy(
                connectionsLimit = max.connectionsLimit, connectionsPerTorrent = max.connectionsPerTorrent,
                torrentConnectBoost = max.torrentConnectBoost,
                connectBurstPerSecond = max.connectBurstPerSecond, unansweredPerTorrent = max.unansweredPerTorrent,
            ),
        )
        assertEquals(max.uploadSlots, mobile.uploadSlots)
        assertEquals(max.activeDownloads, mobile.activeDownloads)
        assertEquals(max.numWant, mobile.numWant)
        assertEquals(max.maxPeerlistSize, mobile.maxPeerlistSize)
        assertTrue(mobile.dhtIndexer && mobile.dhtIndexerOnMobile)
    }
}

private val lenient = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
