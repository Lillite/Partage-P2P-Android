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

    @Test fun datesOfRssAndAtom() {
        assertEquals(java.time.Instant.parse("2026-12-10T06:00:00Z").toEpochMilli(), RssFeedConnector.parseDate("2026-12-10T07:00:00+01:00"))
        assertNull(RssFeedConnector.parseDate("hier"))
        // the day name is often wrong: the date still counts
        assertEquals(java.time.Instant.parse("2026-12-10T06:00:00Z").toEpochMilli(), RssFeedConnector.parseDate("Mon, 10 Dec 2026 06:00:00 GMT"))
    }
}
