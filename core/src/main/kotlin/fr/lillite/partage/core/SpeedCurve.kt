package fr.lillite.partage.core

/** OPT-20: the bytes received at each moment of a speed trial, and what they say of the speed. */
class SpeedCurve {
    private class Point(val ms: Long, val bytes: Long)

    private val points = ArrayList<Point>()

    /** [bytes] received in all, [ms] after the start; a total that goes down (engine restarted) is left out. */
    @Synchronized
    fun add(ms: Long, bytes: Long) {
        val last = points.lastOrNull()
        if (last == null || (ms > last.ms && bytes >= last.bytes)) points += Point(ms, bytes)
    }

    val bytes: Long @Synchronized get() = if (points.isEmpty()) 0 else points.last().bytes - points.first().bytes

    val millis: Long @Synchronized get() = if (points.isEmpty()) 0 else points.last().ms - points.first().ms

    /** Over the whole trial, start included. */
    val average: Long get() = rate(bytes, millis)

    /** The best speed held for [windowMs] in a row; the average when the trial was shorter than that. */
    @Synchronized
    fun best(windowMs: Long = WINDOW_MS): Long = windows(windowMs).maxOfOrNull { it.second } ?: average

    /** Milliseconds from the start to the beginning of the first [windowMs] at 90 % of the best speed; null when nothing came. */
    @Synchronized
    fun rampUp(windowMs: Long = WINDOW_MS): Long? {
        val best = best(windowMs)
        if (best <= 0) return null
        return windows(windowMs).firstOrNull { it.second >= best * NEARLY }?.first
    }

    /** Beginning of each window, counted from the start, and its speed. */
    private fun windows(windowMs: Long): List<Pair<Long, Long>> {
        val first = points.firstOrNull() ?: return emptyList()
        var from = 0
        return points.indices.mapNotNull { to ->
            while (from + 1 < to && points[to].ms - points[from + 1].ms >= windowMs) from++
            val span = points[to].ms - points[from].ms
            if (span < windowMs) null else points[from].ms - first.ms to rate(points[to].bytes - points[from].bytes, span)
        }
    }

    companion object {
        const val WINDOW_MS = 5_000L
        private const val NEARLY = 0.9

        fun rate(bytes: Long, ms: Long): Long = if (ms <= 0) 0 else (bytes * 1000.0 / ms).toLong()
    }
}
