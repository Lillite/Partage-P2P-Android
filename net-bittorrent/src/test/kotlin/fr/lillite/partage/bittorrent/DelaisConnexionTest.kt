package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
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

    /** One byte in libtorrent: 256 gave no boost at all, 512 neither, 500 gave 244. */
    @Test fun theStartBoostNeverWrapsAround() {
        for ((set, sent) in listOf(0 to 0, 200 to 200, 255 to 255, 256 to 255, 500 to 255, 1000 to 255)) {
            val pack = BtSettings(torrentConnectBoost = set).toSettingsPack()
            assertEquals("réglage $set", sent, pack.getInteger(int_types.torrent_connect_boost.swigValue()))
        }
    }
}
