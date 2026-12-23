package fr.lillite.partage.core

/**
 * RS-81: how many events happened within the last hour, by minute: an event older than an hour
 * no longer counts. Safe from several threads; 60 numbers whatever the rate.
 */
class HourCounter {
    private val minutes = LongArray(MINUTES)
    private val stamps = LongArray(MINUTES) { -1 }

    @Synchronized
    fun add(n: Long = 1, at: Long = System.currentTimeMillis()) {
        val minute = at / MINUTE_MS
        val slot = (minute % MINUTES).toInt()
        if (stamps[slot] != minute) {
            stamps[slot] = minute
            minutes[slot] = 0
        }
        minutes[slot] += n
    }

    /** Events within the hour before [at] (the current minute included). */
    @Synchronized
    fun count(at: Long = System.currentTimeMillis()): Long {
        val now = at / MINUTE_MS
        var sum = 0L
        for (i in 0 until MINUTES) if (stamps[i] in (now - MINUTES + 1)..now) sum += minutes[i]
        return sum
    }

    private companion object {
        const val MINUTES = 60
        const val MINUTE_MS = 60_000L
    }
}
