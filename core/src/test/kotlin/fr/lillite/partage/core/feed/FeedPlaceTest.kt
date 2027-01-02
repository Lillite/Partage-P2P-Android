package fr.lillite.partage.core.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** RS-177, RS-178: the part of each source in the Flux, and the Flux that stops growing when the phone is short of room. */
class FeedPlaceTest {
    @get:Rule val dir = TemporaryFolder()
    private var now = 1_000_000L

    private fun item(key: String, vararg sources: String, at: Long = now) = FeedItem(
        key = key, network = FeedNetwork.TORRENT, title = key, published = at, received = at,
        seen = sources.map { FeedSeen(it, it, at) },
    )

    /** Adds one item at the time [at] (the Flux dates an item by its own clock when it takes it in). */
    private fun FeedStore.addAt(at: Long, vararg items: FeedItem) {
        now = at
        add(items.toList())
    }

    @Test fun rs177EachSourceKeepsItsPartTheOldestLeavingFirst() {
        val store = FeedStore(dir.newFile("flux.jsonl"), { now })
        assertTrue(store.onDisk)
        // received in an order other than the one they came in: a10 first, then a1, a2… a9
        store.addAt(100, item("a10", "direct:dht"))
        (1..9).forEach { store.addAt(200L + it, item("a$it", "direct:dht")) }
        (1..3).forEach { store.addAt(300L + it, item("b$it", "rss:b")) }
        // shared by both: it loses the provenance over the part, and stays for the other source
        store.add(listOf(item("a1", "rss:b")))
        store.setFavorite("a2", true)
        store.setLater("a3", true)
        // 0: no limit, the default (the Flux is kept forever)
        assertEquals(0, store.trimSources(0))
        assertEquals(13, store.size)

        val gone = store.trimSources(5)
        // dht has 8 that may leave (a2 and a3 are kept by the user): 3 go, the oldest received:
        // a10, then a1 (only loses dht), then a4
        assertEquals(2, gone)
        assertNull(store.get("a10"))
        assertEquals(listOf("rss:b"), store.get("a1")!!.seen.map { it.sourceId })
        assertNull(store.get("a4"))
        assertNotNull(store.get("a5"))
        assertNotNull("favori", store.get("a2"))
        assertNotNull("plus tard", store.get("a3"))
        assertEquals(7, store.countBySource()["direct:dht"])
        // rss:b has 4 (b1..b3 and a1): under the part, untouched
        assertEquals(4, store.countBySource()["rss:b"])
    }

    @Test fun rs177TheUserItemsStayAndAreNotCountedInThePart() {
        val store = FeedStore(dir.newFile("flux.jsonl"), { now })
        (1..4).forEach { store.addAt(it.toLong(), item("k$it", "site:x")) }
        (1..4).forEach { store.setFavorite("k$it", true) }
        assertEquals(0, store.trimSources(1))
        assertEquals(4, store.size)
        // more favourites than the part: what the source brings next is not taken out at once
        store.addAt(10, item("nouveau", "site:x"))
        assertEquals(0, store.trimSources(1))
        assertNotNull(store.get("nouveau"))
    }

    @Test fun rs177TwoCutsAtOnceNeverEmptyASource() {
        val store = FeedStore(dir.newFile("flux.jsonl"), { now })
        (0 until 40).forEach { n -> store.addAt(n.toLong(), *Array(500) { item("i${n}_$it", "direct:dht") }) }
        val threads = List(2) { Thread { store.trimSources(1_000) } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1_000, store.size)
    }

    @Test fun rs178TheFluxStopsGrowingUnderTheRoomOfAnImport() {
        val store = FeedStore(dir.newFile("flux.jsonl"), { now })
        store.add(listOf(item("old", "rss:a")))
        var room = false
        store.roomLeft = { room }
        now += 10
        store.add(listOf(item("new", "rss:a"), item("old", "rss:b")))
        assertTrue(store.full)
        assertNull("rien de neuf", store.get("new"))
        // what the Flux holds still gains its new sources
        assertEquals(setOf("rss:a", "rss:b"), store.get("old")!!.seen.map { it.sourceId }.toSet())
        room = true
        store.add(listOf(item("new", "rss:a")))
        assertFalse(store.full)
        assertNotNull(store.get("new"))
        assertTrue(store.diskBytes > 0)
    }

    @Test fun rs181ANameOfChildAbuseNeverEntersTheFluxWhateverTheSource() {
        val store = FeedStore(dir.newFile("flux.jsonl"), { now })
        val fresh = store.add(listOf(item("something pthc something", "site:nouveau"), item("The.Pirates.of.the.Caribbean", "site:nouveau")))
        assertEquals(listOf("The.Pirates.of.the.Caribbean"), fresh.map { it.title })
        assertNull(store.get("something pthc something"))
        assertEquals(1, store.size)
    }

    @Test fun rs181TheItemsReceivedBeforeTheFilterAreTakenOutOnce() {
        val file = java.io.File(dir.root, "flux.jsonl")
        // a name of the list of banned words that an earlier version let in: written in the base itself,
        // which does not filter; a log is filtered as it is taken in (FeedProtectionTest)
        val old = item("something pthc something", "rss:a")
        val before = FeedDb.open(file) { now }
        assertNotNull("SQLite intégré", before)
        before!!.add(listOf(old, item("Big.Buck.Bunny", "rss:a")))
        val store = FeedStore(file, { now })
        assertEquals(2, store.size)
        assertEquals(1, store.sweepBanned())
        assertNull(store.get(old.key))
        assertEquals(1, store.size)
        // done for good: not read again at the next start
        assertEquals(0, FeedStore(file, { now }).sweepBanned())
        assertTrue(fr.lillite.partage.core.Classifier.isBanned("something pthc something"))
        assertFalse(fr.lillite.partage.core.Classifier.isBanned("The Pirates of the Caribbean"))
    }

    @Test fun rs181TheTableOfHarvestWordsHoldsNoBannedWord() {
        // RS-167: the words of every language the eMule harvest asks for, read again
        val words = fr.lillite.partage.core.lang.HarvestLanguages.ALL.flatMap { it.ask + it.marks }
        assertTrue(words.isNotEmpty())
        val banned = words.filter { fr.lillite.partage.core.Classifier.isBanned(it) || fr.lillite.partage.core.Classifier.classify(it).banned }
        assertTrue(banned.toString(), banned.isEmpty())
    }
}
