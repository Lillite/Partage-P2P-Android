package fr.lillite.partage.core

import kotlinx.serialization.Serializable

/**
 * PN-10: a periodic job by the phone's clock. When the clock goes back (a wrong date corrected, a
 * battery run flat), the last time is suddenly in the future: the job used to wait until that date,
 * for days or years. Such a date counts as passed; a few seconds ahead (the network's time) does not.
 */
object Due {
    private const val TOLERANCE_MS = 60_000L

    /** [last] is later than [now]: written before the clock went back. */
    fun fromTheFuture(last: Long, now: Long): Boolean = last - now > TOLERANCE_MS

    /** [every] ms have passed since [last], or [last] means nothing any more. */
    fun passed(last: Long, every: Long, now: Long = System.currentTimeMillis()): Boolean = now - last >= every || fromTheFuture(last, now)
}

/**
 * PN-10: the time since the phone started, which no change of date moves: what decides that a site is
 * not asked too soon. The app gives Android's own ([source]), which also counts the phone's sleep.
 */
object Elapsed {
    private const val NANOS_PER_MS = 1_000_000L

    @Volatile var source: () -> Long = { System.nanoTime() / NANOS_PER_MS }

    /** This start of the phone: [source] of two runs of the app compares only inside one. The app gives Android's own. */
    @Volatile var boot: String = java.util.UUID.randomUUID().toString()

    /** That time when the clock says, or will say, [now] (as long as nobody changes the date). */
    fun at(now: Long): Long = source() + (now - System.currentTimeMillis())
}

/**
 * PN-10: when something was asked, kept on disk: by the phone's clock, and by [Elapsed] with the
 * start of the phone it counts from.
 */
@Serializable
data class Moment(val clock: Long, val elapsed: Long = 0, val boot: String = "") {
    /**
     * Ms since then. Inside one start of the phone the date does not count, a restart of the app
     * changes nothing to it. After another one, the clock; null when it says « in the future »: it went back.
     */
    fun age(now: Long, elapsedNow: Long): Long? =
        if (boot == Elapsed.boot && elapsedNow >= elapsed) elapsedNow - elapsed else (now - clock).takeUnless { Due.fromTheFuture(clock, now) }?.coerceAtLeast(0)

    companion object {
        fun now() = Moment(System.currentTimeMillis(), Elapsed.source(), Elapsed.boot)
    }
}
