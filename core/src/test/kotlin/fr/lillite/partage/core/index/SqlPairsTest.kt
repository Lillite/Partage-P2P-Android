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
        assertEquals("流浪 浪地 地球 流 浪 地 球", SqlPairs.tokens("流浪地球 2 1080p"))
        assertEquals("三体 三 体 字幕 字 幕", SqlPairs.tokens("三体 s01 字幕"))
        assertEquals("进 击", SqlPairs.tokens("进a击"))
        // a Latin or Cyrillic name has no row
        assertNull(SqlPairs.tokens("big buck bunny"))
        assertNull(SqlPairs.tokens("петровы в гриппе"))
        // the alphabets of India: their words keep two or three letters once normalized
        assertEquals("हद ह द", SqlPairs.tokens(fr.lillite.partage.core.normalize("हिंदी")))
        assertEquals(""""हद"""", SqlPairs.match(listOf(fr.lillite.partage.core.normalize("हिंदी"))))
        // one letter is a whole token: no prefix scan
        assertEquals(""""地"""", SqlPairs.match(listOf("地")))
        // a letter outside the basic plane (Han extension B) is one letter
        assertEquals("𠀀𠀁 𠀀 𠀁", SqlPairs.tokens("𠀀𠀁"))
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
        // found by the pairs themselves (the old look inside the text would find them too)
        assertEquals(1L, pairs("地球"))
        assertEquals(1L, pairs("体"))
        assertEquals(0L, pairs("sintel"))
    }

    @Test fun rs175ATorrentTakenOutLeavesThePairs() {
        store.put(t(1, "流浪地球.mkv"))
        store.put(t(2, "地球最后的夜晚.mkv"))
        assertTrue(store.remove(h(1)))
        assertEquals(setOf("地球最后的夜晚.mkv"), found("地球"))
        assertEquals(1L, pairs("地球"))
        store.clear()
        store.put(t(3, "其他.mkv"))
        assertEquals(emptySet<String>(), found("地球"))
        assertEquals(0L, pairs("地球"))
        assertEquals(1L, pairs("其他"))
    }

    @Test fun rs175TrimmingAndAListTakenOutLeaveThePairs() {
        (1..10).forEach { store.put(t(it, "地球$it.mkv")) }
        store.trimTo(5)
        assertEquals(store.size.toLong(), pairs("地球"))
        val left = store.size.toLong()
        store.mergeAll((100..104).asSequence().map { t(it, "星球$it.mkv") }, "liste", 1_000)
        assertEquals(5L, pairs("星球"))
        store.removeOrigin("liste")
        assertEquals(0L, pairs("星球"))
        assertEquals(left, pairs("地球"))
    }

    @Test fun rs175AnOpeningCutBeforeTheCursorIsDoneAgain() {
        (1..3).forEach { store.put(t(it, "地球$it.mkv")) }
        store.close()
        // the table made, the cursor not: as after an opening cut between the two
        BundledSQLiteDriver().open(file.path).let { c ->
            c.execSQL("DROP TABLE pairs_fill")
            c.execSQL("DELETE FROM pairs")
            c.close()
        }
        store = SqliteTorrentStore.open(file)!!
        (1..40).forEach { store.put(t(100 + it, "new $it")) }
        assertEquals(3L, pairs("地球"))
        assertEquals(0L, read("SELECT next FROM pairs_fill"))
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
        (1..100).forEach { store.put(t(10_000 + it, "new $it")) }
        assertEquals(setOf("地球1000.mkv", "地球2000.mkv", "地球3000.mkv"), found("地球"))
        // found by the pairs themselves, not only by the old look inside the newest names
        assertEquals(0L to 3L, read("SELECT next FROM pairs_fill") to pairs("地球"))
        // reopened afterwards, nothing is left to fill and nothing is added twice
        store.close()
        store = SqliteTorrentStore.open(file)!!
        (1..100).forEach { store.put(t(20_000 + it, "again $it")) }
        assertEquals(3, store.search(IndexQuery("地球"), 50, 0).size)
        assertEquals(3L, pairs("地球"))
    }

    /** Rows of the pairs table holding [word] (read straight from the table, not through a search). */
    private fun pairs(word: String): Long = SqlPairs.match(listOf(word))?.let { read("SELECT count(*) FROM pairs WHERE pairs MATCH '" + it.replace("'", "''") + "'") } ?: 0L

    private fun read(sql: String): Long = BundledSQLiteDriver().open(file.path).let { c ->
        try {
            c.prepare(sql).use { st -> if (st.step()) st.getLong(0) else -1L }
        } finally { c.close() }
    }
}
