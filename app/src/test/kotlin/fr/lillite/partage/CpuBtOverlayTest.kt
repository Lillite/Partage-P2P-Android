package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.core.cpu.CpuOverlay
import fr.lillite.partage.core.cpu.CpuStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** PF-I4/I5/I6/I7: the steps laid over the BitTorrent settings, the saved ones untouched. */
class CpuBtOverlayTest {
    private val user = BtSettings(
        connectionsPerSecond = 40, hashingThreads = 4, downloadLimit = 0, uploadLimit = 3_000_000,
        altDownloadLimit = 1_000_000, altUploadLimit = 8_000_000,
    )

    @Test fun coldChangesNothing() {
        assertSame(user, user.underCpuLimit(CpuOverlay.of(CpuStep.NONE), 0, 0))
    }

    @Test fun eachStepAddsItsLimitOnly() {
        val hashing = user.underCpuLimit(CpuOverlay.of(CpuStep.HASHING), 0, 0)
        assertEquals(1, hashing.hashingThreads)
        assertEquals(40, hashing.connectionsPerSecond)
        assertEquals(0, hashing.downloadLimit)

        val connections = user.underCpuLimit(CpuOverlay.of(CpuStep.CONNECTIONS), 0, 0)
        assertEquals(10, connections.connectionsPerSecond)
        assertEquals(3_000_000, connections.uploadLimit)
    }

    /** OPT-17: the fast start is slowed in the same share, and silent peers still take nobody's place. */
    @Test fun theFastStartIsScaledNotMistakenForAChoice() {
        val max = BtSettings.preset(fr.lillite.partage.bittorrent.BtProfile.MAX_SPEED)
        val slowed = max.underCpuLimit(CpuOverlay.of(CpuStep.CONNECTIONS), 0, 0)
        assertEquals(slowed.connectionsPerSecond < max.connectionsPerSecond, slowed.effectiveBurst < max.effectiveBurst)
        assertEquals(max.effectiveUnanswered.toDouble(), slowed.effectiveUnanswered.toDouble(), 1.0)
        val byHand = max.copy(connectionsPerSecond = 20).underCpuLimit(CpuOverlay.of(CpuStep.CONNECTIONS), 0, 0)
        assertEquals("never faster than the pace lowered by hand", true, byHand.effectiveBurst <= 20)
    }

    /** The rate step also holds under the alternative rates (and the schedules that switch to them). */
    @Test fun ratesCappedAlternativeRatesToo() {
        val rates = user.underCpuLimit(CpuOverlay.of(CpuStep.RATES), 6_000_000, 4_800_000)
        assertEquals(6_000_000, rates.downloadLimit)
        assertEquals("never above the user's own limit", 3_000_000, rates.uploadLimit)
        assertEquals(1_000_000, rates.altDownloadLimit)
        assertEquals(4_800_000, rates.altUploadLimit)
        // no cap measured yet (nothing moved): the user's limits as they are
        assertEquals(user.uploadLimit, user.underCpuLimit(CpuOverlay.of(CpuStep.RATES), 0, 0).uploadLimit)
    }

    @Test fun theUserSettingsAreNeverWritten() {
        val copy = user.copy()
        user.underCpuLimit(CpuOverlay.of(CpuStep.RATES), 6_000_000, 4_800_000)
        assertEquals(copy, user)
        // 0 means "no limit" for connections: it stays so
        assertEquals(0, user.copy(connectionsPerSecond = 0).underCpuLimit(CpuOverlay.of(CpuStep.RATES), 0, 0).connectionsPerSecond)
    }
}
