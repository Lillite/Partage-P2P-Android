package fr.lillite.partage.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import fr.lillite.partage.core.media.PlayerMemory

/**
 * LG-10: Media3's own buffering rules, under a size that follows the free heap ([PlayerMemory]): the
 * loading pauses while the rest of the app needs the room, and goes on when it is free again. What is
 * already loaded plays on.
 */
@OptIn(UnstableApi::class)
internal class HeapLoadControl(
    private val blocks: DefaultAllocator,
    minBufferMs: Int,
    maxBufferMs: Int,
    startMs: Int,
    rebufferMs: Int,
    private val room: () -> Long = { PlayerMemory.free() },
    private val maxHeap: Long = Runtime.getRuntime().maxMemory(),
) : DefaultLoadControl(
    blocks, minBufferMs, minBufferMs, maxBufferMs, maxBufferMs, startMs, startMs, rebufferMs, rebufferMs,
    PlayerMemory.cap(maxHeap).toInt(), false, false, 0, false,
) {
    private fun budget(): Int = PlayerMemory.budget(
        held = blocks.totalBytesAllocated.toLong() + blocks.unusedBytesAllocated,
        free = room(),
        maxHeap = maxHeap,
    ).toInt()

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val asked = super.shouldContinueLoading(parameters)
        val budget = budget()
        // the blocks already played are kept for reuse up to this size, the others go back to the heap
        blocks.setTargetBufferSize(budget)
        // the allocator only lets go by itself when that size falls, not when blocks are played
        blocks.trim()
        // under half a second ahead playback would stop: only Media3's own limit holds then
        return asked && (parameters.bufferedDurationUs < LOW_US || blocks.totalBytesAllocated < budget)
    }

    /** A buffer as full as the memory allows starts, even short of the seconds wanted: more will not come. */
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
        super.shouldStartPlayback(parameters) || (parameters.bufferedDurationUs >= LOW_US && blocks.totalBytesAllocated >= budget())

    private companion object {
        const val LOW_US = 500_000L
    }
}
