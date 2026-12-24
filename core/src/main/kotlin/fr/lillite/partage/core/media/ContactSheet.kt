package fr.lillite.partage.core.media

/**
 * LG-9: a contact sheet: [count] frames spread over the film (never the black first and last
 * seconds), laid out in a grid as square as possible.
 */
object ContactSheet {
    const val MIN = 9
    const val MAX = 16

    /** The times, in ms, of [count] frames of a film lasting [durationMs]. */
    fun times(durationMs: Long, count: Int): List<Long> {
        val n = count.coerceIn(MIN, MAX)
        if (durationMs <= 0) return emptyList()
        // a margin of 1/(n+1) on each side: the frames sit in the middle of n equal slices
        return (1..n).map { i -> durationMs * i / (n + 1) }
    }

    /** Columns and rows for [count] frames: 9 → 3×3, 12 → 4×3, 16 → 4×4. */
    fun grid(count: Int): Pair<Int, Int> {
        val n = count.coerceIn(MIN, MAX)
        val cols = kotlin.math.ceil(kotlin.math.sqrt(n.toDouble())).toInt()
        val rows = (n + cols - 1) / cols
        return cols to rows
    }

    /** The name of the image saved: « Film - planche.jpg ». */
    fun fileName(film: String): String = film.substringBeforeLast('.').ifBlank { "film" } + " - planche.jpg"
}
