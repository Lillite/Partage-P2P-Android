package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** TM-7: every server is asked for the sources of a new file at once, and never twice within 14 minutes. */
class PremierTourSourcesTest {
    private val servers = List(30) { ServerEntry("S$it", "192.0.2.${it + 1}", 4661) }

    private fun files(n: Int, from: Int = 0) = (from until from + n).map { i -> FirstRound.File("f$i", byteArrayOf(i.toByte(), (i shr 8).toByte()) + ByteArray(14) { (i * 7 + it).toByte() }, 1_000) }

    private class Run(val asks: SourceAsks = SourceAsks(null)) {
        val round = FirstRound(asks)
        val sent = ArrayList<Triple<Long, String, List<String>>>()
        var now = 10_000_000L

        fun run(seconds: Int, files: List<FirstRound.File>, servers: List<ServerEntry>, perPacket: Int = 30) = repeat(seconds) {
            now += 1_000
            for ((s, some) in round.step(now, files, { servers }, { perPacket })) sent += Triple(now, s.id, some.map { it.id })
        }

        fun check() {
            val pairs = sent.flatMap { (t, s, ids) -> ids.map { Triple(s, it, t) } }.groupBy { it.first to it.second }
            for ((k, l) in pairs) assertTrue("$k demandé deux fois", l.map { it.third }.zipWithNext().all { (a, b) -> b - a >= SourceAsks.AGAIN })
        }
    }

    @Test fun aServerListedTwiceIsAskedOnce() {
        val asks = SourceAsks(null)
        asks.alias = { if (it == "nom.example:4661") "198.51.100.7:4661" else null }
        val h = ByteArray(16) { 9 }
        asks.mark("nom.example:4661", listOf(h), 1_000)
        assertFalse(asks.due("198.51.100.7:4661", h, 2_000))
        assertFalse(asks.rested("198.51.100.7:4661", 2_000))
        assertTrue(asks.due("198.51.100.8:4661", h, 2_000))
    }

    @Test fun aNewFileIsAskedOfEveryServerWithinSeconds() {
        val r = Run()
        r.run(20, files(3), servers)
        assertEquals("one packet per server", 30, r.sent.size)
        assertEquals(servers.map { it.id }.toSet(), r.sent.map { it.second }.toSet())
        assertTrue("8 s for 30 servers (20 min before)", r.sent.last().first - r.sent.first().first <= 8_000)
        assertTrue("4 a second at most", r.sent.groupBy { it.first }.values.all { it.size <= FirstRound.SERVERS })
        assertEquals("the round is over", 0, r.round.waiting)
        r.run(60, files(3), servers)
        assertEquals("nothing more", 30, r.sent.size)
        r.check()
    }

    @Test fun pauseAndResumeAskNothingTwice() {
        val r = Run()
        repeat(20) { i -> r.run(30, if (i % 2 == 0) files(2) else emptyList(), servers) }
        assertEquals(30, r.sent.size)
        r.run(14 * 60, emptyList(), servers)
        r.run(20, files(2), servers)
        assertEquals("resumed later: asked again", 60, r.sent.size)
        r.check()
    }

    @Test fun manyFilesStaySpacedOnEachServer() {
        val r = Run()
        r.run(120, files(100), servers)
        assertEquals(30 * 100, r.sent.sumOf { it.third.size })
        assertTrue(r.sent.all { it.third.size <= 30 })
        val gaps = r.sent.groupBy { it.second }.values.flatMap { l -> l.map { it.first }.zipWithNext { a, b -> b - a } }
        assertTrue("15 s between two packets to a server", gaps.all { it >= SourceAsks.PACKET_GAP })
        r.check()
        // an old server takes one file per packet: the round ends all the same, the usual one goes on
        val old = Run()
        old.run(11 * 60, files(100), servers.take(1), perPacket = 1)
        assertEquals(0, old.round.waiting)
        assertTrue(old.sent.size in 30..41)
    }

    @Test fun whatWasAskedSurvivesARestart() {
        val dir = Files.createTempDirectory("demandes").toFile()
        try {
            val f = File(dir, "a.bin")
            val r = Run(SourceAsks(f))
            r.run(20, files(2), servers)
            r.asks.save(r.now)
            val again = SourceAsks(f).also { it.load(r.now + 60_000) }
            assertFalse(again.due(servers[3].id, files(1)[0].hash, r.now + 60_000))
            assertTrue(again.due(servers[3].id, files(1, from = 9)[0].hash, r.now + 60_000))
            assertTrue(again.due(servers[3].id, files(1)[0].hash, r.now + SourceAsks.AGAIN))
            // the phone's clock was set back: nothing stays silent for ever
            assertTrue(SourceAsks(f).also { it.load(5) }.due(servers[3].id, files(1)[0].hash, 5))
            // a damaged file is ignored
            f.writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(SourceAsks(f).also { it.load(r.now) }.due(servers[3].id, files(1)[0].hash, r.now))
        } finally { dir.deleteTree() }
    }

    @Test fun aServerThatHasOurFilesByTcpIsNotAskedByUdp() {
        val a = SourceAsks(null)
        val h = files(1)[0].hash
        a.loggedIn("s", 1_000_000)
        assertFalse(a.due("s", h, 1_000_000 + SourceAsks.AGAIN - 1))
        assertTrue(a.due("s", h, 1_000_000 + SourceAsks.AGAIN))
    }
}
