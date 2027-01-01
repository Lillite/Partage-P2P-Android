package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-96, RS-97, RS-110: imported lists on the real SQLite of the JVM. */
class ListOriginsTest {
    private lateinit var dir: File
    private lateinit var store: SqliteTorrentStore

    private fun h(i: Int) = "%040x".format(i)

    private fun listed(i: Int, name: String, size: Long = 1_000_000_000, published: Long? = null, seeds: Int? = null, scraped: Long? = null, seen: Long = 1_000) =
        IndexedTorrent(h(i), name, size, 0, seen = seen, published = published, seeds = seeds, peers = seeds?.let { 0 }, scraped = scraped)

    @Before fun open() {
        dir = Files.createTempDirectory("index-origines").toFile()
        store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable sur cette machine")
    }

    @After fun close() {
        store.close()
        dir.deleteTree()
    }

    @Test fun rs97EachTorrentRemembersItsListsAndTheirDate() {
        assertEquals(2, store.mergeAll(sequenceOf(listed(1, "Un film", published = 500), listed(2, "Deux")), "liste-a.csv"))
        assertEquals(1, store.mergeAll(sequenceOf(listed(2, "Deux"), listed(3, "Trois")), "liste-b.csv"))
        assertEquals(3, store.size)
        assertEquals(listOf("liste-a.csv", "liste-b.csv"), store.originsOf(h(2)))
        assertEquals(500L, store.get(h(1))!!.published)
        assertEquals(mapOf("liste-a.csv" to 2, "liste-b.csv" to 2), store.origins().associate { it.name to it.torrents })
        assertEquals("filtre par origine", listOf(h(2)), store.search(IndexQuery("deux", origin = "liste-b.csv"), 10, 0).map { it.hash })
        assertEquals(emptyList<String>(), store.search(IndexQuery("trois", origin = "liste-a.csv"), 10, 0).map { it.hash })
    }

    @Test fun rs97RemovingAListKeepsWhatAnotherListOrTheDhtGave() {
        assertTrue(store.put(IndexedTorrent(h(9), "Vu dans la DHT", 1, 0)))
        store.mergeAll(sequenceOf(listed(1, "Seulement A"), listed(2, "A et B"), listed(9, "Vu dans la DHT")), "A")
        store.mergeAll(sequenceOf(listed(2, "A et B")), "B")
        assertEquals(1, store.removeOrigin("A"))
        assertNull(store.get(h(1)))
        assertEquals(listOf("B"), store.originsOf(h(2)))
        assertTrue("la DHT l'avait avant la liste", h(9) in store)
        assertEquals(listOf("B"), store.origins().map { it.name })
        assertEquals(2, store.size)
        assertEquals(0, store.removeOrigin("inconnue"))
    }

    @Test fun rs97AnOldListIsNotEmptiedFirstWhenTheIndexOverflows() {
        // seen = when it entered the index (the import), published = the list's own date (2021)
        store.mergeAll(sequenceOf(listed(1, "Liste de 2021", published = 1_609_459_200_000, seen = 2_000)), "vieille")
        assertTrue(store.put(IndexedTorrent(h(2), "Moisson ancienne", 1, 0, seen = 1_500)))
        store.trimTo(1)
        assertTrue(h(1) in store)
        assertFalse(h(2) in store)
    }

    @Test fun rs99WhatAListBroughtIsNeverTrimmedByTheIndexItself() {
        // a list imported long ago, then a harvest newer than it: trimming takes the harvest only
        store.mergeAll((1..5).asSequence().map { listed(it, "Liste $it", seen = 100) }, "liste")
        (6..10).forEach { assertTrue(store.put(IndexedTorrent(h(it), "Moisson $it", 1, 0, seen = 5_000))) }
        assertEquals(5, store.listed)
        store.trimTo(7)
        assertEquals(7, store.size)
        assertTrue("la liste reste entière", (1..5).all { h(it) in store })
        // even asked for less than the list holds, the list stays: only a removal takes it
        store.trimTo(1)
        assertTrue((1..5).all { h(it) in store })
        assertEquals(5, store.size)
        assertEquals(5, store.removeOrigin("liste"))
        assertEquals(0, store.listed)
    }

    @Test fun rs99ATorrentTheDhtKnewIsTrimmedAgainOnceItsListIsRemoved() {
        assertTrue(store.put(IndexedTorrent(h(1), "Moisson", 1, 0, seen = 100)))
        store.mergeAll(sequenceOf(listed(1, "Moisson")), "liste")
        store.trimTo(0)
        assertTrue("tenu par la liste", h(1) in store)
        store.removeOrigin("liste")
        assertTrue("connu de la DHT avant : il reste après le retrait", h(1) in store)
        assertEquals(0, store.listed)
        store.trimTo(0)
        assertFalse("de nouveau rognable", h(1) in store)
    }

    @Test fun rs99AnIndexMadeBeforeKnowsItsListedTorrentsByTheirLinks() {
        store.mergeAll(sequenceOf(listed(1, "Un"), listed(2, "Deux")), "liste")
        assertTrue(store.put(IndexedTorrent(h(3), "Moisson", 1, 0, seen = 100)))
        store.close()
        // the index as an earlier version left it: no column « listed »
        val raw = androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(File(dir, "i.db").path)
        listOf("torrents_unlisted", "torrents_listed", "torrents_dead_free", "torrents_empty_free", "torrents_enrich").forEach { raw.prepare("DROP INDEX IF EXISTS $it").use { st -> st.step() } }
        raw.prepare("ALTER TABLE torrents DROP COLUMN listed").use { it.step() }
        raw.close()
        store = SqliteTorrentStore.open(File(dir, "i.db"))!!
        assertEquals(2, store.listed)
        store.trimTo(0)
        assertTrue(h(1) in store && h(2) in store)
        assertFalse(h(3) in store)
    }

    @Test fun rs110ThreeOverlappingListsGiveOneEntry() {
        store.mergeAll(sequenceOf(listed(1, "x", seeds = 3, scraped = 100, published = 900)), "A")
        store.mergeAll(sequenceOf(listed(1, "Le vrai nom du film 2024", seeds = 1, scraped = 50, published = 800)), "B")
        store.mergeAll(sequenceOf(listed(1, "Le vrai nom", seeds = 7, scraped = 200)), "C")
        val t = store.get(h(1))!!
        assertEquals(1, store.size)
        assertEquals("nom valide le plus long", "Le vrai nom du film 2024", t.name)
        assertEquals("comptage le plus récent", 7, t.seeds)
        assertEquals(200L, t.scraped)
        assertEquals("date la plus ancienne des listes", 800L, t.published)
        assertEquals(listOf("A", "B", "C"), store.originsOf(h(1)))
        assertEquals("le nouveau nom se cherche", listOf(h(1)), store.search(IndexQuery("film 2024"), 10, 0).map { it.hash })
    }

    @Test fun rs110FilesReadInTheSwarmAreNeverReplacedByAList() {
        assertTrue(store.put(IndexedTorrent(h(1), "Nom lu dans l'essaim", 5_000_000_000, 2, listOf("a/1.mkv", "a/2.mkv"))))
        store.mergeAll(sequenceOf(listed(1, "Un nom de liste bien plus long que l'autre", size = 7)), "A")
        val t = store.get(h(1))!!
        assertEquals("Nom lu dans l'essaim", t.name)
        assertEquals(5_000_000_000, t.size)
        assertEquals(listOf("a/1.mkv", "a/2.mkv"), t.paths)
        assertEquals(listOf("A"), store.originsOf(h(1)))
    }

    @Test fun rs97ListsSurviveTheMetadataArriving() {
        store.mergeAll(sequenceOf(listed(1, "Connu par son nom", published = 300)), "A")
        assertTrue(store.replace(IndexedTorrent(h(1), "Connu par son nom", 10, 1, listOf("f.mkv"))))
        assertEquals(listOf("A"), store.originsOf(h(1)))
        assertEquals(300L, store.get(h(1))!!.published)
    }

    @Test fun rs97TheExportLeavesTheListNamesOut() {
        store.mergeAll(sequenceOf(listed(1, "Exporté")), "mes-listes-privées.csv")
        val out = File(dir, "export.db")
        assertEquals(1, store.exportTo(out))
        val copy = SqliteTorrentStore.open(out)!!
        try {
            assertEquals(emptyList<ListOrigin>(), copy.origins())
            assertTrue(h(1) in copy)
        } finally {
            copy.close()
        }
    }

    @Test fun rs111EachListCountsItsPastilles() {
        store.mergeAll(sequenceOf(listed(1, "????"), listed(2, "Film.2024.1080p.WEBRip.x264.exe"), listed(3, "Un film propre")), "A")
        store.mergeAll(sequenceOf(listed(3, "Un film propre"), listed(4, "Autre film")), "B")
        assertEquals(mapOf("A" to (3 to 2), "B" to (2 to 0)), store.origins().associate { it.name to (it.torrents to it.suspect) })
        store.removeOrigin("A")
        assertEquals(listOf(ListOrigin("B", 2, store.origins().single().first, store.origins().single().last, 0)), store.origins())
    }

    @Test fun rs96NamesTellTheirPastilles() {
        fun marks(t: IndexedTorrent) = IndexQuality.suspicions(t).toSet()
        assertEquals(setOf(IndexQuality.Suspicion.EXECUTABLE), marks(listed(1, "Film.2024.1080p.WEBRip.x264.exe")))
        assertEquals(setOf(IndexQuality.Suspicion.UNREADABLE_NAME), marks(listed(2, "????")))
        assertEquals(setOf(IndexQuality.Suspicion.SIZE), marks(listed(3, "Film.2024.1080p.BluRay", size = 2_000_000)))
        assertEquals(setOf(IndexQuality.Suspicion.TINY), marks(listed(4, "Un album", size = 100)))
        assertEquals(emptySet<IndexQuality.Suspicion>(), marks(listed(5, "2012", size = 4_000_000_000)))
        assertEquals("Nom propre", IndexQuality.cleanName("Nom\u0000 propre\u200B\u202E"))
        assertEquals("abc", IndexQuality.cleanName("a\u0001b\u0002c"))
        assertEquals("composé en NFC", "\u00e9t\u00e9", IndexQuality.cleanName("e\u0301te\u0301"))
        assertNull(IndexQuality.cleanName("\u0001\u0002"))
        assertEquals(300, IndexQuality.cleanName("x".repeat(2_000))!!.length)
        store.mergeAll(sequenceOf(listed(6, "????")), "A")
        assertEquals("pastille comptée sur la page Index", 1, store.counts().suspect)
        val withFiles = IndexedTorrent(h(7), "????", 1_000_000_000, 1, listOf("a.mkv"))
        assertEquals("aussi avec des fichiers", listOf(IndexQuality.Suspicion.UNREADABLE_NAME), IndexQuality.suspicions(withFiles))
    }

    @Test fun rs97ATorrentKeptByAnotherListGoesWithThatListLater() {
        store.mergeAll(sequenceOf(listed(1, "Apporté par A")), "A")
        store.mergeAll(sequenceOf(listed(1, "Apporté par A")), "B")
        assertEquals(0, store.removeOrigin("A"))
        assertTrue(h(1) in store)
        assertEquals("B le tient maintenant", 1, store.removeOrigin("B"))
        assertFalse(h(1) in store)
        assertEquals(0, store.size)
    }

    @Test fun rs97ABigListIsRemovedByChunksAndCountsStayRight() {
        store.removeBatch = 500
        store.mergeAll((1..1_200).asSequence().map { listed(it, "Torrent numéro $it") }, "grosse")
        assertEquals(1_200, store.size)
        assertEquals(1_200, store.removeOrigin("grosse"))
        assertEquals(0, store.size)
        assertEquals(emptyList<String>(), store.search(IndexQuery("numéro"), 10, 0).map { it.hash })
        assertEquals(emptyList<ListOrigin>(), store.origins())
    }

    @Test fun rs97TheOldestOtherListTakesOverAndTheDhtKeepsItsOwn() {
        store.removeBatch = 1
        assertTrue(store.put(IndexedTorrent(h(9), "Connu de la DHT", 1, 0)))
        store.mergeAll(sequenceOf(listed(1, "Un"), listed(9, "Connu de la DHT")), "A")
        store.mergeAll(sequenceOf(listed(1, "Un"), listed(9, "Connu de la DHT")), "B")
        store.mergeAll(sequenceOf(listed(1, "Un"), listed(9, "Connu de la DHT")), "C")
        assertEquals(0, store.removeOrigin("A"))
        assertEquals("C ne l'a pas apporté", 0, store.removeOrigin("C"))
        assertEquals(listOf("B"), store.originsOf(h(1)))
        assertEquals("B l'a repris de A", 1, store.removeOrigin("B"))
        assertFalse(h(1) in store)
        assertTrue("la DHT garde ce qu'elle connaissait", h(9) in store)
    }

    /** The state a removal cut short leaves: the list hidden, marked « being removed ». */
    private fun markRemoving(name: String) {
        val c = androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(File(dir, "i.db").path)
        try {
            c.prepare("UPDATE origins SET removing = 1 WHERE name = ?").use { st ->
                st.bindText(1, name)
                st.step()
            }
        } finally { c.close() }
    }

    @Test fun rs97ARemovalCutShortGoesOnAtTheNextOpening() {
        store.mergeAll(sequenceOf(listed(1, "Un"), listed(2, "Deux")), "A")
        store.close()
        markRemoving("A")
        store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("réouverture")
        assertEquals("cachée dès le début", emptyList<ListOrigin>(), store.origins())
        val until = System.currentTimeMillis() + 10_000
        while (store.size > 0 && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals("reprise après l'arrêt", 0, store.size)
    }

    @Test fun rs97AListImportedAgainDuringItsRemovalKeepsWhatItHolds() {
        store.mergeAll(sequenceOf(listed(3, "Trois")), "B")
        markRemoving("B")
        store.mergeAll(sequenceOf(listed(3, "Trois")), "B")
        store.resumeRemovals()
        Thread.sleep(200)
        assertTrue(h(3) in store)
        assertEquals(listOf("B"), store.origins().map { it.name })
    }

    @Test fun rs97AFullIndexStillMergesAndLinksWhatItKnows() {
        store.mergeAll(sequenceOf(listed(1, "Déjà là", seeds = 1, scraped = 10)), "A")
        assertEquals("plein : rien de neuf", 0, store.mergeAll(sequenceOf(listed(1, "Déjà là", seeds = 9, scraped = 20), listed(2, "Nouveau")), "B", room = 1))
        assertFalse(h(2) in store)
        assertEquals(listOf("A", "B"), store.originsOf(h(1)))
        assertEquals(9, store.get(h(1))!!.seeds)
    }

    @Test fun rs97AListThatKeptNothingIsNotShown() {
        assertEquals(0, store.mergeAll(emptySequence(), "vide"))
        assertEquals(emptyList<ListOrigin>(), store.origins())
    }

    @Test fun rs110AListWithFilesNeverPutsAnUnreadableNameOverAGoodOne() {
        assertTrue(store.put(IndexedTorrent(h(1), "Bon nom venu de la DHT", 0, 0)))
        store.mergeAll(sequenceOf(IndexedTorrent(h(1), "????", 0, 2, listOf("x/1.mkv", "x/2.mkv"), kind = "OTHER")), "magnetico")
        val t = store.get(h(1))!!
        assertEquals("Bon nom venu de la DHT", t.name)
        assertEquals("fichiers pris de la liste", 2, t.files)
        assertEquals("genre du bon nom, pas de « ???? »", null, t.kind)
        assertEquals("taille gardée quand la liste n'en donne pas", 0L, t.size)
        assertEquals("les fichiers se cherchent", listOf(h(1)), store.search(IndexQuery("mkv"), 10, 0).map { it.hash })
    }

    @Test fun rs110SourcesHeardAgainEndADeadEntry() {
        assertTrue(store.put(listed(1, "Mort")))
        repeat(IndexQuality.DEAD_AFTER) { store.setSwarm(h(1), 0, 0, at = 100L + it) }
        assertTrue(store.get(h(1))!!.dead)
        store.mergeAll(sequenceOf(listed(1, "Mort", seeds = 4, scraped = 10_000)), "A")
        assertFalse(store.get(h(1))!!.dead)
    }
}
