package fr.lillite.partage

import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.core.TransferState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-90: when BitTorrent's local peer discovery holds Android's multicast lock. */
class LsdLockTest {
    @Test fun rs90HeldOnlyWhileLsdCanHearPeers() {
        assertTrue(lsdLockWanted(lsd = true, wifi = true, localNetwork = true, running = true, publicActive = true))
        assertFalse("LSD coupé", lsdLockWanted(lsd = false, wifi = true, localNetwork = true, running = true, publicActive = true))
        assertFalse("données mobiles", lsdLockWanted(lsd = true, wifi = false, localNetwork = true, running = true, publicActive = true))
        assertFalse("réseau local refusé", lsdLockWanted(lsd = true, wifi = true, localNetwork = false, running = true, publicActive = true))
        assertFalse("moteur arrêté", lsdLockWanted(lsd = true, wifi = true, localNetwork = true, running = false, publicActive = true))
        assertFalse("aucun torrent public actif", lsdLockWanted(lsd = true, wifi = true, localNetwork = true, running = true, publicActive = false))
    }

    private fun t(state: TransferState, private: Boolean = false) = BtTorrent(
        id = "a".repeat(40), name = "x", state = state, progress = 0f, totalWanted = 0, wantedDone = 0, totalSize = 0,
        downRate = 0, upRate = 0, peers = 0, seeds = 0, totalPeersInSwarm = 0, totalSeedsInSwarm = 0, uploadedTotal = 0,
        downloadedTotal = 0, etaSeconds = null, queuePosition = 0, savePath = "", sequential = false, autoManaged = true,
        isPrivate = private, trackerHosts = emptyList(), category = "", tags = emptySet(), addedAt = 0, completedAt = 0,
        activeSeconds = 0, seedingSeconds = 0, error = null,
    )

    @Test fun rs90OnlyRunningPublicTorrentsCount() {
        for (s in listOf(TransferState.METADATA, TransferState.CHECKING, TransferState.DOWNLOADING, TransferState.STALLED, TransferState.SEEDING)) {
            assertTrue("$s annonce sur le réseau local", lsdAnnouncing(t(s)))
        }
        for (s in listOf(TransferState.PAUSED, TransferState.QUEUED, TransferState.FINISHED, TransferState.ERROR)) {
            assertFalse("$s n'annonce rien", lsdAnnouncing(t(s)))
        }
        assertFalse("torrent privé : jamais de LSD", lsdAnnouncing(t(TransferState.DOWNLOADING, private = true)))
    }
}
