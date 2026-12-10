package fr.lillite.partage.bittorrent

import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * DG-1 (rapport de plantage du 10 déc., build 514) : un ping DHT sans réponse ne tue plus le
 * processus. Même code que le correctif du banc RS (PR 48), sorti à part pour arriver vite dans main.
 */
class DhtPingCrashTest {
    @Test fun timedOutDhtAnswerIsNotRead() {
        assertFalse(isAnswer(org.libtorrent4j.swig.bdecode_node()))
        val ok = org.libtorrent4j.BDecodeNode.bdecode("d1:rd2:id20:aaaaaaaaaaaaaaaaaaaaee1:t2:aa1:y1:re".toByteArray())
        assertTrue(isAnswer(ok.swig()))
    }
}
