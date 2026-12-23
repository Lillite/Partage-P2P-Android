package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Counted
import fr.lillite.partage.core.SourceCounter
import fr.lillite.partage.core.trackers.UdpScrape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * RS-26, RS-27: the sources of the search results that came without any. First the UDP scrape
 * (BEP 15) of the best public trackers, 74 hashes per packet; then, for the hashes no tracker
 * knows, the DHT's BEP 33 scrape. Only public hashes arrive here (SourceCounting.countable).
 *
 * [trackers] gives the public trackers best first, [dht] the DHT scrape of one hash, [allowed]
 * says whether the phone may ask now (no proxy, no anonymous mode: a UDP packet would leave beside
 * the proxy).
 */
class SearchSourceCounter(
    private val trackers: () -> List<String>,
    private val dht: suspend (String) -> DhtSwarm?,
    private val allowed: () -> Boolean,
    private val scrape: (String, List<String>) -> Map<String, UdpScrape.Counts> = { t, h -> UdpScrape.scrape(t, h) },
    private val dhtWaitMs: Long = DHT_WAIT_MS,
) : SourceCounter {
    override suspend fun count(hashes: List<String>): Map<String, Counted> {
        if (hashes.isEmpty() || !allowed()) return emptyMap()
        val found = HashMap<String, Counted>()
        val udp = trackers().filter { it.startsWith("udp://", ignoreCase = true) }.distinct().take(TRACKERS)
        if (udp.isNotEmpty()) {
            val answers = withContext(Dispatchers.IO) {
                coroutineScope { udp.map { t -> async { runCatching { scrape(t, hashes) }.getOrDefault(emptyMap()) } }.awaitAll() }
            }
            // each tracker knows its own part of the swarm: the largest count is kept, never a sum (same peers)
            for (a in answers) {
                for ((h, c) in a) {
                    val was = found[h]
                    val peers = c.seeders + c.leechers
                    if (was == null || peers > was.peers) found[h] = Counted(c.seeders, peers)
                }
            }
        }
        val rest = hashes.filter { it !in found }
        if (rest.isNotEmpty()) {
            val gate = Semaphore(DHT_AT_ONCE)
            val swarms = java.util.concurrent.ConcurrentHashMap<String, DhtSwarm>()
            // what came before the time limit is kept: the slow lookups only are given up
            withTimeoutOrNull(dhtWaitMs) {
                coroutineScope {
                    rest.forEach { h -> launch { gate.withPermit { runCatching { dht(h) }.getOrNull()?.let { swarms[h] = it } } } }
                }
            }
            for ((h, sw) in swarms) if (sw.seeds > 0 || sw.peers > 0) found[h] = Counted(sw.seeds, sw.seeds + sw.peers)
        }
        return found
    }

    companion object {
        /** Public trackers asked per round: the 3 best answer for almost every public torrent. */
        const val TRACKERS = 3

        /** DHT scrapes at once: each one is a short lookup (about 10 nodes). */
        const val DHT_AT_ONCE = 8

        /** The DHT part of one round never waits longer. */
        const val DHT_WAIT_MS = 20_000L
    }
}
