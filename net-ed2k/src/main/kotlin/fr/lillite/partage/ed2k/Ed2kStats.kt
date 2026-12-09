package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import java.io.File

/** One point of a graph: averages over its period (ED-70). */
data class StatPoint(val time: Long, val down: Long, val up: Long, val connections: Int, val sources: Int, val queue: Int)

/** Session and all-time counters (ED-69). */
data class StatTotals(
    val downloaded: Long = 0,
    val uploaded: Long = 0,
    val sessions: Long = 0,
    val runtimeSec: Long = 0,
    val finished: Long = 0,
    val peakDown: Long = 0,
    val peakUp: Long = 0,
)

/** What the statistics screen shows. */
data class StatsSnapshot(
    val sessionStart: Long,
    val session: StatTotals,
    val total: StatTotals,
    /** Last hour (one point every 10 s), last day (every 5 min), last 30 days (every 2 h). */
    val hour: List<StatPoint>,
    val day: List<StatPoint>,
    val month: List<StatPoint>,
)

/**
 * eMule's statistics: bytes and peaks for the session and since the first start, and the
 * history behind the graphs. Fed once a second by the engine; totals and the long series are
 * kept in stats.txt.
 */
class Ed2kStats(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val start = now()
    private var session = StatTotals(sessions = 1)
    private var before = StatTotals()
    private var last = 0L

    private class Bucket(val span: Long, val keep: Int) {
        val points = ArrayDeque<StatPoint>()
        var from = 0L; var n = 0; var down = 0L; var up = 0L; var conns = 0L; var sources = 0L; var queue = 0L
        fun add(t: Long, d: Long, u: Long, c: Int, s: Int, q: Int) {
            if (n > 0 && t - from >= span) flush()
            if (n == 0) from = t
            n++; down += d; up += u; conns += c; sources += s; queue += q
        }
        fun flush() {
            if (n == 0) return
            points.addLast(StatPoint(from, down / n, up / n, (conns / n).toInt(), (sources / n).toInt(), (queue / n).toInt()))
            while (points.size > keep) points.removeFirst()
            n = 0; down = 0; up = 0; conns = 0; sources = 0; queue = 0
        }
        fun all(): List<StatPoint> = points.toList()
    }

    private val hour = Bucket(10_000, 360)
    private val day = Bucket(300_000, 288)
    private val month = Bucket(7_200_000, 360)

    init { load() }

    /** One sample: current rates (bytes/s) and counts. */
    @Synchronized fun sample(down: Long, up: Long, connections: Int, sources: Int, queue: Int) {
        val t = now()
        val dt = if (last == 0L) 0L else (t - last).coerceIn(0, 10_000)
        last = t
        session = session.copy(
            downloaded = session.downloaded + down * dt / 1000,
            uploaded = session.uploaded + up * dt / 1000,
            runtimeSec = (t - start) / 1000,
            peakDown = maxOf(session.peakDown, down),
            peakUp = maxOf(session.peakUp, up),
        )
        hour.add(t, down, up, connections, sources, queue)
        day.add(t, down, up, connections, sources, queue)
        month.add(t, down, up, connections, sources, queue)
    }

    /** Bytes sent and received since eMule started (the mobile data quota counts them). */
    @Synchronized fun sessionBytes(): Long = session.downloaded + session.uploaded

    /** Best rate of this session, bytes/s (alternative rates on an unlimited link). */
    @Synchronized fun peak(up: Boolean): Long = if (up) session.peakUp else session.peakDown

    @Synchronized fun fileFinished() { session = session.copy(finished = session.finished + 1) }

    @Synchronized fun snapshot(): StatsSnapshot = StatsSnapshot(start, session, total(), hour.all(), day.all(), month.all())

    private fun total() = StatTotals(
        downloaded = before.downloaded + session.downloaded,
        uploaded = before.uploaded + session.uploaded,
        sessions = before.sessions + 1,
        runtimeSec = before.runtimeSec + session.runtimeSec,
        finished = before.finished + session.finished,
        peakDown = maxOf(before.peakDown, session.peakDown),
        peakUp = maxOf(before.peakUp, session.peakUp),
    )

    private fun load() {
        if (!file.isFile) return
        runCatching {
            for (line in file.readLines()) {
                val p = line.split(' ')
                when (p[0]) {
                    "total" -> before = StatTotals(p[1].toLong(), p[2].toLong(), p[3].toLong(), p[4].toLong(), p[5].toLong(), p[6].toLong(), p[7].toLong())
                    "jour" -> day.points.addLast(point(p))
                    "mois" -> month.points.addLast(point(p))
                }
            }
        }.onFailure { Journal.w("eMule", "stats.txt illisible : ${it.message}") }
    }

    private fun point(p: List<String>) = StatPoint(p[1].toLong(), p[2].toLong(), p[3].toLong(), p[4].toInt(), p[5].toInt(), p[6].toInt())

    @Synchronized fun save() {
        val t = total()
        val text = buildString {
            append("total ${t.downloaded} ${t.uploaded} ${t.sessions} ${t.runtimeSec} ${t.finished} ${t.peakDown} ${t.peakUp}\n")
            day.points.forEach { append("jour ${it.time} ${it.down} ${it.up} ${it.connections} ${it.sources} ${it.queue}\n") }
            month.points.forEach { append("mois ${it.time} ${it.down} ${it.up} ${it.connections} ${it.sources} ${it.queue}\n") }
        }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { Journal.w("eMule", "Statistiques non enregistrées : ${it.message}") }
    }
}
