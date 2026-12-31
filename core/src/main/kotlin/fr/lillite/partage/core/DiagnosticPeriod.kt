package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The period of the diagnostic file (JD-34 to JD-41): what is dated (journal, crashes, anomalies)
 * keeps only what falls between [from] and [to], both included; the parts that tell the present
 * state stay whole. Times are milliseconds UTC, like the « t » of every journal line. The lines of the
 * app's run [session] are in too, whatever the clock said (« since the last start »).
 */
data class DiagnosticPeriod(val kind: Kind, val from: Long = Long.MIN_VALUE, val to: Long = Long.MAX_VALUE, val session: String? = null) {
    enum class Kind(val id: String, private val labelKey: String) {
        ALL("tout", "diag.period.all"),
        HOUR("heure", "diag.period.hour"),
        DAY("jour", "diag.period.day"),
        LAUNCH("lancement", "diag.period.launch"),
        PRECISE("precise", "diag.period.precise"),
        ;

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)

        companion object {
            /**
             * The choice kept from one time to the next (JD-41). A precise period is not: found again
             * days later it would make an empty file.
             */
            fun remembered(id: String): Kind = entries.firstOrNull { it.id == id && it != PRECISE } ?: ALL
        }
    }

    val whole: Boolean get() = kind == Kind.ALL

    operator fun contains(at: Long): Boolean = whole || at in from..to

    /**
     * A journal file last written at [modified] may hold lines of this period (JD-38). An hour of
     * margin covers a clock put back while the file was being written.
     */
    fun mayHold(modified: Long): Boolean = whole || modified >= from - CLOCK_MARGIN || from < Long.MIN_VALUE + CLOCK_MARGIN

    /** How the lines of [session] start. */
    internal val runMark: String? = session?.let { """{"s":""" + Journal.Json.q(it) + "," }

    /** The line of the file's header (JD-36). */
    fun describe(now: Long, zone: TimeZone = TimeZone.getDefault()): String {
        if (whole) return kind.label
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = zone }
        return kind.label + " (" + f.format(Date(from)) + " → " + f.format(Date(minOf(to, now))) + ")"
    }

    companion object {
        private const val HOUR_MS = 3_600_000L
        const val CLOCK_MARGIN = HOUR_MS
        private const val DAY_MS = 24 * HOUR_MS
        private const val MINUTE_MS = 60_000L

        val ALL = DiagnosticPeriod(Kind.ALL)

        /**
         * The period of [kind] for a file asked at [now]; [launch] is when the app was started, [session]
         * the name of its run ([Journal.session]). The end stays open: after a clock put back, the lines
         * just written carry a later time than now and are still in.
         */
        fun of(kind: Kind, now: Long, launch: Long, session: String? = null): DiagnosticPeriod = when (kind) {
            Kind.HOUR -> DiagnosticPeriod(kind, now - HOUR_MS)
            Kind.DAY -> DiagnosticPeriod(kind, now - DAY_MS)
            Kind.LAUNCH -> DiagnosticPeriod(kind, minOf(launch, now), session = session)
            Kind.ALL, Kind.PRECISE -> ALL
        }

        /** A precise period (JD-35), or null when it ends before it starts. */
        fun precise(from: Long, to: Long): DiagnosticPeriod? = if (to < from) null else DiagnosticPeriod(Kind.PRECISE, from, to)

        /**
         * The moment a date picker and a time picker give (JD-35): [day] is the picker's midnight UTC of
         * the day touched, [hour] and [minute] are read on the phone's clock in [zone]. At the [end] of a
         * period, the whole minute chosen is in.
         */
        fun moment(day: Long, hour: Int, minute: Int, end: Boolean, zone: TimeZone = TimeZone.getDefault()): Long {
            val picked = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT).apply { timeInMillis = day }
            val local = Calendar.getInstance(zone, Locale.ROOT).apply {
                clear()
                set(picked.get(Calendar.YEAR), picked.get(Calendar.MONTH), picked.get(Calendar.DAY_OF_MONTH), hour, minute, 0)
            }
            return local.timeInMillis + if (end) MINUTE_MS - 1 else 0
        }

        /** The picker's midnight UTC of the day [at] falls on in [zone] (the other way of [moment]). */
        fun pickerDay(at: Long, zone: TimeZone = TimeZone.getDefault()): Long {
            val local = Calendar.getInstance(zone, Locale.ROOT).apply { timeInMillis = at }
            return Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT).apply {
                clear()
                set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
            }.timeInMillis
        }
    }
}

/**
 * Tells, line after line of one journal file, which ones are in [period] (JD-37, JD-39). Only the
 * time written on the line counts, never the order of the lines: a clock put back loses nothing. A
 * line without a time (old text format, line cut by a power failure) follows the last dated line
 * before it, so a block stays whole; before any dated line, it is kept.
 */
class PeriodLines(private val period: DiagnosticPeriod) {
    private var last = true
    private val run = period.runMark

    fun keep(line: String): Boolean {
        if (period.whole) return true
        if (run != null && line.contains(run)) {
            last = true
            return true
        }
        var at = line.indexOf(TIME)
        var dated = false
        // two events may share a line (the first one cut by a power failure): one in the period is enough
        while (at >= 0) {
            val t = number(line, at + TIME.length)
            if (t != null) {
                if (t in period) {
                    last = true
                    return true
                }
                dated = true
            }
            at = line.indexOf(TIME, at + TIME.length)
        }
        if (dated) last = false
        return last
    }

    private fun number(s: String, from: Int): Long? {
        var i = from
        var n = 0L
        while (i < s.length && i - from < MAX_DIGITS && s[i] in '0'..'9') {
            n = n * 10 + (s[i] - '0')
            i++
        }
        return if (i == from) null else n
    }

    private companion object {
        /** The field as [Journal.Event.json] writes it; in a message its quotes would be escaped, so it is never found there. */
        const val TIME = ",\"t\":"
        const val MAX_DIGITS = 15
    }
}
