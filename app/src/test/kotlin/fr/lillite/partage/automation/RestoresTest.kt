package fr.lillite.partage.automation

import org.junit.Assert.assertEquals
import org.junit.Test

class RestoresTest {
    /** PN-16: only the progress of a download of this phone is left out of a restore. */
    @Test fun theDownloadsOfThisPhoneKeepTheirProgress() {
        val own = setOf("fichiers/ed2k/resume/aa.atp", "fichiers/ed2k/resume/aa.bak", "fichiers/ed2k/downloads/aa.properties", "fichiers/bittorrent/resume/bb.resume")
        val others = setOf(
            "fichiers/ed2k/resume/cc.atp", "fichiers/bittorrent/resume/aa.resume", "fichiers/ed2k/known.met", "fichiers/aa.json",
            "prives/bittorrent/meta.json", "reglages.json", Backups.INDEX_PART,
        )
        assertEquals(own, Restores.ownStates(own + others, emule = setOf("aa"), torrents = setOf("bb")))
    }
}
