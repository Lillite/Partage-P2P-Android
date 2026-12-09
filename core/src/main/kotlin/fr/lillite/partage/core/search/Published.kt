package fr.lillite.partage.core.search

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Publication dates as the sites write them (CF-37): RSS (« Tue, 09 Dec 2026 10:00:00 +0000 »),
 * ISO 8601, Unix time, « 2026-12-09 10:00 », « 25/12/2026 » (day first, when it cannot be read the other way), and « 3 hours ago » / « il y a 2
 * jours ». Anything else gives null: a date is never guessed.
 */
object Published {
    private val RELATIVE = Regex("(?i)^(?:il y a\\s+)?(\\d+|an?|une?)\\s*(sec|second|seconde|min|minute|h|hr|hour|heure|d|day|jour|w|week|semaine|mo|month|mois|y|yr|year|an|année)s?\\.?(?:\\s+ago)?$")
    private val AMBIGUOUS = Regex("^(\\d{1,2})[/-](\\d{1,2})[/-]\\d{4}")
    private val LOCALS = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss", "yyyy/MM/dd HH:mm", "dd/MM/yyyy HH:mm", "dd.MM.yyyy HH:mm")
        .map { DateTimeFormatter.ofPattern(it, Locale.ROOT) }
    private val DAYS = listOf("yyyy-MM-dd", "yyyy/MM/dd", "dd/MM/yyyy", "dd.MM.yyyy", "dd-MM-yyyy", "MMM d, yyyy", "d MMM yyyy")
        .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

    fun parse(raw: String?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Long? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() && it.length < 64 } ?: return null
        // « 09/12/2026 »: 9 December in Europe, 12 September in the United States. Read only when
        // it cannot be the other (a day above 12, or both the same); otherwise no date.
        AMBIGUOUS.find(s)?.let { m ->
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            if (a <= 12 && b <= 12 && a != b) return null
        }
        val t = when {
            s.all(Char::isDigit) -> s.toLongOrNull()?.let { if (s.length >= 13) it else if (s.length in 9..10) it * 1000 else null }
            else -> attempt { ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                ?: attempt { OffsetDateTime.parse(s).toInstant().toEpochMilli() }
                ?: attempt { java.time.Instant.parse(s).toEpochMilli() }
                ?: attempt { LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli() }
                ?: LOCALS.firstNotNullOfOrNull { f -> attempt { LocalDateTime.parse(s, f).atZone(zone).toInstant().toEpochMilli() } }
                ?: DAYS.firstNotNullOfOrNull { f -> attempt { LocalDate.parse(s, f).atStartOfDay(zone).toInstant().toEpochMilli() } }
                ?: relative(s, now)
        } ?: return null
        // Out of range (a size or an id read as a date): no date rather than a wrong one.
        return t.takeIf { it in EARLIEST..(now + 86_400_000L) }
    }

    private fun relative(s: String, now: Long): Long? {
        when (s.lowercase(Locale.ROOT)) {
            "today", "aujourd'hui", "now", "maintenant" -> return now
            "yesterday", "hier" -> return now - 86_400_000L
        }
        val m = RELATIVE.matchEntire(s) ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: 1L
        val unit = when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "sec", "second", "seconde" -> 1_000L
            "min", "minute" -> 60_000L
            "h", "hr", "hour", "heure" -> 3_600_000L
            "d", "day", "jour" -> 86_400_000L
            "w", "week", "semaine" -> 7 * 86_400_000L
            "mo", "month", "mois" -> 30 * 86_400_000L
            else -> 365 * 86_400_000L
        }
        return now - n * unit
    }

    private inline fun attempt(f: () -> Long): Long? = runCatching(f).getOrNull()

    /** 1 January 1995: older is not a publication date of a shared file. */
    private const val EARLIEST = 788_918_400_000L
}
