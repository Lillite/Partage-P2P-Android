package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RS-22: the memory guard of the DHT store lowers the limits past its budget, restores them below
 * 75 % of it, and never touches the saved settings; the settings pack starts from the plan's
 * bootstrap nodes. Plain Kotlin: no native libtorrent.
 */
class DhtStorageGuardTest {
    @Test fun theBudgetIsAboutFourMegabytesAndSmallerOnASmallPhone() {
        assertEquals(100_000, DhtStorageGuard.PEER_BUDGET)
        assertTrue(DhtStorageGuard.PEER_BUDGET.toLong() * DhtStorageGuard.PEER_ENTRY_BYTES in 3_500_000L..4_500_000L)
        // no phone given (tests, tools): the full budget
        assertEquals(100_000, DhtStorageGuard.budget(null))
        assertEquals(100_000, DhtStorageGuard.budget(ActiveLimits.Phone(totalRam = 0, fdLimit = 1024)))
        val gib = 1024L * 1024 * 1024
        assertEquals(100_000, DhtStorageGuard.budget(ActiveLimits.Phone(8 * gib, 32_768)))
        assertEquals(100_000, DhtStorageGuard.budget(ActiveLimits.Phone(gib, 32_768)))
        assertEquals(52_428, DhtStorageGuard.budget(ActiveLimits.Phone(gib / 2, 32_768)))
        // never below the floor, however small the phone
        assertEquals(DhtStorageGuard.MIN_BUDGET, DhtStorageGuard.budget(ActiveLimits.Phone(16L * 1024 * 1024, 1024)))
    }

    @Test fun thresholdsWithHysteresis() {
        val b = 100_000
        // off: stays off up to the budget, on past it
        assertFalse(DhtStorageGuard.guarded(false, 0, b))
        assertFalse(DhtStorageGuard.guarded(false, 100_000, b))
        assertTrue(DhtStorageGuard.guarded(false, 100_001, b))
        // on: stays on down to 75 % of the budget, off below
        assertTrue(DhtStorageGuard.guarded(true, 100_001, b))
        assertTrue(DhtStorageGuard.guarded(true, 90_000, b))
        assertTrue(DhtStorageGuard.guarded(true, 75_000, b))
        assertFalse(DhtStorageGuard.guarded(true, 74_999, b))
        // between the two thresholds, the state before decides
        assertFalse(DhtStorageGuard.guarded(false, 80_000, b))
        assertTrue(DhtStorageGuard.guarded(true, 80_000, b))
    }

    @Test fun aSequenceChangesStateOnlyAtTheThresholds() {
        val b = 1_000
        var on = false
        val changes = mutableListOf<Long>()
        for (peers in listOf(500L, 999L, 1_000L, 1_001L, 1_200L, 900L, 760L, 750L, 749L, 900L, 1_000L, 1_001L)) {
            val next = DhtStorageGuard.guarded(on, peers, b)
            if (next != on) changes += peers
            on = next
        }
        assertEquals(listOf(1_001L, 749L, 1_001L), changes)
    }

    @Test fun theLowerLimitsFitTheBudgetAndNeverRaiseTheUsersOwn() {
        val l = DhtStorageGuard.limits(100_000)
        assertEquals(DhtStorageGuard.Limits(torrents = 1_000, peers = 50), l)
        // new torrents at the guard rate fit the budget; stored ones are not trimmed (no eviction in libtorrent)
        assertTrue(2L * l.torrents * l.peers <= 100_000)
        assertEquals(BtSettings.DHT_MAX_TORRENTS_RANGE.first, DhtStorageGuard.limits(1).torrents)
        val user = BtSettings()
        val guarded = DhtStorageGuard.apply(user, l)
        assertEquals(1_000 to 50, guarded.dhtMaxTorrents to guarded.dhtMaxPeers)
        assertEquals(user.dhtMaxDhtItems, guarded.dhtMaxDhtItems)
        val low = BtSettings(dhtMaxTorrents = 300, dhtMaxPeers = 50)
        assertEquals(300, DhtStorageGuard.apply(low, l).dhtMaxTorrents)
        assertSame(user, DhtStorageGuard.apply(user, null))
    }

    @Test fun thePackStartsFromThePlanAndTheGuardWithoutTouchingTheSavedSettings() {
        val saved = BtSettings(dhtBootstrapNodes = listOf("dht.libtorrent.org:25401", "dht.aelitis.com:6881", "gone.example:6881"))
        val before = saved.copy()
        val plan = DhtBootstrap.planFor(saved, setOf("gone.example"))
        assertTrue(plan.skipped.isNotEmpty())
        val base = packBase(saved, alt = false, plan = plan, guard = null)
        assertEquals(plan.start, base.dhtBootstrapNodes)
        assertTrue("dht.aelitis.com:6881" !in base.dhtBootstrapNodes && "gone.example:6881" !in base.dhtBootstrapNodes)
        // the saved list keeps every node
        assertEquals(before, saved)
        assertEquals(3, saved.dhtBootstrapNodes.size)
        // the guard lowers the pack only
        val g = packBase(saved, alt = false, plan = plan, guard = DhtStorageGuard.limits(100_000))
        assertEquals(1_000 to 50, g.dhtMaxTorrents to g.dhtMaxPeers)
        assertEquals(BtSettings().dhtMaxTorrents, saved.dhtMaxTorrents)
        // the alternative speeds still apply
        val alt = packBase(saved.copy(altDownloadLimit = 7, altUploadLimit = 3), alt = true, plan = plan, guard = null)
        assertEquals(7 to 3, alt.downloadLimit to alt.uploadLimit)
        assertEquals(plan.start, alt.dhtBootstrapNodes)
    }
}
