package fr.lillite.partage.core

import java.util.Locale

object Format {
    private val units = arrayOf("o", "Ko", "Mo", "Go", "To")
    private val iec = arrayOf("o", "Kio", "Mio", "Gio", "Tio")
    private val si = arrayOf("o", "ko", "Mo", "Go", "To")
    private val bitUnits = arrayOf("bit", "kbit", "Mbit", "Gbit", "Tbit")

    /**
     * How sizes are written (LA-21, BU-164): [CLASSIC] is the app's historical writing (steps of
     * 1 024 named Ko, Mo…), the default; [IEC] gives the same values their exact names (Kio,
     * Mio…); [SI] counts in steps of 1 000 (ko, Mo…), as disk makers do.
     */
    enum class Units(val label: String) { CLASSIC("Ko, Mo (1 024, habituel)"), IEC("Kio, Mio (1 024, noms exacts)"), SI("ko, Mo (1 000)") }

    /** Chosen in the settings; applies to the whole app. */
    @Volatile var sizeUnits: Units = Units.CLASSIC

    /** Rates in bits per second (kbit/s, Mbit/s, steps of 1 000, as line speeds are sold) instead of bytes. */
    @Volatile var bitRates: Boolean = false

    fun size(bytes: Long): String = size(bytes, sizeUnits)

    fun size(bytes: Long, style: Units): String {
        if (bytes < 0) return "?"
        val step = if (style == Units.SI) 1000.0 else 1024.0
        val names = when (style) { Units.CLASSIC -> units; Units.IEC -> iec; Units.SI -> si }
        var v = bytes.toDouble()
        var i = 0
        while (v >= step && i < names.lastIndex) { v /= step; i++ }
        return if (i == 0) "$bytes o" else String.format(Locale.FRANCE, "%.1f %s", v, names[i])
    }

    fun rate(bytesPerSecond: Long): String = if (bitRates) bits(bytesPerSecond) else size(bytesPerSecond) + "/s"

    /** [bytesPerSecond] written in bits per second, steps of 1 000. */
    fun bits(bytesPerSecond: Long): String {
        if (bytesPerSecond < 0) return "?"
        var v = bytesPerSecond.toDouble() * 8
        var i = 0
        while (v >= 1000 && i < bitUnits.lastIndex) { v /= 1000; i++ }
        return if (i == 0) "${v.toLong()} bit/s" else String.format(Locale.FRANCE, "%.1f %s/s", v, bitUnits[i])
    }

    /** A count with French digit grouping (narrow no-break space): 12 345 678. */
    fun count(n: Long): String = String.format(Locale.FRANCE, "%,d", n).replace('\u00A0', '\u202F').replace(' ', '\u202F')

    fun eta(seconds: Long?): String {
        if (seconds == null || seconds < 0) return "∞"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h >= 48 -> "${h / 24} j"
            h > 0 -> "${h} h ${m} min"
            m > 0 -> "${m} min ${s} s"
            else -> "${s} s"
        }
    }
}
