package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who keeps its turn when an upload connection breaks, and when to call a low ID back. */
class UploadRequeueTest {
    private val part = Ed2kHasher.PART_SIZE
    private val size = 2 * part + 1_000_000 // three parts, the last one short

    private fun sent(vararg ranges: Pair<Long, Long>) = LongArray(3).also { p -> ranges.forEach { (b, e) -> Ed2kUploads.addPartBytes(p, b, e) } }

    @Test fun bytesLandInTheirParts() {
        val p = sent(0L to 100L, part - 10 to part + 30, 2 * part to size)
        assertEquals(110L, p[0])
        assertEquals(30L, p[1])
        assertEquals(1_000_000L, p[2])
    }

    @Test fun cutMidDownloadStillWants() {
        val nothing = BooleanArray(3)
        assertTrue("rien reçu", Ed2kUploads.stillWants(size, nothing, null, sent()))
        assertTrue("moitié de la 1re partie", Ed2kUploads.stillWants(size, nothing, null, sent(0L to part / 2)))
        assertTrue("deux parties sur trois", Ed2kUploads.stillWants(size, nothing, null, sent(0L to 2 * part)))
    }

    @Test fun finishedClientLeaves() {
        assertFalse("tout envoyé ici", Ed2kUploads.stillWants(size, BooleanArray(3), null, sent(0L to size)))
        assertFalse("il avait déjà les deux premières", Ed2kUploads.stillWants(size, booleanArrayOf(true, true, false), null, sent(2 * part to size)))
        assertFalse("il avait tout", Ed2kUploads.stillWants(size, BooleanArray(3) { true }, null, sent()))
    }

    @Test fun onlyPartsWeHaveCount() {
        // A partial file of ours: the client got all we have, the rest is not ours to give.
        val ours = booleanArrayOf(true, false, false)
        assertFalse(Ed2kUploads.stillWants(size, BooleanArray(3), ours, sent(0L to part)))
        assertTrue(Ed2kUploads.stillWants(size, BooleanArray(3), ours, sent(0L to part - 1)))
    }

    @Test fun unansweredCallbacksBackOff() {
        assertEquals(60_000L, Ed2kUploads.unansweredDelay(1))
        assertEquals(120_000L, Ed2kUploads.unansweredDelay(2))
        assertEquals(300_000L, Ed2kUploads.unansweredDelay(3))
        assertEquals(300_000L, Ed2kUploads.unansweredDelay(9))
    }
}
