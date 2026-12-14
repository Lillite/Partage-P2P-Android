package fr.lillite.partage.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Cahier OE, lots A and B: the file search under every title of a work, and the titles worked out on the phone. */
class WorkTitlesSearchTest {
    private fun h(n: Int) = "%040x".format(n)
    private fun hit(origin: String, title: String, n: Int, sources: Int = 10) =
        SearchHit(title, 1000, "magnet:?xt=urn:btih:${h(n)}", NetworkId.BITTORRENT, origin, ContentId.BtInfoHash(h(n)), sources)

    /** A source that records the texts it is asked, and whether two were ever asked at once. */
    private class Recorder(
        override val name: String,
        override val liveEveryMillis: Long? = LiveSearch.PUBLIC_MS,
        val answer: (String) -> List<SearchHit>,
    ) : SearchSource {
        override val network = NetworkId.BITTORRENT
        val asked = CopyOnWriteArrayList<SearchQuery>()
        private val running = AtomicInteger()

        @Volatile var overlap = false
        override fun search(query: SearchQuery): Flow<SearchHit> = flow {
            asked += query
            if (running.incrementAndGet() > 1) overlap = true
            delay(20)
            answer(query.text).forEach { emit(it) }
            running.decrementAndGet()
        }
    }

    // ---- OE-1, OE-9: SearchQuery.variants ----

    @Test fun variantQueriesKeepFiltersAndDropNumbers() {
        val q = SearchQuery("Le Voyage S01E02", Category.VIDEO, minSize = 5, ids = WorkIds(imdb = "tt1"), season = 1, episode = 2,
            variants = listOf("The Journey S01E02", "le voyage s01e02", "  ", "Viaje S01E02"),)
        val v = q.variantQueries()
        assertEquals(listOf("The Journey S01E02", "Viaje S01E02"), v.map { it.text })
        assertTrue(v.all { it.ids == WorkIds() && it.variants.isEmpty() && it.minSize == 5L && it.season == 1 && it.episode == 2 && it.category == Category.VIDEO })
        assertEquals(1, q.variantQueries(1).size)
        assertTrue(q.variantQueries(0).isEmpty())
        // accents count: « Amélie » and « Amelie » are two searches (eMule tells them apart)
        assertEquals(1, SearchQuery("Amélie", variants = listOf("Amelie")).variantQueries().size)
    }

    @Test fun withoutVariantsNothingChanges() = runTest {
        val s = Recorder("A") { listOf(hit("A", "debian", 1)) }
        val last = UnifiedSearch(listOf(s)).run(SearchQuery("debian")).last()
        assertEquals(listOf("debian"), s.asked.map { it.text })
        assertEquals(SourceState.Done(1), last.sources["A"])
    }

    // ---- OE-2, OE-3: one after the other on each source, one list ----

    @Test fun everyTitleIsAskedOneAfterTheOtherIntoOneList() = runTest {
        val s = Recorder("A") { t -> when (t) {
            "Shingeki no Kyojin" -> listOf(hit("A", "[Sub] Shingeki no Kyojin 01", 2))
            "L'Attaque des Titans" -> listOf(hit("A", "L'Attaque des Titans E01 VF", 3), hit("A", "Attack on Titan 01 MULTI", 1))
            else -> listOf(hit("A", "Attack on Titan 01 MULTI", 1))
        } }
        val q = SearchQuery("Attack on Titan", ids = WorkIds(anidb = 9541), variants = listOf("L'Attaque des Titans", "Shingeki no Kyojin"))
        val last = UnifiedSearch(listOf(s)).run(q).last()
        assertEquals(listOf("Attack on Titan", "L'Attaque des Titans", "Shingeki no Kyojin"), s.asked.map { it.text })
        assertFalse(s.overlap)
        // the main query alone carries the numbers
        assertEquals(WorkIds(anidb = 9541), s.asked[0].ids)
        assertEquals(WorkIds(), s.asked[1].ids)
        // merged by hash: 3 files, the one seen twice once
        assertEquals(3, last.hits.size)
        assertTrue(last.finished)
        assertEquals(SourceState.Done(4), last.sources["A"])
    }

    // ---- OE-4: relevance against the best title ----

    @Test fun aFileNamedUnderAnotherTitleIsFullyRelevant() {
        val q = SearchQuery("Attack on Titan", variants = listOf("Shingeki no Kyojin"))
        val m = Merger(q, 100)
        assertEquals(1.0, m.relevance("Shingeki.no.Kyojin.S01.1080p"), 0.0)
        assertEquals(1.0, m.relevance("Attack on Titan 01"), 0.0)
        assertEquals(0.0, m.relevance("Something else"), 0.0)
        assertEquals(0.0, Merger(SearchQuery("Attack on Titan"), 100).relevance("Shingeki no Kyojin"), 0.0)
    }

    // ---- OE-5: filters against the search that found the file ----

    @Test fun advancedFiltersCheckEachResultAgainstItsOwnTitle() = runTest {
        val s = Recorder("A", answer = { t -> if (t.startsWith("Le")) listOf(hit("A", "Le Voyage de Chihiro", 1)) else listOf(hit("A", "Spirited Away", 2)) })
        // the main text has operators: « Spirited Away NOT cam »; the variant has none
        val last = UnifiedSearch(listOf(s)).run(SearchQuery("Spirited Away NOT cam", variants = listOf("Le Voyage de Chihiro"))).last()
        assertEquals(setOf("Spirited Away", "Le Voyage de Chihiro"), last.hits.map { it.title }.toSet())
    }

    // ---- OE-6: further pages of every title, in turn ----

    @Test fun eachTitleHasItsPagesOnDemand() = kotlinx.coroutines.runBlocking {
        val asked = CopyOnWriteArrayList<String>()
        val paged = object : PagedSearchSource {
            override val name = "P"
            override val network = NetworkId.BITTORRENT
            override fun pager(query: SearchQuery): SearchPager {
                val base = if (query.text == "main") 0 else 1000
                return NumberedPager { page ->
                    asked += "${query.text}:$page"
                    if (page >= 2) emptyList() else (0 until 10).map { i -> hit("P", "${query.text} $page $i", base + page * 10 + i) }
                }
            }
        }
        val demand = kotlinx.coroutines.flow.MutableStateFlow(5)
        val seen = CopyOnWriteArrayList<SearchSnapshot>()
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            UnifiedSearch(listOf(paged)).run(SearchQuery("main", variants = listOf("other")), demand).collect { seen += it }
        }
        withTimeout(5_000) { while (seen.lastOrNull()?.sources?.get("P") != SourceState.Done(20, more = true)) delay(20) }
        assertEquals(listOf("main:0", "other:0"), asked.toList())
        demand.value = Int.MAX_VALUE
        withTimeout(5_000) { job.join() }
        // main and other in turn, each to its end
        assertEquals(listOf("main:0", "other:0", "main:1", "other:1", "main:2", "other:2"), asked.toList())
        assertEquals(40, seen.last().hits.size)
    }

    // ---- OE-7: budgets ----

    @Test fun carefulSitesGetThreeTitlesAtMost() = runTest {
        val careful = Recorder("Privé", liveEveryMillis = LiveSearch.CAREFUL_MS) { emptyList() }
        val open = Recorder("Public") { emptyList() }
        val q = SearchQuery("a title", variants = (1..10).map { "title $it" })
        UnifiedSearch(listOf(careful, open)).run(q).last()
        assertEquals(SearchSource.CAREFUL_TITLES, careful.asked.size)
        assertEquals(11, open.asked.size)
    }

    // ---- OE-45: titles sent to a site with an account, the user's setting ----

    @Test fun carefulTitlesFollowTheSettingWithinTheSafeCap() = runTest {
        val q = SearchQuery("a title", variants = (1..10).map { "title $it" })
        val five = Recorder("Privé", liveEveryMillis = LiveSearch.CAREFUL_MS) { emptyList() }
        UnifiedSearch(listOf(five), carefulTitles = 5).run(q).last()
        assertEquals(5, five.asked.size)
        val tooMany = Recorder("Privé", liveEveryMillis = LiveSearch.CAREFUL_MS) { emptyList() }
        UnifiedSearch(listOf(tooMany), carefulTitles = 99).run(q).last()
        assertEquals(SearchSource.CAREFUL_TITLES_MAX, tooMany.asked.size)
        val one = Recorder("Privé", liveEveryMillis = LiveSearch.CAREFUL_MS) { emptyList() }
        UnifiedSearch(listOf(one), carefulTitles = 0).run(q).last()
        assertEquals(1, one.asked.size)
    }

    @Test fun carefulSitesGetTheNextTitleOnlyWhenNothingWasFound() = runTest {
        val q = SearchQuery("main", variants = listOf("second", "third", "fourth"))
        val found = Recorder("Privé", liveEveryMillis = LiveSearch.CAREFUL_MS) { t -> if (t == "second") listOf(hit("Privé", t, 2)) else emptyList() }
        UnifiedSearch(listOf(found), carefulTitles = 6).run(q).last()
        // « main » found nothing, « second » found a file: « third » and « fourth » are never sent
        assertEquals(listOf("main", "second"), found.asked.map { it.text })
        // a public site still gets every title
        val open = Recorder("Public") { t -> listOf(hit("Public", t, t.length)) }
        UnifiedSearch(listOf(open), carefulTitles = 6).run(q).last()
        assertEquals(4, open.asked.size)
    }

    @Test fun carefulTitlesAreFiveSecondsApart() = kotlinx.coroutines.runBlocking {
        val s = Recorder("Privé", liveEveryMillis = LiveSearch.CAREFUL_MS) { emptyList() }
        val t0 = System.currentTimeMillis()
        UnifiedSearch(listOf(s), carefulTitles = 2).run(SearchQuery("one", variants = listOf("two"))).last()
        assertEquals(2, s.asked.size)
        assertTrue(System.currentTimeMillis() - t0 >= SearchSource.CAREFUL_GAP_MS)
    }

    @Test fun publicSitesTwelveTitlesHeavySearchesThree() = runTest {
        val heavy = Recorder("Tous", liveEveryMillis = LiveSearch.HEAVY_MS) { emptyList() }
        val open = Recorder("Public") { emptyList() }
        val q = SearchQuery("a title", variants = (1..29).map { "title $it" })
        UnifiedSearch(listOf(heavy, open)).run(q).last()
        assertEquals(SearchSource.CAREFUL_TITLES, heavy.asked.size)
        assertEquals(SearchSource.PUBLIC_TITLES, open.asked.size)
    }

    @Test fun noFurtherPagesForOtherTitlesWhenTheSourceSaysSo() = kotlinx.coroutines.runBlocking {
        val asked = CopyOnWriteArrayList<String>()
        val paged = object : PagedSearchSource {
            override val name = "S"
            override val network = NetworkId.ED2K
            override val variantPages = false
            override fun pager(query: SearchQuery): SearchPager = NumberedPager { page ->
                asked += "${query.text}:$page"
                val base = if (query.text == "main") 0 else 1000
                if (page >= 2) emptyList() else (0 until 10).map { i -> hit("S", "${query.text} $page $i", base + page * 10 + i) }
            }
        }
        val demand = kotlinx.coroutines.flow.MutableStateFlow(Int.MAX_VALUE)
        UnifiedSearch(listOf(paged)).run(SearchQuery("main", variants = listOf("other")), demand).last()
        assertEquals(listOf("main:0", "other:0", "main:1", "main:2"), asked.toList())
    }

    @Test fun aFailedSourceIsNotAskedTheOtherTitles() = runTest {
        val calls = AtomicInteger()
        val broken = object : SearchSource {
            override val name = "B"
            override val network = NetworkId.BITTORRENT
            override fun search(query: SearchQuery): Flow<SearchHit> = flow { calls.incrementAndGet(); error("hors ligne") }
        }
        val last = UnifiedSearch(listOf(broken)).run(SearchQuery("x y", variants = listOf("z w"))).last()
        assertEquals(1, calls.get())
        assertEquals(SourceState.Failed("hors ligne"), last.sources["B"])
    }

    @Test fun aFailingTitleStopsTheOthersButKeepsWhatWasFound() = runTest {
        val s = Recorder("A") { t -> if (t == "bad") error("oups") else listOf(hit("A", t, t.length)) }
        val last = UnifiedSearch(listOf(s)).run(SearchQuery("good one", variants = listOf("fine title", "bad", "never"))).last()
        // the site refused once: it is not asked again (anti-ban), the results already found stay
        assertEquals(listOf("good one", "fine title", "bad"), s.asked.map { it.text })
        assertEquals(setOf("good one", "fine title"), last.hits.map { it.title }.toSet())
        assertEquals(SourceState.Done(2), last.sources["A"])
        assertTrue(last.finished)
    }

    @Test fun titlesOfTheSameSourceAreSpacedOut() = kotlinx.coroutines.runBlocking {
        val s = Recorder("A") { emptyList() }
        val t0 = System.currentTimeMillis()
        UnifiedSearch(listOf(s)).run(SearchQuery("one", variants = listOf("two", "three"))).last()
        assertTrue(System.currentTimeMillis() - t0 >= 2 * SearchSource.TITLE_GAP_MS)
    }

    // ---- OE-8: which title is being asked ----

    @Test fun theStateSaysWhichTitleIsAsked() = runTest {
        val s = Recorder("A") { emptyList() }
        val all = UnifiedSearch(listOf(s)).run(SearchQuery("one", variants = listOf("two", "three")), demand = null).let { f ->
            val out = ArrayList<SearchSnapshot>(); f.collect { out += it }; out
        }
        val titles = all.mapNotNull { (it.sources["A"] as? SourceState.Fetching)?.let { f -> f.title to f.titles } }.distinct()
        assertTrue(titles.toString(), titles.contains(2 to 3))
        assertEquals(SourceState.Done(0), all.last().sources["A"])
    }

    // ---- OE-12, OE-13: derived forms ----

    @Test fun derivedForms() {
        assertEquals("Amelie", TitleVariants.withoutAccents("Amélie"))
        assertEquals("Lœuvre".let { TitleVariants.withoutAccents(it) }, "Loeuvre")
        assertEquals("Mission Impossible Fallout", TitleVariants.withoutPunctuation("Mission: Impossible - Fallout"))
        assertEquals("Mission", TitleVariants.withoutSubtitle("Mission: Impossible - Fallout"))
        assertNull(TitleVariants.withoutSubtitle("Spider-Man"))
        assertEquals("Matrix", TitleVariants.withoutArticle("The Matrix"))
        assertEquals("Âge de glace", TitleVariants.withoutArticle("L'Âge de glace"))
        assertNull(TitleVariants.withoutArticle("Theodore"))
        assertEquals(listOf("Fast and Furious", "Fast et Furious"), TitleVariants.ampersand("Fast & Furious"))
        assertEquals(listOf("Rocky 2"), TitleVariants.numerals("Rocky II"))
        assertEquals(listOf("Rocky II"), TitleVariants.numerals("Rocky 2"))
        // a leading number is often a year or a word: left as is
        assertTrue(TitleVariants.numerals("1917").isEmpty())
        assertEquals("Brat", TitleVariants.transliterate("Брат"))
        assertEquals("Ironiya sudby", TitleVariants.transliterate("Ирония судьбы"))
        assertEquals("Zormpas", TitleVariants.transliterate("Ζορμπάς"))
        assertNull(TitleVariants.transliterate("進撃の巨人"))
        assertNull(TitleVariants.transliterate("Matrix"))
        assertTrue(TitleVariants.derived("L'Âge de glace").containsAll(listOf("L'Age de glace", "LÂge de glace", "Âge de glace", "L Age de glace")))
    }

    // ---- OE-14, OE-15: order, repeats, vague titles ----

    @Test fun orderOfUseRepeatsAndVagueTitles() {
        val titles = listOf(
            LangTitle("Shingeki no Kyojin", "x-jat"), LangTitle("Ataque a los Titanes", "es"), LangTitle("Attack on Titan", "en"),
            LangTitle("L'Attaque des Titans", "fr"), LangTitle("AoT", null), LangTitle("attack on titan", "us"), LangTitle("Titans", null),
        )
        val v = TitleVariants.of("Attack on Titan", "進撃の巨人", titles, "fr", max = 30)
        assertEquals(listOf("Attack on Titan", "進撃の巨人", "L'Attaque des Titans", "Shingeki no Kyojin"), v.take(4))
        // « AoT » is too vague on its own; the same title in other letter case once only
        assertFalse("AoT" in v)
        assertEquals(1, v.count { it.equals("attack on titan", true) })
        assertTrue("Ataque a los Titanes" in v)
        // the derived forms come after the titles the databases gave
        assertTrue(v.indexOf("L Attaque des Titans") > v.indexOf("Ataque a los Titanes"))
        assertEquals(3, TitleVariants.of("Attack on Titan", null, titles, "fr", max = 3).size)
        // the chosen title is kept even when vague
        assertEquals("It", TitleVariants.of("It", null, emptyList(), "fr").first())
        assertTrue(TitleVariants.vague("Love"))
        assertFalse(TitleVariants.vague("進撃"))
        assertFalse(TitleVariants.vague("Le Voyage"))
    }

    @Test fun workQueryCarriesTheVariants() {
        val w = Work("Spirited Away", WorkKind.ANIME, year = 2001, ids = WorkIds(anidb = 112))
        val q = w.query("Spirited Away", variants = listOf("Le Voyage de Chihiro"))
        assertEquals(listOf("Le Voyage de Chihiro"), q.variants)
        assertEquals(2001, q.ids.year)
        assertEquals(listOf(LangTitle("千と千尋の神隠し")), w.copy(originalTitle = "千と千尋の神隠し").knownTitles())
    }

    // ---- OE-40: new numbers merge two cards ----

    @Test fun newNumbersMergeCards() {
        val a = Work("Berserk", WorkKind.BOOK, ids = WorkIds(mangadex = "801513ba"), sources = setOf("MangaDex"))
        val b = Work("ベルセルク", WorkKind.BOOK, ids = WorkIds(mangadex = "801513ba", anilist = 30002), sources = setOf("AniList"))
        val m = WorkMerger.merge(listOf(a, b))
        assertEquals(1, m.size)
        assertEquals(30002, m[0].ids.anilist)
        assertEquals(1, WorkMerger.merge(listOf(Work("Portal", WorkKind.GAME, ids = WorkIds(steam = 400)), Work("Portal (jeu)", WorkKind.GAME, ids = WorkIds(steam = 400)))).size)
        assertEquals(1, WorkMerger.merge(listOf(Work("X", WorkKind.MOVIE, ids = WorkIds(simkl = 5)), Work("Y", WorkKind.MOVIE, ids = WorkIds(simkl = 5)))).size)
    }
}
