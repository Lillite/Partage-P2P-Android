package fr.lillite.partage.core.feed

import fr.lillite.partage.core.CountPace
import fr.lillite.partage.core.Counted
import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.SourceCounter
import fr.lillite.partage.core.SourceCounting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** RS-43: the Flux's entries enriched with their sources (RS-10, RS-27) and their metadata (BEP 9). */
class FeedEnrichTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 10 * 24 * 3_600_000L

    private fun hex(i: Int) = "%040x".format(i + 1)

    private fun item(
        i: Int,
        source: String = "public",
        seeders: Int = -1,
        size: Long = -1,
        torrentUrl: String? = null,
        magnet: String? = "magnet:?xt=urn:btih:${hex(i)}&dn=Doc+$i",
        received: Long = now,
        noCount: Boolean = false,
        page: String? = null,
    ) = FeedItem(
        key = FeedItem.keyOf("Doc $i", size, infoHash = hex(i)), network = FeedNetwork.TORRENT, title = "Doc $i", size = size,
        published = received, received = received, magnet = magnet, torrentUrl = torrentUrl, infoHash = hex(i), seeders = seeders,
        seen = listOf(FeedSeen(source, source, received)), noCount = noCount, page = page,
    )

    /** The pace's own time: its waits move this clock, never the real one. */
    private var paceNow = 0L
    private val sleeps = ArrayList<Long>()

    private fun pace() = CountPace({ paceNow }) {
        sleeps += it
        paceNow += it
    }

    private fun store(vararg items: FeedItem) = FeedStore(tmp.root.resolve("flux.jsonl")) { now }.also { it.add(items.toList()) }

    @Test fun privateAndNotCountableEntriesAreNeverEnriched() {
        val privateTracker = "magnet:?xt=urn:btih:${hex(2)}&tr=https%3A%2F%2Ftracker.example.org%2Fannounce%3Fpasskey%3Dabcdef0123456789abcdef"
        val items = listOf(
            item(0),
            item(1, source = "account-feed"),
            item(2, magnet = privateTracker),
            item(3, noCount = true),
            item(4, source = FeedEnrich.PRIVATE_LIVE),
            item(5, page = "http://site.i2p/torrent/5"),
            item(6, magnet = "magnet:?xt=urn:btih:${hex(6)}&tr=http%3A%2F%2Ftracker.i2p%2Fa"),
        )
        // a hash given by a private place stays private even when a public feed gives it too
        val shared = item(7, source = "account-feed").let { it.copy(seen = it.seen + FeedSeen("public", "public", now)) }
        val all = items + shared
        assertEquals(listOf(hex(0)), FeedEnrich.toCount(all, setOf("account-feed"), now).map { it.first })
        assertEquals(listOf(hex(0)), FeedEnrich.toFetch(all, setOf("account-feed"), now).map { it.first })

        // a whole pass asks nothing for them, and leaves them untouched
        val asked = Collections.synchronizedList(ArrayList<String>())
        val s = store(*all.toTypedArray())
        val e = FeedEnricher(
            s,
            counter = {
                SourceCounter { h ->
                    asked += h
                    h.associateWith { Counted(5, 9) }
                }
            },
            metadata = {
                { h, _ ->
                    asked += "meta:$h"
                    FeedMeta("Doc", 100, 3)
                }
            },
            privateSources = { setOf("account-feed") }, pace = pace(), clock = { now },
        )
        runBlocking { e.pass() }
        // the metadata first, then the counting
        assertEquals(listOf("meta:${hex(0)}", hex(0)), asked.toList())
        all.drop(1).forEach {
            assertEquals(-1, s.get(it.key)!!.seeders)
            assertEquals(-1, s.get(it.key)!!.files)
        }
        // a private feed's items keep their mark once the feed is gone (the mark is sticky in the store)
        s.add(listOf(item(3)))
        assertTrue(s.get(item(3).key)!!.noCount)
    }

    @Test fun aUserPrivateTorrentAndAPrivateMetadataStopTheEnrichment() {
        val s = store(item(0), item(1), item(2, torrentUrl = "https://site.org/2.torrent"))
        val asked = ArrayList<String>()
        val e = FeedEnricher(
            s,
            counter = {
                SourceCounter { h ->
                    asked += h
                    emptyMap()
                }
            },
            metadata = { { h, _ -> FeedMeta("Doc", 100, 2, isPrivate = h == hex(0)) } },
            privateSources = { emptySet() }, privateHash = { it == hex(1) }, pace = pace(), clock = { now },
        )
        runBlocking { e.pass() }
        // the metadata is read before any counting: the torrent with the private flag is never
        // scraped, not even once; the user's private one neither; the .torrent one is counted
        assertEquals(listOf(hex(2)), asked)
        assertTrue(s.get(item(0).key)!!.noCount)
        assertEquals(-1, s.get(item(0).key)!!.files)
        now += FeedEnrich.RECOUNT_MS + FeedEnrich.META_RETRY_MS
        assertNull(FeedEnrich.countable(s.get(item(0).key)!!, emptySet()))
        // a magnet-only entry not yet asked for its metadata waits for it when BEP 9 is on in the pass
        val fresh = listOf(item(5))
        assertTrue(FeedEnrich.toCount(fresh, emptySet(), now, metaFirst = true).isEmpty())
        assertEquals(listOf(hex(5)), FeedEnrich.toCount(fresh, emptySet(), now).map { it.first })
        assertEquals(listOf(hex(5)), FeedEnrich.toCount(fresh.map { it.copy(metaTriedAt = now) }, emptySet(), now, metaFirst = true).map { it.first })
    }

    @Test fun thePaceIsSharedWithTheSearch() = runBlocking {
        // the search's counting is a round of the app's one pace, as a search's (foreground) round
        val before = SourceCounting.pace.rounds
        var inForeground = false
        val counter = SourceCounter { h ->
            inForeground = SourceCounting.pace.searchBusy()
            h.associateWith { Counted(1, 2) }
        }
        val site = object : fr.lillite.partage.core.SearchSource {
            override val name = "Site"
            override val network = fr.lillite.partage.core.NetworkId.BITTORRENT
            override fun search(query: fr.lillite.partage.core.SearchQuery) = kotlinx.coroutines.flow.flowOf(
                fr.lillite.partage.core.SearchHit("Doc", 1, "magnet:?xt=urn:btih:${hex(0)}", fr.lillite.partage.core.NetworkId.BITTORRENT, "Site", fr.lillite.partage.core.ContentId.BtInfoHash(hex(0))),
            )
        }
        fr.lillite.partage.core.UnifiedSearch(listOf(site), counter = counter).run(fr.lillite.partage.core.SearchQuery("doc")).last()
        assertTrue(inForeground)
        assertTrue(SourceCounting.pace.rounds > before)
        // one pass of the Flux counts at most one search's worth, BATCH hashes per round
        val many = (0 until SourceCounting.MAX_PER_SEARCH + 50).map { item(it) }
        assertEquals(SourceCounting.MAX_PER_SEARCH, FeedEnrich.toCount(many, emptySet(), now).size)
        val s = store(*many.take(200).toTypedArray())
        val sizes = ArrayList<Int>()
        val shared = pace()
        val c = SourceCounter { h ->
            sizes += h.size
            emptyMap()
        }
        FeedEnricher(s, counter = { c }, metadata = { null }, privateSources = { emptySet() }, pace = shared, clock = { now }).pass()
        assertEquals(listOf(SourceCounting.BATCH, SourceCounting.BATCH, 200 - 2 * SourceCounting.BATCH), sizes)
        assertEquals(3L, shared.rounds)
    }

    @Test fun backgroundRoundsAreSpacedByRoundMs() = runBlocking {
        paceNow = 1_000_000
        val p = pace()
        val s = store(*(0 until 200).map { item(it) }.toTypedArray())
        val rounds = ArrayList<LongRange>()
        val c = SourceCounter { h ->
            val start = paceNow
            paceNow += 300
            rounds += start..paceNow
            h.associateWith { Counted(1, 2) }
        }
        val pass = FeedEnricher(s, counter = { c }, metadata = { null }, privateSources = { emptySet() }, pace = p, clock = { now }).pass()
        assertEquals(200, pass.counted)
        assertFalse(pass.yielded)
        assertEquals(3, rounds.size)
        // each round of the Flux starts ROUND_MS after the one before ended, not sooner
        rounds.zipWithNext().forEach { (a, b) -> assertEquals(SourceCounting.ROUND_MS, b.first - a.last) }
        assertEquals(listOf(SourceCounting.ROUND_MS, SourceCounting.ROUND_MS), sleeps)
    }

    @Test fun aSearchQueuedBehindTheFluxGoesNextWithoutWaiting() = runBlocking {
        paceNow = 1_000_000
        val p = pace()
        val s = store(*(0 until 200).map { item(it) }.toTypedArray())
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val starts = ArrayList<Pair<String, Long>>()
        val c = SourceCounter { h ->
            starts += "flux" to paceNow
            entered.complete(Unit)
            gate.await()
            paceNow += 100
            h.associateWith { Counted(1, 2) }
        }
        val pass = async { FeedEnricher(s, counter = { c }, metadata = { null }, privateSources = { emptySet() }, pace = p, clock = { now }).pass() }
        entered.await()
        val search = async { p.round(background = false) { starts += "search" to paceNow } }
        yield() // the search now waits for the lock
        gate.complete(Unit)
        val done = pass.await()
        search.await()
        // the Flux stopped after its round in progress; the search went next, with no wait at all
        assertEquals(listOf("flux" to 1_000_000L, "search" to 1_000_100L), starts)
        assertTrue(sleeps.isEmpty())
        assertTrue(done.yielded)
        assertEquals(SourceCounting.BATCH, done.counted)
        // the rest is counted at the next pass, once the search is quiet
        paceNow += 2 * SourceCounting.ROUND_MS
        val next = FeedEnricher(s, counter = { c }, metadata = { null }, privateSources = { emptySet() }, pace = p, clock = { now }).pass()
        assertEquals(200 - SourceCounting.BATCH, next.counted)
    }

    @Test fun aBackgroundRoundStepsAsideWhileASearchCounts() = runBlocking {
        paceNow = 1_000_000
        val p = pace()
        // a search's round running: the background one gives way at once
        val inSearch = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val search = async {
            p.round(background = false) {
                inSearch.complete(Unit)
                release.await()
            }
        }
        inSearch.await()
        assertNull(p.background { "flux" })
        release.complete(Unit)
        search.await()
        // a moment after a search's round, still not: searches come in rounds
        paceNow += SourceCounting.ROUND_MS
        assertNull(p.background { "flux" })
        // twice ROUND_MS after it, the Flux may count again; a search never waits
        paceNow += SourceCounting.ROUND_MS
        assertEquals("flux", p.background { "flux" })
        val t = paceNow
        p.round(background = false) { }
        assertEquals(t, paceNow)
        // round(background = true) waits its turn instead of giving up
        assertEquals("late", p.round(background = true) { "late" })
        assertTrue(paceNow >= t + 2 * SourceCounting.ROUND_MS)
    }

    @Test fun bep9IsBoundedCachedAndOnlyForRecentOrVisibleMagnets() {
        val old = now - FeedEnrich.META_RECENT_MS - 1
        val items = (0 until 20).map { item(it) } + listOf(
            item(20, torrentUrl = "https://site.org/20.torrent"),
            item(21, received = old),
            item(22, received = old),
            item(23, magnet = null),
        )
        val s = store(*items.toTypedArray())
        val running = AtomicInteger()
        var most = 0
        val asked = Collections.synchronizedList(ArrayList<String>())
        val e = FeedEnricher(
            s, counter = { null },
            metadata = {
                { h, _ ->
                    most = maxOf(most, running.incrementAndGet())
                    asked += h
                    delay(20)
                    running.decrementAndGet()
                    if (h == hex(1)) null else FeedMeta("Doc", 1_000, 4)
                }
            },
            privateSources = { emptySet() },
            // the local DHT index already read the 3rd one: no peer asked for it
            known = { if (it == hex(2)) FeedMeta("Doc", 2_000, 7) else null },
            clock = { now },
        )
        val visible = listOf(item(22).key, item(0).key)
        val p = runBlocking { e.pass(visible) }
        assertTrue(most <= FeedEnrich.META_AT_ONCE)
        assertEquals(FeedEnrich.META_PER_PASS, p.fetched + p.fromIndex)
        assertEquals(1, p.fromIndex)
        // the old one on screen goes first, the old one off screen never, nor a .torrent, nor without magnet
        assertEquals(hex(22), asked.first())
        assertFalse(hex(21) in asked || hex(20) in asked || hex(23) in asked)
        assertEquals(7, s.get(item(2).key)!!.files)
        assertEquals(4, s.get(item(22).key)!!.files)
        assertEquals(1_000L, s.get(item(22).key)!!.size)
        // cached: tried ones are not asked again before META_RETRY_MS, even unanswered
        val tried = asked.toSet()
        asked.clear()
        runBlocking { e.pass(visible) }
        assertTrue(asked.none { it in tried })
        now += FeedEnrich.META_RETRY_MS
        assertTrue(FeedEnrich.toFetch(s.all(), emptySet(), now, visible).any { it.first == hex(1) })
    }

    @Test fun countsAreStoredAndRecountedOnlyAfterTheirTime() {
        val s = store(item(0), item(1, seeders = 12), item(2))
        val e = FeedEnricher(s, counter = { SourceCounter { h -> h.associateWith { Counted(3, 10) } } }, metadata = { null }, privateSources = { emptySet() }, pace = pace(), clock = { now })
        val p = runBlocking { e.pass() }
        assertEquals(2, p.counted)
        val one = s.get(item(0).key)!!
        assertEquals(3, one.seeders)
        assertEquals(7, one.peers)
        // the feed's own count stays, never asked
        assertEquals(12, s.get(item(1).key)!!.seeders)
        assertEquals(0L, s.get(item(1).key)!!.countedAt)
        assertTrue(FeedEnrich.toCount(s.all(), emptySet(), now).isEmpty())
        now += FeedEnrich.RECOUNT_MS
        assertEquals(setOf(hex(0), hex(2)), FeedEnrich.toCount(s.all(), emptySet(), now).map { it.first }.toSet())
    }

    @Test fun aRoundWithoutAnyAnswerStampsNothing() {
        val s = store(item(0), item(1))
        var answer = emptyMap<String, Counted>()
        val e = FeedEnricher(s, counter = { SourceCounter { answer } }, metadata = { null }, privateSources = { emptySet() }, pace = pace(), clock = { now })
        // no tracker reached, counting refused: the entries stay « never counted », asked again next pass
        val p = runBlocking { e.pass() }
        assertEquals(2, p.counted)
        assertEquals(0L, s.get(item(0).key)!!.countedAt)
        assertEquals(2, FeedEnrich.toCount(s.all(), emptySet(), now).size)
        // a round that answered stamps its whole batch: the hashes it did not know have no source now
        answer = mapOf(hex(0) to Counted(2, 5))
        runBlocking { e.pass() }
        assertEquals(now, s.get(item(0).key)!!.countedAt)
        assertEquals(now, s.get(item(1).key)!!.countedAt)
        assertEquals(-1, s.get(item(1).key)!!.seeders)
        // no counter (counting off or not allowed now): nothing asked, nothing stamped
        val t = store(item(5))
        runBlocking { FeedEnricher(t, counter = { null }, metadata = { null }, privateSources = { emptySet() }, pace = pace(), clock = { now }).pass() }
        assertEquals(0L, t.get(item(5).key)!!.countedAt)
    }

    @Test fun aPrivateTrackersMagnetMarksTheEntryOnMerge() {
        val privateTracker = "magnet:?xt=urn:btih:${hex(0)}&tr=https%3A%2F%2Ftracker.example.org%2Fannounce%3Fpasskey%3Dabcdef0123456789abcdef"
        // the public copy came first, with its own magnet: the private tracker's one takes its place, never the reverse
        val s = store(item(0))
        s.add(listOf(item(0, source = "other", magnet = privateTracker)))
        val merged = s.get(item(0).key)!!
        assertEquals(privateTracker, merged.magnet)
        assertTrue(merged.noCount)
        assertNull(FeedEnrich.countable(merged, emptySet()))
        assertTrue(FeedEnrich.privateMagnet(privateTracker))
        assertFalse(FeedEnrich.privateMagnet(item(0).magnet))
        assertFalse(FeedEnrich.privateMagnet(null))
        // the live feed marks it as it enters too
        val hit = fr.lillite.partage.core.SearchHit("Doc", 10, privateTracker, fr.lillite.partage.core.NetworkId.BITTORRENT, "Public", fr.lillite.partage.core.ContentId.BtInfoHash(hex(0)))
        assertTrue(LiveFeedConnector.toItem(fr.lillite.partage.core.FeedItem(FeedOrigin.SITES, hit, now)).noCount)
    }

    @Test fun sortsByRealPopularitySizeAndFiles() {
        val a = item(0, seeders = 2).copy(peers = 50, size = 300, files = 1)
        val b = item(1, seeders = 30).copy(peers = 0, size = 100, files = 12)
        val c = item(2).copy(size = -1)
        val s = store(a, b, c)
        assertEquals(listOf(a.key, b.key, c.key), s.query(sort = FeedSort.POPULARITY).map { it.key })
        assertEquals(listOf(b.key, a.key, c.key), s.query(sort = FeedSort.SEEDERS).map { it.key })
        assertEquals(listOf(b.key, a.key, c.key), s.query(sort = FeedSort.SIZE_ASC).map { it.key })
        assertEquals(listOf(a.key, b.key, c.key), s.query(sort = FeedSort.SIZE).map { it.key })
        assertEquals(listOf(b.key, a.key, c.key), s.query(sort = FeedSort.FILES).map { it.key })
        // the sorts of before are all still there
        assertTrue(FeedSort.entries.map { it.name }.containsAll(listOf("DATE", "SIZE", "SEEDERS", "NAME", "SOURCE")))
    }

    @Test fun completenessShareCountsSourcesSizeAndFiles() {
        val full = item(0, seeders = 4, size = 10).copy(files = 2)
        val noFiles = item(1, seeders = 4, size = 10)
        val nothing = item(2)
        val hidden = item(3).copy(hidden = true)
        val ed2k = FeedItem(key = "ed2k:x", network = FeedNetwork.ED2K, title = "x", published = now)
        val c = FeedFacts.completeness(listOf(full, noFiles, nothing, hidden, ed2k))
        assertEquals(3, c.total)
        assertEquals(1, c.complete)
        assertEquals(33, c.percent(c.complete))
        assertEquals(66, c.percent(c.withSources))
        assertEquals(33, c.percent(c.withFiles))
        assertEquals(0, Completeness(0, 0, 0, 0, 0).percent(0))
    }

    @Test fun passesFollowTheFluxBackgroundRules() {
        val c = FeedBackground.CONTINUOUS
        assertEquals(1, FeedEnrich.factor(c, online = true, mobile = false, held = false, screenOpen = false, poorLink = false))
        assertEquals(3, FeedEnrich.factor(c, online = true, mobile = true, held = false, screenOpen = false, poorLink = false))
        assertEquals(2, FeedEnrich.factor(c, online = true, mobile = false, held = false, screenOpen = false, poorLink = true))
        assertEquals(0, FeedEnrich.factor(c, online = false, mobile = false, held = false, screenOpen = true, poorLink = false))
        assertEquals(0, FeedEnrich.factor(c, online = true, mobile = false, held = true, screenOpen = true, poorLink = false))
        // reading in the background off: only while the Flux is on screen
        assertEquals(0, FeedEnrich.factor(FeedBackground.SCREEN, online = true, mobile = false, held = false, screenOpen = false, poorLink = false))
        assertEquals(1, FeedEnrich.factor(FeedBackground.OFF, online = true, mobile = false, held = false, screenOpen = true, poorLink = false))
    }

    @Test fun liveFeedItemsOfAccountsOrNotCountableSourcesAreMarked() {
        val hit = { origin: String -> fr.lillite.partage.core.SearchHit("Doc", 10, "magnet:?xt=urn:btih:${hex(0)}", fr.lillite.partage.core.NetworkId.BITTORRENT, origin, fr.lillite.partage.core.ContentId.BtInfoHash(hex(0))) }
        assertTrue(LiveFeedConnector.toItem(fr.lillite.partage.core.FeedItem(FeedOrigin.ACCOUNTS, hit("Tracker"), now)).noCount)
        assertTrue(LiveFeedConnector.toItem(fr.lillite.partage.core.FeedItem(FeedOrigin.SITES, hit("AnimeTosho"), now), setOf("AnimeTosho")).noCount)
        assertFalse(LiveFeedConnector.toItem(fr.lillite.partage.core.FeedItem(FeedOrigin.SITES, hit("Public"), now), setOf("AnimeTosho")).noCount)
    }
}
