package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Counted
import fr.lillite.partage.core.trackers.UdpScrape
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** RS-26, RS-27: trackers first, the DHT for what they do not know, nothing beside a proxy. */
class SearchSourceCounterTest {
    private val a = "a".repeat(40)
    private val b = "b".repeat(40)
    private val c = "c".repeat(40)

    @Test fun theTrackersFirstThenTheDhtForTheRest(): Unit = runBlocking {
        val scraped = Collections.synchronizedList(mutableListOf<String>())
        val dhtAsked = Collections.synchronizedList(mutableListOf<String>())
        val counter = SearchSourceCounter(
            trackers = { listOf("udp://t1:1337", "https://t2/announce", "udp://t3:80", "udp://t4:6969", "udp://t5:6969") },
            dht = { h ->
                dhtAsked += h
                if (h == b) DhtSwarm(seeds = 4, peers = 6, nodes = 8) else null
            },
            allowed = { true },
            scrape = { t, hashes ->
                scraped += t
                // two trackers see the same swarm: the largest count wins, never a sum
                when (t) {
                    "udp://t1:1337" -> mapOf(a to UdpScrape.Counts(10, 50, 5))
                    "udp://t3:80" -> mapOf(a to UdpScrape.Counts(12, 50, 8))
                    else -> emptyMap()
                }.filterKeys { it in hashes }
            },
        ).apply { dhtOn = { true } }
        val got = counter.count(listOf(a, b, c))
        assertEquals(Counted(12, 20), got[a])
        assertEquals(Counted(4, 10), got[b])
        assertTrue(c !in got)
        // only the 3 best UDP trackers, the HTTPS one is not scraped here
        assertEquals(setOf("udp://t1:1337", "udp://t3:80", "udp://t4:6969"), scraped.toSet())
        assertEquals(setOf(b, c), dhtAsked.toSet())
    }

    /** RS-26: the DHT is asked only once the user turns it on (+1 point at the bench of lot 4b). */
    @Test fun rs26TheDhtIsOffByDefault(): Unit = runBlocking {
        var dhtAsked = false
        val counter = SearchSourceCounter(
            trackers = { listOf("udp://t1:1337") },
            dht = {
                dhtAsked = true
                DhtSwarm(seeds = 1, peers = 1, nodes = 1)
            },
            allowed = { true },
            scrape = { _, _ -> mapOf(a to UdpScrape.Counts(3, 0, 1)) },
        )
        val got = counter.count(listOf(a, b))
        assertEquals(Counted(3, 4), got[a])
        assertTrue(b !in got)
        assertEquals(false, dhtAsked)
    }

    @Test fun nothingAskedWhenNotAllowed(): Unit = runBlocking {
        var asked = false
        val counter = SearchSourceCounter(
            trackers = {
                asked = true
                listOf("udp://t1:1337")
            },
            dht = {
                asked = true
                null
            },
            allowed = { false },
            scrape = { _, _ ->
                asked = true
                emptyMap()
            },
        ).apply { dhtOn = { true } }
        assertTrue(counter.count(listOf(a)).isEmpty())
        assertTrue(!asked)
    }

    @Test fun aSlowDhtLookupDoesNotLoseTheQuickOnes(): Unit = runBlocking {
        val counter = SearchSourceCounter(
            trackers = { emptyList() },
            dht = { h ->
                if (h == a) delay(60_000)
                if (h == a) null else DhtSwarm(1, 1, 3)
            },
            allowed = { true },
            scrape = { _, _ -> emptyMap() },
            dhtWaitMs = 500,
        ).apply { dhtOn = { true } }
        // one lookup at a time: the quick ones before the slow one are kept
        val got = counter.count(listOf(b, c, a))
        assertEquals(setOf(b, c), got.keys)
    }

    @Test fun aFinishedTorrentWithoutPeersGoesToTheDhtAndFewDhtLookupsPerRound(): Unit = runBlocking {
        val dhtAsked = Collections.synchronizedList(mutableListOf<String>())
        val hashes = List(10) { "%040x".format(it + 1) }
        val counter = SearchSourceCounter(
            trackers = { listOf("udp://t1:1337") },
            dht = { h ->
                dhtAsked += h
                DhtSwarm(2, 3, 8)
            },
            allowed = { true },
            scrape = { _, _ -> mapOf(hashes[0] to UdpScrape.Counts(0, 900, 0)) },
        ).apply { dhtOn = { true } }
        val got = counter.count(hashes)
        assertEquals(Counted(2, 5), got[hashes[0]])
        assertEquals(hashes.take(SearchSourceCounter.DHT_PER_ROUND), dhtAsked.toList())
    }
}
