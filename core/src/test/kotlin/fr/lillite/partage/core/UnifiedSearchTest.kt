package fr.lillite.partage.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedSearchTest {
    private val hash = "c12fe1c06bba254a9dc9f519b335aa7c1367a88a"

    private fun source(name: String, network: NetworkId = NetworkId.BITTORRENT, block: suspend () -> List<SearchHit>) =
        object : SearchSource {
            override val name = name
            override val network = network
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { block().forEach { emit(it) } }
        }

    private fun hit(origin: String, title: String, sources: Int, id: ContentId? = ContentId.BtInfoHash(hash)) =
        SearchHit(title, 1000, "magnet:?xt=urn:btih:$hash", NetworkId.BITTORRENT, origin, id, sources)

    @Test fun mergesSameContentAcrossCatalogues() = runTest {
        val search = UnifiedSearch(listOf(
            source("A") { listOf(hit("A", "Debian 13 netinst", 40)) },
            source("B") { listOf(hit("B", "debian-13-netinst", 55), hit("B", "Other thing", 900, null)) },
        ))
        val last = search.run(SearchQuery("debian netinst")).last()
        assertTrue(last.finished)
        assertEquals(2, last.hits.size)
        val debian = last.hits.first()
        assertEquals(55, debian.sources)
        assertEquals(setOf("A", "B"), debian.origins)
    }

    @Test fun relevantResultsComeFirstEvenWithFewerSources() = runTest {
        val last = UnifiedSearch(listOf(source("A") {
            listOf(hit("A", "Unrelated popular", 5000, null), hit("A", "Debian netinst", 3))
        })).run(SearchQuery("debian netinst")).last()
        assertEquals("Debian netinst", last.hits.first().title)
    }

    @Test fun failingAndSlowSourcesDoNotBlockOthers() = runTest {
        val search = UnifiedSearch(listOf(
            source("ok") { listOf(hit("ok", "debian", 1)) },
            source("broken") { error("réseau injoignable") },
            source("slow") { delay(60_000); emptyList() },
        ), timeoutMillis = 1_000)
        val snapshots = search.run(SearchQuery("debian")).toList()
        val last = snapshots.last()
        assertEquals(SourceState.Done(1), last.sources["ok"])
        assertEquals(SourceState.Failed("réseau injoignable"), last.sources["broken"])
        assertEquals(SourceState.TimedOut, last.sources["slow"])
        assertEquals(1, last.hits.size)
    }

    /** Thousands of hits arriving at once: few snapshots, all merged, quickly, and capped. */
    @Test fun floodIsThrottledAndCapped() = kotlinx.coroutines.runBlocking {
        fun many(origin: String, from: Int) = (from until from + 1500).map { i ->
            SearchHit("debian $i", 1000, "magnet:?xt=urn:btih:" + "%040x".format(i), NetworkId.BITTORRENT, origin, ContentId.BtInfoHash("%040x".format(i)), i % 50)
        }
        val start = System.currentTimeMillis()
        val snaps = UnifiedSearch(listOf(source("A") { many("A", 0) }, source("B") { many("B", 500) }, source("C") { many("C", 1000) }), maxHits = 1800)
            .run(SearchQuery("debian")).toList()
        val last = snaps.last()
        assertTrue(last.finished)
        assertEquals(1800, last.hits.size)
        assertTrue("trop d'instantanés : ${snaps.size}", snaps.size < 30)
        assertTrue("trop lent", System.currentTimeMillis() - start < 10_000)
    }

    @Test fun filtersBySizeAndCategory() {
        val q = SearchQuery("x", category = Category.AUDIO, minSize = 10)
        assertTrue(UnifiedSearch.matchesFilters(hit("A", "song.flac", 1), q))
        assertTrue(!UnifiedSearch.matchesFilters(hit("A", "movie.mkv", 1), q))
        assertTrue(!UnifiedSearch.matchesFilters(hit("A", "song.flac", 1).copy(size = 5), q))
    }
}
