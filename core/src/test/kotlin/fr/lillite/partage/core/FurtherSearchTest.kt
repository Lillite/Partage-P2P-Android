package fr.lillite.partage.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** RS-183 to RS-196: « Chercher encore plus » goes further than the sources went by themselves. */
class FurtherSearchTest {
    private fun hit(origin: String, title: String) = "%040x".format(java.math.BigInteger(1, title.toByteArray()).mod(java.math.BigInteger.ONE.shiftLeft(160)))
        .let { SearchHit(title, 1000, "magnet:?xt=urn:btih:$it", NetworkId.BITTORRENT, origin, ContentId.BtInfoHash(it), 1) }

    /** A site: [answer] gives page [page] of the text asked. */
    private open class Site(
        override val name: String,
        override val liveEveryMillis: Long? = LiveSearch.PUBLIC_MS,
        override val countable: Boolean = true,
        val maxPages: Int = 1,
        val extendable: Boolean = false,
        override val furtherGapMillis: Long = 0L,
        val answer: suspend Site.(text: String, page: Int) -> List<SearchHit>,
    ) : PagedSearchSource {
        override val network = NetworkId.BITTORRENT
        val asked = CopyOnWriteArrayList<Pair<String, Int>>()
        override fun pager(query: SearchQuery): SearchPager = NumberedPager(maxPages, extendable) { p ->
            asked += query.text to p
            answer(query.text, p)
        }
    }

    private class Open(val further: SearchFurther, val demand: MutableStateFlow<Int>, val last: MutableStateFlow<SearchSnapshot?>, private val job: Job) {
        suspend fun until(what: (SearchSnapshot) -> Boolean): SearchSnapshot = withTimeout(20_000) { last.first { it != null && what(it) }!! }
        suspend fun ends(): SearchSnapshot = until { it.finished && !it.hasMore }

        /** One push of the button, and what the list became. */
        suspend fun push(): SearchSnapshot {
            val n = further.asked.value + 1
            further.ask()
            return until { it.further?.round == n && it.further?.running == false }
        }
        fun close() = job.cancel()
    }

    private fun CoroutineScope.open(vararg sources: SearchSource, query: SearchQuery = SearchQuery("linux"), demand: Int = Int.MAX_VALUE, queries: Int = 3, search: UnifiedSearch? = null): Open {
        val f = SearchFurther(queries)
        val d = MutableStateFlow(demand)
        val last = MutableStateFlow<SearchSnapshot?>(null)
        val s = search ?: UnifiedSearch(sources.toList(), timeoutMillis = 500, pageTimeoutMillis = 500, publishEveryMillis = 20, memoryRoom = { true })
        return Open(f, d, last, launch { s.run(query, d, further = f).collect { last.value = it } })
    }

    /** RS-184: a source that failed or timed out is asked again, and answers this time. */
    @Test fun sourcesThatFailedAreAskedAgain() = runBlocking {
        val broken = Site("panne") { _, _ -> if (asked.size == 1) error("HTTP 500") else listOf(hit("panne", "linux un")) }
        val slow = Site("lent") { _, _ ->
            if (asked.size == 1) delay(5_000)
            // longer than the first wait, shorter than the second
            delay(700)
            listOf(hit("lent", "linux deux"))
        }
        val o = open(broken, slow)
        assertTrue(o.ends().hits.isEmpty())
        val s = o.push()
        assertEquals(2, s.hits.size)
        assertEquals(2, s.further!!.found)
        assertEquals(0, s.further!!.failed)
        assertTrue(s.sources.values.all { it is SourceState.Done })
        o.close()
    }

    /** RS-192: a source still down is counted, and the round says so. */
    @Test fun sourcesStillDownAreCounted() = runBlocking {
        val o = open(Site("panne") { _, _ -> error("HTTP 500") }, Site("ok") { _, _ -> listOf(hit("ok", "linux")) })
        o.ends()
        val s = o.push()
        assertEquals(1, s.further!!.failed)
        assertEquals(1, s.further!!.asked)
        assertTrue(s.sources["panne"] is SourceState.Failed)
        assertEquals(1, s.hits.size)
        o.close()
    }

    /** RS-185: the page that failed is the one asked again; the pages after it follow, none is skipped. */
    @Test fun aFailedPageIsResumedWithoutSkippingAny() = runBlocking {
        var down = true
        val site = Site("pages", maxPages = 50) { text, p ->
            if (text != "linux" || p >= 4) emptyList() else if (p == 2 && down) error("HTTP 502") else List(5) { hit("pages", "linux p$p n$it") }
        }
        val o = open(site)
        assertEquals(10, o.ends().hits.size)
        down = false
        assertEquals(20, o.push().hits.size)
        assertEquals(listOf(0, 1, 2, 2, 3, 4), site.asked.filter { it.first == "linux" }.map { it.second })
        o.close()
    }

    /** RS-186: the app's own page limit is lifted for a public site, never for a site with an account. */
    @Test fun thePageLimitIsLiftedForPublicSitesOnly() = runBlocking {
        val open = Site("public", maxPages = 3, extendable = true) { text, p -> if (text == "linux" && p < 5) listOf(hit("public", "linux a$p")) else emptyList() }
        val account = Site("compte", LiveSearch.CAREFUL_MS, maxPages = 3) { _, p -> List(30) { hit("compte", "linux c$p $it") } }
        val o = open(open, account)
        assertEquals(93, o.ends().hits.size)
        assertEquals(95, o.push().hits.size)
        o.push()
        assertEquals("le site à compte ne reçoit rien de plus", 3, account.asked.size)
        o.close()
    }

    /** RS-187: narrower requests open other slices of a site that shows 30 results per request. */
    @Test fun narrowerRequestsReachWhatTheSiteDidNotShow() = runBlocking {
        val catalogue = List(200) { "linux " + listOf("debian", "ubuntu", "fedora", "arch")[it % 4] + " numero$it" }
        val site = Site("court") { text, _ ->
            (listOf("recette ubuntu") + catalogue.filter { t -> text.split(' ').all { it in t } }.take(30)).map { hit("court", it) }
        }
        val o = open(site)
        val before = o.ends().hits
        assertEquals(31, before.size)
        val s = o.push()
        assertTrue("${s.hits.size}", s.hits.size > 60)
        assertEquals(s.hits.size - before.size, s.further!!.found)
        assertEquals("trois demandes de plus par défaut", 4, site.asked.size)
        // RS-195: what was listed stays first
        assertEquals(before.map { it.key }.toSet(), s.hits.take(before.size).map { it.key }.toSet())
        // the word alone brings nothing else in
        assertTrue(s.hits.count { !it.title.startsWith("linux") } == 1)
        o.close()
    }

    /** RS-187: a result without the words searched, that a further request brings, is left out. */
    @Test fun resultsOfTheAddedWordAloneAreLeftOut() = runBlocking {
        val site = Site("large") { text, _ -> if (text == "linux") List(40) { hit("large", "linux debian $it") } + List(40) { hit("large", "linux $it") } else List(10) { hit("large", "debian seul $it") } }
        val o = open(site)
        o.ends()
        assertEquals(0, o.push().further!!.found)
        o.close()
    }

    /** RS-187: no further request to a site with an account, to a personal indexer, nor to a short list. */
    @Test fun accountsIndexersAndShortListsGetNoFurtherRequest() = runBlocking {
        fun many(n: String): suspend Site.(String, Int) -> List<SearchHit> = { _, _ -> List(50) { hit(n, "linux $n debian $it") } }
        val account = Site("compte", LiveSearch.CAREFUL_MS, answer = many("compte"))
        val indexer = Site("indexeur", countable = false, answer = many("indexeur"))
        val local = Site("local", LiveSearch.LOCAL_MS, answer = many("local"))
        val short = Site("peu") { _, _ -> List(3) { hit("peu", "linux peu debian $it") } }
        val o = open(account, indexer, local, short)
        o.ends()
        val s = o.push()
        listOf(account, indexer, local, short).forEach { assertEquals(it.name, 1, it.asked.size) }
        assertTrue(s.further!!.nothingLeft)
        o.close()
    }

    /** The words sent never come from a site with an account, a personal indexer or a hidden site. */
    @Test fun wordsOfPrivatePlacesAreNotSent() = runBlocking {
        val account = Site("compte", LiveSearch.CAREFUL_MS) { _, _ -> List(50) { hit("compte", "linux secretun $it") } }
        val indexer = Site("indexeur", countable = false) { _, _ -> List(50) { hit("indexeur", "linux secretdeux $it") } }
        val hidden = Site("i2p") { _, _ -> List(50) { hit("i2p", "linux secrettrois $it") } }
        val public = Site("public") { _, _ -> List(25) { hit("public", "linux ouvert $it") } + List(30) { hit("public", "linux $it") } }
        val s = UnifiedSearch(listOf(account, indexer, hidden, public), publishEveryMillis = 20, notCountable = setOf("i2p"), memoryRoom = { true })
        val o = open(search = s, queries = 10)
        o.ends()
        o.push()
        assertTrue(public.asked.any { it.first == "linux ouvert" })
        (account.asked + indexer.asked + hidden.asked + public.asked).forEach { assertFalse(it.first, "secret" in it.first) }
        o.close()
    }

    /** RS-188: the other spelling goes first, and RS-196 sets how many requests a round makes. */
    @Test fun otherSpellingFirstAndTheSettingIsFollowed() = runBlocking {
        fun site(n: String) = Site(n) { text, _ -> List(40) { hit(n, "$text debian$it film") } }
        val one = site("un")
        val o = open(one, query = SearchQuery("été"), queries = 1)
        o.ends()
        o.push()
        assertEquals(listOf("été", "ete"), one.asked.map { it.first })
        o.close()
        assertEquals(10, SearchFurther(99).queries)
        assertEquals(1, SearchFurther(0).queries)
        assertTrue(FurtherWords.spellings(SearchQuery("linux")).isEmpty())
        assertTrue(FurtherWords.spellings(SearchQuery("été OR hiver")).isEmpty())
    }

    /** RS-189, RS-190: a network's own wider search comes first, then its own way with each word. */
    @Test fun aNetworkGoesFurtherItsOwnWay() = runBlocking {
        val words = CopyOnWriteArrayList<String?>()
        val kad = object : Site("Kad", answer = { _, _ -> List(6) { hit("Kad", "linux debian $it") } + List(7) { hit("Kad", "linux n$it") } }), FurtherSource {
            override fun further(query: SearchQuery, word: String?): SearchPager? {
                words += word
                return SearchPager { emit ->
                    emit(hit("Kad", "linux trouve ${word ?: "ailleurs"}"))
                    false
                }
            }
        }
        val o = open(kad, queries = 1)
        o.ends()
        assertEquals(2, o.push().further!!.found)
        assertEquals(listOf(null, "debian"), words.toList())
        o.close()
    }

    /** RS-191: the limit rises at each push while the memory allows it, and the list stops growing when it does not. */
    @Test fun theLimitRisesWithTheMemory() = runBlocking {
        var room = true
        val site = Site("grand", maxPages = 500) { text, p -> if (text == "linux") List(1_000) { hit("grand", "linux $p $it") } else emptyList() }
        val s = UnifiedSearch(listOf(site), publishEveryMillis = 20, memoryRoom = { room })
        val o = open(search = s)
        val first = o.ends()
        assertEquals(UnifiedSearch.MAX_HITS, first.hits.size)
        assertTrue(first.capped)
        val more = o.push()
        assertEquals(2 * UnifiedSearch.MAX_HITS, more.hits.size)
        assertEquals(UnifiedSearch.MAX_HITS, more.further!!.found)
        assertFalse(more.further!!.memoryFull)
        room = false
        val none = o.push()
        assertEquals(0, none.further!!.found)
        assertTrue(none.further!!.memoryFull)
        assertFalse(none.further!!.nothingLeft)
        o.close()
    }

    /** RS-193: nothing new anywhere is said; the next push still tries other words. */
    @Test fun nothingLeftIsSaidAndCanBeTriedAgain() = runBlocking {
        val site = Site("fini") { _, _ -> List(40) { hit("fini", "linux ${listOf("debian", "ubuntu", "fedora", "arch")[it % 4]} $it") } }
        val o = open(site, queries = 1)
        o.ends()
        // one word for nothing does not say there is nothing left: others were not tried
        assertFalse(o.push().further!!.nothingLeft)
        assertTrue(o.push().further!!.nothingLeft)
        val before = site.asked.size
        o.push()
        assertEquals(before + 1, site.asked.size)
        assertEquals("jamais deux fois la même demande", site.asked.size, site.asked.toSet().size)
        o.close()
    }

    /** RS-194: stopped at once, what was found stays, and the next push goes on from there. */
    @Test fun aRoundCanBeStoppedAndResumed() = runBlocking {
        val site = Site("long", maxPages = 100) { text, p ->
            if (p > 0) delay(30)
            if (text != "linux" || p >= 20) emptyList() else List(5) { hit("long", "linux $p $it") }
        }
        val o = open(site, demand = 1)
        assertTrue(o.until { it.hasMore }.hits.size == 5)
        o.further.ask()
        o.until { it.hits.size >= 20 }
        o.further.stop()
        val s = o.until { it.further?.running == false }
        assertTrue(s.further!!.stopped)
        assertTrue(s.finished)
        assertTrue(s.hits.size in 20..99)
        assertEquals(100, o.push().hits.size)
        o.close()
    }

    /** RS-187: the words cut the results in different parts, as written in the names, never a word searched. */
    @Test fun wordsSplitTheResults() {
        val titles = List(30) { "Linux français $it" } + List(25) { "linux français 1080p x$it" } + List(20) { "linux Ελληνικά $it" } + List(40) { "linux z$it" }
        val w = FurtherWords.of(SearchQuery("linux"), titles)
        assertEquals("ελληνικά", w[if (w[0] == "français") 1 else 0])
        assertTrue("français" in w && "1080p" in w)
        assertFalse("linux" in w)
        assertEquals("mkv (\"a b\" OR c)", FurtherWords.narrowed(SearchQuery("\"a b\" OR c"), "mkv").text)
        assertTrue(FurtherWords.of(SearchQuery("linux"), emptyList()).isEmpty())
    }

    /** RS-185, RS-193: a page that always fails is given up, and keeps neither its source nor the others from going on. */
    @Test fun aPageThatNeverComesBlocksNothing() = runBlocking {
        val bad = Site("cassé", maxPages = 50) { text, p -> if (text == "linux" && p == 1) error("HTTP 403") else if (p > 1) emptyList() else List(40) { hit("cassé", "$text debian $it") } }
        val fine = Site("fini") { _, _ -> List(40) { hit("fini", "linux ${listOf("arch", "ubuntu", "fedora", "suse", "mint", "gentoo")[it % 6]} $it") } }
        val o = open(bad, fine, queries = 1)
        o.ends()
        repeat(7) { o.push() }
        // once by the search, three times by the rounds
        assertEquals(4, bad.asked.count { it == "linux" to 1 })
        assertTrue("d'autres demandes ensuite", bad.asked.any { it.first != "linux" })
        assertTrue("la source finie est réessayée", fine.asked.size > 3)
        o.close()
    }

    /** RS-194: a stop during the pause before a request keeps that request for the next push. */
    @Test fun aStopDuringThePauseLosesNoRequest() = runBlocking {
        val site = Site("lent", furtherGapMillis = 400) { text, _ -> List(40) { hit("lent", "$text debian$it film") } }
        val o = open(site, query = SearchQuery("été"), queries = 1)
        o.ends()
        o.further.ask()
        o.until { it.further?.running == true }
        delay(100)
        o.further.stop()
        o.until { it.further?.running == false }
        assertEquals(1, site.asked.size)
        o.push()
        assertEquals(listOf("été", "ete"), site.asked.map { it.first })
        o.close()
    }

    /** RS-190: the source's pause holds before the first request of a round too. */
    @Test fun thePauseHoldsBetweenRounds() = runBlocking {
        val times = CopyOnWriteArrayList<Long>()
        val site = Site("rythme", furtherGapMillis = 300) { text, _ ->
            times += System.nanoTime() / 1_000_000
            List(40) { hit("rythme", "$text ${listOf("arch", "ubuntu", "fedora")[it % 3]} $it") }
        }
        val o = open(site, queries = 2)
        o.ends()
        o.push()
        o.push()
        assertTrue("${times.size}", times.size >= 4)
        times.zipWithNext { a, b -> assertTrue("${b - a} ms", b - a >= 290) }
        o.close()
    }

    /** RS-194: a double tap is one round, and a stop leaves none behind it. */
    @Test fun aDoubleTapIsOneRound() = runBlocking {
        val site = Site("double", furtherGapMillis = 200) { text, _ -> List(40) { hit("double", "$text ${listOf("arch", "ubuntu", "fedora")[it % 3]} $it") } }
        val o = open(site, queries = 3)
        o.ends()
        o.further.ask()
        o.until { it.further?.running == true }
        o.further.ask()
        o.further.stop()
        o.until { it.further?.running == false }
        val n = site.asked.size
        delay(500)
        assertFalse(o.last.value!!.further!!.running)
        assertEquals(n, site.asked.size)
        o.close()
    }

    /** RS-193: no source answers: said as such, not as « nothing left ». */
    @Test fun noAnswerAtAllIsNotNothingLeft() = runBlocking {
        val o = open(Site("a") { _, _ -> error("hors ligne") }, Site("b") { _, _ -> error("hors ligne") })
        o.ends()
        val f = o.push().further!!
        assertTrue(f.noAnswer)
        assertFalse(f.nothingLeft)
        o.close()
    }

    /** RS-184: a site with an account that failed is asked again once, whatever the pushes. */
    @Test fun anAccountSiteIsRetriedOnce() = runBlocking {
        val site = Site("compte", LiveSearch.CAREFUL_MS, furtherGapMillis = 300) { _, _ -> error("HTTP 503") }
        assertTrue(site.withAccount)
        val o = open(site)
        o.ends()
        // stopped during the pause: the retry is still to come
        o.further.ask()
        o.until { it.further?.running == true }
        delay(50)
        o.further.stop()
        o.until { it.further?.running == false }
        assertEquals(1, site.asked.size)
        assertTrue(o.push().further!!.noAnswer)
        // nothing sent any more: the connection is not to blame
        assertFalse(o.push().further!!.noAnswer)
        assertEquals(2, site.asked.size)
        o.close()
    }

    /** RS-191: a list that fills up on the last page of a request does not ask that request again. */
    @Test fun aListFullOnALastPageIsNotReadAgain() = runBlocking {
        // the first round has room for 15 more pages: the 16th and last one fills the list
        val site = Site("plein", maxPages = 16) { text, p -> if (text == "linux") List(1_000) { hit("plein", "linux $p $it") } else emptyList() }
        val s = UnifiedSearch(listOf(site), publishEveryMillis = 20, maxHits = 1_000, memoryRoom = { true })
        val o = open(search = s)
        o.until { it.capped }
        assertEquals(16_000, o.push().hits.size)
        o.push()
        assertEquals(site.asked.size, site.asked.toSet().size)
        o.close()
    }

    /** RS-194: a page under way when the round is stopped is taken whole. */
    @Test fun aPageStoppedHalfwayIsTakenWhole() = runBlocking {
        val site = Site("entier", maxPages = 30) { text, p -> if (text != "linux" || p >= 12) emptyList() else List(700) { hit("entier", "linux $p $it") } }
        val o = open(site, demand = 1)
        o.until { it.hasMore }
        repeat(4) {
            o.further.ask()
            o.until { it.further?.running == true }
            delay(15)
            o.further.stop()
            o.until { it.further?.running == false }
        }
        assertEquals(12 * 700, o.push().hits.size)
        o.close()
    }
}
