package fr.lillite.partage.core.feed

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.LIVE_FEED_MAX_VIA
import fr.lillite.partage.core.LiveFeed
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** RS-147 (the server of each eMule file) and RS-148 (the Flux filtered by server). */
class FeedServersTest {
    @get:Rule val dir = TemporaryFolder()

    private val a = "1.2.3.4:4661"
    private val b = "[2001:db8::1]:4242"

    private fun hit(n: Int, vararg via: String) = SearchHit(
        "fichier $n", 1000, "ed2k://|file|fichier $n|1000|%032x|/".format(n), NetworkId.ED2K, "eD2k",
        ContentId.Ed2kHash("%032x".format(n)), via = via.toList(),
    )

    private fun connector(live: LiveFeed, origins: Set<String> = setOf("ED2K", "KAD")) =
        LiveFeedConnector(live, { origins }, { emptyMap() }, { emptySet() }, { if (it == a) "Serveur A" else null })

    @Test fun rs147AFileSeenByTwoServersIsOneFileThatNamesBoth() {
        val live = LiveFeed()
        live.addAll(FeedOrigin.ED2K, listOf(hit(1, a)), at = 10)
        // the same file again from another server: not a new file, but a new server for it
        assertEquals(0, live.addAll(FeedOrigin.ED2K, listOf(hit(1, b)), at = 20))
        assertEquals(1, live.items.value.size)
        assertEquals(mapOf(a to 10L, b to 20L), live.via.of(live.items.value.single()))
        // seen again by the first server: its first date stays
        live.addAll(FeedOrigin.ED2K, listOf(hit(1, a)), at = 30)
        assertEquals(mapOf(a to 10L, b to 20L), live.via.of(live.items.value.single()))
    }

    @Test fun rs147TheServersOfAFileAreBounded() {
        val live = LiveFeed()
        repeat(LIVE_FEED_MAX_VIA + 5) { live.addAll(FeedOrigin.ED2K, listOf(hit(1, "10.0.0.$it:4661")), at = it.toLong()) }
        assertEquals(LIVE_FEED_MAX_VIA, live.via.of(live.items.value.single()).size)
    }

    @Test fun rs147TheServersOfADroppedFileAreForgotten() {
        val live = LiveFeed(max = 1)
        live.addAll(FeedOrigin.ED2K, listOf(hit(1, a)), at = 1)
        live.addAll(FeedOrigin.ED2K, listOf(hit(2, b)), at = 2)
        assertEquals(mapOf(b to 1), live.via.counts())
        live.clear()
        assertTrue(live.via.counts().isEmpty())
    }

    @Test fun rs147TheFluxItemSaysEachServerWithItsDateAndKadSaysKad() {
        val live = LiveFeed()
        live.addAll(FeedOrigin.ED2K, listOf(hit(1, a, b)), at = 10)
        live.addAll(FeedOrigin.KAD, listOf(hit(2)), at = 11)
        val items = connector(live).latest().associateBy { it.title }
        val seen = items.getValue("fichier 1").seen
        assertEquals(listOf("direct:ED2K", "direct:ED2K/$a", "direct:ED2K/$b"), seen.map { it.sourceId })
        assertEquals(listOf(10L, 10L, 10L), seen.map { it.at })
        assertTrue(seen[1].sourceName.contains("Serveur A ($a)"))
        // a server the list does not know is named by its address
        assertTrue(seen[2].sourceName.endsWith(b))
        assertEquals(listOf("direct:KAD"), items.getValue("fichier 2").seen.map { it.sourceId })
    }

    @Test fun rs148EachServerIsASourceOfTheEd2kOriginForTheFilters() {
        val live = LiveFeed()
        live.addAll(FeedOrigin.ED2K, listOf(hit(1, a, b), hit(2, a)), at = 10)
        val sources = connector(live).sources()
        val servers = sources.filter { it.parent != null }
        assertEquals(listOf("direct:ED2K/$a", "direct:ED2K/$b"), servers.map { it.id })
        assertEquals(listOf(2, 1), servers.map { it.itemCount })
        assertTrue(servers.all { it.parent == "direct:ED2K" && it.network == FeedNetwork.ED2K })
        assertTrue(sources.filter { it.parent == null }.map { it.id }.containsAll(listOf("direct:ED2K", "direct:KAD")))
        // the eD2k origin off: no server offered
        assertTrue(connector(live, setOf("KAD")).sources().none { it.parent != null })
    }

    @Test fun rs148ParentOfKnowsOnlyTheServers() {
        assertEquals("direct:ED2K", LiveFeedConnector.parentOf(LiveFeedConnector.serverSourceId(a)))
        assertNull(LiveFeedConnector.parentOf("direct:ED2K"))
        assertNull(LiveFeedConnector.parentOf("direct:KAD"))
        assertNull(LiveFeedConnector.parentOf("rss:direct:ED2K/x"))
    }

    private fun item(n: Int, vararg sources: String) = FeedItem(
        key = "k$n", network = FeedNetwork.ED2K, title = "fichier $n", size = 1000, published = 1,
        seen = sources.map { FeedSeen(it, it, 1) },
    )

    @Test fun rs148MaskingTheEd2kOriginMasksItsServersInMemoryAndOnDisk() {
        val server = LiveFeedConnector.serverSourceId(a)
        val onlyEd2k = item(1, "direct:ED2K", server)
        val alsoRss = item(2, "direct:ED2K", server, "rss:x")
        assertFalse(onlyEd2k.hasSourceOutside(setOf("direct:ED2K")))
        assertTrue(alsoRss.hasSourceOutside(setOf("direct:ED2K")))
        // a server is never masked by another origin
        assertTrue(onlyEd2k.hasSourceOutside(setOf("direct:KAD")))
        val now = { 5L }
        val log = FeedLog(File(dir.root, "journal.jsonl"), now)
        val db = FeedDb.open(File(dir.root, "flux.jsonl"), now)!!
        for (backend in listOf<FeedBackend>(log, db)) {
            backend.add(listOf(onlyEd2k, alsoRss))
            assertEquals(1, backend.unread(setOf("direct:ED2K")))
            assertEquals(2, backend.unread(setOf("direct:KAD")))
            assertEquals(2, backend.unread(emptySet()))
        }
    }

    @Test fun rs148TheFilterOnOneServerOrSeveralShowsTheirFilesOnly() {
        val log = FeedLog(File(dir.root, "journal.jsonl")) { 5L }
        val db = FeedDb.open(File(dir.root, "flux.jsonl")) { 5L }!!
        val sa = LiveFeedConnector.serverSourceId(a)
        val sb = LiveFeedConnector.serverSourceId(b)
        for (backend in listOf<FeedBackend>(log, db)) {
            backend.add(listOf(item(1, "direct:ED2K", sa), item(2, "direct:ED2K", sb), item(3, "direct:ED2K", sa, sb), item(4, "direct:KAD")))
            fun titles(vararg s: String) = backend.query(FeedFilter(sources = s.toSet()), FeedSort.DATE, Int.MAX_VALUE).map { it.title }.sorted()
            assertEquals(listOf("fichier 1", "fichier 3"), titles(sa))
            assertEquals(listOf("fichier 1", "fichier 2", "fichier 3"), titles(sa, sb))
            // « tous »: no source chosen
            assertEquals(4, titles().size)
        }
    }

    @Test fun rs147AFileFirstSeenOnKadNamesTheServerThatGaveItToo() {
        val live = LiveFeed()
        live.addAll(FeedOrigin.KAD, listOf(hit(1)), at = 10)
        live.addAll(FeedOrigin.ED2K, listOf(hit(1, a)), at = 20)
        val item = connector(live).latest().single()
        assertEquals(listOf("direct:KAD", "direct:ED2K/$a"), item.seen.map { it.sourceId })
        // the servers off: none named
        assertEquals(listOf("direct:KAD"), connector(live, setOf("KAD")).latest().single().seen.map { it.sourceId })
    }

    @Test fun rs147ARemovedFileForgetsItsServers() {
        val live = LiveFeed()
        live.addAll(FeedOrigin.ED2K, listOf(hit(1, a)), at = 1)
        assertTrue(live.remove(hit(1).id!!.key))
        assertTrue(live.via.counts().isEmpty())
    }

    @Test fun rs147AServerComingLaterJoinsTheStoredItemOnceAndTheServersAreBounded() {
        val sa = LiveFeedConnector.serverSourceId(a)
        val sb = LiveFeedConnector.serverSourceId(b)
        val log = FeedLog(File(dir.root, "journal.jsonl")) { 5L }
        val db = FeedDb.open(File(dir.root, "flux.jsonl")) { 5L }!!
        for (backend in listOf<FeedBackend>(log, db)) {
            backend.add(listOf(item(1, "direct:ED2K", sa)))
            backend.add(listOf(item(1, "direct:ED2K", sa, sb)))
            assertEquals(1, backend.size)
            assertEquals(listOf("direct:ED2K", sa, sb), backend.all().single().seen.map { it.sourceId })
            // many servers later: LIVE_FEED_MAX_VIA kept, the other sources always
            val many = (0 until LIVE_FEED_MAX_VIA + 10).map { LiveFeedConnector.serverSourceId("10.0.0.$it:4661") }
            backend.add(listOf(item(1, *(many + "rss:x").toTypedArray())))
            val seen = backend.all().single().seen.map { it.sourceId }
            assertEquals(LIVE_FEED_MAX_VIA, seen.count { LiveFeedConnector.parentOf(it) != null })
            assertTrue("rss:x" in seen)
        }
    }

    @Test fun rs148TheServersOfTheFilterComeFromTheFluxItself() {
        val sa = LiveFeedConnector.serverSourceId(a)
        val sb = LiveFeedConnector.serverSourceId(b)
        val log = FeedLog(File(dir.root, "journal.jsonl")) { 5L }
        val db = FeedDb.open(File(dir.root, "flux.jsonl")) { 5L }!!
        for (backend in listOf<FeedBackend>(log, db)) {
            backend.add(listOf(item(1, "direct:ED2K", sa), item(2, "direct:ED2K", sa, sb), item(3, "direct:KAD", "direct:ED2K")))
            assertEquals(mapOf(sa to 2, sb to 1), backend.countUnder(LiveFeedConnector.serverSourceId("")))
            assertEquals(2, backend.unreadBySource()[sa])
        }
        // after a restart the live feed knows no server: the Flux still offers them, by name
        val live = LiveFeed()
        val sources = LiveFeedConnector(live, { setOf("ED2K") }, { emptyMap() }, { emptySet() }, { if (it == a) "Serveur A" else null }) {
            db.countUnder(LiveFeedConnector.serverSourceId(""))
        }.sources().filter { it.parent != null }
        assertEquals(listOf(sa to 2, sb to 1), sources.map { it.id to it.itemCount })
        assertTrue(sources.first().name.contains("Serveur A"))
    }

    @Test fun rs148MaskingTheOriginCountsTheSameForReadAllAndTheListInBothStores() {
        val sa = LiveFeedConnector.serverSourceId(a)
        val log = FeedLog(File(dir.root, "journal.jsonl")) { 5L }
        val db = FeedDb.open(File(dir.root, "flux.jsonl")) { 5L }!!
        val muted = setOf("direct:ED2K")
        for (backend in listOf<FeedBackend>(log, db)) {
            backend.add(listOf(item(1, "direct:ED2K", sa), item(2, "direct:ED2K", sa, "rss:x")))
            for (bySource in listOf(false, true)) {
                assertEquals(listOf("fichier 2"), backend.rows(FeedFilter(), FeedSort.DATE, muted, bySource).items().map { it.title }.toList())
            }
            backend.markAllRead(FeedFilter(), 0, muted)
            // the masked item stays unread, the other is read
            assertEquals(listOf(false, true), backend.all().sortedBy { it.title }.map { it.read })
        }
    }

    @Test fun rs148TheStoredCountsAreReadAgainAtMostOnceAMinute() {
        val store = FeedStore(File(dir.root, "flux.jsonl")) { 5L }
        val sa = LiveFeedConnector.serverSourceId(a)
        store.add(listOf(item(1, "direct:ED2K", sa)))
        assertEquals(mapOf(sa to 1), store.serverCounts(now = 1_000))
        store.add(listOf(item(2, "direct:ED2K", sa)))
        assertEquals(mapOf(sa to 1), store.serverCounts(now = 1_000 + FeedStore.SERVERS_MS - 1))
        assertEquals(mapOf(sa to 2), store.serverCounts(now = 1_000 + FeedStore.SERVERS_MS))
    }
}
