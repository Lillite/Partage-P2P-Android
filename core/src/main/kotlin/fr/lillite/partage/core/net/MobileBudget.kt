package fr.lillite.partage.core.net

import java.time.LocalDate

/**
 * P4: the mobile data the second network used, by day and by month, and the limits on it. Pure:
 * [today] and the storage come from outside. A day or a month is the phone's own calendar.
 */
class MobileBudget(saved: State = State(), private val today: () -> LocalDate = LocalDate::now) {
    /** [day] and [month] as « 2026-12-31 » and « 2026-12 »; empty: never used. */
    data class State(val day: String = "", val dayBytes: Long = 0, val month: String = "", val monthBytes: Long = 0) {
        override fun toString(): String = "$day $dayBytes $month $monthBytes"

        companion object {
            /** What [toString] wrote; anything else counts as nothing used. */
            fun of(text: String): State {
                val p = text.split(' ')
                if (p.size != 4) return State()
                return State(p[0], p[1].toLongOrNull()?.coerceAtLeast(0) ?: return State(), p[2], p[3].toLongOrNull()?.coerceAtLeast(0) ?: return State())
            }
        }
    }

    private var state = saved

    /** The counts as of today: a new day or a new month starts at zero. */
    @Synchronized fun now(): State {
        val d = today().toString()
        val m = d.substringBeforeLast('-')
        if (state.day != d) state = state.copy(day = d, dayBytes = 0)
        if (state.month != m) state = state.copy(month = m, monthBytes = 0)
        return state
    }

    @Synchronized fun add(bytes: Long): State {
        val s = now()
        if (bytes <= 0) return s
        state = s.copy(dayBytes = s.dayBytes + bytes, monthBytes = s.monthBytes + bytes)
        return state
    }

    /** Limits in megabytes (10^6 bytes, as operators count); 0: no limit. */
    fun dayFull(limitMo: Int): Boolean = limitMo > 0 && now().dayBytes >= limitMo * MO

    fun monthFull(limitMo: Int): Boolean = limitMo > 0 && now().monthBytes >= limitMo * MO

    companion object {
        const val MO = 1_000_000L
    }
}

/** E6: one notification per limit reached: again only another day (or month), or for a limit raised and reached again. */
class LimitNotices(private var told: Set<String> = emptySet()) {
    /** True once for this [hold] in the current day or month with this limit; [told] is what to save. */
    fun shouldTell(hold: SecondPathHold?, now: MobileBudget.State, dayLimitMo: Int, monthLimitMo: Int): Boolean {
        val key = when (hold) {
            SecondPathHold.DAY_LIMIT -> "${now.day}:$dayLimitMo"
            SecondPathHold.MONTH_LIMIT -> "${now.month}:$monthLimitMo"
            else -> return false
        }
        if (key in told) return false
        told = told.filterTo(HashSet()) { it.startsWith(now.month) } + key
        return true
    }

    fun saved(): Set<String> = told
}
