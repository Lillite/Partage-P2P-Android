package fr.lillite.partage.bittorrent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-92: the number of active torrents follows the phone, may be set very high, and warns past the safe value. */
class ActiveLimitsTest {
    private val gib = 1024L * 1024 * 1024
    private val cost = ActiveLimits.Cost(ramBytes = 1024L * 1024, fds = 0.5, loopMicros = 50.0)

    @After fun noPhone() { ActiveLimits.phone = null }

    @Test fun rs92aSafeIsTheSmallestOfTheThreeBounds() {
        // 16 GiB / 4 / 1 MiB = 4096; 32768 / 2 / 0.5 = 32768; 100 ms / 50 µs = 2000
        assertEquals(2000, ActiveLimits.safe(16 * gib, 32_768, cost))
        assertEquals(ActiveLimits.Bound.LOOP, ActiveLimits.bound(16 * gib, 32_768, cost))
        // 4 GiB: memory decides (1024)
        assertEquals(1024, ActiveLimits.safe(4 * gib, 32_768, cost))
        assertEquals(ActiveLimits.Bound.MEMORY, ActiveLimits.bound(4 * gib, 32_768, cost))
        // few descriptors: they decide
        assertEquals(100, ActiveLimits.safe(16 * gib, 100, cost))
        assertEquals(ActiveLimits.Bound.DESCRIPTORS, ActiveLimits.bound(16 * gib, 100, cost))
        // nothing costs anything: the ceiling
        assertEquals(ActiveLimits.CEILING, ActiveLimits.safe(1024 * gib, 1L shl 40, ActiveLimits.Cost(1, 0.0, 0.0)))
    }

    @Test fun rs92bDefaultNeverBelowTheBalancedValue() {
        assertEquals(ActiveLimits.FLOOR, ActiveLimits.default(0, 32_768, cost))
        assertEquals(ActiveLimits.FLOOR, ActiveLimits.default(16 * gib, 4, cost))
        assertEquals(2000, ActiveLimits.default(16 * gib, 32_768, cost))
    }

    @Test fun rs92bPresetsFollowThePhoneOnlyForTheFullProfiles() {
        assertEquals("sans téléphone, préréglage inchangé", 200, BtSettings.preset(BtProfile.MAX_SPEED).activeLimit)
        ActiveLimits.phone = ActiveLimits.Phone(16 * gib, 32_768)
        val d = ActiveLimits.default(16 * gib, 32_768)
        for (p in listOf(BtProfile.MAX_SPEED, BtProfile.MOBILE_DATA, BtProfile.BALANCED)) {
            val s = BtSettings.preset(p)
            val old = BtSettings.presetBeforeRs92(p)
            assertEquals(p.name, maxOf(old.activeLimit, d), s.activeLimit)
            assertEquals(p.name, maxOf(old.activeDownloads, d), s.activeDownloads)
            assertEquals(p.name, maxOf(old.activeSeeds, d), s.activeSeeds)
        }
        // Batterie and Connexion faible stay low on purpose
        assertEquals(6, BtSettings.preset(BtProfile.BATTERY).activeLimit)
        assertEquals(3, BtSettings.preset(BtProfile.POOR_LINK).activeLimit)
        // choosing a profile takes the raised values too
        assertEquals(BtSettings.preset(BtProfile.MAX_SPEED).activeLimit, BtSettings().withProfile(BtProfile.MAX_SPEED).activeLimit)
    }

    @Test fun rs92bRaisingNeverLowers() {
        val tiny = ActiveLimits.Phone(1, 1)
        val s = BtSettings.presetBeforeRs92(BtProfile.MAX_SPEED)
        val r = ActiveLimits.raised(s, tiny)
        assertEquals(s.activeLimit, r.activeLimit)
        assertEquals(s.activeSeeds, r.activeSeeds)
    }

    @Test fun rs92bSavedSettingsMoveOnceAndKeepWhatTheUserSet() {
        ActiveLimits.phone = ActiveLimits.Phone(16 * gib, 32_768)
        val d = ActiveLimits.default(16 * gib, 32_768)
        val old = BtSettings.presetBeforeRs92(BtProfile.MAX_SPEED)
        // still at the shipped values: they move
        val moved = old.withMeasuredActive()
        assertEquals(maxOf(200, d), moved.activeLimit)
        assertEquals(ActiveLimits.ACTIVE_REV, moved.activeRev)
        // set by the user (here lower on purpose): kept
        val mine = old.copy(activeLimit = 7, activeSeeds = 9).withMeasuredActive()
        assertEquals(7, mine.activeLimit)
        assertEquals(9, mine.activeSeeds)
        assertEquals(maxOf(20, d), mine.activeDownloads)
        // once only: a later choice of the user is never moved again
        val later = moved.copy(activeLimit = 200).withMeasuredActive()
        assertEquals(200, later.activeLimit)
    }

    @Test fun rs92aTheAndroidBenchLowersOnlyWhatTheOldCostSet() {
        ActiveLimits.phone = ActiveLimits.Phone(16 * gib, 32_768)
        val was = ActiveLimits.default(16 * gib, 32_768, ActiveLimits.MEASURED_REV1)
        val now = ActiveLimits.default(16 * gib, 32_768)
        assertEquals("100 ms / 70 µs", 1428, was)
        assertEquals("100 ms / 120 µs (émulateur Android)", 833, now)
        val rev1 = BtSettings.preset(BtProfile.MAX_SPEED).copy(activeLimit = was, activeDownloads = was, activeSeeds = 5000, activeRev = 1)
        val moved = rev1.withMeasuredActive()
        // set by the old cost: now the Android value
        assertEquals(now, moved.activeLimit)
        assertEquals(now, moved.activeDownloads)
        // set by the user: kept, even far above the safe value
        assertEquals(5000, moved.activeSeeds)
        assertEquals(ActiveLimits.ACTIVE_REV, moved.activeRev)
        // once only
        assertEquals(moved.copy(activeLimit = was), moved.copy(activeLimit = was).withMeasuredActive())
    }

    @Test fun rs92cTheSettingsGoUpToTheCeiling() {
        listOf("activeLimit", "activeDownloads", "activeSeeds").forEach { key ->
            val item = BtSettingsCatalog.items.single { it.key == key } as SettingItem.Number
            assertEquals(key, ActiveLimits.CEILING, item.max)
            assertEquals(key, 100_000, item.max)
            // a value far past the safe one is accepted as is
            assertEquals(key, 90_000, item.get(item.set(BtSettings(), 90_000)))
        }
    }

    @Test fun rs92dWarnsPastTheSafeValueWithoutRefusing() {
        val ram = 16 * gib
        val safe = ActiveLimits.safe(ram, 32_768, cost)
        val ok = BtSettings(activeLimit = safe, activeDownloads = 5, activeSeeds = 4)
        assertEquals(emptyList<ActiveLimits.Warning>(), ActiveLimits.check(ok, ram, 32_768, cost = cost))
        val high = ok.copy(activeLimit = safe + 1, activeSeeds = 50_000)
        val w = ActiveLimits.check(high, ram, 32_768, cost = cost)
        assertEquals(listOf("activeLimit", "activeSeeds"), w.map { it.key })
        assertTrue(w.all { it.safe == safe && it.bound == ActiveLimits.Bound.LOOP })
        assertEquals(50_000, w.last().value)
        // queue off: every torrent is active, the number of torrents is what counts
        val off = ok.copy(queueing = false, activeLimit = 1_000_000)
        assertEquals(emptyList<ActiveLimits.Warning>(), ActiveLimits.check(off, ram, 32_768, torrents = safe, cost = cost))
        assertEquals(listOf("queueing"), ActiveLimits.check(off, ram, 32_768, torrents = safe + 1, cost = cost).map { it.key })
    }

    @Test fun rs92dReadsThisProcess() {
        assertTrue(ActiveLimits.fdLimit() > 0)
        assertTrue(ActiveLimits.openDescriptors() > 0)
        assertTrue(ActiveLimits.processRssKiB() > 0)
    }
}
