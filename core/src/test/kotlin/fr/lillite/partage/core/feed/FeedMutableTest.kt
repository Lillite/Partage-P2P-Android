package fr.lillite.partage.core.feed

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** RS-24: a BEP 46 link read in the Flux only, its versions as items, never back to an older one. */
class FeedMutableTest {
    @get:Rule val tmp = TemporaryFolder()

    private val a = "a".repeat(40)
    private val b = "b".repeat(40)
    private val link = FeedMutableLink(magnet = "magnet:?xs=urn:btpk:" + "07".repeat(32), key = "07".repeat(32) + ":", name = "Hebdo", addedAt = 1)

    @Test fun rs24AHigherSequenceToAnotherTorrentIsANewVersionNeverAnOlderOne() {
        val v1 = link.read(a.uppercase(), 3, 100)
        assertEquals(a, v1.infoHash)
        assertEquals(3, v1.seq)
        assertEquals(100, v1.seenAt)
        // an older sequence number pointing elsewhere: ignored (BEP 44)
        val old = v1.read(b, 2, 200)
        assertEquals(a, old.infoHash)
        assertEquals(100, old.seenAt)
        assertEquals(200, old.checkedAt)
        // the same torrent with a higher number: not a new version, the number kept
        val same = v1.read(a, 5, 300)
        assertEquals(a, same.infoHash)
        assertEquals(5, same.seq)
        assertEquals(100, same.seenAt)
        // then a newer one
        val v2 = same.read(b, 6, 400)
        assertEquals(b, v2.infoHash)
        assertEquals(400, v2.seenAt)
        assertEquals("", v2.problem)
    }

    @Test fun rs24NothingReadKeepsTheVersionAndSaysWhy() {
        val v1 = link.read(a, 3, 100)
        val none = v1.read(null, -1, 200)
        assertEquals(a, none.infoHash)
        assertEquals(3, none.seq)
        assertEquals(FeedMutableLink.NOTHING, none.problem)
        assertEquals(200, none.checkedAt)
        assertEquals("", none.read(a, 3, 300).problem)
    }

    @Test fun rs24ReadAgainOnceItsTurnCame() {
        assertTrue(link.due(0, 30))
        val r = link.read(a, 1, 1_000_000)
        assertFalse(r.due(1_000_000 + 29 * 60_000L, 30))
        assertTrue(r.due(1_000_000 + 30 * 60_000L, 30))
    }

    @Test fun rs24OneItemPerVersionByItsTorrentReadOnlyAndSeenOnTheLink() {
        val i = FeedMutable.item(link.key, "Hebdo émission", link.magnet, a.uppercase(), 7, 500)
        assertEquals("btih:$a", i.key)
        assertEquals(a, i.infoHash)
        assertEquals("magnet:?xt=urn:btih:$a&dn=Hebdo%20%C3%A9mission", i.magnet)
        // the version in words, no raw attribute shown as « bep46 : … »
        assertTrue(i.description.contains("7"))
        assertTrue(i.attrs.isEmpty())
        assertEquals(FeedMutable.sourceId(link.key), i.seen.single().sourceId)
        assertEquals(link.magnet, i.seen.single().link)
        assertTrue(FeedMutable.isSource(i.seen.single().sourceId))
        assertFalse(FeedMutable.isSource("direct:DHT"))
        // no name: the start of its key
        assertTrue(FeedMutable.item(link.key, "", link.magnet, a, 7, 500).title.contains("07070707"))
    }

    @Test fun rs24TwoVersionsAreTwoItemsOfTheFluxTheSameOneOnce() {
        val store = FeedStore(File(tmp.root, "flux.jsonl"))
        val first = store.add(listOf(FeedMutable.item(link.key, "Hebdo", link.magnet, a, 1, 100)))
        assertEquals(1, first.size)
        assertTrue(store.add(listOf(FeedMutable.item(link.key, "Hebdo", link.magnet, a, 1, 200))).isEmpty())
        assertEquals(1, store.add(listOf(FeedMutable.item(link.key, "Hebdo", link.magnet, b, 2, 300))).size)
        assertEquals(2, store.query().size)
    }

    @Test fun rs24AReadingNeverPutsBackALinkRemovedMeanwhile() {
        val read = link.read(a, 3, 100)
        assertTrue(FeedMutable.withRead(emptyList(), read).isEmpty())
        // removed then added again during the reading: the new entry stays
        val again = link.copy(addedAt = 50)
        assertEquals(listOf(again), FeedMutable.withRead(listOf(again), read))
        assertEquals(listOf(read), FeedMutable.withRead(listOf(link), read))
    }

    @Test fun rs24AVersionAppliedInBitTorrentStaysTheSameItem() {
        val store = FeedStore(File(tmp.root, "flux.jsonl"))
        val waiting = FeedMutable.item(link.key, "Hebdo", link.magnet, b, 5, 100)
        store.add(listOf(waiting))
        store.add(listOf(FeedMutable.item(link.key, "Hebdo", link.magnet, b, 5, 900)))
        val kept = store.query().single()
        assertEquals(waiting.description, kept.description)
        assertTrue(kept.attrs.isEmpty())
    }

    @Test fun rs24TheFluxLinksAreKeptWithItsSettings() {
        assertTrue(FeedSettings().mutableLinks.isEmpty())
        val book = FeedBook(File(tmp.root, "flux.json"))
        book.update { it.copy(mutableLinks = listOf(link.read(a, 3, 100))) }
        val again = FeedBook(File(tmp.root, "flux.json"))
        assertEquals(a, again.settings.mutableLinks.single().infoHash)
        // an older file, without the field, still reads
        assertTrue(Json { ignoreUnknownKeys = true }.decodeFromString<FeedSettings>("{}").mutableLinks.isEmpty())
    }
}
