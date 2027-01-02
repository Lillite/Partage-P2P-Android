package fr.lillite.partage.bittorrent

import java.util.concurrent.ConcurrentHashMap

/**
 * OPT-22: the speed shown, from the bytes really received over the last [WINDOW_MS].
 *
 * libtorrent's own figure keeps four fifths of the second before: after a start it needs ten
 * seconds to show 90 % of the real speed, and as long to fall. Measured with 400 sources, the
 * line was full after 6 s and the screen said so after 14.
 */
internal class RecentRate {
    private class Seen(val at: Long, val down: Long, val up: Long)

    private val all = ConcurrentHashMap<String, ArrayDeque<Seen>>()

    /** Bytes per second received and sent by [id], whose counters are at [down] and [up] at [now] (ms, a clock that never goes back). */
    fun of(id: String, now: Long, down: Long, up: Long): Pair<Long, Long> {
        val seen = all.getOrPut(id) { ArrayDeque() }
        synchronized(seen) {
            // the torrent was added again: its counters start from 0
            if (seen.isNotEmpty() && (down < seen.last().down || up < seen.last().up)) seen.clear()
            if (seen.isEmpty() || now > seen.last().at) seen.addLast(Seen(now, down, up))
            // the first one kept is the last to be at least as old as the window
            while (seen.size > 2 && now - seen[1].at >= WINDOW_MS) seen.removeFirst()
            val from = seen.first()
            val to = seen.last()
            val ms = to.at - from.at
            if (ms < SHORTEST_MS) return 0L to 0L
            return (to.down - from.down) * 1000 / ms to (to.up - from.up) * 1000 / ms
        }
    }

    fun of(id: String, s: org.libtorrent4j.TorrentStatus): Pair<Long, Long> =
        of(id, System.nanoTime() / 1_000_000, s.totalPayloadDownload(), s.totalPayloadUpload())

    fun keepOnly(ids: Set<String>) {
        all.keys.retainAll(ids)
    }

    companion object {
        const val WINDOW_MS = 2_900L
        const val SHORTEST_MS = 500L
    }
}
