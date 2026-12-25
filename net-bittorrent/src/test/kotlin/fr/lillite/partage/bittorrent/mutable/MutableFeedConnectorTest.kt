package fr.lillite.partage.bittorrent.mutable

import fr.lillite.partage.core.feed.FeedBook
import fr.lillite.partage.core.feed.FeedHub
import fr.lillite.partage.core.feed.FeedMutable
import fr.lillite.partage.core.feed.FeedMutableLink
import fr.lillite.partage.core.feed.FeedStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** RS-24: the BEP 46 links in the Flux, on the one subscription of LF-11 ([MutableFeeds]). */
class MutableFeedConnectorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val followedLink = MutableLink(ByteArray(32) { 1 }, ByteArray(0), "Suivi")
    private val fluxLink = MutableLink(ByteArray(32) { 2 }, "s".toByteArray(), "Lu")
    private val a = "a".repeat(40)
    private val b = "b".repeat(40)
    private val c = "c".repeat(40)

    private class Feeds : MutableFeeds {
        val reads = HashMap<String, MutableRead?>()
        val asked = ArrayList<String>()
        override fun read(link: MutableLink): MutableRead? = reads[link.key].also { asked += link.key }
        override val subscriptions: StateFlow<List<MutableSubscription>> get() = state
        val state = MutableStateFlow<List<MutableSubscription>>(emptyList())
    }

    private fun followed(infoHash: String = a, pending: String = "", checkedAt: Long = 1_000) =
        MutableSubscription(followedLink.key, followedLink.toMagnet(), "Suivi", infoHash = infoHash, seq = 4, torrentId = infoHash, checkedAt = checkedAt, pending = pending, pendingSeq = if (pending.isEmpty()) -1 else 5)

    private fun fluxOnly() = MutableFeedReader.linkOf(fluxLink.toMagnet(), 10)!!

    @Test fun rs24TheFollowedLinksShowInTheFluxWithTheVersionWaitingForTheUser() {
        val feeds = Feeds()
        feeds.state.value = listOf(followed(pending = b))
        val k = MutableFeedConnector(feeds, { emptyList() })
        val items = k.latest()
        assertEquals(listOf("btih:$a", "btih:$b"), items.map { it.key })
        assertTrue(items[1].description.contains("5"))
        val src = k.sources().single()
        assertEquals(FeedMutable.sourceId(followedLink.key), src.id)
        assertEquals("Suivi", src.name)
        assertEquals(2, src.itemCount)
        assertEquals(1_000 + 30 * 60_000L, src.nextRead)
        // BitTorrent off: no next reading promised
        assertEquals(0, MutableFeedConnector(feeds, { emptyList() }, running = { false }).sources().single().nextRead)
        // never read yet: nothing in the Flux, the source shows
        feeds.state.value = listOf(followed(infoHash = "", checkedAt = 0))
        assertTrue(k.latest().isEmpty())
        assertEquals(1, k.sources().size)
    }

    @Test fun rs24AFluxLinkShowsItsVersionOnceAndAFollowedOneWins() {
        val feeds = Feeds()
        val read = fluxOnly().read(c, 9, 500)
        val k = MutableFeedConnector(feeds, { listOf(read, fluxOnly().copy(key = "vide")) })
        assertEquals(listOf("btih:$c"), k.latest().map { it.key })
        assertEquals(500, k.latest().single().published)
        assertEquals(2, k.sources().size)
        assertEquals(0, k.sources().first { it.id == FeedMutable.sourceId("vide") }.itemCount)
        // followed in BitTorrent too: one source, the followed one
        feeds.state.value = listOf(MutableSubscription(fluxLink.key, fluxLink.toMagnet(), "Lu", infoHash = a, seq = 1, torrentId = a, checkedAt = 600))
        assertEquals(listOf("btih:$a"), k.latest().map { it.key })
        assertEquals(1, k.sources().count { it.id == FeedMutable.sourceId(fluxLink.key) })
    }

    @Test fun rs24TheReaderReadsOnlyTheFluxLinksDueNeverAFollowedOne() {
        val feeds = Feeds()
        var now = 1_000_000L
        val reader = MutableFeedReader(feeds, clock = { now })
        feeds.reads[fluxLink.key] = MutableRead(c, 3)
        val saved = ArrayList<FeedMutableLink>()
        assertEquals(1, reader.readDue(listOf(fluxOnly()), 30) { saved += it })
        assertEquals(c, saved.single().infoHash)
        // not due yet: not read
        now += 10 * 60_000L
        assertEquals(0, reader.readDue(saved.toList(), 30) { saved += it })
        assertEquals(1, feeds.asked.size)
        // due, the same version: saved (checked again), not counted as new
        now += 30 * 60_000L
        assertEquals(0, reader.readDue(listOf(saved.last()), 30) { saved += it })
        assertEquals(2, saved.size)
        // nothing on the DHT: the version stays, the reason is noted
        feeds.reads[fluxLink.key] = null
        now += 30 * 60_000L
        reader.readDue(listOf(saved.last()), 30) { saved += it }
        assertEquals(c, saved.last().infoHash)
        assertEquals(FeedMutableLink.NOTHING, saved.last().problem)
        // followed in BitTorrent: its loop reads it, never twice
        feeds.state.value = listOf(MutableSubscription(fluxLink.key, fluxLink.toMagnet()))
        now += 30 * 60_000L
        val before = feeds.asked.size
        reader.readDue(listOf(saved.last()), 30) { saved += it }
        assertEquals(before, feeds.asked.size)
    }

    @Test fun rs24NothingIsNotedWhileBitTorrentIsStopped() {
        val feeds = Feeds()
        var on = false
        val reader = MutableFeedReader(feeds, running = { on }, clock = { 1_000L })
        val saved = ArrayList<FeedMutableLink>()
        assertEquals(0, reader.readDue(listOf(fluxOnly()), 30) { saved += it })
        assertTrue(saved.isEmpty())
        assertTrue(feeds.asked.isEmpty())
        // stopped during the reading (the DHT gave nothing): not a failure, nothing noted
        val stopping = object : MutableFeeds by feeds {
            override fun read(link: MutableLink): MutableRead? = null.also { on = false }
        }
        on = true
        MutableFeedReader(stopping, running = { on }, clock = { 1_000L }).readDue(listOf(fluxOnly()), 30) { saved += it }
        assertTrue(saved.isEmpty())
        // running: read and noted
        on = true
        feeds.reads[fluxLink.key] = MutableRead(a, 1)
        assertEquals(1, reader.readDue(listOf(fluxOnly()), 30) { saved += it })
        assertEquals(a, saved.single().infoHash)
    }

    @Test fun rs24OnlyABep46LinkEntersTheFlux() {
        val l = MutableFeedReader.linkOf(fluxLink.toMagnet() + "&tr=udp%3A%2F%2Fx", 7)
        assertNotNull(l)
        l!!
        assertEquals(fluxLink.key, l.key)
        assertEquals("Lu", l.name)
        assertEquals(7, l.addedAt)
        assertNull(MutableFeedReader.linkOf("magnet:?xt=urn:btih:$a", 7))
        assertNull(MutableFeedReader.linkOf("https://exemple.invalid/rss", 7))
    }

    @Test fun rs24ANewVersionIsANewItemOfTheFluxTheSameOneIsNot() {
        val feeds = Feeds()
        var links = listOf(fluxOnly().read(a, 1, 100))
        val hub = FeedHub(FeedStore(File(tmp.root, "flux.jsonl")), FeedBook(File(tmp.root, "flux.json"))) { listOf(MutableFeedConnector(feeds, { links })) }
        assertEquals(1, hub.collectFull().fresh.size)
        assertTrue(hub.collectFull().fresh.isEmpty())
        links = listOf(links.single().read(b, 2, 200))
        assertEquals(listOf("btih:$b"), hub.collectFull().fresh.map { it.key })
        // the old version stays in the history
        assertEquals(2, hub.store.query().size)
    }
}
