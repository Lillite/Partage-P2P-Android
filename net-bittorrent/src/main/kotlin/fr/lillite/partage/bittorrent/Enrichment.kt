package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.EnrichBudget
import fr.lillite.partage.core.trackers.UdpScrape

/**
 * RS-104: one round of the enrichment of imported torrents. Those known by their name only go to
 * the metadata queue (BEP 9, through the session's proxy when one is set); all of them get their
 * sources by the UDP scrape (BEP 15) of the best public trackers, 74 to a packet, only when a UDP
 * packet may leave from here ([udpAllowed]: no proxy, no chosen interface, no anonymous mode, the
 * VPN up when there is one). Under a daily cap; a torrent of ours that is private is never asked.
 * A tracker that knows no source records nothing: only a found swarm is written (the « sans
 * sources depuis » mark stays the one of the DHT readings, nothing is erased).
 */
@Suppress("LongParameterList")
internal class Enrichment(
    private val index: DhtIndex,
    private val budget: EnrichBudget,
    private val trackers: () -> List<String>,
    private val udpAllowed: () -> Boolean,
    private val queueName: (String) -> Boolean,
    private val isPrivate: (String) -> Boolean,
    private val scrape: (String, List<String>) -> Map<String, UdpScrape.Counts> = { t, h -> UdpScrape.scrape(t, h) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Round(val asked: Int, val names: Int, val sourced: Int)

    fun round(perDay: Int, batch: Int = BATCH): Round {
        val left = budget.left(perDay)
        if (perDay <= 0 || left <= 0) return Round(0, 0, 0)
        val now = clock()
        // one walk through the listed torrents a day at most: a round only reads the queue
        if (budget.fillDue()) {
            index.fillEnrichment(perDay, now)
            budget.filled()
        }
        val taken = index.takeEnrichment(minOf(batch, left), now).filterNot { (h, _) -> isPrivate(h) }
        if (taken.isEmpty()) return Round(0, 0, 0)
        val names = taken.count { (h, nameOnly) -> nameOnly && runCatching { queueName(h) }.getOrDefault(false) }
        val sourced = if (runCatching(udpAllowed).getOrDefault(false)) sources(taken.map { it.first }) else 0
        budget.spent(taken.size, names, sourced)
        return Round(taken.size, names, sourced)
    }

    /** The largest count any tracker gives (each knows its own part of the swarm), written when it has a source. */
    private fun sources(hashes: List<String>): Int {
        val best = HashMap<String, UdpScrape.Counts>()
        trackers().filter { it.startsWith("udp://", ignoreCase = true) }.distinct().take(TRACKERS).forEach { t ->
            runCatching { scrape(t, hashes) }.getOrDefault(emptyMap()).forEach { (h, c) ->
                val was = best[h]
                if (c.seeders + c.leechers > 0 && (was == null || c.seeders + c.leechers > was.seeders + was.leechers)) best[h] = c
            }
        }
        best.forEach { (h, c) -> runCatching { index.setSwarm(h, c.seeders, c.leechers) } }
        return best.size
    }

    companion object {
        /** Ten UDP packets a tracker a round (74 hashes each). */
        const val BATCH = UdpScrape.MAX_HASHES * 10
        const val TRACKERS = 3
    }
}
