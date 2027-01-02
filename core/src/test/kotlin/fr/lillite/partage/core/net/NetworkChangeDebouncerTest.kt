package fr.lillite.partage.core.net

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** CX-4 and CX-6: one recovery per network change, at once when Android validates the network. */
@OptIn(ExperimentalCoroutinesApi::class)
class NetworkChangeDebouncerTest {
    private fun TestScope.debouncer(runs: MutableList<Long>) =
        NetworkChangeDebouncer(backgroundScope, now = { testScheduler.currentTime }) { runs += testScheduler.currentTime }

    @Test fun fallbackAfterTwoSeconds() = runTest {
        val runs = mutableListOf<Long>()
        val d = debouncer(runs)
        d.onAddressesChanged()
        advanceTimeBy(1_999)
        runCurrent()
        assertEquals(emptyList<Long>(), runs)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(2_000L), runs)
    }

    @Test fun validatedNetworkRunsAtOnce() = runTest {
        val runs = mutableListOf<Long>()
        val d = debouncer(runs)
        d.onAddressesChanged()
        advanceTimeBy(300)
        runCurrent()
        d.onValidated()
        runCurrent()
        assertEquals(listOf(300L), runs)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, runs.size) // the 2 s fallback does not run a second time
        println("Mesure CX-4 : reprise 300 ms après le changement au lieu de 2 000 ms")
    }

    @Test fun validatedWithoutChangeDoesNothing() = runTest {
        val runs = mutableListOf<Long>()
        val d = debouncer(runs)
        d.onValidated()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(emptyList<Long>(), runs)
    }

    @Test fun aBurstGivesOneRecovery() = runTest {
        val runs = mutableListOf<Long>()
        val d = debouncer(runs)
        repeat(5) { d.onAddressesChanged(); advanceTimeBy(200) }
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, runs.size)
    }

    @Test fun aChangeRightAfterARecoveryWaitsForTheGap() = runTest {
        val runs = mutableListOf<Long>()
        val d = debouncer(runs)
        d.onAddressesChanged()
        d.onValidated()
        runCurrent()
        assertEquals(listOf(0L), runs)
        advanceTimeBy(500)
        d.onAddressesChanged()
        d.onValidated()
        runCurrent()
        // held: the second recovery comes 2 s after the first change's recovery at the earliest
        assertEquals(1, runs.size)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, runs.size)
        assertEquals(true, runs[1] - runs[0] >= 2_000)
    }

    /** Review of lot 1: a change that comes while the recovery runs gets its own recovery. */
    @Test fun aChangeDuringTheRecoveryIsNotLost() = runTest {
        val runs = mutableListOf<Long>()
        val d = NetworkChangeDebouncer(backgroundScope, now = { testScheduler.currentTime }) {
            runs += testScheduler.currentTime
            kotlinx.coroutines.delay(3_000) // a slow recovery
        }
        d.onAddressesChanged()
        advanceTimeBy(2_500)
        runCurrent()
        assertEquals(1, runs.size)
        d.onAddressesChanged() // while the first recovery still runs
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(2, runs.size)
    }

    /** CX-67: the usual case, the network was validated before its addresses came. */
    @Test fun aNetworkAlreadyValidatedRunsAtOnce() = runTest {
        val runs = mutableListOf<Long>()
        val d = debouncer(runs)
        d.onValidated() // too early: nothing to do yet
        d.onAddressesChanged(validated = true)
        runCurrent()
        assertEquals(listOf(0L), runs)
        advanceTimeBy(500)
        d.onAddressesChanged(validated = true)
        runCurrent()
        assertEquals("the gap between two recoveries still holds", 1, runs.size)
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(listOf(0L, 2_000L), runs)
    }

    @Test fun validatedDuringTheWaitEndsIt() = runTest {
        val runs = mutableListOf<Long>()
        val d = debouncer(runs)
        d.onAddressesChanged()
        advanceTimeBy(400)
        runCurrent()
        d.onAddressesChanged(validated = true)
        runCurrent()
        assertEquals(listOf(400L), runs)
    }
}
