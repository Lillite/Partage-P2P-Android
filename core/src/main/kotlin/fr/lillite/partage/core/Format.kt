package fr.lillite.partage.core

import java.util.Locale

object Format {
    private val units = arrayOf("o", "Ko", "Mo", "Go", "To")

    fun size(bytes: Long): String {
        if (bytes < 0) return "?"
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return if (i == 0) "$bytes o" else String.format(Locale.FRANCE, "%.1f %s", v, units[i])
    }

    fun rate(bytesPerSecond: Long): String = size(bytesPerSecond) + "/s"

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
