package fr.lillite.partage.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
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

    /** PF-I5: with the processor limited, at most [parallel] sources at once, and every source still answers. */
    @Test fun limitedParallelismStillAsksEverySource() = runTest {
        // the sources run on Dispatchers.Default (several threads, real time): atomic counters,
        // a plain Int loses updates there and once read 1 for 2 (seen on the CI)
        val running = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        val sources = (1..6).map { i ->
            source("s$i") {
                val now = running.incrementAndGet()
                most.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                delay(1_000)
                running.decrementAndGet()
                // a content of its own per source: the merger would join same-titled hits without one
                listOf(hit("s$i", "debian $i", i, ContentId.BtInfoHash("%040x".format(i))))
            }
        }
        val last = UnifiedSearch(sources, timeoutMillis = 1_500, parallel = 2).run(SearchQuery("debian")).last()
        assertEquals("deux sources à la fois au plus", 2, most.get())
        assertEquals("un résultat par source", 6, last.hits.size)
        assertTrue(last.sources.values.all { it is SourceState.Done })
        // without a limit: all at once, as before
        running.set(0)
        most.set(0)
        UnifiedSearch(sources, timeoutMillis = 1_500).run(SearchQuery("debian")).last()
        assertEquals("sans limite, toutes à la fois", 6, most.get())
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

    /** A query of exclusions only (no word left for a BitTorrent site) does not crash: sent as typed, filters applied. */
    @Test fun exclusionsOnlyQueryDoesNotCrash() = kotlinx.coroutines.runBlocking {
        val q = SearchQuery("NOT cam")
        assertTrue(q.advanced)
        assertTrue(q.plainText.isBlank())
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val bt = object : SearchSource {
            override val name = "BT"
            override val network = NetworkId.BITTORRENT
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { asked += query.text; emit(hit("BT", "Le voyage CAM", 1)); emit(hit("BT", "Le voyage 1080p", 2, ContentId.BtInfoHash("%040x".format(7)))) }
        }
        val last = UnifiedSearch(listOf(bt)).run(q).toList().last()
        assertEquals(listOf("NOT cam"), asked.toList())
        assertEquals(listOf("Le voyage 1080p"), last.hits.map { it.title })
    }

    /** A site with 5 pages of 10: pages come only as the demand rises, then the source says it is done. */
    @Test fun pagesAreFetchedOnDemandUntilExhausted() = kotlinx.coroutines.runBlocking {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val paged = object : PagedSearchSource {
            override val name = "P"
            override val network = NetworkId.BITTORRENT
            override fun pager(query: SearchQuery) = NumberedPager { page ->
                asked.incrementAndGet()
                if (page >= 5) emptyList() else (0 until 10).map { i ->
                    val n = page * 10 + i
                    SearchHit("debian $n", 1000, "magnet:?xt=urn:btih:" + "%040x".format(n), NetworkId.BITTORRENT, "P", ContentId.BtInfoHash("%040x".format(n)), 100 - n)
                }
            }
        }
        val demand = kotlinx.coroutines.flow.MutableStateFlow(5)
        val seen = java.util.concurrent.CopyOnWriteArrayList<SearchSnapshot>()
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { UnifiedSearch(listOf(paged)).run(SearchQuery("debian"), demand).collect { seen += it } }
        // first page only while the demand is met
        withTimeout(5_000) { while (seen.lastOrNull()?.sources?.get("P") != SourceState.Done(10, more = true)) delay(20) }
        delay(300)
        assertEquals(1, asked.get())
        val firstTitles = seen.last().hits.map { it.title }
        // the screen moves on: one more page
        demand.value = 15
        withTimeout(5_000) { while (seen.last().hits.size < 20 || !seen.last().finished) delay(20) }
        assertEquals(2, asked.get())
        // earlier results keep their place
        assertEquals(firstTitles, seen.last().hits.take(10).map { it.title })
        assertTrue(seen.last().hasMore)
        // « load everything »: until the source is empty, then the flow completes
        demand.value = Int.MAX_VALUE
        withTimeout(5_000) { job.join() }
        assertEquals(50, seen.last().hits.size)
        assertTrue(!seen.last().hasMore)
        assertEquals(6, asked.get())
    }

    @Test fun pagingStopsAtTheCap() = kotlinx.coroutines.runBlocking {
        val endless = object : PagedSearchSource {
            override val name = "E"
            override val network = NetworkId.BITTORRENT
            override fun pager(query: SearchQuery) = NumberedPager { page ->
                (0 until 100).map { i ->
                    val n = page * 100 + i
                    SearchHit("debian $n", 1000, "magnet:?xt=urn:btih:" + "%040x".format(n), NetworkId.BITTORRENT, "E", ContentId.BtInfoHash("%040x".format(n)), 1)
                }
            }
        }
        val last = withTimeout(10_000) {
            UnifiedSearch(listOf(endless), maxHits = 450).run(SearchQuery("debian"), kotlinx.coroutines.flow.MutableStateFlow(Int.MAX_VALUE)).toList().last()
        }
        assertEquals(450, last.hits.size)
        assertTrue(last.capped)
        assertTrue(!last.hasMore)
    }

    /** Without a demand (saved searches), a paged source gives its first page and the search ends. */
    @Test fun noDemandMeansFirstPageOnly() = runTest {
        val paged = object : PagedSearchSource {
            override val name = "P"
            override val network = NetworkId.BITTORRENT
            override fun pager(query: SearchQuery) = NumberedPager { page -> listOf(hit("P", "debian $page", 1, ContentId.BtInfoHash("%040x".format(page)))) }
        }
        val last = UnifiedSearch(listOf(paged)).run(SearchQuery("debian")).last()
        assertEquals(1, last.hits.size)
        assertEquals(SourceState.Done(1), last.sources["P"])
    }

    /** A live search asks again and puts the files published since in the list; paused, it asks nothing. */
    @Test fun liveSearchFindsNewFilesWithoutRunningAgain() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val published = java.util.concurrent.CopyOnWriteArrayList(listOf(hit("S", "debian 1", 5, ContentId.BtInfoHash("%040x".format(1)))))
        val src = object : SearchSource {
            override val name = "S"
            override val network = NetworkId.BITTORRENT
            override val liveEveryMillis = 50L
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { calls++; published.toList().forEach { emit(it) } }
        }
        val live = kotlinx.coroutines.flow.MutableStateFlow(1)
        val seen = java.util.concurrent.CopyOnWriteArrayList<SearchSnapshot>()
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            UnifiedSearch(listOf(src), publishEveryMillis = 20).run(SearchQuery("debian"), live = live).collect { seen += it }
        }
        withTimeout(5_000) { while (seen.lastOrNull()?.hits?.size != 1) delay(10) }
        published += hit("S", "debian 2 nouveau", 9, ContentId.BtInfoHash("%040x".format(2)))
        withTimeout(5_000) { while (seen.last().hits.size != 2) delay(10) }
        assertTrue("la recherche vivante reste ouverte", job.isActive)
        // paused: no more requests
        live.value = 0
        delay(200)
        val frozen = calls
        delay(400)
        assertEquals(frozen, calls)
        job.cancel()
    }
}
