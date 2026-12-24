package fr.lillite.partage.diag

/**
 * PF-G3: how long the transfer service held its CPU and Wi-Fi locks since the app started, shown in
 * the diagnostic. Only measured: the locks are taken and given back exactly as before (TransferService).
 */
object Locks {
    val cpu = HeldTime()
    val wifi = HeldTime()

    /** The diagnostic's line. */
    fun line(now: Long = HeldTime.now()): String =
        "Verrous depuis le lancement : processeur tenu ${cpu.describe(now)} · Wi-Fi tenu ${wifi.describe(now)}"
}

/** Time a lock was held; [held] is told each time the service looks at its lock. */
class HeldTime(private val clock: () -> Long = ::now) {
    private var since = -1L
    private var totalMs = 0L
    private var times = 0

    @Synchronized
    fun held(on: Boolean) {
        val t = clock()
        if (on && since < 0) {
            since = t
            times++
        } else if (!on && since >= 0) {
            totalMs += t - since
            since = -1L
        }
    }

    @Synchronized
    fun totalMs(now: Long = clock()): Long = totalMs + if (since >= 0) now - since else 0

    @Synchronized
    fun describe(now: Long = clock()): String {
        val held = if (since >= 0) ", tenu en ce moment depuis ${minutes(now - since)}" else ""
        return "${minutes(totalMs(now))} en $times fois$held"
    }

    companion object {
        /** Since boot, deep sleep included (Android's own clock for wake locks). */
        fun now(): Long = android.os.SystemClock.elapsedRealtime()

        fun minutes(ms: Long): String = when {
            ms < 60_000 -> "${ms / 1000} s"
            ms < 3_600_000 -> "${ms / 60_000} min"
            else -> "${ms / 3_600_000} h ${ms % 3_600_000 / 60_000} min"
        }
    }
}
