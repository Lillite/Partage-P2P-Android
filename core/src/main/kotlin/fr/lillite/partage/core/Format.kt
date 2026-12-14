package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.util.Locale

/** Sizes, rates, counts and durations in the user's language (CF-62, LG-5); French by default. */
object Format {
    private val unitKeys = arrayOf("format.byte", "format.kilo", "format.mega", "format.giga", "format.tera")

    private fun numbers(): Locale = Texts.numbers()

    fun size(bytes: Long): String {
        if (bytes < 0) return "?"
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < unitKeys.lastIndex) { v /= 1024; i++ }
        return if (i == 0) "$bytes ${Texts.raw(unitKeys[0])}" else String.format(numbers(), "%.1f %s", v, Texts.raw(unitKeys[i]))
    }

    fun rate(bytesPerSecond: Long): String = size(bytesPerSecond) + "/s"

    /** A count with the language's digit grouping; in French a narrow no-break space: 12 345 678. */
    fun count(n: Long): String {
        val s = String.format(numbers(), "%,d", n)
        return if (Texts.language == Texts.BASE) s.replace('\u00A0', '\u202F').replace(' ', '\u202F') else s
    }

    fun eta(seconds: Long?): String {
        if (seconds == null || seconds < 0) return "∞"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h >= 48 -> Texts.raw("format.days").replace("{0}", (h / 24).toString())
            h > 0 -> Texts.raw("format.hoursMinutes").replace("{0}", h.toString()).replace("{1}", m.toString())
            m > 0 -> Texts.raw("format.minutesSeconds").replace("{0}", m.toString()).replace("{1}", s.toString())
            else -> Texts.raw("format.seconds").replace("{0}", s.toString())
        }
    }
}
