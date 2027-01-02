package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** RS-57: the full scrape of public trackers (opentracker), with care for the trackers. */
class FullScrapeTest {
    private fun dir(): File = Files.createTempDirectory("scrape").toFile()

    private fun hash(i: Int) = ByteArray(20) { (i + it).toByte() }
    private fun hex(i: Int) = hash(i).joinToString("") { "%02x".format(it) }

    /** A bencoded full scrape: « files » → 20-byte hash → complete, downloaded, incomplete. */
    private fun scrape(vararg torrents: Triple<Int, Int, Int>, extra: String = ""): ByteArray = ByteArrayOutputStream().apply {
        write("d5:filesd".toByteArray())
        torrents.forEach { (i, seeds, peers) ->
            write("20:".toByteArray()); write(hash(i))
            write("d8:completei${seeds}e10:downloadedi5e10:incompletei${peers}e4:name3:abce".toByteArray())
        }
        write("e$extra".toByteArray())
        write("e".toByteArray())
    }.toByteArray()

    @Test fun rs57TheScrapeAddressFollowsTheAnnounceAddress() {
        assertEquals("http://t.example:6969/scrape", FullScrape.scrapeUrl("http://t.example:6969/announce"))
        assertEquals("https://t.example/scrape.php", FullScrape.scrapeUrl("https://T.example/announce.php"))
        assertNull("un chemin plus long peut porter une clé privée", FullScrape.scrapeUrl("http://t.example/0123456789abcdef/announce"))
        assertNull("pas de segment announce", FullScrape.scrapeUrl("http://t.example/a"))
        assertNull("UDP : pas de scrape complet", FullScrape.scrapeUrl("udp://t.example:6969/announce"))
        assertNull("une adresse avec paramètres n'est jamais demandée", FullScrape.scrapeUrl("http://t.example/announce?key=1"))
        assertNull(FullScrape.scrapeUrl("http://user@t.example/announce"))
    }

    @Test fun aValueNestedLikeNoTrackerDoesIsRefused() {
        fun read(depth: Int) = runCatching { FullScrape.parse(("d1:x" + "l".repeat(depth) + "e".repeat(depth) + "e").byteInputStream(), 1L shl 20) { } }
        assertEquals("sans « files », ce n'est pas un relevé, mais il se lit", false, read(10).getOrThrow())
        assertTrue(read(100_000).exceptionOrNull() is java.io.IOException)
    }

    @Test fun rs57AFullScrapeIsReadTorrentByTorrentAndTheBestAreKept() {
        val body = scrape(Triple(1, 5, 1), Triple(2, 0, 9), Triple(3, 50, 2), Triple(4, 7, 0))
        val got = ArrayList<FullScrape.Torrent>()
        val fs = FullScrape(dir()) { FullScrape.Reply(200, body.inputStream()) }
        assertEquals(FullScrape.Outcome.OK, fs.run("http://t/scrape", keep = 2, maxBytes = 1 shl 20) { got += it })
        assertEquals(listOf(hex(3), hex(4)), got.map { it.hash }) // most complete sources first, none without
        assertEquals(50, got.first().seeds)
        assertEquals(2, got.first().peers)
    }

    @Test fun rs57ATrackerThatRefusesIsNeverAskedAgain() {
        val d = dir()
        var asked = 0
        val failure = "d14:failure reason20:full scrape disablede".toByteArray()
        val fs = FullScrape(d) { asked++; FullScrape.Reply(200, failure.inputStream()) }
        assertEquals(FullScrape.Outcome.REFUSED, fs.run("http://a/scrape", 10, 1 shl 20, now = 0) { })
        val later = 10 * FullScrape.DAY
        assertEquals(FullScrape.Outcome.NOT_DUE, fs.run("http://a/scrape", 10, 1 shl 20, now = later) { })
        assertTrue(fs.due(listOf("http://a/announce"), later).isEmpty())
        // Kept across restarts.
        assertTrue(FullScrape(d) { error("jamais") }.due(listOf("http://a/announce"), later).isEmpty())
        val notFound = FullScrape(dir()) { asked++; FullScrape.Reply(404, null) }
        assertEquals(FullScrape.Outcome.REFUSED, notFound.run("http://b/scrape", 10, 1 shl 20) { })
        assertEquals(2, asked)
    }

    @Test fun rs57OnceADayAtMostAndAServerErrorIsTriedTheNextDay() {
        var code = 503
        val fs = FullScrape(dir()) { if (code == 200) FullScrape.Reply(200, scrape(Triple(1, 3, 0)).inputStream()) else FullScrape.Reply(code, null) }
        assertEquals(FullScrape.Outcome.FAILED, fs.run("http://c/scrape", 10, 1 shl 20, now = 1000) { })
        code = 200
        assertEquals("pas deux fois le même jour", FullScrape.Outcome.NOT_DUE, fs.run("http://c/scrape", 10, 1 shl 20, now = 2000) { })
        assertEquals(listOf("http://c/scrape"), fs.due(listOf("http://c/announce"), 1000 + FullScrape.DAY))
        assertEquals(FullScrape.Outcome.OK, fs.run("http://c/scrape", 10, 1 shl 20, now = 1000 + FullScrape.DAY) { })
        assertEquals(1 to 1, fs.summary())
    }

    @Test fun rs57AHugeAnswerIsCutAtOurLimitAndWhatCameIsKept() {
        val body = scrape(*(1..200).map { Triple(it, it, 0) }.toTypedArray())
        val got = ArrayList<FullScrape.Torrent>()
        val fs = FullScrape(dir()) { FullScrape.Reply(200, body.inputStream()) }
        assertEquals(FullScrape.Outcome.OK, fs.run("http://d/scrape", 1000, maxBytes = 2_000) { got += it })
        assertTrue(got.size in 1 until 200)
    }

    @Test fun rs57OtherKeysAndNonsenseAreSkippedNeverCrash() {
        val withExtra = scrape(Triple(1, 2, 0), extra = "5:flagsd20:min_request_intervali3600ee4:listl1:ai2ee")
        assertTrue(FullScrape.parse(withExtra.inputStream(), 1 shl 20) { })
        assertTrue(!FullScrape.parse("d4:spam4:eggse".byteInputStream(), 1 shl 20) { })
        assertTrue(runCatching { FullScrape.parse("d5:filesd99999999999:".byteInputStream(), 1 shl 20) { } }.isFailure)
    }

    @Test fun rs57OneTrackerOnSeveralPortsOrSchemesIsAskedOnce() {
        val fs = FullScrape(dir()) { FullScrape.Reply(404, null) }
        val due = fs.due(listOf("http://t.example:6969/announce", "https://t.example/announce", "http://u.example/announce"), now = 0)
        assertEquals(listOf("http://t.example:6969/scrape", "http://u.example/scrape"), due)
        assertEquals(FullScrape.Outcome.REFUSED, fs.run(due[0], 10, 1 shl 20, now = 0) { })
        assertEquals("un refus vaut pour tout l'hôte", listOf("http://u.example/scrape"), fs.due(listOf("https://t.example/announce", "http://u.example/announce"), now = 10 * FullScrape.DAY))
    }

    @Test fun rs57AVeryLongNumberKeepsTheReaderInPlace() {
        val body = "d5:filesd20:".toByteArray() + hash(1) + "d8:completei123456789012345678901234567890e10:incompletei4eeee".toByteArray()
        val got = ArrayList<FullScrape.Torrent>()
        assertTrue(FullScrape.parse(body.inputStream(), 1 shl 20) { got += it })
        assertEquals(4, got.single().peers)
    }
}
