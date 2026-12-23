package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.Bencode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy
import java.net.URL
import java.util.Collections

/** RS-46: the BEP 17 seeds that libtorrent 2 no longer reads. */
@OptIn(ExperimentalCoroutinesApi::class)
class Bep17SeedsTest {
    private val hash = ByteArray(20) { (it * 13).toByte() }

    @Test fun theHttpSeedsOfATorrentAreRead() {
        val t = Bencode.encode(mapOf("announce" to "http://t/a", "httpseeds" to listOf("http://seed.example/seed.php", "ftp://x/y", "https://b.example/s")))
        assertEquals(listOf("http://seed.example/seed.php", "https://b.example/s"), Bep17Seeds.httpSeedsOf(t))
        // a single string, and none
        assertEquals(listOf("http://one.example/s"), Bep17Seeds.httpSeedsOf(Bencode.encode(mapOf("httpseeds" to "http://one.example/s"))))
        assertTrue(Bep17Seeds.httpSeedsOf(Bencode.encode(mapOf("announce" to "http://t/a"))).isEmpty())
        assertTrue(Bep17Seeds.httpSeedsOf("pas un torrent".toByteArray()).isEmpty())
        // an address that is no URL is left out (it would stop the worker at each try)
        assertEquals(listOf("http://ok.example/s"), Bep17Seeds.httpSeedsOf(Bencode.encode(mapOf("httpseeds" to listOf("http://bad host/|x", "http://ok.example/s")))))
    }

    @Test fun theRequestCarriesTheHashByteByByteAndThePiece() {
        val u = Bep17Seeds.requestUrl("http://seed.example/seed.php", ByteArray(20) { 0x0f }, 7).toString()
        assertEquals("http://seed.example/seed.php?info_hash=" + "%0F".repeat(20) + "&piece=7", u)
        assertTrue(Bep17Seeds.requestUrl("http://s.example/x?k=1", hash, 0).toString().startsWith("http://s.example/x?k=1&info_hash="))
    }

    private class FakeHost(val target: Bep17Seeds.Target, pieces: List<Int>) : Bep17Seeds.Host {
        val wanted = Collections.synchronizedList(pieces.toMutableList())
        val delivered = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
        var downloading = true
        override fun seededTorrents() = if (downloading) listOf(target) else emptyList()
        override fun piecesToFetch(id: String) = wanted.toList()
        override fun deliver(id: String, piece: Int, data: ByteArray) {
            delivered += piece to data.size
            wanted.remove(piece)
        }
        override fun proxy(): Proxy = Proxy.NO_PROXY
    }

    @Test fun piecesAreFetchedAndHandedToTheEngineTheLastOneShorter() = runTest {
        val target = Bep17Seeds.Target("t", hash, listOf("http://seed.example/s"), pieceLength = 16, totalSize = 40)
        val host = FakeHost(target, listOf(0, 1, 2))
        val asked = mutableListOf<URL>()
        val seeds = Bep17Seeds(this, host, { u, _, _ ->
            asked += u
            val piece = u.query.substringAfter("piece=").toInt()
            Bep17Seeds.Answer(200, ByteArray(target.pieceSize(piece)))
        }, StandardTestDispatcher(testScheduler))
        seeds.step()
        runCurrent()
        assertEquals(listOf(0 to 16, 1 to 16, 2 to 8), host.delivered.toList())
        assertEquals(3, seeds.piecesDelivered)
        seeds.stopAll()
    }

    @Test fun a503IsWaitedOutAndAWrongSizeIsNeverDelivered() = runTest {
        val target = Bep17Seeds.Target("t", hash, listOf("http://seed.example/s"), pieceLength = 16, totalSize = 32)
        val host = FakeHost(target, listOf(0))
        var calls = 0
        val seeds = Bep17Seeds(this, host, { _, _, _ ->
            calls++
            when (calls) {
                1 -> Bep17Seeds.Answer(503, "120".toByteArray())
                2 -> Bep17Seeds.Answer(200, ByteArray(5))
                else -> Bep17Seeds.Answer(200, ByteArray(16))
            }
        }, StandardTestDispatcher(testScheduler))
        seeds.step()
        runCurrent()
        assertEquals(1, calls)
        // the server asked for 120 s: nothing before
        advanceTimeBy(119_000)
        assertEquals(1, calls)
        advanceTimeBy(2_000)
        assertEquals(2, calls)
        assertTrue(host.delivered.isEmpty())
        advanceTimeBy(Bep17Seeds.RETRY_MS + 1_000)
        assertEquals(listOf(0 to 16), host.delivered.toList())
        seeds.stopAll()
    }

    @Test fun aPausedTorrentStopsItsWorkerEvenBetweenQuickAnswers() = runTest {
        val target = Bep17Seeds.Target("t", hash, listOf("http://seed.example/s"), pieceLength = 16, totalSize = 16 * 100)
        val host = FakeHost(target, (0 until 100).toList())
        lateinit var seeds: Bep17Seeds
        seeds = Bep17Seeds(this, host, { u, _, _ ->
            val piece = u.query.substringAfter("piece=").toInt()
            // the user pauses the torrent after the third piece
            if (piece == 2) {
                host.downloading = false
                seeds.step()
            }
            Bep17Seeds.Answer(200, ByteArray(16))
        }, StandardTestDispatcher(testScheduler))
        seeds.step()
        runCurrent()
        assertEquals(3, host.delivered.size)
    }

    @Test fun busyAnswersAreNeverFailures() = runTest {
        val target = Bep17Seeds.Target("t", hash, listOf("http://seed.example/s"), pieceLength = 16, totalSize = 16)
        val host = FakeHost(target, listOf(0))
        var calls = 0
        val seeds = Bep17Seeds(this, host, { _, _, _ ->
            calls++
            if (calls <= Bep17Seeds.MAX_FAILURES + 3) Bep17Seeds.Answer(503, "1".toByteArray()) else Bep17Seeds.Answer(200, ByteArray(16))
        }, StandardTestDispatcher(testScheduler))
        seeds.step()
        advanceTimeBy(60_000)
        assertEquals(listOf(0 to 16), host.delivered.toList())
        seeds.stopAll()
    }

    @Test fun aFewWorkersAtOnceAndAnAnswerReadNoFurtherThanThePiece() = runTest {
        val target = Bep17Seeds.Target("t", hash, List(10) { "http://s$it.example/s" }, pieceLength = 16, totalSize = 16 * 50)
        val host = FakeHost(target, (0 until 50).toList())
        val limits = Collections.synchronizedList(mutableListOf<Int>())
        val seeds = Bep17Seeds(this, host, { _, _, max ->
            limits += max
            Bep17Seeds.Answer(503, "600".toByteArray())
        }, StandardTestDispatcher(testScheduler))
        seeds.step()
        runCurrent()
        assertEquals(Bep17Seeds.MAX_WORKERS, limits.size)
        assertTrue(limits.all { it == 17 })
        seeds.stopAll()
    }

    @Test fun aPausedTorrentFreesItsSlotsForAnotherOne() = runTest {
        val a = Bep17Seeds.Target("a", hash, List(Bep17Seeds.MAX_WORKERS) { "http://a$it.example/s" }, pieceLength = 16, totalSize = 16 * 10)
        val b = Bep17Seeds.Target("b", hash, listOf("http://b.example/s"), pieceLength = 16, totalSize = 16 * 10)
        var targets = listOf(a, b)
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val host = object : Bep17Seeds.Host {
            override fun seededTorrents() = targets
            override fun piecesToFetch(id: String) = (0 until 10).toList()
            override fun deliver(id: String, piece: Int, data: ByteArray) = Unit
            override fun proxy(): Proxy = Proxy.NO_PROXY
        }
        val seeds = Bep17Seeds(this, host, { u, _, _ ->
            asked += u.host
            Bep17Seeds.Answer(503, "60".toByteArray())
        }, StandardTestDispatcher(testScheduler))
        seeds.step()
        runCurrent()
        // the cap is taken by a: b waits
        assertTrue(asked.none { it == "b.example" })
        // a is paused: its workers stop, b gets a slot
        targets = listOf(b)
        seeds.step()
        runCurrent()
        asked.clear()
        advanceTimeBy(61_000)
        assertEquals(listOf("b.example"), asked.toSet().toList())
        seeds.stopAll()
    }

    @Test fun aSeedThatKeepsFailingIsLeftAlone() = runTest {
        val target = Bep17Seeds.Target("t", hash, listOf("http://seed.example/s"), pieceLength = 16, totalSize = 32)
        val host = FakeHost(target, listOf(0, 1))
        var calls = 0
        val seeds = Bep17Seeds(this, host, { _, _, _ ->
            calls++
            Bep17Seeds.Answer(404, ByteArray(0))
        }, StandardTestDispatcher(testScheduler))
        seeds.step()
        advanceTimeBy(Bep17Seeds.RETRY_MS * (Bep17Seeds.MAX_FAILURES + 2))
        assertEquals(Bep17Seeds.MAX_FAILURES, calls)
        // and not started again
        seeds.step()
        advanceTimeBy(Bep17Seeds.RETRY_MS * 3)
        assertEquals(Bep17Seeds.MAX_FAILURES, calls)
    }
}
