package fr.lillite.partage.core.media

/** LG-31 to LG-33: when the file that follows is prepared, and which parts of it. */
object NextUp {
    private const val MIB = 1024L * 1024

    /** What is loaded in memory of the next file, and what the file playing must have ahead first. */
    const val LOAD_MS = 10_000L
    const val LEAD_IN_MEMORY_MS = 30_000L

    /** A file still downloading: this much of it already there after the position, or all of the rest. */
    const val LEAD_ON_DISK_MS = 300_000L

    private const val HEAD = 8 * MIB
    private const val TAIL = 2 * MIB
    private const val AT_RESUME = 8 * MIB

    /** Memory the player must be allowed ([PlayerMemory.budget]) to start preparing, and to keep what is prepared. */
    private const val ROOM_TO_START = 40 * MIB
    private const val ROOM_TO_KEEP = 28 * MIB
    private const val MAX_SHARE = 16 * MIB

    /** LG-33: the memory allows a second file; [on] = it is being prepared (a lower bar, so it does not flicker). */
    fun roomy(budget: Long, on: Boolean): Boolean = budget >= if (on) ROOM_TO_KEEP else ROOM_TO_START

    /** The part of [budget] the file playing leaves to the next one. */
    fun share(budget: Long): Long = minOf(MAX_SHARE, budget / 4)

    /** LG-32: the file playing, seen as [slices], can spare the network for the next one. */
    fun spare(slices: BooleanArray, positionMs: Long, durationMs: Long): Boolean {
        if (slices.isEmpty() || durationMs <= 0) return false
        val first = (positionMs.coerceIn(0, durationMs) * slices.size / durationMs).toInt().coerceAtMost(slices.size - 1)
        val missing = (first until slices.size).firstOrNull { !slices[it] } ?: return true
        return missing * durationMs / slices.size - positionMs >= LEAD_ON_DISK_MS
    }

    /**
     * LG-32: the pieces of the next file to ask for, the most useful first: its start, its end (the
     * index of many MKV and MP4 files), then the place it resumes at ([resumeShare], 0 to 1).
     */
    fun pieces(offset: Long, size: Long, pieceLength: Int, resumeShare: Double = 0.0): List<Int> {
        if (size <= 0 || pieceLength <= 0) return emptyList()
        fun span(from: Long, length: Long): IntRange {
            val a = from.coerceIn(0, size - 1)
            val b = (a + length - 1).coerceIn(a, size - 1)
            return ((offset + a) / pieceLength).toInt()..((offset + b) / pieceLength).toInt()
        }
        val resume = if (resumeShare > 0) span((size * resumeShare.coerceAtMost(1.0)).toLong(), AT_RESUME) else IntRange.EMPTY
        return (span(0, HEAD) + span(size - TAIL, TAIL) + resume).distinct()
    }
}
