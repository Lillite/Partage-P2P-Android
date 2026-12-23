package fr.lillite.partage.core.cpu

import org.junit.Assert.assertEquals
import org.junit.Test

/** PF-I5: the temporary rate cap of the strongest step. */
class CpuRateLimitTest {
    @Test fun noRateStepNoCap() {
        assertEquals(0L, cpuRateCap(10_000_000, 1.0))
    }

    @Test fun shareOfTheMeasuredRate() {
        assertEquals(6_000_000L, cpuRateCap(10_000_000, 0.6))
    }

    @Test fun neverUnderTheFloor() {
        assertEquals(CPU_RATE_FLOOR, cpuRateCap(1_000, 0.6))
    }

    /** Nothing moved when the step began: no cap rather than 64 KiB/s for the whole step. */
    @Test fun nothingMeasuredNoCap() {
        assertEquals(0L, cpuRateCap(0, 0.6))
    }

    @Test fun neverAboveTheUserLimit() {
        assertEquals(0L, underCap(0, 0))
        assertEquals(500L, underCap(500, 0))
        assertEquals(300L, underCap(0, 300))
        assertEquals(300L, underCap(500, 300))
        assertEquals(200L, underCap(200, 300))
    }
}
