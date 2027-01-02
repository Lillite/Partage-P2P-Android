package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.EnrichBudget
import fr.lillite.partage.core.trackers.UdpScrape

/**
 * RS-104: one round of the enrichment of imported torrents, under a daily cap.
 *
 * - A torrent known by its name only goes to the metadata queue (BEP 9) first; its sources come
 *   once its metadata says it is public (the engine scrapes a torrent as it enters the index).
 * - The others get their sources by the UDP scrape (BEP 15) of the best public trackers, 74 to a
 *   packet, one packet a second at most, a tracker that refused never asked again and one that did
 *   not answer left for longer and longer. When the trackers answered and none knows a source, one
 *   more empty reading is written (the « sans sources depuis » mark of RS-63); the swarm the list
 *   gave is kept, nothing is erased.
 * - Nothing leaves when [route] says no (a proxy, a chosen interface, the anonymous mode, the VPN
 *   down): asked before each tracker and each packet. A private torrent of ours is never asked.
 * - Only what really went counts in the cap and is marked asked; the rest waits.
 */
@Suppress("LongParameterList")
internal class Enrichment(
    private val index: DhtIndex,
    private val budget: EnrichBudget,
    private val trackers: () -> List<String>,
    private val route: () -> Boolean,
    private val namesOn: () -> Boolean,
    private val queueName: (String) -> Queued,
    private val isPrivate: (String) -> Boolean,
    private val scrape: (String, List<String>, () -> Boolean) -> UdpScrape.Outcome = { t, h, go -> UdpScrape.scrapeAll(t, h, gapMs = PACKET_GAP_MS, go = go) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** What the metadata queue did with a name: took it (or has it), is full (the next names wait), or will not ask it (already tried, known). */
    enum class Queued { YES, FULL, NO }

    data class Round(val asked: Int, val names: Int, val sourced: Int, val empty: Int = 0)

    /** A tracker's manners: refused once, never again; silent, left 5 min, then twice as long each time (a day at most). */
    private class Manners(var refused: Boolean = false, var silent: Int = 0, var until: Long = 0)

    private val manners = HashMap<String, Manners>()

    fun round(perDay: Int, batch: Int = BATCH): Round {
        val left = budget.left(perDay)
        if (perDay <= 0 || left <= 0 || !allowed()) return NOTHING
        val now = clock()
        // once a day at most (a failed fill is tried again at the next round): a round only reads the queue
        if (budget.fillDue() && index.fillEnrichment(perDay, now) != null) budget.filled()
        val peeked = index.peekEnrichment(minOf(batch, left), names = runCatching(namesOn).getOrDefault(false), sources = true)
        if (peeked.isEmpty()) return NOTHING
        val (ours, open) = peeked.partition { (h, _) -> privateOrUnknown(h) }
        val (queued, skipped) = names(open)
        val full = open.filterNot { it.second }.map { it.first }
        val read = if (full.isEmpty()) Read(emptySet(), emptyMap(), emptySet()) else sources(full, now)
        read.found.forEach { (h, c) -> index.setSwarm(h, c.seeders, c.leechers, now) }
        val went = queued + read.asked
        // a private torrent of ours, or a name the queue will not ask: marked, never counted
        index.enrichmentAsked(went + skipped + ours.map { it.first }, read.empty, now)
        budget.spent(went.size, queued.size, read.found.size)
        return Round(went.size, queued.size, read.found.size, read.empty.size)
    }

    /** The names into the metadata queue, in order, until it is full: those it took, and those it will never ask. */
    private fun names(open: List<Pair<String, Boolean>>): Pair<List<String>, List<String>> {
        val queued = ArrayList<String>()
        val skipped = ArrayList<String>()
        // the metadata queue full: the next names wait for the next round, unmarked
        for ((h, _) in open.filter { it.second }) {
            val q = runCatching { queueName(h) }.getOrDefault(Queued.FULL)
            if (q == Queued.FULL) break
            if (q == Queued.YES) queued += h else skipped += h
        }
        return queued to skipped
    }

    /** What the trackers said: the torrents really asked, those with a source (largest count kept), those no answering tracker knows a source of. */
    private class Read(val asked: Set<String>, val found: Map<String, UdpScrape.Counts>, val empty: Set<String>)

    private fun sources(hashes: List<String>, now: Long): Read {
        val best = HashMap<String, UdpScrape.Counts>()
        val answered = HashSet<String>()
        var sent = false
        for (t in usable(now)) {
            if (!allowed()) break
            val o = runCatching { scrape(t, hashes, route) }.getOrNull()
            mind(t, o, now)
            if (o?.answered == true) sent = true
            o?.takeIf { it.answered }?.counts.orEmpty().forEach { (h, c) ->
                answered += h
                val was = best[h]
                if (c.seeders + c.leechers > 0 && (was == null || c.seeders + c.leechers > was.seeders + was.leechers)) best[h] = c
            }
        }
        // a tracker that answered nothing at all: the torrents were not really asked (they wait)
        val asked = if (sent) hashes.toSet() else emptySet()
        return Read(asked, best, answered - best.keys)
    }

    private fun allowed() = runCatching(route).getOrDefault(false)

    private fun privateOrUnknown(h: String) = runCatching { isPrivate(h) }.getOrDefault(true)

    private fun usable(now: Long): List<String> = trackers().filter { it.startsWith("udp://", ignoreCase = true) }.distinct()
        .filter { t -> manners[t]?.let { !it.refused && it.until <= now } ?: true }.take(TRACKERS)

    private fun mind(t: String, o: UdpScrape.Outcome?, now: Long) {
        val m = manners.getOrPut(t) { Manners() }
        when {
            o?.refused == true -> m.refused = true

            o?.answered == true -> m.silent = 0

            else -> {
                m.silent++
                m.until = now + (SILENT_MS shl (m.silent - 1).coerceAtMost(SILENT_STEPS)).coerceAtMost(DAY_MS)
            }
        }
    }

    companion object {
        /** Ten UDP packets a tracker a round (74 hashes each). */
        const val BATCH = UdpScrape.MAX_HASHES * 10
        const val TRACKERS = 3
        const val PACKET_GAP_MS = 1_000L
        private const val SILENT_MS = 5 * 60_000L
        private const val SILENT_STEPS = 9
        private const val DAY_MS = 24 * 3_600_000L
        private val NOTHING = Round(0, 0, 0)
    }
}
