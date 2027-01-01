package fr.lillite.partage.core.index

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-175: words of one or two letters written without spaces, over the whole index. */
class SqlPairsTest {
    private lateinit var dir: File
    private lateinit var store: SqliteTorrentStore
    private val file get() = File(dir, "i.db")

    private fun h(i: Int) = "%040x".format(i)
    private fun t(i: Int, name: String) = IndexedTorrent(h(i), name, 1, 1, emptyList(), i.toLong())
    private fun found(text: String) = store.search(IndexQuery(text), 50, 0).map { it.name }.toSet()

    @Before fun open() {
        dir = Files.createTempDirectory("index-pairs").toFile()
        store = SqliteTorrentStore.open(file) ?: error("SQLite intégré introuvable sur cette machine")
    }

    @After fun close() {
        store.close()
        dir.deleteTree()
    }

    @Test fun rs175TokensAreThePairsOfEachRunAndItsLastLetter() {
        assertEquals("流浪 浪地 地球 球", SqlPairs.tokens("流浪地球 2 1080p"))
        assertEquals("三体 体 字幕 幕", SqlPairs.tokens("三体 s01 字幕"))
        assertEquals("进 击", SqlPairs.tokens("进a击"))
        // a Latin or Cyrillic name has no row
        assertNull(SqlPairs.tokens("big buck bunny"))
        assertNull(SqlPairs.tokens("петровы в гриппе"))
        // the alphabets of India: their words keep two or three letters once normalized
        assertEquals("हद द", SqlPairs.tokens(fr.lillite.partage.core.normalize("हिंदी")))
        assertEquals(""""हद"""", SqlPairs.match(listOf(fr.lillite.partage.core.normalize("हिंदी"))))
        assertEquals(""""地"*""", SqlPairs.match(listOf("地")))
        assertEquals(""""地球" AND "流浪 浪地"""", SqlPairs.match(listOf("地球", "流浪地")))
        assertNull(SqlPairs.match(listOf("地球", "hd")))
    }

    @Test fun rs175OneOrTwoLettersAreFoundInsideAName() {
        store.put(t(1, "流浪地球2.2023.1080p.mkv"))
        store.put(t(2, "三体.S01.mkv"))
        store.put(t(3, "หนังฟ้า.2024.mp4"))
        store.put(t(4, "Sintel.2010.mkv"))
        assertEquals(setOf("流浪地球2.2023.1080p.mkv"), found("地球"))
        assertEquals(setOf("流浪地球2.2023.1080p.mkv"), found("地"))
        assertEquals(setOf("三体.S01.mkv"), found("体"))
        assertEquals(setOf("หนังฟ้า.2024.mp4"), found("ฟ้"))
        // with a longer Latin word, checked in the text of each candidate
        assertEquals(setOf("流浪地球2.2023.1080p.mkv"), found("地球 1080p"))
        assertEquals(emptySet<String>(), found("地球 720p"))
    }

    @Test fun rs175ATorrentTakenOutLeavesThePairs() {
        store.put(t(1, "流浪地球.mkv"))
        store.put(t(2, "地球最后的夜晚.mkv"))
        assertTrue(store.remove(h(1)))
        assertEquals(setOf("地球最后的夜晚.mkv"), found("地球"))
        store.clear()
        store.put(t(3, "其他.mkv"))
        assertEquals(emptySet<String>(), found("地球"))
    }

    @Test fun rs175AnIndexMadeBeforeIsFilledLittleByLittle() {
        // an index of an earlier version: its torrents, no pairs table
        store.putAll((1..3_000).asSequence().map { i -> t(i, if (i % 1_000 == 0) "地球$i.mkv" else "film $i") })
        store.close()
        BundledSQLiteDriver().open(file.path).let { c ->
            c.execSQL("DROP TABLE pairs")
            c.execSQL("DROP TABLE pairs_fill")
            c.close()
        }
        store = SqliteTorrentStore.open(file)!!
        // the adds fill the older rows, the newest first, until every name is read
        (1..300).forEach { store.put(t(10_000 + it, "new $it")) }
        assertEquals(setOf("地球1000.mkv", "地球2000.mkv", "地球3000.mkv"), found("地球"))
        // found by the pairs themselves, not only by the old look inside the newest names
        assertEquals(0L to 3L, read("SELECT next FROM pairs_fill") to read("SELECT count(*) FROM pairs WHERE pairs MATCH '\"地球\"'"))
        // reopened afterwards, nothing is left to fill and nothing is added twice
        store.close()
        store = SqliteTorrentStore.open(file)!!
        (1..100).forEach { store.put(t(20_000 + it, "again $it")) }
        assertEquals(3, store.search(IndexQuery("地球"), 50, 0).size)
        assertEquals(3L, read("SELECT count(*) FROM pairs WHERE pairs MATCH '\"地球\"'"))
    }

    private fun read(sql: String): Long = BundledSQLiteDriver().open(file.path).let { c ->
        try {
            c.prepare(sql).use { st -> if (st.step()) st.getLong(0) else -1L }
        } finally { c.close() }
    }
}
