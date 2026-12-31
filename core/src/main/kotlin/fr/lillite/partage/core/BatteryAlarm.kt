package fr.lillite.partage.core

/** PN-22: the moments of a dying battery when everything is written: once at each step down, never while it charges. */
class BatteryAlarm {
    private var last = Int.MAX_VALUE

    /** True when [percent] just passed one of [STEPS] going down. */
    @Synchronized fun due(percent: Int, charging: Boolean): Boolean {
        if (charging || percent < 0) {
            last = Int.MAX_VALUE
            return false
        }
        val step = STEPS.firstOrNull { percent <= it } ?: Int.MAX_VALUE
        return (step < last).also { last = step }
    }

    companion object {
        /** From the lowest: phones turn themselves off anywhere from 3 % to 0. */
        val STEPS = listOf(1, 2, 3, 5)
    }
}
