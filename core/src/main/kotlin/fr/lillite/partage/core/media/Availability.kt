package fr.lillite.partage.core.media

/**
 * LG-2: what part of a file still downloading is already there, as [buckets] slices for the
 * player's progress bar. A slice is there when every piece it touches is.
 */
object Availability {
    fun buckets(offset: Long, size: Long, pieceLength: Int, buckets: Int, have: (Int) -> Boolean): BooleanArray {
        if (size <= 0 || pieceLength <= 0 || buckets <= 0) return BooleanArray(0)
        val n = buckets.coerceAtMost(maxOf(1L, size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val known = HashMap<Int, Boolean>()
        return BooleanArray(n) { b ->
            val start = offset + size * b / n
            val end = offset + size * (b + 1) / n - 1
            val first = (start / pieceLength).toInt()
            val last = (maxOf(start, end) / pieceLength).toInt()
            (first..last).all { p -> known.getOrPut(p) { have(p) } }
        }
    }

    /** The share already there, 0 to 1. */
    fun share(slices: BooleanArray): Float = if (slices.isEmpty()) 0f else slices.count { it }.toFloat() / slices.size

    /** True when the slice holding [positionMs] of a file lasting [durationMs] is there. */
    fun at(slices: BooleanArray, positionMs: Long, durationMs: Long): Boolean {
        if (slices.isEmpty() || durationMs <= 0) return true
        val i = (positionMs.coerceIn(0, durationMs) * slices.size / durationMs).toInt().coerceAtMost(slices.size - 1)
        return slices[i]
    }
}
