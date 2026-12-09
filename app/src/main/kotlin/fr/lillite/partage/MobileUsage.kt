package fr.lillite.partage

import android.content.Context
import java.util.Calendar

/**
 * eMule's traffic on mobile data, month by month (Réglages › eMule › Réseau mobile : quota).
 * Counted from eMule's own byte counters, so other apps never count.
 */
class MobileUsage(context: Context) {
    private val prefs = context.getSharedPreferences("quota-mobile", Context.MODE_PRIVATE)

    private fun month(): Int = Calendar.getInstance().let { it.get(Calendar.YEAR) * 100 + it.get(Calendar.MONTH) + 1 }

    @Synchronized fun usedBytes(): Long =
        if (prefs.getInt("mois", 0) == month()) prefs.getLong("octets", 0) else 0L

    @Synchronized fun add(bytes: Long) {
        val m = month()
        val before = if (prefs.getInt("mois", 0) == m) prefs.getLong("octets", 0) else 0L
        prefs.edit().putInt("mois", m).putLong("octets", before + bytes).apply()
    }

    @Synchronized fun reset() { prefs.edit().putInt("mois", month()).putLong("octets", 0).apply() }
}
