package fr.lillite.partage.search

import fr.lillite.partage.search.media.TvMazeDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lot R (CF-37, CF-44): publication dates read from the sources that give one, and TVmaze episodes. */
class PublishedDatesTest {
    private val h = "c12fe1c06bba254a9dc9f519b335aa7c1367a88a"
    private val t = 1_765_274_400_000L // 9 December 2025 10:00 UTC

    @Test fun apibayAdded() {
        val body = """[{"id":"1","name":"Debian","info_hash":"$h","leechers":"1","seeders":"2","size":"10","added":"1765274400"}]"""
        assertEquals(t, ApiBaySource().parse(body).single().published)
    }

    @Test fun torrentsCsvCreated() {
        val body = """{"torrents":[{"infohash":"$h","name":"Ubuntu","size_bytes":5,"created_unix":1765274400,"seeders":1,"leechers":0}]}"""
        assertEquals(t, TorrentsCsvSource().parse(body).single().published)
    }

    @Test fun torznabPubDate() {
        val xml = """<rss><channel><item><title>Debian</title><pubDate>Tue, 09 Dec 2025 10:00:00 +0000</pubDate><size>10</size>
            <link>magnet:?xt=urn:btih:$h</link><torznab:attr name="seeders" value="3"/></item></channel></rss>"""
        assertEquals(t, TorznabSource("J", "https://example.org/api", "k").parse(xml).single().published)
    }

    @Test fun rssPubDate() {
        val xml = """<rss><channel><item><title>Anime</title><link>magnet:?xt=urn:btih:$h</link>
            <pubDate>Tue, 09 Dec 2025 10:00:00 -0000</pubDate></item></channel></rss>"""
        assertEquals(t, RssSearchSource("Nyaa", "https://nyaa.si/?page=rss&q={q}").parse(xml).single().published)
    }

    @Test fun noDateGivenStaysUnknown() {
        val body = """[{"id":"1","name":"Debian","info_hash":"$h","leechers":"1","seeders":"2","size":"10"}]"""
        assertNull(ApiBaySource().parse(body).single().published)
    }

    @Test fun cardigannDateField() {
        val def = """
            id: datesite
            name: Date Site
            type: public
            links: [ "https://example.invalid/" ]
            requestDelay: 0
            search:
              paths:
                - path: "search/{{ .Keywords }}/"
              rows:
                selector: "tr:has(a)"
              fields:
                title:
                  selector: a
                download:
                  selector: a
                  attribute: href
                size:
                  selector: td.size
                date:
                  optional: true
                  selector: td.d
                  filters:
                    - { name: dateparse, args: "yyyy-MM-dd HH:mm:ss" }
        """.trimIndent()
        val page = """<table><tr><td><a href="magnet:?xt=urn:btih:$h">Linux</a></td><td class="size">1 GB</td><td class="d">2025-12-09T10:00:00Z</td></tr>
            <tr><td><a href="magnet:?xt=urn:btih:${h.reversed()}">Linux 2</a></td><td class="size">1 GB</td><td class="d">n/a</td></tr></table>"""
        val hits = fr.lillite.partage.search.cardigann.CardigannSource(fr.lillite.partage.search.cardigann.CardigannDefinition.parse(def))
            .parse(page, "https://example.invalid/search/linux/", "html", null, fr.lillite.partage.core.SearchQuery("linux"))
        assertEquals(listOf(t, null), hits.map { it.published })
    }

    @Test fun tvmazeEpisodes() {
        val json = """[{"id":1,"season":1,"number":1,"name":"Winter Is Coming","airstamp":"2011-04-18T01:00:00+00:00"},
            {"id":2,"season":1,"number":2,"name":"Later","airstamp":null},{"id":3,"name":"Bad"}]"""
        val eps = TvMazeDb().parseEpisodes(json)
        assertEquals(2, eps.size)
        assertEquals(1_303_088_400_000L, eps[0].airedAt)
        assertNull(eps[1].airedAt)
        assertEquals("Winter Is Coming", eps[0].name)
    }

    /** The calendar keeps episodes far ahead (« prochain épisode ») and shows older than 1995. */
    @Test fun tvmazeEpisodesFarAheadAndLongAgo() {
        val json = """[{"season":3,"number":1,"airstamp":"2031-01-05T20:00:00-05:00"},{"season":1,"number":1,"airstamp":"1963-11-23T17:15:00+00:00"}]"""
        val eps = TvMazeDb().parseEpisodes(json)
        assertEquals(java.time.OffsetDateTime.parse("2031-01-05T20:00:00-05:00").toInstant().toEpochMilli(), eps[0].airedAt)
        assertEquals(java.time.OffsetDateTime.parse("1963-11-23T17:15:00+00:00").toInstant().toEpochMilli(), eps[1].airedAt)
    }
}
