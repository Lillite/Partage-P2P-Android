package fr.lillite.partage.core.media

/**
 * LG-6: what a gesture on the picture does, as plain arithmetic so the rules are tested on the JVM.
 * The left half drives the brightness, the right half the volume; a horizontal swipe seeks; a
 * double tap jumps back on the left third, forward on the right third, plays or pauses in between.
 */
object PlayerGestures {
    enum class Axis { NONE, SEEK, BRIGHTNESS, VOLUME }

    enum class Tap { BACK, TOGGLE, FORWARD }

    /** Pixels a finger travels before a swipe is read as one (below that it is a tap). */
    const val SLOP_DP = 16f

    /** A full-width swipe seeks this much, or the whole file when shorter. */
    const val FULL_SWIPE_MS = 120_000L

    /** The axis a swipe from [startX] (0 to [width]) moving by ([dx], [dy]) follows. */
    fun axis(startX: Float, width: Float, dx: Float, dy: Float, slopPx: Float): Axis {
        if (kotlin.math.abs(dx) < slopPx && kotlin.math.abs(dy) < slopPx) return Axis.NONE
        if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) return Axis.SEEK
        return if (startX < width / 2) Axis.BRIGHTNESS else Axis.VOLUME
    }

    /** The position a horizontal swipe of [dx] pixels over [width] leads to, inside the file. */
    fun seekTarget(startMs: Long, durationMs: Long, dx: Float, width: Float): Long {
        if (width <= 0f) return startMs
        val span = if (durationMs > 0) minOf(FULL_SWIPE_MS, durationMs) else FULL_SWIPE_MS
        val target = startMs + (dx / width * span).toLong()
        return if (durationMs > 0) target.coerceIn(0, durationMs) else target.coerceAtLeast(0)
    }

    /** A level (volume or brightness, 0 to 1) after a vertical swipe of [dy] pixels (up is negative) over [height]. */
    fun level(start: Float, dy: Float, height: Float): Float {
        if (height <= 0f) return start
        return (start - dy / height).coerceIn(0f, 1f)
    }

    fun tap(x: Float, width: Float): Tap = when {
        x < width / 3 -> Tap.BACK
        x > width * 2 / 3 -> Tap.FORWARD
        else -> Tap.TOGGLE
    }

    /** Zoom after a pinch, kept between 1× and 4×. */
    fun zoom(current: Float, pinch: Float): Float = (current * pinch).coerceIn(1f, MAX_ZOOM)

    const val MAX_ZOOM = 4f

    /** A seek of [deltaMs] shown as « +10 s » / « −1 min 05 s ». */
    fun delta(deltaMs: Long): String {
        val sign = if (deltaMs < 0) "−" else "+"
        val s = kotlin.math.abs(deltaMs) / 1000
        return if (s < 60) "$sign$s s" else "$sign${s / 60} min %02d s".format(s % 60)
    }

    /** A position as « 1:02:03 » or « 2:03 ». */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0)) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
