package fr.lillite.partage.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The torrent feeds as items of the Flux (FX-1, FX-13). */
class RssFeedConnectorTest {
    @Test fun aFeedItemBecomesAFluxItemKeyedByItsHash() {
        val i = RssItem(
            "Show S01E01 1080p", "g1", "magnet:?xt=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01&dn=x", null, null,
            1_234, 12, 3, "https://site.example/t/1", "Tue, 10 Dec 2026 06:00:00 GMT",
        )
        val f = RssFeedConnector.toItem("https://site.example/rss", "Site", i, 99)
        assertEquals("btih:abcdef0123456789abcdef0123456789abcdef01", f.key)
        assertEquals(12, f.seeders)
        assertEquals("Site", f.firstSource)
        assertEquals(java.time.Instant.parse("2026-12-10T06:00:00Z").toEpochMilli(), f.published)
    }

    @Test fun aPrivateFeedsItemsAreNeverCountedNorAskedToPeers() {
        val rss = RssAutomation(java.io.File(java.nio.file.Files.createTempDirectory("rs43").toFile(), "rss.json"), okhttp3.OkHttpClient())
        val open = rss.addFeed("https://site.example/rss", "Public", account = false)
        val shut = rss.addFeed("https://tracker.example/rss", "Tracker", account = true)
        fun item(n: Int) = RssItem("Doc $n", "g$n", "magnet:?xt=urn:btih:${"%040x".format(n)}", null, null, 1_234, -1, -1, null, null)
        rss.items[open.url] = listOf(item(1))
        rss.items[shut.url] = listOf(item(2))
        val got = RssFeedConnector(rss).latest().associateBy { it.title }
        // RS-43: the mark stays on the item, so it holds after the feed is removed
        org.junit.Assert.assertFalse(got.getValue("Doc 1").noCount)
        org.junit.Assert.assertTrue(got.getValue("Doc 2").noCount)
    }

    @Test fun aPrivateTrackersMagnetInAPublicFeedIsMarked() {
        val magnet = "magnet:?xt=urn:btih:${"%040x".format(3)}&tr=https%3A%2F%2Ftracker.example.org%2Fannounce%3Fpasskey%3Dabcdef0123456789abcdef"
        val i = RssItem("Doc 3", "g3", magnet, null, null, 1_234, -1, -1, null, null)
        org.junit.Assert.assertTrue(RssFeedConnector.toItem("https://site.example/rss", "Public", i, 0).noCount)
    }

    @Test fun datesOfRssAndAtom() {
        assertEquals(java.time.Instant.parse("2026-12-10T06:00:00Z").toEpochMilli(), RssFeedConnector.parseDate("2026-12-10T07:00:00+01:00"))
        assertNull(RssFeedConnector.parseDate("hier"))
        // the day name is often wrong: the date still counts
        assertEquals(java.time.Instant.parse("2026-12-10T06:00:00Z").toEpochMilli(), RssFeedConnector.parseDate("Mon, 10 Dec 2026 06:00:00 GMT"))
    }
}
