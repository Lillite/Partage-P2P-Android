package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.swig.settings_pack.int_types

/** OPT-13: a silent peer gives its slot back quickly, also with settings saved before. */
class DelaisConnexionTest {
    private fun saved(seconds: Int, utpMs: Int = 3000, profile: BtProfile = BtProfile.MAX_SPEED) =
        BtSettings.preset(profile).copy(peerConnectTimeout = seconds, utpConnectTimeoutMs = utpMs, connectRev = 0)

    @Test fun theOldDefaultAndTheVeryLongDelaysAreMovedOnce() {
        for (old in listOf(10, 21, 60, 120)) {
            val moved = saved(old).withFasterConnects()
            assertEquals("délai enregistré $old s", BtSettings.CONNECT_SECONDS, moved.peerConnectTimeout)
            assertEquals(BtSettings.UTP_CONNECT_MS, moved.utpConnectTimeoutMs)
            // the user sets it again: it stays
            assertEquals(120, moved.copy(peerConnectTimeout = 120).withFasterConnects().peerConnectTimeout)
        }
    }

    @Test fun aReasonableChoiceAndThePoorLinkProfileStay() {
        val mine = saved(15, utpMs = 5000).withFasterConnects()
        assertEquals(listOf(15, 5000), listOf(mine.peerConnectTimeout, mine.utpConnectTimeoutMs))
        val short = saved(4, utpMs = 800).withFasterConnects()
        assertEquals(listOf(4, 800), listOf(short.peerConnectTimeout, short.utpConnectTimeoutMs))
        val poor = saved(30, profile = BtProfile.POOR_LINK).withFasterConnects()
        assertEquals(listOf(30, 3000), listOf(poor.peerConnectTimeout, poor.utpConnectTimeoutMs))
    }

    /** « Connexion faible » chosen, or forced over another profile, waits longer; leaving it gives the short delays back. */
    @Test fun thePoorLinkBringsItsDelaysAndGivesThemBack() {
        val usual = BtSettings.preset(BtProfile.MAX_SPEED)
        val poor = usual.withProfile(BtProfile.POOR_LINK)
        assertEquals(listOf(20, 3000), listOf(poor.peerConnectTimeout, poor.utpConnectTimeoutMs))
        val back = poor.withProfile(BtProfile.MAX_SPEED)
        assertEquals(listOf(BtSettings.CONNECT_SECONDS, BtSettings.UTP_CONNECT_MS), listOf(back.peerConnectTimeout, back.utpConnectTimeoutMs))
        val mine = usual.copy(peerConnectTimeout = 15).withProfile(BtProfile.MOBILE_DATA)
        assertEquals("le choix de l'utilisateur reste sur données mobiles", 15, mine.peerConnectTimeout)
    }

    /** Everything put back to the defaults, then a delay chosen: it is not moved at the next start. */
    @Test fun aPresetIsNeverMovedAgain() {
        assertEquals(60, BtSettings.preset(BtProfile.MAX_SPEED).copy(peerConnectTimeout = 60).withFasterConnects().peerConnectTimeout)
    }

    /** OPT-17: settings saved before get the fast start of their profile, once, and keep every value chosen by hand. */
    @Test fun settingsSavedBeforeGetTheFastStartOfTheirProfile() {
        for ((rev, p) in (0..1).flatMap { r -> BtProfile.entries.map { r to it } }) {
            val preset = BtSettings.preset(p)
            val old = preset.copy(connectBurstPerSecond = BtSettings().connectBurstPerSecond, unansweredPerTorrent = BtSettings().unansweredPerTorrent, connectRev = rev)
            assertEquals("$p, révision $rev", preset, old.withFasterConnects())
        }
        val saved = BtSettings.preset(BtProfile.MAX_SPEED).copy(connectRev = 1)
        val slow = saved.copy(connectionsPerSecond = 15).withFasterConnects()
        assertEquals("un rythme baissé à la main reste", listOf(15, 15, 0), listOf(slow.connectionsPerSecond, slow.effectiveBurst, slow.effectiveUnanswered))
        val chosen = saved.copy(peerConnectTimeout = 60, connectionsPerSecond = 900).withFasterConnects()
        assertEquals(listOf(60, 900), listOf(chosen.peerConnectTimeout, chosen.connectionsPerSecond))
        val later = saved.withFasterConnects().copy(connectBurstPerSecond = 3, protectBox = false)
        assertEquals(later, later.withFasterConnects())
    }

    /** On mobile data the carrier gives few ports: no faster start, and the peers called count too. */
    @Test fun mobileDataKeepsItsOwnPace() {
        val mobile = BtSettings.preset(BtProfile.MAX_SPEED).withProfile(BtProfile.MOBILE_DATA)
        assertEquals(listOf(100, 0), listOf(mobile.effectiveBurst, mobile.effectiveUnanswered))
    }

    /** One byte in libtorrent: 256 gave no boost at all, 512 neither, 500 gave 244. */
    @Test fun theStartBoostNeverWrapsAround() {
        for ((set, sent) in listOf(0 to 0, 200 to 200, 255 to 255, 256 to 255, 500 to 255, 1000 to 255)) {
            val pack = BtSettings(torrentConnectBoost = set).toSettingsPack()
            assertEquals("réglage $set", sent, pack.getInteger(int_types.torrent_connect_boost.swigValue()))
        }
    }

    /** OPT-17: values lowered by hand after the migration are followed by the fast start, unless its own were chosen too. */
    @Test fun theFastStartFollowsWhatWasLowered() {
        val max = BtSettings.preset(BtProfile.MAX_SPEED)
        assertEquals(listOf(500, 1000), listOf(max.effectiveBurst, max.effectiveUnanswered))
        assertEquals(listOf(20, 0), max.copy(connectionsPerSecond = 20).let { listOf(it.effectiveBurst, it.effectiveUnanswered) })
        assertEquals(200, max.copy(connectionsPerTorrent = 100).effectiveUnanswered)
        assertEquals(300, max.copy(connectionsLimit = 600, connectionsPerTorrent = 300).effectiveUnanswered)
        assertEquals(listOf(90, 50), max.copy(connectionsPerSecond = 20, connectBurstPerSecond = 90, unansweredPerTorrent = 50).let { listOf(it.effectiveBurst, it.effectiveUnanswered) })
        val balanced = BtSettings.preset(BtProfile.BALANCED)
        assertTrue("les autres torrents gardent de la place", balanced.connectionsPerTorrent + balanced.effectiveUnanswered < balanced.connectionsLimit)
        // the processor limiter scales the pace for a moment: that is not the user's hand
        val scaled = max.withStartResolved().copy(connectionsPerSecond = 25, connectBurstPerSecond = 125)
        assertEquals(listOf(125, 1000), listOf(scaled.effectiveBurst, scaled.effectiveUnanswered))
        assertEquals(20, max.copy(connectionsPerSecond = 20).withStartResolved().effectiveBurst)
        assertEquals("un torrent seul ne prend pas tout", 0, max.copy(connectionsLimit = 500).effectiveUnanswered)
    }
}
