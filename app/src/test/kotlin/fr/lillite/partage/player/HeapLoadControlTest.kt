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

    private companion object {
        const val MIB = 1024L * 1024
    }
}
