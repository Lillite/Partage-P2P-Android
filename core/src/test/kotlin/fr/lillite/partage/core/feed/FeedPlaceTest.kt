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

    @Test fun rs177EachSourceKeepsItsPartTheOldestLeavingFirst() {
        val store = FeedStore(dir.newFile("flux.jsonl"), { now })
        assertTrue(store.onDisk)
        store.add((1..10).map { item("a$it", "direct:dht", at = it.toLong()) })
        store.add((1..3).map { item("b$it", "rss:b", at = it.toLong()) })
        // shared by both: it loses the provenance over the part, and stays for the other source
        store.add(listOf(item("a1", "rss:b", at = 1)))
        store.setFavorite("a2", true)
        store.setLater("a3", true)
        // 0: no limit, the default (the Flux is kept forever)
        assertEquals(0, store.trimSources(0))
        assertEquals(13, store.size)

        val gone = store.trimSources(5)
        // dht had 10: 5 leave, the oldest not kept by the user (a4 to a8; a1 only loses dht)
        assertEquals(4, gone)
        assertEquals(listOf("rss:b"), store.get("a1")!!.seen.map { it.sourceId })
        assertNotNull("favori", store.get("a2"))
        assertNotNull("plus tard", store.get("a3"))
        assertNull(store.get("a4"))
        assertNotNull(store.get("a9"))
        assertEquals(5, store.countBySource()["direct:dht"])
        // rss:b has 4 now (b1..b3 and a1): under the part, untouched
        assertEquals(4, store.countBySource()["rss:b"])
    }

    @Test fun rs177TheUserItemsStayEvenOverThePart() {
        val store = FeedStore(dir.newFile("flux.jsonl"), { now })
        store.add((1..4).map { item("k$it", "site:x", at = it.toLong()) })
        (1..4).forEach { store.setFavorite("k$it", true) }
        assertEquals(0, store.trimSources(1))
        assertEquals(4, store.size)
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

    @Test fun rs181TheTableOfHarvestWordsHoldsNoBannedWord() {
        // RS-167: the words of every language the eMule harvest asks for, read again
        val words = fr.lillite.partage.core.lang.HarvestLanguages.ALL.flatMap { it.ask + it.marks }
        assertTrue(words.isNotEmpty())
        assertTrue(words.filter { fr.lillite.partage.core.Classifier.classify(it).banned }.toString(), words.none { fr.lillite.partage.core.Classifier.classify(it).banned })
    }
}
