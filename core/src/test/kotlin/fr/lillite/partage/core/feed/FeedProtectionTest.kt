package fr.lillite.partage.core.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The protection filter of names applies to the Flux, whatever the source, and to what it received before. */
class FeedProtectionTest {
    @get:Rule val dir = TemporaryFolder()

    // the same name the classifier's own test refuses
    private val refused = "something pthc something"

    private fun item(title: String, source: String = "rss:a") = FeedItem(
        key = title, network = FeedNetwork.TORRENT, title = title, published = 1, seen = listOf(FeedSeen(source, source, 1)),
    )

    @Test fun aFilteredNameNeverEntersTheFluxWhateverTheSource() {
        val store = FeedStore(dir.newFile("flux.jsonl"))
        val fresh = store.add(listOf(item(refused, "direct:mutable"), item("Big.Buck.Bunny")))
        assertEquals(listOf("Big.Buck.Bunny"), fresh.map { it.title })
        assertNull(store.get(refused))
        assertEquals(1, store.size)
    }

    @Test fun theLogOfAnEarlierVersionIsFilteredAsItIsTakenIn() {
        val file = dir.newFile("flux.jsonl")
        // written as the log of an earlier version, which let every name in
        FeedLog(file).add(listOf(item(refused), item("Big.Buck.Bunny")))
        val store = FeedStore(file)
        // the first conversion to the base still goes through
        assertTrue(store.onDisk)
        assertNull(store.get(refused))
        assertEquals(1, store.size)
    }

    @Test fun aLogKeptInMemoryIsWrittenAgainWithoutThem() {
        val file = dir.newFile("flux.jsonl")
        FeedLog(file).add(listOf(item(refused), item("Big.Buck.Bunny")))
        assertEquals(1, FeedLog(file).size)
        assertTrue(file.readLines().none { it.contains(refused) })
    }

    /** A base written before the filter: [FeedDb.add] itself does not filter, as the Flux did then. */
    private fun oldBase(file: java.io.File) {
        val db = FeedDb.open(file) { 1L }
        assertNotNull("SQLite intégré", db)
        db!!.add(listOf(item(refused), item("Big.Buck.Bunny")))
    }

    @Test fun whatWasReceivedBeforeIsTakenOutOnceAndForGood() {
        val file = java.io.File(dir.root, "flux.jsonl")
        oldBase(file)
        val store = FeedStore(file)
        assertTrue(store.onDisk)
        assertEquals(2, store.size)
        assertEquals(1, store.sweepBanned())
        assertNull(store.get(refused))
        assertEquals(1, store.size)
        val again = FeedStore(file)
        assertNull(again.get(refused))
        assertEquals(0, again.sweepBanned())
    }

    @Test fun aCollectionTakesThemOutWithoutBeingAsked() {
        val file = java.io.File(dir.root, "flux.jsonl")
        oldBase(file)
        val hub = FeedHub(FeedStore(file), FeedBook(java.io.File(dir.root, "flux.json"))) { emptyList() }
        hub.collectFull()
        assertNull(hub.store.get(refused))
        assertEquals(1, hub.store.size)
    }

    @Test fun theCheapCheckSaysWhatTheClassifierSays() {
        for (name in listOf(refused, "something.pthc.something", "Big.Buck.Bunny.1080p", "")) {
            assertEquals(name, fr.lillite.partage.core.Classifier.classify(name).banned, fr.lillite.partage.core.Classifier.isBanned(name))
        }
    }
}
