package fr.lillite.partage.core

import java.util.concurrent.TimeUnit

/** How the app starts after what happened to its last runs. */
enum class StartMode {
    /** As usual, also after one isolated crash: every transfer goes on by itself (PN-20). */
    NORMAL,

    /** A second crash close to the first: the torrents come back paused. */
    CAREFUL,

    /** PN-21: a third one in a row: nothing starts, a plain page gives the log, a backup and the report. */
    RESCUE,

    /** Chosen on that page: the app opens, its networks wait for the user. */
    OFFLINE,
}

/**
 * PN-20, PN-21: the crashes in a row, kept between runs. A run that lasts [STABLE_MS] ends the row, and
 * so do a day without a crash and a new version of the app (it may well be the cure).
 */
data class CrashStreak(val count: Int = 0, val at: Long = 0, val version: Long = 0) {
    /** The row and the way to start, [failures] runs having ended badly since the last start; [asked] on the rescue page. */
    fun next(failures: Int, now: Long, version: Long, asked: StartMode? = null): Pair<CrashStreak, StartMode> {
        // a clock that went back tells nothing: the row goes on
        val over = version != this.version || now - at >= FORGOTTEN_MS
        val n = (if (over) 0 else count) + failures
        val state = CrashStreak(n, if (failures > 0 || over) now else at, version)
        return when {
            // one more crash after this start, and the page is back
            failures == 0 && asked != null -> state.copy(count = LIMIT - 1, at = now) to asked

            n >= LIMIT -> state to StartMode.RESCUE

            n >= 2 && failures > 0 -> state to StartMode.CAREFUL

            else -> state to StartMode.NORMAL
        }
    }

    companion object {
        const val LIMIT = 3
        val STABLE_MS = TimeUnit.MINUTES.toMillis(10)
        val FORGOTTEN_MS = TimeUnit.DAYS.toMillis(1)
    }
}
