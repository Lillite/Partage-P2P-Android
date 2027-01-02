package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.bittorrent.DhtIndex
import fr.lillite.partage.bittorrent.FullScrape
import fr.lillite.partage.bittorrent.TorrentFileEntry
import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** IP-1, IP-3, IP-4: the I2P catalogue (full scrape of I2P trackers, hashes heard on the I2P DHT, its own search source). */
class I2pCatalogueTest {
    private fun h(i: Int) = "%040x".format(i)

    private fun dir(): File = Files.createTempDirectory("i2pcat").toFile()

    private var clock = 1_000_000_000_000L

    private fun catalogue(d: File = dir(), open: (String) -> FullScrape.Reply = { error("pas de réseau") }) =
        I2pCatalogue(d, open, DhtIndex(File(d, "i2p-index.jsonl"), disk = null), now = { clock })

    private fun preview(name: String, private: Boolean = false, files: List<String> = listOf("$name.mkv")) = TorrentPreview(
        id = "x", v1Hash = null, v2Hash = null, name = name, totalSize = 1_000_000, pieceLength = 16_384, pieces = 62,
        isPrivate = private, files = files.mapIndexed { i, p -> TorrentFileEntry(i, p, 1_000_000L / files.size, padding = false) },
        torrentBytes = ByteArray(0),
    )

    /** A full scrape as opentracker answers it: « files » with one dictionary per 20-byte hash. */
    private fun fullScrape(vararg torrents: Triple<Int, Int, Int>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("d5:filesd".toByteArray())
        for ((i, seeds, peers) in torrents) {
            out.write("20:".toByteArray())
            out.write(ByteArray(20).also { b -> b[19] = i.toByte() })
            out.write("d8:completei${seeds}e10:incompletei${peers}ee".toByteArray())
        }
        out.write("ee".toByteArray())
        return out.toByteArray()
    }

    @Test fun scrapeAddressesOfI2pTrackers() {
        assertEquals("http://abc.b32.i2p/s", I2pCatalogue.scrapeUrl("http://abc.b32.i2p/a"))
        assertEquals("http://tracker2.postman.i2p/scrape.php", I2pCatalogue.scrapeUrl("http://tracker2.postman.i2p/announce.php"))
        assertEquals("http://t.i2p:7331/scrape", I2pCatalogue.scrapeUrl("http://t.i2p:7331/announce"))
        // never a clearnet tracker, a key in the query, another path
        assertNull(I2pCatalogue.scrapeUrl("http://tracker.example/announce"))
        assertNull(I2pCatalogue.scrapeUrl("http://t.i2p/announce?passkey=1"))
        assertNull(I2pCatalogue.scrapeUrl("http://t.i2p/x/announce"))
        assertTrue(I2pCatalogue.TRACKERS.isNotEmpty() && I2pCatalogue.TRACKERS.all { I2pCatalogue.scrapeUrl(it) != null })
    }

    @Test fun aCatalogueMagnetCarriesTheI2pTrackers() {
        val m = I2pCatalogue.magnet(h(7).uppercase(), "Un film")
        assertTrue(m.startsWith("magnet:?xt=urn:btih:${h(7)}&dn=Un+film"))
        // libtorrent makes a magnet with a .i2p tracker an I2P torrent; the backup tracker of i2psnark (IP-4) is there
        assertEquals(I2pCatalogue.MAGNET_TRACKERS.size, Regex("&tr=").findAll(m).count())
        assertTrue(I2pCatalogue.MAGNET_TRACKERS.all { ".i2p" in it })
        assertTrue("udp%3A%2F%2Fw7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p%3A6969" in m)
    }

    @Test fun theBestSourcesComeFirstAndEachHashIsTriedOnce() {
        val c = catalogue()
        assertTrue(c.offer(h(1), 2))
        assertTrue(c.offer(h(2), 9))
        assertFalse(c.offer(h(1), 5)) // known: its score only goes up
        assertFalse(c.offer("pas une empreinte", 9))
        assertEquals(listOf(h(2), h(1)), c.next(5))
        assertFalse(c.offer(h(2), 50)) // tried once: never asked again
        assertEquals(emptyList<String>(), c.next(5))
    }

    @Test fun theQueueIsBounded() {
        val c = catalogue()
        repeat(I2pCatalogue.QUEUE_MAX) { c.offer(h(it + 1), 2) }
        assertFalse(c.offer(h(999_999), 1)) // no better than the weakest: refused
        assertTrue(c.offer(h(999_998), 3)) // better: the weakest goes
        assertEquals(I2pCatalogue.QUEUE_MAX, c.status().queued)
    }

    @Test fun aFullScrapeOfAnI2pTrackerFillsTheQueueOnceADay() {
        val asked = ArrayList<String>()
        val c = catalogue { url ->
            asked += url
            FullScrape.Reply(200, ByteArrayInputStream(fullScrape(Triple(1, 3, 1), Triple(2, 40, 2), Triple(3, 0, 9))))
        }
        val offered = c.scrapeRound(listOf("http://abc.b32.i2p/a", "http://abc.b32.i2p:80/a", "http://tracker.example/announce"))
        assertEquals(listOf("http://abc.b32.i2p/s"), asked) // one host once; never a clearnet tracker
        assertEquals(2, offered) // the torrent without a complete source is left out (its files cannot be read)
        assertEquals(listOf("02", "01"), c.next(5).map { it.takeLast(2) })
        assertEquals(0, c.scrapeRound(listOf("http://abc.b32.i2p/a")))
        assertEquals(1, asked.size) // not asked again the same day
        assertEquals(1, c.status().trackers)
        assertEquals(setOf("abc.b32.i2p"), c.status().answers.keys)
        assertTrue(c.status().answers.getValue("abc.b32.i2p").startsWith("OK (HTTP 200, « d5:filesd20:"))
    }

    @Test fun aShortScrapePathThatIsNotFoundIsAskedByItsLongName() {
        val asked = ArrayList<String>()
        val c = catalogue { url ->
            asked += url
            if (url.endsWith("/s")) FullScrape.Reply(404, ByteArrayInputStream(ByteArray(0)))
            else FullScrape.Reply(200, ByteArrayInputStream(fullScrape(Triple(4, 2, 0))))
        }
        assertEquals(1, c.scrapeRound(listOf("http://abc.b32.i2p/a")))
        assertEquals(listOf("http://abc.b32.i2p/s", "http://abc.b32.i2p/scrape"), asked)
        // a long path is never retried, an answer other than « not found » neither
        asked.clear()
        fun answering(code: Int): (String) -> FullScrape.Reply = { u ->
            asked += u
            FullScrape.Reply(code, null)
        }
        I2pCatalogue.openShortOrLong(answering(404), "http://t.i2p/scrape")
        val viaProxy = I2pCatalogue.openShortOrLong(answering(403), "http://t.i2p/s")
        assertEquals(listOf("http://t.i2p/scrape", "http://t.i2p/s"), asked)
        // an answer that may come from the I2P proxy is a failure (tried again), never a lasting refusal
        assertEquals(503, viaProxy.code)
    }

    @Test fun anAnswerOfTheProxyNeverRefusesATrackerForGood() {
        val d = dir()
        var code = 403
        val c = catalogue(d) { FullScrape.Reply(code, ByteArrayInputStream(fullScrape(Triple(9, 1, 0)))) }
        assertEquals(0, c.scrapeRound(listOf("http://abc.b32.i2p/announce")))
        // the next day (a new catalogue on the same folder, a day later), it is asked again
        code = 200
        val scrape = FullScrape(File(d, "scrape")) { FullScrape.Reply(code, ByteArrayInputStream(fullScrape(Triple(9, 1, 0)))) }
        val later = System.currentTimeMillis() + 25 * 3_600_000L
        assertEquals(FullScrape.Outcome.OK, scrape.run("http://abc.b32.i2p/scrape", keep = 10, maxBytes = 1 shl 20, now = later) { })
    }

    @Test fun aPageInsteadOfBencodeIsAFailureAndOnlyTheTrackerCanRefuse() {
        val d = dir()
        val page = "<html><body>Address helper</body></html>".toByteArray()
        val c = catalogue(d) { FullScrape.Reply(200, ByteArrayInputStream(page)) }
        c.scrapeRound(listOf("http://abc.b32.i2p/a"))
        val seen = c.status().answers.getValue("abc.b32.i2p")
        assertTrue(seen, seen.startsWith("FAILED (HTTP 503, « <html><body>Address helper"))
        // asked again the next day: not refused for good
        val scrape = FullScrape(File(d, "scrape")) { FullScrape.Reply(200, ByteArrayInputStream(fullScrape(Triple(9, 1, 0)))) }
        val later = System.currentTimeMillis() + 25 * 3_600_000L
        assertEquals(FullScrape.Outcome.OK, scrape.run("http://abc.b32.i2p/s", keep = 10, maxBytes = 1 shl 20, now = later) { })
        // the tracker's own bencoded refusal is kept, with its words
        val refusing = catalogue { FullScrape.Reply(200, ByteArrayInputStream("d14:failure reason9:no scrapee".toByteArray())) }
        refusing.scrapeRound(listOf("http://def.b32.i2p/a"))
        assertEquals("REFUSED (HTTP 200, « d14:failure reason9:no scrapee »)", refusing.status().answers.getValue("def.b32.i2p"))
    }

    @Test fun aRoundStopsWhenToldTo() {
        val asked = ArrayList<String>()
        val c = catalogue { url ->
            asked += url
            FullScrape.Reply(200, ByteArrayInputStream(fullScrape(Triple(1, 1, 0))))
        }
        var left = 1
        c.scrapeRound(listOf("http://a.i2p/a", "http://b.i2p/a", "http://c.i2p/a")) { left-- > 0 }
        assertEquals(listOf("http://a.i2p/s"), asked)
    }

    @Test fun hashesHeardOnTheI2pDhtAreQueued() {
        val c = catalogue()
        c.heard(ByteArray(20).also { it[19] = 5 })
        c.heard(ByteArray(19)) // not a hash
        assertEquals(listOf(h(5)), c.next(5))
        assertEquals(1, c.status().heard)
    }

    @Test fun privateOrBannedTorrentsNeverEnterAndTheSourceGivesI2pMagnets() = runBlocking {
        val c = catalogue()
        assertFalse(c.result(h(1), null))
        assertFalse(c.result(h(2), preview("Torrent privé", private = true)))
        assertTrue(c.result(h(3), preview("Documentaire libre sur les oiseaux")))
        assertEquals(1, c.index.size)
        val hits = I2pCatalogueSource(c).search(SearchQuery("oiseaux")).toList()
        val hit = hits.single()
        assertEquals(I2pCatalogue.NAME, hit.origin)
        assertEquals(I2pCatalogue.magnet(h(3), "Documentaire libre sur les oiseaux"), hit.link)
        // in the catalogue: queued in memory (the DHT's thread never asks the base), skipped when taken
        assertTrue(c.offer(h(3), 9))
        assertTrue(c.offer(h(4), 1))
        assertEquals(listOf(h(4)), c.next(5))
        assertEquals(1, c.status().added)
    }

    /** RS-26: hashes found on I2P are never counted by the public trackers or the DHT, from the real address. */
    @Test fun theCatalogueIsNeverCountedInTheClear() {
        val src = I2pCatalogueSource(catalogue())
        assertFalse(src.countable)
        assertFalse(fr.lillite.partage.core.SourceCounting.worthCounting(listOf(src)))
    }

    /** The hashes tried are kept across a restart, and forgotten after 30 days. */
    @Test fun triedHashesSurviveARestart() {
        val d = dir()
        val c = catalogue(d)
        c.offer(h(1), 2)
        assertEquals(listOf(h(1)), c.next(5))
        val again = catalogue(d)
        again.offer(h(1), 9) // heard before the list is read: dropped when it is
        assertEquals(emptyList<String>(), again.next(5))
        clock += (I2pCatalogue.TRIED_DAYS + 1) * 86_400_000L
        val later = catalogue(d)
        assertTrue(later.offer(h(1), 2))
        assertEquals(listOf(h(1)), later.next(5))
    }

    /** The tracker whose full scrape listed a hash is asked first when its file list is read. */
    @Test fun aReadAsksTheTrackerThatListedTheHashFirst() {
        val c = catalogue()
        val tracker = "http://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrs.b32.i2p/a"
        assertEquals(tracker, I2pCatalogue.announceOf(I2pCatalogue.scrapeUrl(tracker)!!))
        assertTrue(c.offer(h(2), 3, tracker))
        assertEquals(listOf(h(2)), c.next(5))
        val m = c.readMagnet(h(2))
        val trs = Regex("&tr=([^&]+)").findAll(m).map { java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }.toList()
        assertEquals(tracker, trs.first())
        assertTrue(trs.containsAll(I2pCatalogue.MAGNET_TRACKERS))
        // a clearnet address never goes in: the read stays on I2P
        assertFalse(I2pCatalogue.magnet(h(3), first = listOf("http://tracker.example.org/announce")).contains("example.org"))
    }

    /** A read round that finds nothing waits longer each time, up to 15 minutes; one that finds something resets it. */
    @Test fun emptyReadRoundsAreSpacedOut() {
        val c = catalogue()
        assertTrue(c.readsDue())
        c.roundDone(asked = 4, read = 0)
        assertFalse(c.readsDue())
        clock += I2pCatalogue.BACKOFF_BASE_MS
        assertTrue(c.readsDue())
        repeat(10) { c.roundDone(4, 0) }
        clock += I2pCatalogue.BACKOFF_MAX_MS - 1
        assertFalse(c.readsDue())
        clock += 1
        assertTrue(c.readsDue())
        c.roundDone(4, 1)
        assertTrue(c.readsDue())
        c.roundDone(0, 0)
        assertFalse(c.readsDue())
        clock += I2pCatalogue.EMPTY_QUEUE_WAIT_MS
        assertTrue(c.readsDue())
    }

    /** A full scrape answer past its deadline stops being read. */
    @Test fun aSlowAnswerStopsAtItsDeadline() {
        val r = I2pCatalogue.withDeadline(FullScrape.Reply(200, ByteArrayInputStream("d5:filesdee".toByteArray())), clock + 10, { clock })
        assertEquals('d'.code, r.body!!.read())
        clock += 11
        assertTrue(runCatching { r.body!!.read() }.exceptionOrNull() is java.net.SocketTimeoutException)
    }
}
