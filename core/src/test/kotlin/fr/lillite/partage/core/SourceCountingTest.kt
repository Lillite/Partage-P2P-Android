package fr.lillite.partage.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** RS-26, RS-27: the results without sources get the sources counted on the trackers and the DHT. */
class SourceCountingTest {
    private fun hex(i: Int) = "%040x".format(i + 1)

    private fun source(name: String, careful: Boolean = false, countable: Boolean? = null, waitMs: Long = 0, hits: List<SearchHit>) = object : SearchSource {
        override val name = name
        override val network = NetworkId.BITTORRENT
        override val liveEveryMillis: Long? = if (careful) LiveSearch.CAREFUL_MS else LiveSearch.PUBLIC_MS
        override val countable: Boolean get() = countable ?: !withAccount
        override fun search(query: SearchQuery): Flow<SearchHit> = flow {
            kotlinx.coroutines.delay(waitMs)
            hits.forEach { emit(it) }
        }
    }

    private fun hit(i: Int, sources: Int = 0, link: String = "magnet:?xt=urn:btih:${hex(i)}&dn=Doc+$i", origin: String = "Site") =
        SearchHit("Doc $i", 1000L + i, link, NetworkId.BITTORRENT, origin, ContentId.BtInfoHash(hex(i)), sources)

    @Test fun resultsWithoutSourcesGetTheCountedOnes() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<List<String>>())
        val counter = SourceCounter { hashes ->
            asked += hashes
            hashes.associateWith { Counted(seeds = 7, peers = 12) }.filterKeys { it != hex(2) }
        }
        val last = UnifiedSearch(listOf(source("Site", hits = listOf(hit(0), hit(1), hit(2), hit(3, sources = 50)))), counter = counter)
            .run(SearchQuery("doc")).last()
        assertTrue(last.finished)
        val byTitle = last.hits.associateBy { it.title }
        assertEquals(12, byTitle.getValue("Doc 0").sources)
        assertEquals(7, byTitle.getValue("Doc 0").completeSources)
        assertTrue(byTitle.getValue("Doc 0").origins.size == 2)
        // the link to download stays the site's magnet, with its name and trackers
        assertEquals(hit(0).link, byTitle.getValue("Doc 0").best.link)
        // nothing known for this one: it stays as it came
        assertEquals(0, byTitle.getValue("Doc 2").sources)
        // a result that has sources is not asked
        assertEquals(50, byTitle.getValue("Doc 3").sources)
        assertEquals(listOf(listOf(hex(0), hex(1), hex(2))), asked.toList())
    }

    @Test fun aPageIsAskedInRoundsOf74() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<Int>())
        val counter = SourceCounter { hashes ->
            asked += hashes.size
            emptyMap()
        }
        UnifiedSearch(listOf(source("Site", hits = List(100) { hit(it) })), counter = counter).run(SearchQuery("doc")).last()
        assertEquals(listOf(74, 26), asked.toList())
    }

    @Test fun neverMoreThanTheFirstThousandPerSearch() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<Int>())
        val counter = SourceCounter { hashes ->
            asked += hashes.size
            emptyMap()
        }
        UnifiedSearch(listOf(source("Site", hits = List(1_200) { hit(it) })), counter = counter).run(SearchQuery("doc")).last()
        assertEquals(SourceCounting.MAX_PER_SEARCH, asked.sum())
    }

    @Test fun privateHashesNeverGoToThePublicTrackersNorTheDht() {
        val public = source("Site", hits = emptyList())
        assertEquals(hex(0), SourceCounting.countable(hit(0), public))
        // a site with an account, a source that says no (Torznab), a .torrent without hash, sources already given
        assertNull(SourceCounting.countable(hit(0), source("Compte", careful = true, hits = emptyList())))
        assertNull(SourceCounting.countable(hit(0), source("Indexeur", countable = false, hits = emptyList())))
        assertNull(SourceCounting.countable(hit(0, link = "https://site.example/1.torrent"), public))
        assertNull(SourceCounting.countable(hit(0, sources = 3), public))
        // a magnet whose tracker carries a personal key: a private tracker
        val tracker = "https%3A%2F%2Ftracker.example%2Fannounce%3Fpasskey%3Dabcdef0123456789abcdef"
        assertNull(SourceCounting.countable(hit(0, link = "magnet:?xt=urn:btih:${hex(0)}&tr=$tracker"), public))
    }

    @Test fun aHashAPrivatePlaceGaveIsNeverCountedAndItsLinkStaysFirst() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val counter = SourceCounter { hashes ->
            asked += hashes
            hashes.associateWith { Counted(seeds = 30, peers = 40) }
        }
        val privateLink = "https://tracker.example/download/1.torrent?passkey=abcdef0123456789abcdef"
        val account = source("Compte", careful = true, hits = listOf(hit(0, sources = 10, link = privateLink)))
        val public = source("Site", hits = listOf(hit(0), hit(1)))
        val last = UnifiedSearch(listOf(account, public), counter = counter).run(SearchQuery("doc")).last()
        // the same hash from the account site: never sent out, whichever came first
        assertTrue(hex(0) !in asked)
        assertEquals(listOf(hex(1)), asked.toList())
        assertEquals(privateLink, last.hits.single { it.title == "Doc 0" }.best.link)
    }

    @Test fun nothingIsSentBeforeASlowPrivateSiteHasAnswered() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val counter = SourceCounter { hashes ->
            asked += hashes
            emptyMap()
        }
        val privateLink = "https://tracker.example/download/1.torrent?passkey=abcdef0123456789abcdef"
        // the account site answers well after the public one's page was ready to count
        val account = source("Compte", careful = true, waitMs = 3 * SourceCounting.ROUND_MS, hits = listOf(hit(0, sources = 10, link = privateLink)))
        UnifiedSearch(listOf(source("Site", hits = listOf(hit(0), hit(1))), account), counter = counter).run(SearchQuery("doc")).last()
        assertEquals(listOf(hex(1)), asked.toList())
    }

    @Test fun theHashesOfASiteReachedOverI2pAreNeverCounted() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val counter = SourceCounter { hashes ->
            asked += hashes
            emptyMap()
        }
        val sites = listOf(source("Site i2p", hits = listOf(hit(0))), source("Site", hits = listOf(hit(1))))
        UnifiedSearch(sites, counter = counter, notCountable = setOf("Site i2p")).run(SearchQuery("doc")).last()
        assertEquals(listOf(hex(1)), asked.toList())
        // alone, it does not even start the counting
        assertTrue(!SourceCounting.worthCounting(sites.take(1), setOf("Site i2p")))
    }

    @Test fun aCountedReportGivesItsSourcesNeverItsLink() = runBlocking {
        val counter = SourceCounter { hashes -> hashes.associateWith { Counted(seeds = 30, peers = 40) } }
        val other = "magnet:?xt=urn:btih:${hex(0)}&dn=Autre+site"
        val last = UnifiedSearch(listOf(source("Site", hits = listOf(hit(0))), source("Autre", hits = listOf(hit(0, link = other)))), counter = counter)
            .run(SearchQuery("doc")).last()
        val r = last.hits.single()
        assertEquals(40, r.sources)
        assertTrue(!r.best.counted)
    }

    @Test fun noCountingWithoutAPublicBitTorrentSourceAndNoWaitAtTheEnd() = runBlocking {
        var asked = false
        val counter = SourceCounter {
            asked = true
            emptyMap()
        }
        val emule = object : SearchSource {
            override val name = "eMule"
            override val network = NetworkId.ED2K
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { }
        }
        val t0 = System.currentTimeMillis()
        assertTrue(UnifiedSearch(listOf(emule), counter = counter).run(SearchQuery("doc")).last().finished)
        // a public source whose results all have sources: the search ends as soon as it does
        UnifiedSearch(listOf(source("Site", hits = listOf(hit(0, sources = 5)))), counter = counter).run(SearchQuery("doc")).last()
        assertTrue(!asked)
        assertTrue(System.currentTimeMillis() - t0 < SourceCounting.ROUND_MS)
    }

    @Test fun aFailingCounterLeavesTheResultsAsTheyCame() = runBlocking {
        val counter = SourceCounter { error("réseau coupé") }
        val last = UnifiedSearch(listOf(source("Site", hits = listOf(hit(0)))), counter = counter).run(SearchQuery("doc")).last()
        assertTrue(last.finished)
        assertEquals(0, last.hits.single().sources)
    }

    @Test fun withoutCounterNothingChanges() = runBlocking {
        val last = UnifiedSearch(listOf(source("Site", hits = listOf(hit(0))))).run(SearchQuery("doc")).last()
        assertEquals(setOf("Site"), last.hits.single().origins)
    }
}
