package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-64 to RS-68 and RS-70 on the real SQLite (bundled, FTS5) of the JVM. */
class SqliteTorrentStoreTest {
    private lateinit var dir: File
    private lateinit var store: SqliteTorrentStore

    private fun h(i: Int) = "%040x".format(i)
    private fun t(i: Int, name: String, paths: List<String> = emptyList(), seen: Long = i.toLong()) =
        IndexedTorrent(h(i), name, 1, paths.size.coerceAtLeast(1), paths, seen)

    private fun hashes(text: String, limit: Int = 50, offset: Int = 0) = store.search(IndexQuery(text), limit, offset).map { it.hash }

    @Before fun open() {
        dir = Files.createTempDirectory("index-sqlite").toFile()
        store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable sur cette machine")
    }

    @After fun close() {
        store.close()
        dir.deleteTree()
    }

    @Test fun rs64KeepsReadsAndReopens() {
        assertEquals("SQLite FTS5", store.engine)
        assertTrue(store.put(t(1, "Big Buck Bunny 1080p", listOf("bbb/movie.mkv")).copy(kind = "MOVIE")))
        assertFalse(store.put(t(1, "doublon")))
        assertTrue(h(1) in store)
        assertTrue(h(1).uppercase() in store)
        assertEquals(1, store.size)
        assertTrue(store.setSwarm(h(1), 12, 3, at = 77))
        assertFalse(store.setSwarm(h(9), 1, 1, at = 1))
        store.close()
        store = SqliteTorrentStore.open(File(dir, "i.db"))!!
        val back = store.get(h(1))!!
        assertEquals("Big Buck Bunny 1080p", back.name)
        assertEquals(listOf("bbb/movie.mkv"), back.paths)
        assertEquals("MOVIE", back.kind)
        assertEquals(12, back.seeds)
        assertEquals(3, back.peers)
        assertEquals(77L, back.scraped)
        assertEquals(1, store.size)
        assertTrue(store.diskBytes > 0)
    }

    @Test fun rs64WordsOfTheNameAndOfTheFilesAreFound() {
        store.put(t(1, "Le Fabuleux Destin d'Amélie Poulain 1080p", listOf("Amelie/film.mkv", "Amelie/sous-titres.srt")))
        store.put(t(2, "Debian Linux 12"))
        assertEquals(listOf(h(1)), hashes("amelie 1080P"))
        assertEquals(listOf(h(1)), hashes("sous titres")) // through a file path
        assertEquals(listOf(h(1)), hashes("fabul")) // start of a word
        assertEquals(emptyList<String>(), hashes("amelie 720p"))
        assertEquals(listOf(h(2)), hashes("linux NOT amelie"))
        assertEquals(setOf(h(1), h(2)), hashes("debian OR poulain").toSet())
        assertEquals(listOf(h(1)), hashes("\"destin d amelie\""))
    }

    @Test fun rs66EquivalentsFindTheOtherWritings() {
        store.put(t(1, "Serie Name S01E02 FRENCH 1080p"))
        store.put(t(2, "Serie Name 1x03 VOSTFR"))
        assertEquals(listOf(h(1)), hashes("serie name 1x02"))
        assertEquals(listOf(h(2)), hashes("serie name s01e03"))
        assertEquals(listOf(h(1)), hashes("serie vf"))
        // An excluded word takes no equivalent with it.
        assertEquals(listOf(h(2)), hashes("serie NOT french"))
    }

    @Test fun rs65PartOfAWordAndSpellingMistakes() {
        store.put(t(1, "TheMatrix 1999"))
        store.put(t(2, "Sintel open movie"))
        store.put(t(3, "Collection", listOf("Archives/ElephantsDream.mkv")))
        assertEquals(listOf(h(1)), hashes("matrix")) // inside a glued word (trigrams)
        assertEquals(listOf(h(2)), hashes("sintek")) // one mistake, and nothing found without it
        assertEquals(emptyList<String>(), hashes("1x04")) // numbers are never « corrected »
        assertEquals(listOf(h(3)), hashes("elephants")) // inside a file path
        // Glued words with accents inside a path, as the old index found them.
        store.put(t(5, "Film", listOf("LeFabuleuxDestinDAmélie.mkv")))
        assertEquals(listOf(h(5)), hashes("destindamelie"))
        // A language written without spaces: two characters inside the name.
        store.put(t(4, "進撃の巨人 第1話"))
        assertEquals(listOf(h(4)), hashes("巨人"))
    }

    @Test fun rs67ExactMatchesFirstThenSourcesAndFreshness() {
        store.put(t(1, "Linuxmint 22", seen = 10))
        store.put(t(2, "Debian Linux 12", seen = 1))
        store.put(t(3, "Ubuntu Linux 24", seen = 1).copy(seeds = 300))
        store.put(t(4, "Collection", listOf("Linux/notes.txt"), seen = 10))
        assertEquals(listOf(h(3), h(2), h(1), h(4)), hashes("linux"))
        // Pages follow each other without gaps nor repeats.
        assertEquals(hashes("linux"), hashes("linux", limit = 2) + hashes("linux", limit = 2, offset = 2))
    }

    @Test fun rs68FiltersAreAppliedByTheIndex() {
        store.put(t(1, "Sintel film", paths = listOf("sintel.mkv")).copy(size = 5_000, kind = "MOVIE", seeds = 10))
        store.put(t(2, "Sintel bande originale", paths = listOf("sintel.flac")).copy(size = 50, kind = "MUSIC"))
        fun q(q: IndexQuery) = store.search(q, 50, 0).map { it.hash }
        assertEquals(listOf(h(1)), q(IndexQuery("sintel", minSize = 1_000)))
        assertEquals(listOf(h(2)), q(IndexQuery("sintel", maxSize = 100)))
        assertEquals(listOf(h(2)), q(IndexQuery("sintel", kinds = setOf("MUSIC", "AUDIOBOOK"))))
        assertEquals(listOf(h(1)), q(IndexQuery("sintel", minSources = 5)))
        assertEquals(listOf(h(1)), q(IndexQuery("sintel", minComplete = 1)))
        assertEquals(listOf(h(2)), q(IndexQuery("sintel", extension = "flac")))
        assertEquals(listOf(h(2)), q(IndexQuery("sintel", seenSince = 2)))
    }

    @Test fun rs70TheOldestGoPastTheLimitAndClearEmpties() {
        store.putAll((1..30).asSequence().map { t(it, "torrent numero $it", seen = it.toLong()) })
        assertEquals(30, store.size)
        store.trimTo(20)
        assertEquals(20, store.size)
        assertFalse(h(1) in store)
        assertTrue(h(30) in store)
        // The words of the torrents gone are gone too.
        assertEquals(20, hashes("torrent", limit = 100).size)
        store.clear()
        assertEquals(0, store.size)
        assertEquals(emptyList<String>(), hashes("torrent"))
    }

    @Test fun rs64OddWordsNeverBreakTheSearch() {
        store.put(t(1, "AND OR NOT NEAR"))
        store.put(t(2, "Tom and Jerry Collection"))
        assertEquals(listOf(h(1)), hashes("near"))
        // Punctuation between words never turns a search into « everything ».
        assertEquals(listOf(h(2)), hashes("tom & jerry"))
        assertEquals(emptyList<String>(), hashes("zzz !!"))
        assertEquals(listOf(h(1)), hashes("near -"))
        assertEquals(emptyList<String>(), hashes("\"".repeat(3) + "((("))
        // Only an exclusion: the newest torrents without that word (eMule's meaning of a leading NOT).
        assertEquals(listOf(h(2)), hashes("NOT near"))
    }

    /** RS-58: a « name only » torrent is replaced by its full entry: one row, its old words gone, the new ones found. */
    @Test fun rs58ReplaceSwapsANameOnlyEntryForTheFullOne() {
        store.put(IndexedTorrent(h(1), "Nom donne par la DHT", 0, 0))
        assertTrue(store.get(h(1))!!.nameOnly)
        assertTrue(store.replace(t(1, "Sintel Director Cut", listOf("sintel/movie.mkv"))))
        assertEquals(1, store.size)
        assertEquals(false, store.get(h(1))!!.nameOnly)
        assertEquals(listOf(h(1)), hashes("director"))
        assertEquals(emptyList<String>(), hashes("dht"))
        assertTrue("absent : ajouté", store.replace(t(2, "Autre")))
        assertEquals(2, store.size)
    }

    /** RS-31/RS-58: what is given to others is filtered by the store itself (pages stay full), and a torrent can be taken out. */
    @Test fun rs31SharingFiltersInTheStoreAndRemoveTakesATorrentOut() {
        (1..10).forEach { store.put(t(it, "Linux $it")) }
        (11..20).forEach { store.put(IndexedTorrent(h(it), "Linux nom $it", 0, 0)) }
        val q = IndexQuery("linux", withFiles = true, excluded = setOf(h(1), "pas une empreinte' OR 1=1 --"))
        val page = store.search(q, 5, 0).map { it.hash }
        assertEquals(5, page.size)
        val all = store.search(q, 50, 0).map { it.hash }
        assertEquals((2..10).map(::h).toSet(), all.toSet())
        assertTrue(store.hasMetadata(h(2)))
        assertEquals(false, store.hasMetadata(h(12)))
        assertEquals(false, store.hasMetadata(h(99)))
        assertTrue(store.remove(h(12)))
        assertEquals(false, store.remove(h(12)))
        assertEquals(19, store.size)
        assertEquals(emptyList<String>(), hashes("nom 12"))
    }
}
