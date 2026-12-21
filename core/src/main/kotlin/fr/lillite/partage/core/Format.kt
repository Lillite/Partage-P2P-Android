package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.util.Locale

/** Sizes, rates, counts and durations in the user's language (CF-62, LG-5); French by default. */
object Format {
    private val unitKeys = arrayOf("format.byte", "format.kilo", "format.mega", "format.giga", "format.tera")
    private val iecKeys = arrayOf("format.byte", "format.iec.kilo", "format.iec.mega", "format.iec.giga", "format.iec.tera")
    private val siKeys = arrayOf("format.byte", "format.si.kilo", "format.si.mega", "format.si.giga", "format.si.tera")
    private val bitKeys = arrayOf("format.bit", "format.bit.kilo", "format.bit.mega", "format.bit.giga", "format.bit.tera")

    private fun numbers(): Locale = Texts.numbers()

    /**
     * How sizes are written (LA-21, BU-164): [CLASSIC] is the app's historical writing (steps of
     * 1 024 named Ko, Mo…), the default; [IEC] gives the same values their exact names (Kio,
     * Mio…); [SI] counts in steps of 1 000 (ko, Mo…), as disk makers do.
     */
    enum class Units(private val labelKey: String) {
        CLASSIC("format.units.classic"), IEC("format.units.iec"), SI("format.units.si");

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)
    }

    /** Chosen in the settings; applies to the whole app. */
    @Volatile var sizeUnits: Units = Units.CLASSIC

    /** Rates in bits per second (kbit/s, Mbit/s, steps of 1 000, as line speeds are sold) instead of bytes. */
    @Volatile var bitRates: Boolean = false

    fun size(bytes: Long): String = size(bytes, sizeUnits)

    fun size(bytes: Long, style: Units): String {
        if (bytes < 0) return "?"
        val step = if (style == Units.SI) 1000.0 else 1024.0
        val keys = when (style) { Units.CLASSIC -> unitKeys; Units.IEC -> iecKeys; Units.SI -> siKeys }
        var v = bytes.toDouble()
        var i = 0
        while (v >= step && i < keys.lastIndex) { v /= step; i++ }
        return if (i == 0) "$bytes ${Texts.raw(keys[0])}" else String.format(numbers(), "%.1f %s", v, Texts.raw(keys[i]))
    }

    fun rate(bytesPerSecond: Long): String = if (bitRates) bits(bytesPerSecond) else size(bytesPerSecond) + "/s"

    /** [bytesPerSecond] written in bits per second, steps of 1 000. */
    fun bits(bytesPerSecond: Long): String {
        if (bytesPerSecond < 0) return "?"
        var v = bytesPerSecond.toDouble() * 8
        var i = 0
        while (v >= 1000 && i < bitKeys.lastIndex) { v /= 1000; i++ }
        return if (i == 0) "${v.toLong()} ${Texts.raw(bitKeys[0])}/s" else String.format(numbers(), "%.1f %s/s", v, Texts.raw(bitKeys[i]))
    }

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
