package fr.lillite.partage.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RssAutomationTest {
    private fun item(t: String, g: String = t) = RssItem(t, g, "magnet:?xt=urn:btih:" + "%040x".format(g.hashCode().toLong() and 0xffffffffL), null, null, 0, 0, 0, null, null)

    @Test fun wordsRegexAndExclusions() {
        val r = RssRule("s", mustContain = "show 1080p|show 2160p", mustNotContain = "hevc")
        assertTrue(RssAutomation.matches(r, "The.Show.S01E01.1080p.WEB"))
        assertTrue(RssAutomation.matches(r, "The Show S01E01 2160p"))
        assertFalse(RssAutomation.matches(r, "The.Show.S01E01.720p"))
        assertFalse(RssAutomation.matches(r, "The.Show.S01E01.1080p.HEVC"))
        assertTrue(RssAutomation.matches(RssRule("w", mustContain = "sh?w s01*"), "show s01e02"))
        assertTrue(RssAutomation.matches(RssRule("re", mustContain = "^the\\.show\\.s0[12]", regex = true), "The.Show.S02E09"))
        assertFalse(RssAutomation.matches(RssRule("bad", mustContain = "(", regex = true), "x"))
    }

    @Test fun episodes() {
        assertEquals("S01E02", RssAutomation.episodeOf("Show.S01E02.1080p"))
        assertEquals("S03E10", RssAutomation.episodeOf("Show 3x10 HDTV"))
        assertNull(RssAutomation.episodeOf("Film 2024 1080p"))
        val f = "1x05-1x07;2x01;3x02-"
        assertTrue(RssAutomation.episodeAllowed(f, "S01E06"))
        assertFalse(RssAutomation.episodeAllowed(f, "S01E08"))
        assertTrue(RssAutomation.episodeAllowed(f, "S02E01"))
        assertFalse(RssAutomation.episodeAllowed(f, "S02E02"))
        assertTrue(RssAutomation.episodeAllowed(f, "S04E01"))
        assertTrue(RssAutomation.episodeAllowed("S02E01-", "show s02e03"))
    }

    @Test fun aDamagedFileIsPutAsideAndNeverLost() {
        val dir = Files.createTempDirectory("rss").toFile()
        val file = File(dir, "rss.json")
        file.writeText("{\"feeds\": [")
        RssAutomation(file)
        val a = RssAutomation(file) // a second start puts nothing more aside
        a.setFeeds(listOf(RssFeed("https://example.org/rss", "Ex")))
        assertEquals("{\"feeds\": [", dir.listFiles().orEmpty().single { ".illisible-" in it.name }.readText())
        assertEquals(1, RssAutomation(file).feeds.size)
    }

    @Test fun aWriteThatFailsKeepsTheChangeInMemory() {
        // its folder is a plain file: nothing can be written there, as on a phone that is full
        val blocked = File(Files.createTempDirectory("rss").toFile(), "bloque").apply { writeText("x") }
        val a = RssAutomation(File(blocked, "rss.json"))
        a.setFeeds(listOf(RssFeed("https://example.org/rss", "Ex")))
        a.setRules(listOf(RssRule("show", mustContain = "show")))
        assertEquals(1, a.feeds.size)
        assertEquals(1, a.rules.size)
    }

    @Test fun firstFetchIsSeenThenSmartEpisodes() {
        val file = File(Files.createTempDirectory("rss").toFile(), "rss.json")
        val a = RssAutomation(file)
        val feed = RssFeed("https://example.org/rss", "Ex")
        a.setFeeds(listOf(feed))
        a.setRules(listOf(RssRule("show", mustContain = "show")))
        assertEquals(0, a.process(feed, listOf(item("Show S01E01 720p"))).size) // first fetch: history only
        val m = a.process(feed, listOf(item("Show S01E02 1080p"), item("Show S01E02 720p"), item("Show S01E01 720p"), item("Other S01E02")))
        assertEquals(listOf("Show S01E02 720p"), m.map { it.item.title }) // oldest release of the new episode, once
        assertTrue(m.single().link!!.startsWith("magnet:"))
        // Not added yet (the add failed): offered again at the next refresh.
        val again = a.process(feed, listOf(item("Show S01E02 1080p"), item("Show S01E02 720p")))
        assertEquals(listOf("Show S01E02 720p"), again.map { it.item.title })
        a.markDone(again.single())
        // Survives a restart.
        val b = RssAutomation(file)
        assertEquals(0, b.process(feed, listOf(item("Show S01E02 2160p"))).size)
        assertEquals(1, b.process(feed, listOf(item("Show S01E03 1080p"))).size)
    }
}
