package fr.lillite.partage.player

import androidx.annotation.OptIn
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.upstream.DefaultAllocator
import fr.lillite.partage.core.media.NextUp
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
    /**
     * LG-31: the media id of the one file that may load ahead (null: none): the current one leaves it
     * a share, once well ahead itself. Media3 offers whatever follows the file being *loaded*: at the
     * end of an episode that is the one after the next, whose parts nobody has checked.
     */
    @Volatile var allowed: String? = null

    /** LG-28: a finger moves through the file: only what the picture needs is read, not what follows it. */
    @Volatile var scrubbing = false

    private val period = Timeline.Period()
    private val window = Timeline.Window()

    /** How far ahead the current file was at its last check (playback thread). */
    private var aheadUs = 0L

    /** LG-33: the memory lets a second file in (main thread). */
    fun roomForNext(): Boolean = NextUp.roomy(budget().toLong(), allowed != null)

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
        aheadUs = parameters.bufferedDurationUs
        val mine = if (allowed != null && aheadUs >= LEAD_US) budget - NextUp.share(budget.toLong()).toInt() else budget
        if (scrubbing && aheadUs >= SCRUB_US) return false
        return asked && (parameters.bufferedDurationUs < LOW_US || blocks.totalBytesAllocated < mine)
    }

    /** LG-31: the next file loads only behind a current one well ahead, and inside the same budget. */
    override fun shouldContinuePreloading(playerId: PlayerId, timeline: Timeline, mediaPeriodId: MediaPeriodId, bufferedDurationUs: Long): Boolean =
        allowed != null && allowed == mediaId(timeline, mediaPeriodId) && aheadUs >= LEAD_US && blocks.totalBytesAllocated < budget()

    private fun mediaId(t: Timeline, id: MediaPeriodId): String = t.getWindow(t.getPeriodByUid(id.periodUid, period).windowIndex, window).mediaItem.mediaId

    /** A buffer as full as the memory allows starts, even short of the seconds wanted: more will not come. */
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
        super.shouldStartPlayback(parameters) || (parameters.bufferedDurationUs >= LOW_US && blocks.totalBytesAllocated >= budget())

    private companion object {
        const val LOW_US = 500_000L
        const val SCRUB_US = 5_000_000L
        const val LEAD_US = NextUp.LEAD_IN_MEMORY_MS * 1_000
    }
}
