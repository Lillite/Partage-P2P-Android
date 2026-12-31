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
    private lateinit var store: SqliteTorrentStore

    private fun h(i: Int) = "%040x".format(i)
    private fun listed(i: Int, name: String) = IndexedTorrent(h(i), name, 1_000_000_000, 0)

    @Before fun open() {
        dir = Files.createTempDirectory("dht-listes").toFile()
        val f = File(dir, "i.jsonl")
        store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable")
        index = DhtIndex(f, disk = store)
    }

    @After fun close() {
        store.close()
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
        // control characters never hide a banned word, in the name or in a path
        assertEquals(0, index.importAll(sequenceOf(listed(2, "pt\u0001hc"), listed(3, "pt\u200Bhc")), origin = "liste.csv"))
        assertEquals(0, index.importAll(sequenceOf(IndexedTorrent(h(4), "Anodin", 10, 1, listOf("pt\u0002hc/a.mp4"))), origin = "liste.csv"))
        assertEquals(0, index.size)
        // a name of control characters only: the cleaned paths are judged all the same
        assertTrue(index.add(DhtEntry(h(5), "Anodin", 0, 0)))
        assertEquals(0, index.importAll(sequenceOf(IndexedTorrent(h(5), "\u0001", 10, 1, listOf("pt\u200Bhc/a.mp4"))), origin = "liste.csv"))
        assertFalse(h(5) in index)
    }

    @Test fun rs96ABannedCopyLaterInTheSameListStillTakesTheCleanOneOut() {
        index.importAll(sequenceOf(listed(1, "Nom anodin"), IndexedTorrent(h(1), "Nom anodin", 10, 1, listOf("pthc/a.mp4"))), origin = "A")
        assertFalse(h(1) in index)
    }

    @Test fun rs96AListThatShowsBannedFilesRemovesTheEntryAlreadyKept() {
        assertTrue(index.add(DhtEntry(h(1), "Nom anodin", 0, 0)))
        assertEquals(0, index.importAll(sequenceOf(IndexedTorrent(h(1), "Nom anodin", 10, 1, listOf("pthc/a.mp4"))), origin = "magnetico"))
        assertFalse(h(1) in index)
    }

    @Test fun rs97TheListDateGoesOutWithTheEntry() {
        index.importAll(sequenceOf(listed(1, "Daté").copy(published = 1234)), origin = "A")
        assertEquals(1234L, index.get(h(1))!!.published)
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

    @Test fun rs114AV2OnlyMagnetIsImportedThenFoundWithItsBtmhLink() {
        val v2 = "ab".repeat(32)
        assertEquals(1, index.importAll(sequenceOf(IndexedTorrent(v2, "Film en v2 seul", 1_000_000_000, 0)), origin = "v2.txt"))
        val hit = index.search(fr.lillite.partage.core.index.IndexQuery("film v2")).single().toHit("DHT") ?: error("aucun résultat")
        assertTrue(hit.link.startsWith("magnet:?xt=urn:btmh:1220$v2&dn="))
        assertEquals("pas d'identité v1", null, hit.id)
        assertEquals("jamais donné aux autres utilisateurs", emptyList<Any>(), index.shared("film", 10, 0))
        // the DHT and a backup never bring one (no list)
        assertEquals(0, index.importAll(sequenceOf(IndexedTorrent("cd".repeat(32), "Autre v2", 1, 0))))
    }
}
