package fr.lillite.partage.core.media

/** LG-26 to LG-29: when the picture may follow the finger, as plain rules tested on the JVM. */
object Scrub {
    /** A hundredth of what the whole gesture covers: a long bar snaps to near pictures, a fine swipe stays exact. */
    private const val TOLERANCE_SHARE = 100
    private const val MAX_TOLERANCE_MS = 15_000L

    /** Kept before the end while the finger is down, so the file never ends under it. */
    private const val END_MARGIN_MS = 500L

    /** A move shorter than a frame shows nothing new. */
    private const val FRAME_MS = 40L

    /** How far from the place aimed at the picture shown may be, for a gesture covering [spanMs]. */
    fun tolerance(spanMs: Long): Long = (spanMs / TOLERANCE_SHARE).coerceIn(0, MAX_TOLERANCE_MS)

    /** What a full-width swipe covers in a file lasting [durationMs] (see [PlayerGestures.seekTarget]). */
    fun swipeSpan(durationMs: Long): Long =
        if (durationMs > 0) minOf(PlayerGestures.FULL_SWIPE_MS, durationMs) else PlayerGestures.FULL_SWIPE_MS

    /** The place shown while the finger is on [targetMs]. */
    fun shown(targetMs: Long, durationMs: Long): Long = targetMs.coerceIn(0, maxOf(0, durationMs - END_MARGIN_MS))

    /** True when going from [lastMs] (null: nothing shown yet) to [targetMs] is worth a new picture. */
    fun moved(lastMs: Long?, targetMs: Long): Boolean = lastMs == null || kotlin.math.abs(targetMs - lastMs) >= FRAME_MS

    /**
     * LG-28: the picture at [targetMs] can be shown without asking the network for anything:
     * a finished file always; a file still downloading ([stream]) when its slice and the one before
     * (where the key picture may be) are there, with what the local stream asks for ahead of each
     * read ([STREAM_AHEAD]). Slices not read yet count as missing.
     */
    fun ready(stream: Boolean, slices: BooleanArray, targetMs: Long, durationMs: Long, sizeBytes: Long): Boolean {
        if (!stream) return true
        if (slices.isEmpty() || durationMs <= 0 || sizeBytes <= 0) return false
        val at = (targetMs.coerceIn(0, durationMs) * slices.size / durationMs).toInt().coerceAtMost(slices.size - 1)
        val ahead = (STREAM_AHEAD * slices.size / sizeBytes).toInt().coerceAtMost(slices.size) + 1
        return (maxOf(0, at - 1)..minOf(slices.size - 1, at + ahead)).all { slices[it] }
    }

    /** What the local stream asks of the torrent ahead of each read (StreamServer). */
    private const val STREAM_AHEAD = 32L * 1024 * 1024
}
