package fr.lillite.partage.bittorrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.security.MessageDigest
import kotlin.random.Random

/** RS-10 (BEP 33 scrape) and RS-11 (most seen first), without the network: a simulated DHT. */
class DhtScrapeTest {
    private fun ip(i: Int) = InetAddress.getByAddress(byteArrayOf(10, (i shr 16).toByte(), (i shr 8).toByte(), i.toByte()))

    @Test fun rs10BloomFilterMatchesLibtorrent() {
        // libtorrent's bloom_filter<256>::set uses the first 4 bytes of SHA-1(address), two 11-bit indexes
        val bf = ByteArray(Bep33.BYTES)
        val a = ip(1)
        Bep33.insert(bf, a)
        val k = MessageDigest.getInstance("SHA-1").digest(a.address)
        val i1 = ((k[0].toInt() and 0xff) or ((k[1].toInt() and 0xff) shl 8)) % 2048
        val i2 = ((k[2].toInt() and 0xff) or ((k[3].toInt() and 0xff) shl 8)) % 2048
        assertTrue(bf[i1 / 8].toInt() and (1 shl (i1 and 7)) != 0)
        assertTrue(bf[i2 / 8].toInt() and (1 shl (i2 and 7)) != 0)
        assertEquals(1, Bep33.estimate(bf))
        assertEquals(0, Bep33.estimate(ByteArray(Bep33.BYTES)))
    }

    @Test fun rs10EstimateIsCloseForRealSwarmSizes() {
        for (n in listOf(5, 50, 300, 1000)) {
            val bf = ByteArray(Bep33.BYTES)
            repeat(n) { Bep33.insert(bf, ip(it + 7)) }
            val e = Bep33.estimate(bf)
            assertTrue("$n estimé $e", kotlin.math.abs(e - n) <= maxOf(2, n / 10))
        }
    }

    @Test fun rs10MergedFiltersCountEachPeerOnce() {
        val a = ByteArray(Bep33.BYTES); val b = ByteArray(Bep33.BYTES)
        repeat(40) { Bep33.insert(a, ip(it)) }
        repeat(40) { Bep33.insert(b, ip(it + 20)) } // 20 in common
        val e = Bep33.estimate(Bep33.merge(listOf(a, b)))
        assertTrue("estimé $e", e in 57..63)
    }

    @Test fun rs10CompactNodesAreRead() {
        val id = ByteArray(20) { it.toByte() }
        val v4 = id + byteArrayOf(1, 2, 3, 4) + byteArrayOf(0x1a, 0xe1.toByte())
        val n = parseCompactNodes(v4 + v4.copyOf(10), v6 = false) // a truncated second entry is ignored
        assertEquals(1, n.size)
        assertEquals("1.2.3.4", n[0].host); assertEquals(6881, n[0].port); assertTrue(n[0].id!!.contentEquals(id))
        val v6 = id + ByteArray(15) + byteArrayOf(1) + byteArrayOf(0, 80)
        assertEquals("0:0:0:0:0:0:0:1", parseCompactNodes(v6, v6 = true).single().host)
        assertTrue(parseCompactNodes(id + byteArrayOf(1, 2, 3, 4, 0, 0), v6 = false).isEmpty()) // port 0
    }

    /** A simulated DHT: 400 nodes with random ids; the 8 closest to the torrent keep its peers. */
    private class FakeDht(target: ByteArray, seeds: Int, peers: Int) {
        val nodes = List(400) { DhtNode(Random(it).nextBytes(20), "10.0.${it / 250}.${it % 250 + 1}", 6881) }
        val holders = ScrapeLookup.closest(nodes, target, 8).map { it.key }.toSet()
        val bfsd = ByteArray(Bep33.BYTES).also { f -> repeat(seeds) { Bep33.insert(f, InetAddress.getByAddress(byteArrayOf(1, 1, (it shr 8).toByte(), it.toByte()))) } }
        val bfpe = ByteArray(Bep33.BYTES).also { f -> repeat(peers) { Bep33.insert(f, InetAddress.getByAddress(byteArrayOf(2, 2, (it shr 8).toByte(), it.toByte()))) } }
        val asked = ArrayList<DhtNode>()
        fun answer(n: DhtNode, target: ByteArray): Triple<List<DhtNode>, ByteArray?, ByteArray?> {
            asked += n
            // each node knows the 8 nodes closest to the target among a slice of the network
            val slice = nodes.filterIndexed { i, _ -> (i + n.port + n.host.hashCode()) % 5 == 0 }
            val hold = n.key in holders
            return Triple(ScrapeLookup.closest(slice, target, 8), if (hold) bfsd else null, if (hold) bfpe else null)
        }
    }

    @Test fun rs10LookupReachesTheClosestNodesAndEstimatesTheSwarm() = runBlocking {
        val target = Random(99).nextBytes(20)
        val dht = FakeDht(target, seeds = 120, peers = 40)
        lateinit var scraper: DhtScraper
        scraper = DhtScraper(
            send = { n, t, seq -> val (nodes, s, p) = dht.answer(n, t); Thread { scraper.onAnswer(seq, nodes, s, p) }.start(); true },
            startNodes = { dht.nodes.shuffled(Random(1)).take(16) },
        )
        val swarm = scraper.scrape(target.joinToString("") { "%02x".format(it) })
        assertNotNull(swarm)
        assertTrue("sources estimées ${swarm!!.seeds}", swarm.seeds in 110..130)
        assertTrue("téléchargeurs estimés ${swarm.peers}", swarm.peers in 35..45)
        assertTrue("au plus 32 questions : ${dht.asked.size}", dht.asked.size <= 32)
        assertEquals("aucun nœud interrogé deux fois", dht.asked.size, dht.asked.toSet().size)
    }

    @Test fun rs10UnansweredScrapeEndsWithoutResult() = runBlocking {
        val scraper = DhtScraper(send = { _, _, _ -> true }, startNodes = { List(5) { DhtNode(Random(it).nextBytes(20), "10.1.1.$it", 1) } }, questionTimeoutMs = 100)
        val t0 = System.nanoTime()
        assertNull(scraper.scrape("00".repeat(20), deadlineMs = 5_000))
        assertTrue("fin dès que tous les nœuds ont expiré", (System.nanoTime() - t0) / 1_000_000 < 3_000)
        assertFalse(scraper.owns(DhtScraper.SEQ_BASE))
        assertNull(DhtScraper(send = { _, _, _ -> true }, startNodes = { emptyList() }).scrape("zz"))
    }

    @Test fun rs10TimedOutAnswerIsCountedAsTimeout() = runBlocking {
        lateinit var scraper: DhtScraper
        scraper = DhtScraper(
            send = { _, _, seq -> Thread { scraper.onTimeout(seq) }.start(); true },
            startNodes = { List(3) { DhtNode(Random(it).nextBytes(20), "10.2.2.$it", 1) } },
        )
        val t0 = System.nanoTime()
        assertNull(scraper.scrape("11".repeat(20)))
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3_000)
    }

    @Test fun rs11MostSeenFirstThenNewest() = runBlocking {
        val q = PopularQueue(capacity = 3)
        q.offer("a"); q.offer("b"); q.offer("c")
        assertTrue(q.bump("a")); assertTrue(q.bump("a")); assertTrue(q.bump("c"))
        assertFalse(q.offer("a"))
        assertFalse(q.bump("z"))
        assertEquals(listOf("a", "c", "b"), List(3) { q.receive() })
        // full: the least seen and oldest goes
        q.offer("x"); q.offer("y"); q.offer("z"); q.bump("x"); q.offer("w")
        assertFalse("y, le moins vu et le plus ancien, est sorti", "y" in q)
        assertEquals(listOf("x", "w", "z"), List(3) { q.poll() })
        assertNull(q.poll())
    }

    @Test fun rs11ArrivalOrderForTheBench() = runBlocking {
        val q = PopularQueue(popularFirst = false)
        q.offer("a"); q.offer("b"); q.bump("b"); q.bump("b")
        assertEquals(listOf("a", "b"), List(2) { q.receive() })
        // full, in arrival order: the oldest goes, like the queue before RS-11
        val f = PopularQueue(capacity = 2, popularFirst = false)
        f.offer("1"); f.offer("2"); f.offer("3")
        assertEquals(listOf("2", "3"), List(2) { f.receive() })
        q.close()
        assertNull(q.receive())
    }

    @Test fun rs11WakeUpTokensDoNotPileUp() = runBlocking {
        val q = PopularQueue(capacity = 10)
        repeat(100_000) { q.offer("h$it") } // a saturated queue: only 10 waiting, 10 tokens
        val got = List(10) { q.receive() }
        assertEquals(10, got.toSet().size)
        assertNull(kotlinx.coroutines.withTimeoutOrNull(300) { q.receive() })
    }

    @Test fun rs10ScrapeNumbersFitIn32Bits() {
        // libtorrent carries the request number as a pointer: 32 bits on armeabi-v7a
        assertTrue(DhtScraper.SEQ_BASE + 1_000_000_000L < Int.MAX_VALUE.toLong())
    }

    @Test fun rs10NodesThatAnswerWithoutPeersMeanZeroNotUnknown() {
        val target = ByteArray(20)
        val l = ScrapeLookup(target)
        assertNull(l.result())
        val n = DhtNode(ByteArray(20) { 1 }, "10.9.9.9", 1)
        l.add(listOf(n))
        assertEquals(n, l.next())
        l.onAnswer(n, emptyList(), null, null)
        assertEquals(DhtSwarm(0, 0, 0), l.result())
    }

    @Test fun rs10ScrapeWaitsForTheRoutingTable() = runBlocking {
        var calls = 0
        lateinit var scraper: DhtScraper
        scraper = DhtScraper(
            send = { _, _, seq -> Thread { scraper.onAnswer(seq, emptyList(), null, null) }.start(); true },
            startNodes = { if (++calls < 3) emptyList() else listOf(DhtNode(ByteArray(20), "10.3.3.3", 1)) },
        )
        assertEquals(DhtSwarm(0, 0, 0), scraper.scrape("22".repeat(20), deadlineMs = 4_000))
        assertTrue(calls >= 3)
    }
}
