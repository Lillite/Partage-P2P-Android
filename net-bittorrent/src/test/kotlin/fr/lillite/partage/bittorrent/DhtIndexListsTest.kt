package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.IndexQuality
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-96, RS-97, RS-110: imported lists in the DHT index, on the real SQLite of the JVM. */
class DhtIndexListsTest {
    private lateinit var dir: File
    private lateinit var index: DhtIndex

    private fun h(i: Int) = "%040x".format(i)
    private fun listed(i: Int, name: String) = IndexedTorrent(h(i), name, 1_000_000_000, 0)

    @Before fun open() {
        dir = Files.createTempDirectory("dht-listes").toFile()
        val f = File(dir, "i.jsonl")
        index = DhtIndex(f, disk = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable"))
    }

    @After fun close() {
        dir.deleteRecursively()
    }

    @Test fun rs96AnUnreadableNameFromAListIsKeptWithItsPastilleButTheDhtRefusesIt() {
        assertEquals(1, index.importAll(sequenceOf(listed(1, "\u0001\u0002????\u0003")), origin = "liste.csv"))
        val kept = index.get(h(1))?.toIndexed() ?: error("introuvable")
        assertEquals("control characters cleaned", "????", kept.name)
        assertEquals(listOf(IndexQuality.Suspicion.UNREADABLE_NAME), IndexQuality.suspicions(kept))
        // the same name heard in the DHT stays refused (poisoning)
        assertFalse(index.add(DhtEntry(h(2), "????", 1_000_000_000, 0)))
        assertFalse(h(2) in index)
        // and a restored backup (no list) keeps the old rule
        assertEquals(0, index.importAll(sequenceOf(listed(3, "????"))))
    }

    @Test fun rs96ChildAbuseMaterialStaysBlockedInEveryList() {
        val banned = "pthc" // bitmagnet's banned words, the same as the Classifier
        assertEquals(0, index.importAll(sequenceOf(listed(1, banned)), origin = "liste.csv"))
        assertFalse(h(1) in index)
    }

    @Test fun rs96AFileListReadLaterRemovesANameOnlyEntryThatProvesBanned() {
        assertEquals(1, index.importAll(sequenceOf(listed(1, "Nom anodin")), origin = "liste.csv"))
        assertFalse(index.add(DhtEntry(h(1), "Nom anodin", 10, 1, listOf("pthc/video.mp4"))))
        assertFalse(h(1) in index)
    }

    @Test fun rs97TwoListsThenOneRemoved() {
        assertEquals(2, index.importAll(sequenceOf(listed(1, "Un"), listed(2, "Deux")), origin = "A"))
        assertEquals(1, index.importAll(sequenceOf(listed(2, "Deux"), listed(3, "Trois")), origin = "B"))
        assertEquals(listOf("A", "B"), index.originsOf(h(2).uppercase()))
        assertEquals(mapOf("A" to 2, "B" to 2), index.origins().associate { it.name to it.torrents })
        assertEquals(1, index.removeOrigin("A"))
        assertFalse(h(1) in index)
        assertTrue(h(2) in index)
        assertTrue(h(3) in index)
        assertEquals(listOf("B"), index.origins().map { it.name })
    }
}
