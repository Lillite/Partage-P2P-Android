package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-15 : un fil principal figé de 2,5 s à 4 s est vu (l'ancien veilleur le manquait). */
class FreezeWatchTest {
    /** A fake main thread busy over [busy] (start..end, ms), on a fake clock moved by sleep. */
    private fun watch(busy: LongRange, rounds: Int): Pair<Int, List<Long>> {
        var clock = 0L
        val queue = ArrayList<Runnable>()
        var freezes = 0
        val freed = ArrayList<Long>()
        fun pump() { if (clock !in busy) { queue.forEach { it.run() }; queue.clear() } }
        val w = FreezeWatch(
            post = { queue += it; pump() },
            now = { clock },
            sleep = { ms -> repeat((ms / 10).toInt()) { clock += 10; pump() } },
            onFreeze = { freezes++ },
            onFreed = { freed += it },
        )
        repeat(rounds) { w.round() }
        return freezes to freed
    }

    @Test fun aFreezeOfThreeSecondsIsReportedOnce() {
        // Starts right after an answer: the case the old 2 s loop missed.
        val (freezes, freed) = watch(510L..3_600L, rounds = 12)
        assertEquals(1, freezes)
        assertEquals(1, freed.size)
        assertTrue(freed.toString(), freed[0] in 2_000L..3_200L)
    }

    @Test fun aShortPauseIsNotAFreeze() {
        val (freezes, _) = watch(1_000L..2_200L, rounds = 12)
        assertEquals(0, freezes)
    }

    @Test fun nothingWhenTheThreadAnswers() {
        val (freezes, freed) = watch(LongRange.EMPTY, rounds = 20)
        assertEquals(0, freezes)
        assertTrue(freed.isEmpty())
    }
}
