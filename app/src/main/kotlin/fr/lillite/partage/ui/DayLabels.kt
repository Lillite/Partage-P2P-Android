package fr.lillite.partage.ui

import java.util.Calendar

/**
 * PF-C16: the day headers of the Flux list (FX-11), each day's label worked out once per list. A
 * calendar and a date format made for each of thousands of items, at each redraw of the list, made
 * the Flux slow to open and stutter while transfers ran. The labels are the same as before:
 * [today] from midnight on, [yesterday] in the 24 hours before, [format] of the item's date otherwise.
 */
internal class DayLabels(
    now: Long,
    private val today: String,
    private val yesterday: String,
    private val format: (Long) -> String,
) {
    private val calendar = Calendar.getInstance()
    private val todayStart = startOfDay(now)
    private val yesterdayStart = todayStart - DAY_MS

    /** The calendar day of the last label given, from its midnight to the next one. */
    private var from = Long.MAX_VALUE
    private var until = Long.MIN_VALUE
    private var label = ""
    private val byDay = HashMap<Long, String>()

    /** How many dates were formatted (once per day met in the list). */
    var formatted = 0
        private set

    fun of(t: Long): String {
        if (t >= todayStart) return today
        if (t >= yesterdayStart) return yesterday
        if (t >= from && t < until) return label
        val start = startOfDay(t)
        calendar.timeInMillis = start
        calendar.add(Calendar.DAY_OF_MONTH, 1)
        from = start
        until = calendar.timeInMillis
        label = byDay.getOrPut(start) {
            formatted++
            format(t)
        }
        return label
    }

    private fun startOfDay(t: Long): Long = calendar.run {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
