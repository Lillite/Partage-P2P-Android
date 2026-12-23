package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Counted
import fr.lillite.partage.core.SourceCounter
import fr.lillite.partage.core.trackers.UdpScrape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    /**
     * RS-26: the DHT's BEP 33 scrape for the hashes no tracker knows. Off by default: on the bench
     * of lot 4b it added 1 point (87 % with the trackers, 88 % with the DHT), under the 10 points
     * an addition needs to stay on; the user may turn it on. Read at each round, so a change of the
     * setting applies to the searches already open.
     */
    @Volatile var dhtOn: () -> Boolean = { false }

    override suspend fun count(hashes: List<String>): Map<String, Counted> {
        if (hashes.isEmpty() || !allowed()) return emptyMap()
        val found = fromTrackers(hashes)
        // the DHT scrapes run one at a time (one lookup table): a few per round, the first of the page
        val rest = hashes.filter { it !in found }.take(DHT_PER_ROUND)
        if (rest.isNotEmpty() && dhtOn()) found += fromDht(rest)
        return found
    }

    /** The UDP scrape of the best public trackers, at once. */
    private suspend fun fromTrackers(hashes: List<String>): HashMap<String, Counted> {
        val found = HashMap<String, Counted>()
        val udp = trackers().filter { it.startsWith("udp://", ignoreCase = true) }.distinct().take(TRACKERS)
        if (udp.isEmpty()) return found
        val answers = withContext(Dispatchers.IO) {
            coroutineScope { udp.map { t -> async { runCatching { scrape(t, hashes) }.getOrDefault(emptyMap()) } }.awaitAll() }
        }
        // each tracker knows its own part of the swarm: the largest count is kept, never a sum (same peers)
        for (a in answers) {
            for ((h, c) in a) {
                val was = found[h]
                val peers = c.seeders + c.leechers
                // a torrent finished by many but without any peer now has no source
                if (peers > 0 && (was == null || peers > was.peers)) found[h] = Counted(c.seeders, peers)
            }
        }
        return found
    }

    /** The DHT scrape of [rest], one after the other; what came before the time limit is kept. */
    private suspend fun fromDht(rest: List<String>): Map<String, Counted> {
        val swarms = HashMap<String, DhtSwarm>()
        withTimeoutOrNull(dhtWaitMs) {
            for (h in rest) {
                val sw = try {
                    dht(h)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (sw != null) swarms[h] = sw
            }
        }
        return swarms.filterValues { it.seeds > 0 || it.peers > 0 }.mapValues { (_, sw) -> Counted(sw.seeds, sw.seeds + sw.peers) }
    }

    companion object {
        /** Public trackers asked per round: the 3 best answer for almost every public torrent. */
        const val TRACKERS = 3

        /** DHT scrapes per round (one at a time, 6 s at most each): the trackers answer for most. */
        const val DHT_PER_ROUND = 3

        /** The DHT part of one round never waits longer. */
        const val DHT_WAIT_MS = 20_000L
    }
}
