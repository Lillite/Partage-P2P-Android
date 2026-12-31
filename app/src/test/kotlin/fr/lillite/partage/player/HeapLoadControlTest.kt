package fr.lillite.partage.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.upstream.Allocation
import androidx.media3.exoplayer.upstream.DefaultAllocator
import fr.lillite.partage.core.media.PlayerMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LG-24: the loading follows the free heap (cahier LG). */
@OptIn(UnstableApi::class)
class HeapLoadControlTest {
    private val blocks = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
    private var free = 200 * MIB
    private val control = HeapLoadControl(blocks, 50_000, 120_000, 1_000, 2_000, room = { free }, maxHeap = 256 * MIB)
        .also { it.onPrepared(PlayerId.UNSET) }
    private val film = SinglePeriodTimeline(C.TIME_UNSET, true, false, false, null, MediaItem.EMPTY)
    private val held = ArrayList<Allocation>()

    private fun load(mib: Long) = repeat((mib * MIB / C.DEFAULT_BUFFER_SEGMENT_SIZE).toInt()) { held += blocks.allocate() }

    private fun state(aheadMs: Long) = LoadControl.Parameters(
        PlayerId.UNSET, film, MediaPeriodId(film.getUidOfPeriod(0)), 0, aheadMs * 1_000, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET,
    )

    @Test fun aFreeHeapKeepsTheWholeBuffer() {
        load(60)
        assertTrue(control.shouldContinueLoading(state(5_000)))
    }

    @Test fun aFullHeapPausesTheLoadingThenItGoesOn() {
        load(20)
        free = 10 * MIB
        assertFalse(control.shouldContinueLoading(state(5_000)))
        assertTrue("playback would stop for good", control.shouldContinueLoading(state(100)))
        free = 200 * MIB
        assertTrue(control.shouldContinueLoading(state(5_000)))
    }

    @Test fun aBufferTheHeapCannotGrowStartsPlaying() {
        load(20)
        assertFalse(control.shouldStartPlayback(state(600)))
        free = 10 * MIB
        assertTrue(control.shouldStartPlayback(state(600)))
    }

    @Test fun playedBlocksGoBackToAFullHeap() {
        load(40)
        free = 0
        control.shouldContinueLoading(state(5_000))
        held.forEach { blocks.release(it) }
        control.shouldContinueLoading(state(5_000))
        assertEquals(PlayerMemory.FLOOR, blocks.unusedBytesAllocated.toLong())
    }

    private fun mayPrepare(id: String = "suivant"): Boolean {
        val t = SinglePeriodTimeline(C.TIME_UNSET, true, false, false, null, MediaItem.Builder().setMediaId(id).build())
        return control.shouldContinuePreloading(PlayerId.UNSET, t, MediaPeriodId(t.getUidOfPeriod(0)), 0)
    }

    @Test fun aMovingFingerReadsLittleAhead() {
        control.scrubbing = true
        assertTrue(control.shouldContinueLoading(state(4_000)))
        assertFalse(control.shouldContinueLoading(state(5_000)))
        control.scrubbing = false
        assertTrue(control.shouldContinueLoading(state(5_000)))
    }

    @Test fun theFileAfterTheNextNeverLoads() {
        // the current file all in memory, Media3 loads the next one itself and offers the third
        control.allowed = "suivant"
        control.shouldContinueLoading(state(60_000))
        assertTrue(mayPrepare())
        assertFalse(mayPrepare("troisième"))
    }

    @Test fun theNextFileLoadsOnlyBehindACurrentOneWellAhead() {
        control.shouldContinueLoading(state(40_000))
        assertFalse("not asked", mayPrepare())
        control.allowed = "suivant"
        assertTrue(mayPrepare())
        control.shouldContinueLoading(state(20_000))
        assertFalse("the current file is short", mayPrepare())
    }

    @Test fun theCurrentFileLeavesAShareToTheNextOne() {
        control.allowed = "suivant"
        load(50)
        // 64 MiB in all: 48 for the current file once 30 s ahead, the rest for the next one
        assertFalse(control.shouldContinueLoading(state(40_000)))
        assertTrue(mayPrepare())
        assertTrue("short, it takes everything again", control.shouldContinueLoading(state(20_000)))
        control.shouldContinueLoading(state(40_000))
        load(14)
        assertFalse("never past the budget", mayPrepare())
    }

    @Test fun aFullHeapGivesTheNextFileUp() {
        assertTrue(control.roomForNext())
        control.allowed = "suivant"
        free = 30 * MIB
        assertFalse(control.roomForNext())
        free = 65 * MIB
        assertTrue("kept", control.roomForNext())
        control.allowed = null
        assertFalse("not started again", control.roomForNext())
    }

    private companion object {
        const val MIB = 1024L * 1024
    }
}
