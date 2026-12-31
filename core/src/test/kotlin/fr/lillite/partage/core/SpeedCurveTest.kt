package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** OPT-20: what a curve of received bytes says. */
class SpeedCurveTest {
    /** One point a second: [rates] in bytes per second. */
    private fun curve(vararg rates: Int) = SpeedCurve().apply {
        add(0, 0)
        rates.fold(0L) { sum, r -> (sum + r).also { add(1000L * (1 + rates.indices.first { i -> rates.take(i + 1).sum().toLong() == it }), it) } }
    }

    @Test fun averageBestAndRampUp() {
        val c = curve(10, 20, 100, 100, 100, 100, 100, 100, 100)
        assertEquals(730, c.bytes)
        assertEquals(81, c.average)
        assertEquals(100, c.best())
        assertEquals("début de la première période de 5 s à 90 %", 2_000L, c.rampUp())
    }

    @Test fun aShortTrialGivesItsAverage() {
        val c = curve(40, 60)
        assertEquals(50, c.best())
        assertNull(c.rampUp())
    }

    @Test fun nothingReceivedIsZeroNotAnError() {
        assertEquals(0, SpeedCurve().average)
        assertEquals(0, SpeedCurve().best())
        assertNull(SpeedCurve().apply { (0..9).forEach { add(it * 1000L, 0) } }.rampUp())
    }

    @Test fun aTotalThatGoesDownIsLeftOut() {
        val c = SpeedCurve().apply { listOf(0L to 0L, 1000L to 500L, 2000L to 100L, 2500L to 700L).forEach { (ms, b) -> add(ms, b) } }
        assertEquals(700, c.bytes)
    }
}
