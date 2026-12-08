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

    @Test fun blockedWordsInspectorAndFakes() = kotlinx.coroutines.runBlocking {
        val md4 = "0123456789abcdef0123456789abcdef"
        val src = source("E", NetworkId.ED2K) {
            listOf(
                SearchHit("voyage.2024.mkv", 700_000_000, "ed2k://|file|voyage.2024.mkv|700000000|$md4|/", NetworkId.ED2K, "E", ContentId.Ed2kHash(md4), 10),
                SearchHit("voyage.2024.1080p.avi.exe", 700_000_000, "x", NetworkId.ED2K, "E", ContentId.Ed2kHash("f".repeat(32)), 50),
                SearchHit("voyage interdit.mkv", 700_000_000, "y", NetworkId.ED2K, "E", ContentId.Ed2kHash("e".repeat(32)), 5),
            )
        }
        val inspector = HitInspector { links -> if (links.any { (it.id as? ContentId.Ed2kHash)?.hex == md4 }) HitCheck(setOf(HitMark.DOWNLOADED)) else HitCheck() }
        val last = UnifiedSearch(listOf(src), inspector = inspector, blockedWords = listOf("Interdit")).run(SearchQuery("voyage")).toList().last()
        assertEquals(listOf("voyage.2024.mkv", "voyage.2024.1080p.avi.exe"), last.hits.map { it.title })
        assertTrue(HitMark.DOWNLOADED in last.hits[0].check.marks)
        assertTrue(HitMark.SUSPECT in last.hits[1].check.marks)
        val hidden = UnifiedSearch(listOf(src), hideFakes = true).run(SearchQuery("voyage")).toList().last()
        assertEquals(listOf("voyage.2024.mkv", "voyage interdit.mkv"), hidden.hits.map { it.title })
    }

    @Test fun advancedQueriesFilterEveryNetwork() {
        val q = SearchQuery("voyage NOT cam")
        assertTrue(q.advanced)
        assertEquals("voyage", q.plainText)
        assertTrue(UnifiedSearch.matchesFilters(hit("A", "Le voyage 1080p", 1), q))
        assertTrue(!UnifiedSearch.matchesFilters(hit("A", "Le voyage CAM", 1), q))
        assertTrue(!SearchQuery("ed2k://|file|a (b).mkv|1|0123456789abcdef0123456789abcdef|/").advanced)
    }
}
