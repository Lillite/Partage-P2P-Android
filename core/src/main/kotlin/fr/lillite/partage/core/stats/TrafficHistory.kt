package fr.lillite.partage.core.stats

import fr.lillite.partage.core.i18n.Texts
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * Statistics common to both networks (CF-85): bytes received and sent per day, per network
 * (BitTorrent, eMule) and per connection (Wi-Fi, mobile data, other). Fed with the engines'
 * running totals; a total that goes back (engine reset) starts a new count without a negative.
 */
class TrafficHistory(private val keepDays: Int = 3 * 366) {
    enum class Net { BITTORRENT, ED2K }
    enum class Link(private val labelKey: String) { WIFI("traffic.link.wifi"), MOBILE("traffic.link.mobile"), OTHER("traffic.link.other"),
        ;

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)
    }

    data class Day(val date: LocalDate, val net: Net, val link: Link, val down: Long, val up: Long)

    data class Total(val down: Long = 0, val up: Long = 0) {
        operator fun plus(o: Total) = Total(down + o.down, up + o.up)
        val ratio: Double? get() = if (down > 0) up.toDouble() / down else null
    }

    private val days = HashMap<Triple<LocalDate, Net, Link>, LongArray>()
    private val last = HashMap<Net, Pair<Long, Long>>()

    private fun add(day: LocalDate, net: Net, link: Link, down: Long, up: Long) {
        if (down == 0L && up == 0L) return
        val a = days.getOrPut(Triple(day, net, link)) { LongArray(2) }
        a[0] += down
        a[1] += up
    }

    /**
     * The engine of [net] now counts [down]/[up] bytes since it ever started. [beside]: what of it went
     * by the mobile network used beside the Wi-Fi since the reading before (VT-T15). False: nothing was
     * written, [beside] is still to be given.
     */
    @Synchronized fun sample(net: Net, down: Long, up: Long, link: Link, today: LocalDate, beside: Total = Total()): Boolean {
        val before = last[net]
        last[net] = down to up
        // No baseline yet, or an engine not started (its totals read 0 until it loads them), or a
        // total that went back (engine reset): this reading only becomes the new starting point.
        // Otherwise the whole lifetime total would land on today.
        if (before == null || (before.first == 0L && before.second == 0L) || down < before.first || up < before.second) return false
        val dd = down - before.first
        val du = up - before.second
        if (dd == 0L && du == 0L) return false
        // headers are in [beside], not always in the engine's totals: never more than what went through
        val md = beside.down.coerceIn(0, dd)
        val mu = beside.up.coerceIn(0, du)
        add(today, net, link, dd - md, du - mu)
        add(today, net, Link.MOBILE, md, mu)
        val oldest = today.minusDays(keepDays.toLong())
        if (days.size > 8 * keepDays) days.keys.removeIf { it.first.isBefore(oldest) }
        return true
    }

    @Synchronized fun all(): List<Day> = days.map { (k, v) -> Day(k.first, k.second, k.third, v[0], v[1]) }.sortedBy { it.date }

    /** Totals from [from] to [to] included, filtered by network and link (null = all). */
    @Synchronized fun total(from: LocalDate, to: LocalDate, net: Net? = null, link: Link? = null): Total =
        days.entries.filter { (k, _) -> !k.first.isBefore(from) && !k.first.isAfter(to) && (net == null || k.second == net) && (link == null || k.third == link) }
            .fold(Total()) { t, (_, v) -> t + Total(v[0], v[1]) }

    enum class Period(private val labelKey: String) { DAY("traffic.period.day"), WEEK("traffic.period.week"), MONTH("traffic.period.month"), YEAR("traffic.period.year"),
        ;

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)
    }

    /** First day of the period that holds [d]. */
    fun start(p: Period, d: LocalDate): LocalDate = when (p) {
        Period.DAY -> d
        Period.WEEK -> d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Period.MONTH -> d.withDayOfMonth(1)
        Period.YEAR -> d.withDayOfYear(1)
    }

    fun next(p: Period, d: LocalDate): LocalDate = when (p) {
        Period.DAY -> d.plusDays(1)
        Period.WEEK -> d.plusWeeks(1)
        Period.MONTH -> d.plusMonths(1)
        Period.YEAR -> d.plusYears(1)
    }

    data class Bar(val from: LocalDate, val wifi: Total, val mobile: Total, val other: Total) {
        val all: Total get() = wifi + mobile + other
    }

    /** The last [count] periods up to [today], oldest first: one bar each, split by connection. */
    fun bars(p: Period, today: LocalDate, count: Int, net: Net? = null): List<Bar> {
        var s = start(p, today)
        val starts = ArrayList<LocalDate>()
        repeat(count) { starts.add(0, s); s = start(p, s.minusDays(1)) }
        return starts.map { f ->
            val to = next(p, f).minusDays(1)
            Bar(f, total(f, to, net, Link.WIFI), total(f, to, net, Link.MOBILE), total(f, to, net, Link.OTHER))
        }
    }

    /** « Ce mois-ci : 120 Go reçus, 300 Go envoyés, ratio 2,5 » (CF-85). */
    fun monthSummary(today: LocalDate, size: (Long) -> String): String {
        val t = total(start(Period.MONTH, today), today)
        val ratio = t.ratio?.let { "ratio " + "%.1f".format(Texts.numbers(), it) } ?: "ratio —"
        return Texts.get("traffic.month", size(t.down), size(t.up), ratio)
    }

    // ---- File: one line per day, network and link ----

    @Synchronized fun lines(): List<String> = days.map { (k, v) -> "${k.first}\t${k.second}\t${k.third}\t${v[0]}\t${v[1]}" }.sorted()

    @Synchronized fun load(lines: List<String>) {
        days.clear()
        lines.forEach { l ->
            val p = l.split('\t')
            if (p.size < 5) return@forEach
            val d = runCatching { LocalDate.parse(p[0]) }.getOrNull() ?: return@forEach
            val n = runCatching { Net.valueOf(p[1]) }.getOrNull() ?: return@forEach
            val k = runCatching { Link.valueOf(p[2]) }.getOrNull() ?: return@forEach
            days[Triple(d, n, k)] = longArrayOf(p[3].toLongOrNull() ?: 0, p[4].toLongOrNull() ?: 0)
        }
    }
}
