package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-172: the local index keeps and finds the names of every alphabet, none read as unreadable. */
class IndexScriptsTest {
    /** A name in each of 12 alphabets, and a word of it typed in a search. */
    private val names = listOf(
        "Amélie.Poulain.2001.mkv" to "poulain",
        "Брат.1997.BDRip.mkv" to "брат",
        "Η.Ταινία.Μου.2020.mkv" to "ταινια",
        "فيلم.عربي.2021.mp4" to "عربي",
        "סרט.ישראלי.2019.mkv" to "ישראלי",
        "फ़िल्म.हिंदी.2022.mkv" to "हिंदी",
        "தமிழ்.படம்.2023.mkv" to "தமிழ்",
        "หนังไทย.2024.mp4" to "ไทย",
        "流浪地球2.2023.mkv" to "地球",
        "進撃の巨人.S04.mkv" to "巨人",
        "기생충.2019.mkv" to "기생충",
        "ფილმი.ქართული.2018.mkv" to "ქართული",
    )

    @Test fun rs172EveryAlphabetIsKeptAndFound() {
        val dir = Files.createTempDirectory("index-scripts").toFile()
        val store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable sur cette machine")
        try {
            names.forEachIndexed { i, (name, _) ->
                assertFalse(name, IndexQuality.absurdName(name))
                assertTrue(name, IndexQuality.readableName(name))
                assertEquals(name, java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC), IndexQuality.cleanName(name))
                assertTrue(name, store.put(IndexedTorrent("%040x".format(i + 1), name, 1, 1, emptyList(), i.toLong())))
            }
            names.forEach { (name, word) -> assertEquals(word, listOf(name), store.search(IndexQuery(word), 10, 0).map { it.name }) }
        } finally {
            store.close()
            dir.deleteTree()
        }
    }

    @Test fun rs172TheJoinersBetweenTwoLettersStay() {
        // Persian « I want » with its non-joiner, and a Malayalam chillu written with a joiner after a virama
        assertEquals("می\u200Cخواهم", IndexQuality.cleanName("می\u200Cخواهم"))
        assertEquals("മന്\u200Dറ", IndexQuality.cleanName("മന്\u200Dറ"))
        // elsewhere they go, as the other invisible characters
        assertEquals("abc", IndexQuality.cleanName("\u200Cabc\u200D"))
        assertEquals("a b", IndexQuality.cleanName("a\u200C b\u200E"))
    }
}
