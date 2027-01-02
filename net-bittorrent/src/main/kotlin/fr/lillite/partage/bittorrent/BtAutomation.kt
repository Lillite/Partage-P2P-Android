package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

// Lot 3b, planning and automation (LD-19 to LD-24). Pure pieces, applied by the engine.

/** LD-19: what one hour of the week does. */
@Serializable
enum class GridAction(private val labelKey: String) {
    FULL("bt.btAutomation.pleineVitesse"),
    REDUCED("bt.btAutomation.limitesReduites"),
    UPLOAD_ONLY("bt.btAutomation.envoiSeul"),
    DOWNLOAD_ONLY("bt.btAutomation.receptionSeule"),
    PAUSE("bt.gridAction.pause.label"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/**
 * LD-19: the week hour by hour (7 × 24 cells, Monday 0 h first), beside the simple schedule
 * ([RateSchedule]) that stays as it is. Stored as one letter per hour, for a short settings file.
 */
@Serializable
data class WeekGrid(
    val enabled: Boolean = false,
    /** 168 letters: F full, R reduced, U upload only, D download only, P pause. */
    val cells: String = "F".repeat(HOURS),
    /** Limits of [GridAction.REDUCED], bytes/s (0 = none). */
    val reducedDownload: Int = 512 * 1024,
    val reducedUpload: Int = 128 * 1024,
) {
    fun at(day: Int, hour: Int): GridAction = code(cells.getOrNull(index(day, hour)) ?: 'F')

    fun now(t: LocalDateTime): GridAction = if (!enabled) GridAction.FULL else at(t.dayOfWeek.value, t.hour)

    /** The same grid with [action] on the hours [hours] of [days] (ISO days 1 to 7). */
    fun with(days: Collection<Int>, hours: Collection<Int>, action: GridAction): WeekGrid {
        val c = normalized().toCharArray()
        for (d in days) for (h in hours) c[index(d, h)] = letter(action)
        return copy(cells = String(c))
    }

    /**
     * AL-9: [action] from [from] h to [to] h (1 to 24) on [days]. An end at or before the start is
     * the next day's: « 22 h to 6 h » on Friday also sets Saturday from 0 h to 6 h.
     */
    fun range(days: Collection<Int>, from: Int, to: Int, action: GridAction): WeekGrid =
        if (to > from) with(days, (from until to).toList(), action)
        else with(days, (from..23).toList(), action).with(days.map { it % 7 + 1 }, (0 until to).toList(), action)

    /** AL-9: one stretch of a day with the same action, [to] excluded (24 = midnight). */
    data class Run(val from: Int, val to: Int, val action: GridAction)

    /** AL-9: the day [day] as stretches, to write it out in words. */
    fun runs(day: Int): List<Run> {
        val out = mutableListOf<Run>()
        for (h in 0..23) {
            val a = at(day, h)
            val last = out.lastOrNull()
            if (last?.action == a) out[out.lastIndex] = last.copy(to = h + 1) else out += Run(h, h + 1, a)
        }
        return out
    }

    private fun normalized(): String = cells.padEnd(HOURS, 'F').take(HOURS)

    companion object {
        const val HOURS = 7 * 24

        fun index(day: Int, hour: Int): Int = (day.coerceIn(1, 7) - 1) * 24 + hour.coerceIn(0, 23)

        fun letter(a: GridAction): Char = when (a) {
            GridAction.FULL -> 'F'
            GridAction.REDUCED -> 'R'
            GridAction.UPLOAD_ONLY -> 'U'
            GridAction.DOWNLOAD_ONLY -> 'D'
            GridAction.PAUSE -> 'P'
        }

        fun code(c: Char): GridAction = when (c) {
            'R' -> GridAction.REDUCED
            'U' -> GridAction.UPLOAD_ONLY
            'D' -> GridAction.DOWNLOAD_ONLY
            'P' -> GridAction.PAUSE
            else -> GridAction.FULL
        }
    }
}

/** LD-20: torrents removed by themselves (off by default; a preview shows what would go). */
@Serializable
data class AutoRemove(
    val enabled: Boolean = false,
    /** Removed once this ratio is reached (0 = not by ratio). */
    val ratio: Float = 0f,
    /** Removed this many days after completion (0 = not by age). */
    val ageDays: Int = 0,
    /** Removed, oldest complete first, while the free space is under this (MiB, 0 = not by space). */
    val minFreeMiB: Long = 0,
    /** The files go with the torrent. */
    val withFiles: Boolean = false,
    /** Never removed: torrents of these categories (a sub-category is covered). */
    val keepCategories: Set<String> = emptySet(),
    /** Private torrents too (their tracker often asks for a seeding time: off by default). */
    val includePrivate: Boolean = false,
) {
    /**
     * Torrents to remove now, with the reason, oldest complete first. Only complete ones. With the files, only those
     * of which every file came from the torrent ([ours]): nobody is there to see that one of them was the user's.
     */
    fun pick(all: List<BtTorrent>, nowMs: Long, freeBytes: Long, ours: (BtTorrent) -> Boolean = { true }): List<Pair<BtTorrent, String>> {
        if (!enabled) return emptyList()
        val done = all.filter { it.completedAt > 0 && it.progress >= 1f && !kept(it.category) && mayTake(it) }.sortedBy { it.completedAt }
        val out = LinkedHashMap<String, Pair<BtTorrent, String>>()
        val mayErase = HashMap<String, Boolean>() // reads the dates of its files: once each, and only when about to go
        fun free(t: BtTorrent) = !withFiles || mayErase.getOrPut(t.id) { ours(t) }
        for (t in done) reasonOf(t, nowMs)?.takeIf { free(t) }?.let { out[t.id] = t to it }
        // only removing files frees space
        if (minFreeMiB > 0 && withFiles) freeSpace(done, freeBytes, out, ::free)
        return out.values.toList()
    }

    private fun reasonOf(t: BtTorrent, nowMs: Long): String? = when {
        ratio > 0f && t.ratio >= ratio -> "ratio ${"%.2f".format(t.ratio)} atteint"
        ageDays > 0 && nowMs - t.completedAt >= ageDays * DAY_MS -> Texts.get("bt.btAutomation.termineDepuisPlus", ageDays)
        else -> null
    }

    private fun freeSpace(done: List<BtTorrent>, freeBytes: Long, out: MutableMap<String, Pair<BtTorrent, String>>, mayGo: (BtTorrent) -> Boolean) {
        var free = freeBytes
        val want = minFreeMiB * 1024L * 1024
        for (t in done) {
            if (free >= want) break
            if (mayGo(t)) {
                if (t.id !in out) out[t.id] = t to "espace libre sous $minFreeMiB Mio"
                free += t.totalWanted
            }
        }
    }

    /**
     * A private torrent only when chosen; with the files, never a torrent with nothing downloaded
     * here (the user's own files, shared or created on the phone).
     */
    private fun mayTake(t: BtTorrent): Boolean = (includePrivate || !t.isPrivate) && (!withFiles || t.downloadedTotal > 0)

    private fun kept(category: String): Boolean = keepCategories.any { category == it || category.startsWith("$it/") }

    companion object {
        const val DAY_MS = 24 * 3600 * 1000L
    }
}

/** LD-21: seeds with the fewest complete sources go first in the queue of shares. */
object SmartSeeding {
    /** Ids of the complete torrents, the rarest first (fewest seeds in the swarm, then most peers waiting). */
    fun order(seeds: List<BtTorrent>): List<String> = seeds
        .filter { it.progress >= 1f }
        .sortedWith(compareBy<BtTorrent> { it.totalSeedsInSwarm.coerceAtLeast(0) }.thenByDescending { it.totalPeersInSwarm })
        .map { it.id }
}

/** LD-22: a torrent with no peer for a while: announce again, then pause and resume. */
class StallWatch(private val minutes: Int) {
    /** The delay this watch was made for. */
    val minutesSet: Int get() = minutes

    private val since = HashMap<String, Long>()
    private val step = HashMap<String, Int>()

    enum class Act { NOTHING, REANNOUNCE, RESTART }

    /** One look at a torrent; returns what to do. */
    fun look(t: BtTorrent, nowMs: Long): Act {
        if (minutes <= 0 || t.state != TransferState.DOWNLOADING || t.peers > 0) {
            since.remove(t.id)
            step.remove(t.id)
            return Act.NOTHING
        }
        val start = since.getOrPut(t.id) { nowMs }
        val n = step[t.id] ?: 0
        if (nowMs - start < (n + 1) * minutes * 60_000L) return Act.NOTHING
        step[t.id] = n + 1
        // first a new announce everywhere, then a pause and resume, which also asks the DHT again
        return if (n % 2 == 0) Act.REANNOUNCE else Act.RESTART
    }

    fun forget(keep: Set<String>) {
        since.keys.retainAll(keep)
        step.keys.retainAll(keep)
    }
}

/** LD-23: complete torrents checked again every [days] days, one at a time, on the charger. */
object RecheckPlan {
    /** The torrent to check now, or null: the one checked longest ago, if due. */
    fun next(
        complete: List<String>,
        lastChecked: Map<String, Long>,
        days: Int,
        nowMs: Long,
        charging: Boolean,
        checking: Boolean,
    ): String? {
        if (days <= 0 || !charging || checking) return null
        return complete
            .map { it to (lastChecked[it] ?: 0L) }
            .filter { nowMs - it.second >= days * AutoRemove.DAY_MS }
            .minByOrNull { it.second }?.first
    }
}

/** LD-24: filters of the history (finished, removed), with download time and final ratio. */
object HistoryFilter {
    enum class Kind(private val labelKey: String) {
        ALL("bt.btAutomation.tout"),
        FINISHED("bt.btAutomation.termines"),
        REMOVED("bt.btAutomation.supprimes"),
        PRESENT("bt.btAutomation.encore"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    fun apply(entries: List<BtHistoryEntry>, kind: Kind): List<BtHistoryEntry> = when (kind) {
        Kind.ALL -> entries
        Kind.FINISHED -> entries.filter { it.finishedAt > 0 }
        Kind.REMOVED -> entries.filter { it.removedAt > 0 }
        Kind.PRESENT -> entries.filter { it.removedAt == 0L }
    }

    /** Milliseconds from the add (or the file list for a magnet) to the end, null = not finished. */
    fun downloadTime(e: BtHistoryEntry): Long? {
        if (e.finishedAt <= 0) return null
        val start = e.lastAddedAt.takeIf { it in 1..e.finishedAt } ?: e.addedAt
        return (e.finishedAt - start).takeIf { start > 0 && it >= 0 }
    }
}

/** What the lot 3b automation does now, for the screens. */
data class AutomationState(
    /** Why the limits are what they are (« Données mobiles, Appel en cours »…), empty = the general ones. */
    val reason: String = "",
    val grid: GridAction = GridAction.FULL,
    val vpn: VpnGuard.State = VpnGuard.State.OFF,
    /** Why everything is paused by the automation, empty = it is not. */
    val pausedBy: List<String> = emptyList(),
    /** LD-31: port forwarded by the VPN and listened on, 0 = none. */
    val forwardedPort: Int = 0,
    /** LD-31: why the VPN port could not be had, empty = no error. */
    val forwardError: String = "",
    /** LD-29: ranges in the merged block lists. */
    val blocklistRanges: Int = 0,
    /** LD-28: ranges blocked by country. */
    val countryRanges: Int = 0,
)
