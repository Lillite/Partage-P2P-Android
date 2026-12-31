package fr.lillite.partage.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.TimeZone

/**
 * Bytes received and sent per day (the last [days] days) and per month (the last [months]
 * months), on Wi-Fi and on mobile data separately (LA-10, BU-106). Days and months are kept
 * apart so that the months outlive the days. Local calendar of the phone.
 */
class VolumeBook(private val days: Int = 90, private val months: Int = 24, private val zone: () -> TimeZone = { TimeZone.getDefault() }) {
    @Serializable
    data class Volume(val down: Long = 0, val up: Long = 0, val downMobile: Long = 0, val upMobile: Long = 0) {
        val totalDown: Long get() = down + downMobile
        val totalUp: Long get() = up + upMobile
        operator fun plus(o: Volume) = Volume(down + o.down, up + o.up, downMobile + o.downMobile, upMobile + o.upMobile)
    }

    @Serializable
    private data class Saved(val days: Map<String, Volume> = emptyMap(), val months: Map<String, Volume> = emptyMap())

    private val byDay = java.util.TreeMap<String, Volume>()
    private val byMonth = java.util.TreeMap<String, Volume>()

    /** Counts [down] and [up] bytes exchanged at [now], on mobile data when [mobile]. */
    @Synchronized
    fun add(now: Long, down: Long, up: Long, mobile: Boolean) {
        if (down <= 0 && up <= 0) return
        val v = if (mobile) Volume(downMobile = down.coerceAtLeast(0), upMobile = up.coerceAtLeast(0)) else Volume(down = down.coerceAtLeast(0), up = up.coerceAtLeast(0))
        val (d, m) = keys(now)
        byDay[d] = (byDay[d] ?: Volume()) + v
        byMonth[m] = (byMonth[m] ?: Volume()) + v
        while (byDay.size > days) byDay.pollFirstEntry()
        while (byMonth.size > months) byMonth.pollFirstEntry()
    }

    /**
     * VT-T15: [down] and [up] in all, [besideDown] and [besideUp] of them by the mobile data beside the
     * usual network. These may come a moment after the totals that hold them: what the call before wrote
     * for the usual network is then taken back from the next ones, and never more than that.
     */
    @Synchronized
    fun addBoth(now: Long, down: Long, up: Long, mobile: Boolean, besideDown: Long, besideUp: Long) {
        val d = down - besideDown.coerceAtLeast(0) - owedDown
        val u = up - besideUp.coerceAtLeast(0) - owedUp
        owedDown = (-d).coerceIn(0, maxOf(lastDown, owedDown))
        owedUp = (-u).coerceIn(0, maxOf(lastUp, owedUp))
        lastDown = d.coerceAtLeast(0)
        lastUp = u.coerceAtLeast(0)
        add(now, d, u, mobile)
        add(now, besideDown, besideUp, true)
    }

    private var lastDown = 0L
    private var lastUp = 0L
    private var owedDown = 0L
    private var owedUp = 0L

    /** « 2026-12-10 » and « 2026-12 » for [now] in the phone's time zone. */
    fun keys(now: Long): Pair<String, String> {
        val c = Calendar.getInstance(zone()).apply { timeInMillis = now }
        val y = c.get(Calendar.YEAR); val mo = c.get(Calendar.MONTH) + 1; val d = c.get(Calendar.DAY_OF_MONTH)
        val m = "%04d-%02d".format(java.util.Locale.ROOT, y, mo)
        return "$m-%02d".format(java.util.Locale.ROOT, d) to m
    }

    /** Days, newest first. */
    @Synchronized
    fun days(): List<Pair<String, Volume>> = byDay.descendingMap().map { it.key to it.value }

    /** Months, newest first. */
    @Synchronized
    fun months(): List<Pair<String, Volume>> = byMonth.descendingMap().map { it.key to it.value }

    @Synchronized
    fun toJson(): String = json.encodeToString(Saved.serializer(), Saved(byDay.toMap(), byMonth.toMap()))

    /** Restores what [toJson] wrote; false when it cannot be read: nothing is changed then. */
    @Synchronized
    fun load(text: String): Boolean {
        val s = runCatching { json.decodeFromString(Saved.serializer(), text) }.getOrNull() ?: return false
        byDay.clear(); byDay.putAll(s.days)
        byMonth.clear(); byMonth.putAll(s.months)
        while (byDay.size > days) byDay.pollFirstEntry()
        while (byMonth.size > months) byMonth.pollFirstEntry()
        return true
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
