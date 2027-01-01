package fr.lillite.partage.core.lang

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.index.IndexQuery
import fr.lillite.partage.core.index.IndexedTorrent
import fr.lillite.partage.core.index.SqliteTorrentStore
import fr.lillite.partage.core.normalize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-173: a Russian or Ukrainian title found whether it is typed in Latin or in Cyrillic letters. */
class TranslitTest {
    @Test fun rs173OneSpellingEachWay() {
        assertEquals("брат", Translit.other("brat"))
        assertEquals("ирония", Translit.other("ironiya"))
        assertEquals("щука", Translit.other("shchuka"))
        assertEquals("жизн", Translit.other("zhizn"))
        // « y » after a vowel is « й », found as « и » once normalized
        assertEquals(normalize("достоевский"), Translit.other("dostoevskiy"))
        assertEquals("bratya", Translit.other(normalize("Братья")))
        assertEquals("khorosho", Translit.other("хорошо"))
        // « -ий » and « -ый » end as release names write them
        assertEquals("dostoevskiy", Translit.other(normalize("Достоевский")))
        assertEquals("krasny", Translit.other(normalize("красный")))
        assertEquals("kino", Translit.other(normalize("Кино")))
        // too short, mixed, in another alphabet, or an English word: nothing
        assertNull(Translit.other("bar"))
        assertNull(Translit.other("film2"))
        assertNull(Translit.other(normalize("ταινία")))
        assertNull(Translit.other("jerry"))
        assertNull(Translit.other("matrix"))
        assertNull(Translit.other("the"))
    }

    @Test fun rs173TheSearchFindsTheOtherAlphabet() {
        val dir = Files.createTempDirectory("translit").toFile()
        val store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable sur cette machine")
        try {
            store.put(IndexedTorrent("%040x".format(1), "Брат.1997.BDRip.mkv", 1, 1, emptyList(), 1))
            store.put(IndexedTorrent("%040x".format(2), "Bratya.2020.WEB-DL.mkv", 1, 1, emptyList(), 2))
            store.put(IndexedTorrent("%040x".format(3), "Sintel.2010.mkv", 1, 1, emptyList(), 3))
            assertEquals(listOf("Брат.1997.BDRip.mkv"), store.search(IndexQuery("brat 1997"), 10, 0).map { it.name })
            assertEquals(listOf("Bratya.2020.WEB-DL.mkv"), store.search(IndexQuery("братья"), 10, 0).map { it.name })
            // the words typed come first: a Latin « sintel » is not pushed back by a Cyrillic one
            store.put(IndexedTorrent("%040x".format(4), "Синтел.2011.mkv", 1, 1, emptyList(), 4))
            assertEquals("Sintel.2010.mkv", store.search(IndexQuery("sintel"), 10, 0).first().name)
        } finally {
            store.close()
            dir.deleteTree()
        }
    }
}
