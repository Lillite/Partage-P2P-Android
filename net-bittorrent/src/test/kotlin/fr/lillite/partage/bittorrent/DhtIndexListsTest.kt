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

    @Test fun rs112TheUnifiedSearchTellsTheListsAndThePastilles() {
        index.importAll(sequenceOf(listed(1, "Un film 2024 1080p"), listed(2, "Un.film.2024.1080p.WEBRip.x264.exe")), origin = "liste-a.csv")
        index.importAll(sequenceOf(listed(1, "Un film 2024 1080p")), origin = "liste-b.csv")
        val hits = ArrayList<fr.lillite.partage.core.SearchHit>()
        kotlinx.coroutines.runBlocking { DhtIndexSource(index).pager(fr.lillite.partage.core.SearchQuery("film")).next { hits += it } }
        val first = hits.single { it.id?.key?.endsWith(h(1)) == true }
        assertTrue(first.check.notes.toString(), first.check.notes.any { "liste-a.csv, liste-b.csv" in it })
        val suspect = hits.single { it.id?.key?.endsWith(h(2)) == true }
        assertTrue("pastille montrée, rien écarté", fr.lillite.partage.core.HitMark.SUSPECT in suspect.check.marks)
        assertTrue(suspect.check.notes.any { "liste-a.csv" in it })
        assertEquals(mapOf(h(1) to listOf("liste-a.csv", "liste-b.csv")), index.listsOf(listOf(h(1).uppercase(), "f".repeat(40))))
        // more hashes than one query takes
        assertEquals(setOf(h(1), h(2)), index.listsOf((1..1_200).map { h(it) }).keys)
    }

    @Test fun rs109TheIndexKeepsTheSizeChosenWithinItsRoom() {
        val gb = 1L shl 30
        val big = DhtIndex(File(dir, "b.jsonl"), disk = SqliteTorrentStore.open(File(dir, "b.db")), freeBytes = { 200 * gb }, totalBytes = { 500 * gb })
        assertEquals("automatique : 5 millions au plus", fr.lillite.partage.core.index.IndexRanking.AUTO_CEILING, big.capacity)
        big.chosen = 20_000_000
        assertEquals(20_000_000, big.capacity)
        // a margin of 1 GB or 5 % of 500 GB (25 GB): 175 GB of room, far above 20 millions
        big.chosen = 200_000_000
        assertEquals(((200 - 25) * gb / fr.lillite.partage.core.index.ImportSpace.BYTES_PER_TORRENT).toInt(), big.capacity)
        big.room = fr.lillite.partage.core.index.ImportSpace({ 0 }, { 500 * gb }, minFree = 100 * gb, percent = 0)
        assertEquals("la marge choisie par l'utilisateur compte", ((200 - 100) * gb / fr.lillite.partage.core.index.ImportSpace.BYTES_PER_TORRENT).toInt(), big.capacity)
        big.chosen = 0
        assertEquals(fr.lillite.partage.core.index.IndexRanking.AUTO_CEILING, big.capacity)
    }

    @Test fun rs112EachVersionTellsItsOwnLists() {
        index.importAll(sequenceOf(listed(1, "Une serie S01 1080p")), origin = "liste-a.csv")
        index.importAll(sequenceOf(listed(2, "Une serie S01 720p")), origin = "liste-b.csv")
        val head = DhtEntry(h(1), "Une serie S01 1080p", 1, 0, versions = listOf(DhtEntry(h(2), "Une serie S01 720p", 1, 0), DhtEntry(h(3), "Une serie S01 480p", 1, 0)))
        val lists = index.listsOf(listOf(h(1), h(2), h(3)))
        val hits = head.toHits("Index DHT local") { lists[it].orEmpty() }
        assertEquals(3, hits.size)
        assertEquals(listOf("Venu de la liste importée : liste-a.csv"), hits[0].check.notes.filter { "liste" in it })
        assertEquals(listOf("Venu de la liste importée : liste-b.csv"), hits[1].check.notes.filter { "liste" in it })
        assertEquals("vue seulement dans la DHT : aucune liste", emptyList<String>(), hits[2].check.notes.filter { "liste" in it })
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
        val rows = sequenceOf(
            IndexedTorrent(v2, "Film en v2 seul", 1_000_000_000, 1, listOf("film.mkv")),
            // other contents (other sizes and files): never grouped as versions of one another (RS-62)
            IndexedTorrent(h(1), "Film en v1", 2_000_000_000, 1, listOf("un.mkv")),
            IndexedTorrent(h(2), "Autre film en v1", 3_000_000_000, 1, listOf("deux.mkv")),
        )
        assertEquals(3, index.importAll(rows, origin = "v2.txt"))
        assertEquals("compté à part", 1, index.lastV2Added)
        val hit = index.search(fr.lillite.partage.core.index.IndexQuery("v2 seul")).single().toHit("DHT") ?: error("aucun résultat")
        assertTrue(hit.link.startsWith("magnet:?xt=urn:btmh:1220$v2&dn="))
        assertEquals("pas d'identité v1", null, hit.id)
        // never given to other users, and pages keep their size (the store leaves it out)
        assertEquals(listOf(h(1), h(2)).sorted(), index.shared("film", 10, 0).map { it.hash }.sorted())
        assertEquals(1, index.shared("film", 1, 0).size)
        assertEquals(1, index.shared("film", 1, 1).size)
        // a group whose head is a v2 alone still groups (RS-62)
        val head = DhtEntry(v2, "Film", 1, 1, versions = listOf(DhtEntry(h(1), "Film", 1, 1)))
        val hits = head.toHits("DHT")
        assertEquals(2, hits.size)
        assertEquals("btih:${h(1)}", hits[0].groupKey)
        assertEquals(hits[0].groupKey, hits[1].groupKey)
        assertEquals("réimportée : rien de neuf", 0, index.importAll(sequenceOf(IndexedTorrent(v2, "Film en v2 seul", 1, 1, listOf("f.mkv"))), origin = "v2.txt").let { index.lastV2Added })
        // the DHT and a backup never bring one (no list)
        assertEquals(0, index.importAll(sequenceOf(IndexedTorrent("cd".repeat(32), "Autre v2", 1, 0))))
    }
}
