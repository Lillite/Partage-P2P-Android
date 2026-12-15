package fr.lillite.partage.ed2k

import kotlinx.coroutines.runBlocking
import org.dkf.jed2k.exception.ErrorCode
import org.dkf.jed2k.exception.JED2KException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cahier DG-23 : la même recherche Kad relancée pendant qu'elle tourne. */
class KadAskTest {
    @Test fun theSameSearchStillRunningIsWaitedFor() = runBlocking {
        var calls = 0
        val e = KadAsk.launch(waitMs = 5_000, retryMs = 10) {
            calls++
            if (calls < 3) throw JED2KException(ErrorCode.DHT_REQUEST_ALREADY_RUNNING)
        }
        assertNull(e)
        assertEquals(3, calls)
    }

    @Test fun itGivesUpAtTheSearchDelay() = runBlocking {
        var t = 0L
        var calls = 0
        val e = KadAsk.launch(waitMs = 100, retryMs = 10, now = { t.also { t += 10 } }) {
            calls++; throw JED2KException(ErrorCode.DHT_REQUEST_ALREADY_RUNNING)
        }
        assertTrue(KadAsk.busy(e!!))
        assertTrue(calls in 2..10)
    }

    @Test fun anotherErrorIsNotRetried() = runBlocking {
        var calls = 0
        val e = KadAsk.launch(waitMs = 5_000, retryMs = 10) { calls++; throw JED2KException(ErrorCode.DHT_TRACKER_ABORTED) }
        assertEquals(1, calls)
        assertFalse(KadAsk.busy(e!!))
    }

    @Test fun anErrorIsNeverNull() {
        val text = KadAsk.describe(JED2KException(ErrorCode.DHT_REQUEST_ALREADY_RUNNING))
        assertTrue(text, text.startsWith("DHT_REQUEST_ALREADY_RUNNING") && "null" !in text)
        assertEquals("NullPointerException", KadAsk.describe(NullPointerException()))
        assertEquals("panne", KadAsk.describe(IllegalStateException("panne")))
    }
}
