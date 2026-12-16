package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.Bencode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.random.Random

/** Lot 11 of the RS spec: the index at full power (RS-49 to RS-53), without libtorrent. */
class IndexFullPowerTest {
    private enum class Peer { GOOD, REJECTS, WRONG_DATA, NO_EXTENSION, NO_UT_METADATA }

    /** A peer that serves [info] by BEP 9, or misbehaves as asked. Returns its port. */
    private fun peer(info: ByteArray, hash: ByteArray, mode: Peer = Peer.GOOD, theirUt: Int = 2): Int {
        val server = ServerSocket(0)
        Thread {
            server.use { srv ->
                srv.accept().use { s ->
                    val input = DataInputStream(s.getInputStream())
                    val out = DataOutputStream(s.getOutputStream())
                    input.readFully(ByteArray(68))
                    val hs = Bep9Fetcher.handshake(hash, Random.nextBytes(20))
                    if (mode == Peer.NO_EXTENSION) hs[25] = 0
                    out.write(hs)
                    fun send(ext: Int, payload: ByteArray) {
                        out.writeInt(2 + payload.size); out.writeByte(20); out.writeByte(ext); out.write(payload); out.flush()
                    }
                    // Noise first, as real peers do: a bitfield and an unchoke.
                    out.writeInt(3); out.writeByte(5); out.write(byteArrayOf(0x7f, 0)); out.writeInt(1); out.writeByte(1)
                    val m = if (mode == Peer.NO_UT_METADATA) emptyMap<String, Any>() else mapOf("ut_metadata" to theirUt)
                    send(0, Bencode.encode(mapOf("m" to m, "metadata_size" to info.size)))
                    // Read until the reader hangs up before closing: closing with its messages still
                    // unread makes the kernel send a reset, which the reader may see before our last
                    // message (« Connection reset », PROTOCOL instead of the expected failure, #145).
                    fun drain() {
                        s.soTimeout = 10_000
                        runCatching { while (input.read() >= 0) Unit }
                    }
                    if (mode == Peer.NO_EXTENSION || mode == Peer.NO_UT_METADATA) { drain(); return@use }
                    // Their extension handshake, then one request per piece.
                    if (!answerPieces(input, info, mode, theirUt, ::send)) { drain(); return@use }
                    runCatching { input.read() }
                }
            }
        }.apply { isDaemon = true }.start()
        return server.localPort
    }

    /** Answers each metadata request of the reader; false when the peer stops early ([Peer.REJECTS]). */
    private fun answerPieces(input: DataInputStream, info: ByteArray, mode: Peer, theirUt: Int, send: (Int, ByteArray) -> Unit): Boolean {
        val pieces = (info.size + Bep9Fetcher.PIECE - 1) / Bep9Fetcher.PIECE
        var answered = 0
        while (answered < pieces) {
            val len = input.readInt()
            val body = ByteArray(len).also { input.readFully(it) }
            if (body[0].toInt() != 20 || body[1].toInt() != theirUt) continue
            @Suppress("UNCHECKED_CAST")
            val req = Bencode.decode(body.copyOfRange(2, body.size)) as Map<String, Any>
            val i = (req["piece"] as Long).toInt()
            if (mode == Peer.REJECTS) { send(Bep9Fetcher.OUR_UT_METADATA, Bencode.encode(mapOf("msg_type" to 2, "piece" to i))); return false }
            val from = i * Bep9Fetcher.PIECE
            val data = info.copyOfRange(from, minOf(info.size, from + Bep9Fetcher.PIECE))
            if (mode == Peer.WRONG_DATA) data[0] = (data[0] + 1).toByte()
            send(Bep9Fetcher.OUR_UT_METADATA, Bencode.encode(mapOf("msg_type" to 1, "piece" to i, "total_size" to info.size)) + data)
            answered++
        }
        return true
    }

    private fun info(size: Int): ByteArray {
        val name = "Un film libre.mkv"
        val pad = "x".repeat(maxOf(0, size - 80))
        return Bencode.encode(mapOf("length" to 123456L, "name" to name, "piece length" to 16384, "pieces" to ByteArray(20), "zz" to pad))
    }

    private fun sha1(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b)

    @Test fun rs50ReadsTheMetadataFromAPeerAndChecksIt() {
        // 40 kB: three pieces, the last one short.
        val info = info(40_000)
        val hash = sha1(info)
        val r = Bep9Fetcher().fetch(hash, "127.0.0.1", peer(info, hash))
        assertTrue(r is Bep9Fetcher.Result.Ok)
        assertArrayEquals(info, (r as Bep9Fetcher.Result.Ok).info)
        // A v2 torrent as the DHT samples it (SHA-256 cut to 20 bytes) is accepted too.
        val v2 = MessageDigest.getInstance("SHA-256").digest(info).copyOf(20)
        assertTrue(Bep9Fetcher.matches(v2, info))
    }

    @Test fun rs50RefusesWhatIsNotTheTorrent() {
        val info = info(20_000)
        val hash = sha1(info)
        fun why(mode: Peer) = (Bep9Fetcher().fetch(hash, "127.0.0.1", peer(info, hash, mode)) as Bep9Fetcher.Result.Failed).why
        assertEquals(Bep9Fetcher.Failure.BAD_HASH, why(Peer.WRONG_DATA))
        assertEquals(Bep9Fetcher.Failure.REJECTED, why(Peer.REJECTS))
        assertEquals(Bep9Fetcher.Failure.NO_EXTENSION, why(Peer.NO_EXTENSION))
        assertEquals(Bep9Fetcher.Failure.NO_METADATA, why(Peer.NO_UT_METADATA))
        // Nobody listening.
        val closed = ServerSocket(0).let { val p = it.localPort; it.close(); p }
        assertEquals(Bep9Fetcher.Failure.CONNECT, (Bep9Fetcher(connectTimeoutMs = 500).fetch(hash, "127.0.0.1", closed) as Bep9Fetcher.Result.Failed).why)
    }

    @Test fun rs50RefusesAnInfoDictionaryTooBig() {
        val info = info(20_000)
        val hash = sha1(info)
        val r = Bep9Fetcher(maxMetadata = 10_000).fetch(hash, "127.0.0.1", peer(info, hash))
        assertEquals(Bep9Fetcher.Failure.TOO_BIG, (r as Bep9Fetcher.Result.Failed).why)
    }

    @Test fun rs50PeerSearchStopsOnceEnoughPeersAreKnown() = runBlocking {
        val target = Random.nextBytes(20)
        val hex = target.joinToString("") { "%02x".format(it) }
        val nodes = List(40) { DhtNode(Random(it).nextBytes(20), "10.2.0.$it", 6881) }
        var asked = 0
        lateinit var scraper: DhtScraper
        scraper = DhtScraper(
            send = { _, _, _ -> false },
            startNodes = { nodes.take(8) },
            sendGetPeers = { n, _, seq ->
                asked++
                val i = n.host.substringAfterLast('.').toInt()
                // Each node gives 4 peers and its name for the torrent.
                val values = List(4) { "192.0.2.${i * 4 + it}" to 6881 }
                Thread { scraper.onAnswer(seq, nodes.drop(8), null, null, values, "Nom annoncé") }.start()
                true
            },
        )
        val found = scraper.findPeers(hex, enough = 16)!!
        assertTrue(found.answered)
        assertTrue(found.peers.size >= 16)
        assertEquals("Nom annoncé", found.name)
        assertTrue("arrêtée tôt : $asked questions", asked < 32)
    }

    @Test fun rs50TheSamplingNodeIsAskedOnceAndAlone() = runBlocking {
        val hex = Random.nextBytes(20).joinToString("") { "%02x".format(it) }
        val source = DhtNode(null, "198.51.100.9", 6881)
        val askedHosts = ArrayList<String>()
        lateinit var scraper: DhtScraper
        scraper = DhtScraper(
            send = { _, _, _ -> false },
            // The routing table is never used for a question to the source.
            startNodes = { List(8) { DhtNode(Random(it).nextBytes(20), "10.3.0.$it", 6881) } },
            sendGetPeers = { n, _, seq ->
                synchronized(askedHosts) { askedHosts += n.host }
                val closer = List(8) { DhtNode(Random(100 + it).nextBytes(20), "10.4.0.$it", 6881) }
                Thread { scraper.onAnswer(seq, closer, null, null, listOf("192.0.2.50" to 51413), null) }.start()
                true
            },
        )
        val found = scraper.askNode(hex, source)!!
        assertEquals(listOf("198.51.100.9"), askedHosts)
        assertEquals(listOf("192.0.2.50" to 51413), found.peers)
        assertTrue(found.answered)
    }

    @Test fun rs50ASilentSourceEndsTheQuestionWithoutPeers() = runBlocking {
        val hex = Random.nextBytes(20).joinToString("") { "%02x".format(it) }
        var asked = 0
        val scraper = DhtScraper(
            send = { _, _, _ -> false },
            startNodes = { emptyList() },
            questionTimeoutMs = 200,
            sendGetPeers = { _, _, _ -> asked++; true },
        )
        val found = scraper.askNode(hex, DhtNode(null, "198.51.100.10", 6881), deadlineMs = 2_000)!!
        assertEquals(1, asked)
        assertTrue(found.peers.isEmpty())
        assertFalse(found.answered)
    }

    @Test fun rs50HintsAreUsedOnceAndTheOldestForgotten() {
        val hints = PeerHints(max = 2)
        hints.put("AA".repeat(20), "198.51.100.1", 6881)
        hints.put("bb".repeat(20), "198.51.100.2", 6881)
        hints.put("cc".repeat(20), "198.51.100.3", 6881)
        hints.put("dd".repeat(20), "198.51.100.4", 0) // no port: not a usable hint
        assertEquals(2, hints.size)
        assertNull(hints.take("aa".repeat(20)))
        assertEquals("198.51.100.2" to 6881, hints.take("BB".repeat(20)))
        assertNull(hints.take("bb".repeat(20)))
        assertEquals("198.51.100.3" to 6881, hints.take("cc".repeat(20)))
    }

    @Test fun rs50PeersOfAGetPeersAnswerAreRead() {
        val v4 = byteArrayOf(192.toByte(), 0, 2, 7, 0x1a, 0xe1.toByte())
        val v6 = ByteArray(16).also { it[0] = 0x20; it[1] = 0x01; it[15] = 1 } + byteArrayOf(0x1a, 0xe1.toByte())
        val zeroPort = byteArrayOf(192.toByte(), 0, 2, 8, 0, 0)
        assertEquals(listOf("192.0.2.7" to 6881, "2001:0:0:0:0:0:0:1" to 6881), parseCompactPeers(listOf(v4, v6, zeroPort, ByteArray(3))))
    }

    @Test fun rs51rs52PaceClimbsWhileItPaysAndHalvesWhenHot() {
        val p = IndexPace()
        assertEquals(META_WORKERS_BOOSTED, p.workers)
        assertEquals(CRAWL_RATE_BOOSTED, p.rate)
        repeat(20) { p.adjust(fetched = p.workers * 10L, queueFull = false, hot = false, lowMemory = false) }
        assertEquals(META_WORKERS_MAX, p.workers)
        assertEquals(CRAWL_RATE_MAX, p.rate)
        // The queue is full: no more samples than the metadata stage can take.
        p.adjust(fetched = p.workers * 10L, queueFull = true, hot = false, lowMemory = false)
        assertEquals(CRAWL_RATE_MAX - IndexPace.STEP_RATE, p.rate)
        // Fewer torrents per worker: fewer workers.
        p.adjust(fetched = p.workers * 2L, queueFull = false, hot = false, lowMemory = false)
        assertEquals(META_WORKERS_MAX - IndexPace.STEP_WORKERS, p.workers)
        // The phone warms up: half at once.
        val before = p.workers
        p.adjust(fetched = 1000, queueFull = false, hot = true, lowMemory = false)
        assertEquals(before / 2, p.workers)
        p.adjust(fetched = 1000, queueFull = false, hot = false, lowMemory = true)
        assertEquals(maxOf(META_WORKERS_BOOSTED, before / 4), p.workers)
        p.reset()
        assertEquals(META_WORKERS_BOOSTED, p.workers)
    }

    @Test fun rs53TorrentsWithoutPeersGetOneSecondChance() {
        val parked = ParkedHashes(delayMs = 1000)
        assertTrue(parked.park("a", now = 0))
        assertTrue(parked.park("b", now = 10))
        assertTrue(parked.due(10, now = 500).isEmpty())
        assertEquals(listOf("a"), parked.due(10, now = 1005))
        assertEquals(listOf("b"), parked.due(10, now = 1100))
        // Still nobody the second time: dropped.
        assertFalse(parked.park("a", now = 2000))
        assertEquals(0, parked.size)
        assertTrue(parked.park("a", now = 3000))
    }

    @Test fun rs49FunnelCountsEachStepAndEachFailure() {
        val f = IndexFunnel()
        f.queued.addAndGet(5); f.tried.addAndGet(4); f.withPeers.incrementAndGet(); f.noPeers.incrementAndGet()
        f.fail(Bep9Fetcher.Failure.CONNECT); f.fail(Bep9Fetcher.Failure.CONNECT); f.fail(Bep9Fetcher.Failure.TIMEOUT)
        val s = f.snapshot()
        assertEquals(5, s.queued)
        assertEquals(4, s.tried)
        assertEquals(mapOf("CONNECT" to 2L, "TIMEOUT" to 1L), s.failures)
        assertNull(s.failures["BAD_HASH"])
    }

    @Test fun rs50APeerNeverHoldsAThreadPastTheTotalTime() {
        // Handshake then one byte every 300 ms: each read is quick, the whole is not.
        val hash = Random.nextBytes(20)
        val server = ServerSocket(0)
        Thread {
            server.use { srv ->
                srv.accept().use { s ->
                    DataInputStream(s.getInputStream()).readFully(ByteArray(68))
                    s.getOutputStream().write(Bep9Fetcher.handshake(hash, Random.nextBytes(20)))
                    runCatching { repeat(100) { s.getOutputStream().write(0); Thread.sleep(300) } }
                }
            }
        }.apply { isDaemon = true }.start()
        val t0 = System.nanoTime()
        val r = Bep9Fetcher(readTimeoutMs = 5_000, totalTimeoutMs = 1_500).fetch(hash, "127.0.0.1", server.localPort)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(r is Bep9Fetcher.Result.Failed)
        assertTrue("tenu $ms ms", ms < 4_000)
    }

    @Test fun rs50AbsurdLengthsAreFailuresNotCrashes() {
        // A bencoded string claiming 2^31-1 bytes: refused as malformed, never an exception of another kind.
        val bad = "d1:m2147483647:x".toByteArray()
        assertTrue(runCatching { Bencode.decodePrefix(bad) }.exceptionOrNull() is Bencode.Malformed)
        // An extended message larger than a piece needs.
        val hash = Random.nextBytes(20)
        val server = ServerSocket(0)
        Thread {
            server.use { srv ->
                srv.accept().use { s ->
                    DataInputStream(s.getInputStream()).readFully(ByteArray(68))
                    val out = DataOutputStream(s.getOutputStream())
                    out.write(Bep9Fetcher.handshake(hash, Random.nextBytes(20)))
                    out.writeInt(200_000); out.writeByte(20); out.flush()
                    runCatching { s.getInputStream().read() }
                }
            }
        }.apply { isDaemon = true }.start()
        val r = Bep9Fetcher().fetch(hash, "127.0.0.1", server.localPort)
        assertEquals(Bep9Fetcher.Failure.PROTOCOL, (r as Bep9Fetcher.Result.Failed).why)
    }

    @Test fun rs50OnlyPublicAddressesAreAsked() {
        listOf("127.0.0.1", "10.1.2.3", "192.168.1.1", "172.16.0.9", "169.254.1.1", "224.0.0.1", "::1", "fe80::1", "fd00::5", "0.0.0.0")
            .forEach { assertFalse(it, Bep9Fetcher.isPublic(it)) }
        listOf("93.184.216.34", "2001:4860:4860::8888", "100.64.1.1").forEach { assertTrue(it, Bep9Fetcher.isPublic(it)) }
    }

    @Test fun rs53AHashParkedAgainGoesToTheEnd() {
        val parked = ParkedHashes(delayMs = 1000)
        parked.park("a", now = 0)
        parked.park("b", now = 100)
        parked.park("a", now = 200) // heard of again before its turn
        assertEquals(listOf("b"), parked.due(10, now = 1150))
        assertEquals(listOf("a"), parked.due(10, now = 1250))
    }
}
