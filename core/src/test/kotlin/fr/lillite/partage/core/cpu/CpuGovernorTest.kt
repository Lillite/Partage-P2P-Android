package fr.lillite.partage.core.cpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PF-I1 to PF-I4: settings, heat, load and regulator of the processor limit. */
class CpuGovernorTest {
    private val s = 1_000_000_000L

    /** PF-I1: the default is automatic, nothing limited while the phone is cold. */
    @Test fun defaultIsAutomaticAndColdIsNeverLimited() {
        val d = CpuLimitSettings()
        assertEquals(CpuLimitMode.AUTO, d.mode)
        val g = CpuGovernor()
        // even a busy app is not limited while cold, in automatic mode
        val st = g.next(d, Heat(status = 0, headroom = 0.3f), load = 95.0, nanos = s)
        assertEquals(CpuStep.NONE, st.step)
        assertFalse(st.overlay.limited)
    }

    /** PF-I1: the target is held between 10 and 100 %. */
    @Test fun targetIsBounded() {
        assertEquals(10, CpuLimitSettings(targetPercent = 1).target)
        assertEquals(100, CpuLimitSettings(targetPercent = 250).target)
        assertEquals(30, CpuLimitSettings(targetPercent = 30).target)
    }

    /** PF-I2: each thermal status, the headroom and the battery temperature give a step. */
    @Test fun heatGivesTheStep() {
        assertEquals(CpuStep.NONE, Heat().step())
        assertEquals(CpuStep.NONE, Heat(status = 0).step())
        assertEquals(CpuStep.DISPLAY, Heat(status = 1).step())
        assertEquals(CpuStep.SEARCHES, Heat(status = 2).step())
        assertEquals(CpuStep.HASHING, Heat(status = 3).step())
        assertEquals(CpuStep.CONNECTIONS, Heat(status = 4).step())
        assertEquals(CpuStep.RATES, Heat(status = 5).step())
        assertEquals(CpuStep.RATES, Heat(status = 6).step())
        assertEquals(CpuStep.NONE, Heat(headroom = 0.5f).step())
        assertEquals(CpuStep.DISPLAY, Heat(headroom = 0.9f).step())
        assertEquals(CpuStep.HASHING, Heat(headroom = 1.2f).step())
        assertEquals(CpuStep.NONE, Heat(headroom = Float.NaN).step())
        // Android 9: the battery only
        assertEquals(CpuStep.NONE, Heat(batteryCelsius = 35f).step())
        assertEquals(CpuStep.SEARCHES, Heat(batteryCelsius = 43f).step())
        assertEquals(CpuStep.CONNECTIONS, Heat(batteryCelsius = 50f).step())
        // the strongest of the three wins
        assertEquals(CpuStep.HASHING, Heat(status = 1, headroom = 1.0f, batteryCelsius = 30f).step())
    }

    /** PF-I4: a headroom or a temperature hovering on a threshold does not swing the step every 5 s. */
    @Test fun heatOnAThresholdHoldsTheStep() {
        val up = Heat(headroom = 0.86f).step()
        assertEquals(CpuStep.DISPLAY, up)
        assertEquals(CpuStep.DISPLAY, Heat(headroom = 0.84f).step(up))
        assertEquals(CpuStep.DISPLAY, Heat(headroom = 0.81f).step(up))
        assertEquals(CpuStep.NONE, Heat(headroom = 0.79f).step(up))
        assertEquals(CpuStep.SEARCHES, Heat(batteryCelsius = 41.5f).step(CpuStep.SEARCHES))
        assertEquals(CpuStep.DISPLAY, Heat(batteryCelsius = 40.9f).step(CpuStep.SEARCHES))
        // with a headroom, the battery is not used (Android 11+ knows better)
        assertEquals(CpuStep.NONE, Heat(headroom = 0.5f, batteryCelsius = 46f).step())
        val g = CpuGovernor()
        val seq = listOf(0.86f, 0.84f, 0.86f, 0.83f, 0.85f, 0.84f).map { g.next(CpuLimitSettings(), Heat(headroom = it), null, s).step }
        assertEquals(List(6) { CpuStep.DISPLAY }, seq)
    }

    /** PF-I3: utime + stime read after the process name, even one with spaces and parentheses. */
    @Test fun procStatIsRead() {
        val line = "4242 (fr.lillite.partage (x) y) S 1 4242 0 0 -1 4194624 9000 0 3 0 1200 345 0 0 20 0 80 0 900 0 0"
        assertEquals(1545L, CpuLoad.cpuTicks(line))
        assertNull(CpuLoad.cpuTicks("illisible"))
        assertNull(CpuLoad.cpuTicks("1 (a) S 1 2"))
    }

    /** PF-I3: the load is the share of all cores: 2 s of processor in 1 s on 8 cores = 25 %. */
    @Test fun loadIsShareOfAllCores() {
        val l = CpuLoad(ticksPerSecond = 100, cores = 8)
        fun line(t: Long) = "1 (p) S 1 1 0 0 -1 0 0 0 0 0 $t 0 0 0 20 0 1 0 1 0 0"
        assertNull(l.sample(line(1000), 10 * s))
        assertEquals(25.0, l.sample(line(1200), 11 * s)!!, 0.001)
        assertEquals(0.0, l.sample(line(1200), 12 * s)!!, 0.001)
        assertEquals(100.0, l.sample(line(99_999), 13 * s)!!, 0.001) // never above 100 %
    }

    /** PF-I4: one step at a time, a dead band and a pause after each move: no swinging. */
    @Test fun regulatorDoesNotOscillate() {
        val r = CpuRegulator(holdSamples = 2)
        // load at the target: inside the dead band, nothing moves
        repeat(10) { assertEquals(CpuStep.NONE, r.next(30.0, 30)) }
        // too high: up one step, then waits before the next one
        assertEquals(CpuStep.DISPLAY, r.next(60.0, 30))
        assertEquals(CpuStep.DISPLAY, r.next(60.0, 30))
        assertEquals(CpuStep.SEARCHES, r.next(60.0, 30))
        // a load between 70 % and 110 % of the target holds the step
        repeat(10) { assertEquals(CpuStep.SEARCHES, r.next(25.0, 30)) }
        // well under: down one step at a time
        assertEquals(CpuStep.DISPLAY, r.next(5.0, 30))
        assertEquals(CpuStep.DISPLAY, r.next(5.0, 30))
        assertEquals(CpuStep.NONE, r.next(5.0, 30))
        assertEquals(CpuStep.NONE, r.next(5.0, 30))
        // never above the strongest step
        repeat(30) { r.next(100.0, 10) }
        assertEquals(CpuStep.RATES, r.step)
    }

    /** PF-I1: « toujours bridé » follows the chosen share even cold; « plafond » only when hot. */
    @Test fun modesUseTheRegulatorAsChosen() {
        val always = CpuGovernor()
        var st = CpuState()
        repeat(6) { st = always.next(CpuLimitSettings(CpuLimitMode.ALWAYS, 30), Heat(status = 0), 80.0, (it + 1) * s) }
        assertTrue(st.limited)
        assertFalse("bridé par le taux choisi, pas par la chaleur", st.becauseHot)

        val capped = CpuGovernor()
        repeat(6) { st = capped.next(CpuLimitSettings(CpuLimitMode.AUTO_CAPPED, 30), Heat(status = 0), 80.0, (it + 1) * s) }
        assertEquals("froid : pas de bridage", CpuStep.NONE, st.step)
        repeat(6) { st = capped.next(CpuLimitSettings(CpuLimitMode.AUTO_CAPPED, 30), Heat(status = 2), 80.0, (it + 7) * s) }
        assertTrue(st.limited)
        assertTrue(st.becauseHot)
        st = capped.next(CpuLimitSettings(CpuLimitMode.AUTO_CAPPED, 30), Heat(status = 0), 80.0, 20 * s)
        assertEquals("refroidi : tout revient d'un coup", CpuStep.NONE, st.step)

        val off = CpuGovernor()
        st = off.next(CpuLimitSettings(CpuLimitMode.OFF), Heat(status = 6), 100.0, s)
        assertEquals(CpuStep.NONE, st.step)
    }

    /** PF-I9: the time spent limited is counted. */
    @Test fun limitedTimeIsCounted() {
        val g = CpuGovernor()
        g.next(CpuLimitSettings(), Heat(status = 3), null, 1 * s)
        g.next(CpuLimitSettings(), Heat(status = 3), null, 4 * s)
        val st = g.next(CpuLimitSettings(), Heat(status = 0), null, 6 * s)
        assertEquals(5_000L, st.limitedMs)
        assertEquals(5_000L, g.next(CpuLimitSettings(), Heat(status = 0), null, 9 * s).limitedMs)
    }

    /** PF-I5, PF-I7: each step keeps the ones below, and nothing ever reaches zero. */
    @Test fun stepsAddUpAndNeverStopAnything() {
        assertEquals(CpuOverlay.NONE, CpuOverlay.of(CpuStep.NONE))
        val display = CpuOverlay.of(CpuStep.DISPLAY)
        assertEquals(3, display.refreshFactor)
        assertEquals(1.0, display.searchShare, 0.0)
        val rates = CpuOverlay.of(CpuStep.RATES)
        assertTrue(rates.hashingPaused)
        assertTrue(rates.searchShare < 1.0 && rates.connectShare < 1.0 && rates.rateShare < 1.0)
        assertTrue(rates.rateShare > 0.0 && rates.connectShare > 0.0)
        for (step in CpuStep.entries) {
            val o = CpuOverlay.of(step)
            assertTrue(scaled(1, o.connectShare) >= 1)
            assertTrue(scaled(200, o.searchShare) >= 1)
        }
        assertEquals(0, scaled(0, 0.25)) // 0 = « sans limite » stays as it is
        assertEquals(50, scaled(200, 0.25))
    }
}
