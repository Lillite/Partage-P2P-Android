package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.core.cpu.CpuOverlay
import fr.lillite.partage.core.cpu.CpuStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** PF-I4/I5/I6/I7: the steps laid over the BitTorrent settings, the saved ones untouched. */
class CpuBtOverlayTest {
    private val user = BtSettings(connectionsPerSecond = 40, hashingThreads = 4, downloadLimit = 0, uploadLimit = 3_000_000)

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

        val rates = user.underCpuLimit(CpuOverlay.of(CpuStep.RATES), 10_000_000, 8_000_000)
        assertEquals(6_000_000, rates.downloadLimit)
        assertEquals("never above the user's own limit", 3_000_000, rates.uploadLimit)
    }

    @Test fun theUserSettingsAreNeverWritten() {
        val copy = user.copy()
        user.underCpuLimit(CpuOverlay.of(CpuStep.RATES), 10_000_000, 8_000_000)
        assertEquals(copy, user)
        // unlimited stays unlimited for connections: 0 means "no limit" in libtorrent
        assertEquals(0, user.copy(connectionsPerSecond = 0).underCpuLimit(CpuOverlay.of(CpuStep.RATES), 0, 0).connectionsPerSecond)
    }
}
