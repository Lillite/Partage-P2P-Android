package fr.lillite.partage.core.cpu

import org.junit.Assert.assertEquals
import org.junit.Test

/** PF-I5: the temporary rate limit of the strongest step. */
class CpuRateLimitTest {
    @Test fun noRateStepKeepsTheUserLimit() {
        assertEquals(0L, cpuRateLimit(0, 10_000_000, 1.0))
        assertEquals(500_000L, cpuRateLimit(500_000, 10_000_000, 1.0))
    }

    @Test fun shareOfTheMeasuredRateNeverAboveTheUserLimit() {
        assertEquals(6_000_000L, cpuRateLimit(0, 10_000_000, 0.6))
        assertEquals(2_000_000L, cpuRateLimit(2_000_000, 10_000_000, 0.6))
    }

    @Test fun neverUnderTheFloor() {
        assertEquals(CPU_RATE_FLOOR, cpuRateLimit(0, 0, 0.6))
        assertEquals(CPU_RATE_FLOOR, cpuRateLimit(0, 1_000, 0.6))
    }
}
