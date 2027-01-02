package fr.lillite.partage.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Values sampled over time at three resolutions, for the graphs (LA-8): the last hour in
 * 10-second points, the last day in 4-minute points and the last 30 days in 2-hour points,
 * 360 points each. Each point is the average of the samples that fell into it. Kept in one
 * small JSON file so that the day and the month survive a restart; a stop leaves a gap in
 * time, never a false value.
 */
class MetricHistory(val names: List<String>) {
    enum class Period(private val key: String, val stepMs: Long, val points: Int) {
        HOUR("history.hour", 10_000L, 360),
        DAY("history.day", 240_000L, 360),
        MONTH("history.month", 7_200_000L, 360),
        ;

        val label: String get() = fr.lillite.partage.core.i18n.Texts.get(key)
    }

    /** One point: its start time and one average per name, in [names] order. */
    @Serializable
    data class Point(val t: Long, val v: List<Long>)

    @Serializable
    private data class Track(
        val points: MutableList<Point> = ArrayList(),
        var bucket: Long = -1,
        var sums: MutableList<Long> = ArrayList(),
        var count: Int = 0,
    )

    @Serializable
    private data class Saved(val names: List<String>, val tracks: Map<String, Track>)

    private val tracks: MutableMap<Period, Track> = Period.entries.associateWith { Track() }.toMutableMap()

    /** Adds one sample taken at [now] (one value per name). */
    @Synchronized
    fun add(now: Long, values: List<Long>) {
        require(values.size == names.size) { "${values.size} valeurs pour ${names.size} mesures" }
        for (p in Period.entries) {
            val tr = tracks.getValue(p)
            val b = now / p.stepMs
            if (b != tr.bucket) {
                flush(p, tr)
                tr.bucket = b
                tr.sums = MutableList(names.size) { 0L }
                tr.count = 0
            }
            for (i in values.indices) tr.sums[i] += values[i]
            tr.count++
        }
    }

    private fun flush(p: Period, tr: Track) {
        if (tr.bucket < 0 || tr.count == 0) return
        tr.points += Point(tr.bucket * p.stepMs, tr.sums.map { it / tr.count })
        while (tr.points.size > p.points) tr.points.removeAt(0)
    }

    /**
     * The points of [period] that are not older than the period's span before [now], the
     * point being filled included (its average so far), oldest first.
     */
    @Synchronized
    fun series(period: Period, now: Long = System.currentTimeMillis()): List<Point> {
        val tr = tracks.getValue(period)
        val from = now - period.stepMs * period.points
        val done = tr.points.filter { it.t >= from }
        val current = if (tr.bucket >= 0 && tr.count > 0) listOf(Point(tr.bucket * period.stepMs, tr.sums.map { it / tr.count })) else emptyList()
        return done + current.filter { it.t >= from }
    }

    /** The values of one name in [series], for a chart. */
    fun values(points: List<Point>, name: String): List<Long> {
        val i = names.indexOf(name)
        return if (i < 0) emptyList() else points.map { it.v.getOrElse(i) { 0L } }
    }

    @Synchronized
    fun toJson(): String = json.encodeToString(Saved.serializer(), Saved(names, tracks.mapKeys { it.key.name }))

    /** Restores what [toJson] wrote; a file for other names starts empty. False when it cannot be read: nothing is changed then. */
    @Synchronized
    fun load(text: String): Boolean {
        val s = runCatching { json.decodeFromString(Saved.serializer(), text) }.getOrNull() ?: return false
        if (s.names != names) return true
        for (p in Period.entries) s.tracks[p.name]?.let { tr -> if (tr.sums.size == names.size || tr.count == 0) tracks[p] = tr }
        return true
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
