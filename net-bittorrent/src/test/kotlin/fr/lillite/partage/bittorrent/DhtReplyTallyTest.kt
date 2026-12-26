package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-35 : les réponses de la DHT tiennent en une ligne par torrent et par période, sans perdre le compte. */
class DhtReplyTallyTest {
    @Test fun oneLinePerTorrentAndPeriod() {
        var now = 0L
        val t = DhtReplyTally(30_000) { now }
        assertTrue("la première est écrite", t.add("aaaa", 5))
        repeat(500) { assertFalse(t.add("aaaa", 2)) }
        assertTrue("chaque torrent a sa ligne", t.add("bbbb", 1))
        now = 29_999
        assertTrue(t.due().isEmpty())
        now = 30_000
        val s = t.due().single() // bbbb n'a rien reçu de plus
        assertEquals("aaaa", s.torrent)
        assertEquals(500, s.replies)
        assertEquals(1_000, s.peers)
        assertEquals(30, s.seconds)
        assertTrue("nouvelle période", t.add("aaaa", 1))
    }

    /** Une alerte déjà écrite par AlertJournal n'est pas répétée sous « libtorrent » ; les autres le restent. */
    @Test fun noRepeatedLine() {
        val before = fr.lillite.partage.core.Journal.level
        try {
            fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
            assertTrue(writtenByAlertJournal("TRACKER_ERROR"))
            assertTrue(writtenByAlertJournal("DHT_REPLY"))
            assertFalse(writtenByAlertJournal("ADD_TORRENT"))
            fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.INFO
            assertFalse("rien n'est écrit : rien n'est tu", writtenByAlertJournal("DHT_REPLY"))
        } finally { fr.lillite.partage.core.Journal.level = before }
    }
}
