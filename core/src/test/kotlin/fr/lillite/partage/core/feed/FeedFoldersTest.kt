package fr.lillite.partage.core.feed

import org.junit.Assert.assertEquals
import org.junit.Test

/** PN-32: never two folders of the same name, never a feed twice in a folder. */
class FeedFoldersTest {
    @Test
    fun aNameTypedWithASpaceIsTheSameFolder() {
        val one = emptyList<FeedFolder>().withFolder("Films ")
        assertEquals(listOf(FeedFolder("Films")), one)
        assertEquals(one, one.withFolder("Films ").withFolder(" Films").withFolder("  "))
    }

    @Test
    fun aFeedImportedAgainIsNotPutTwice() {
        val folders = listOf(FeedFolder("Séries"), FeedFolder("Films", listOf("a", "b")))
        assertEquals(listOf(FeedFolder("Séries"), FeedFolder("Films", listOf("a", "b", "c"))), folders.withFolder("Films", listOf("b", "c", "c")))
        assertEquals(listOf("x"), folders.withFolder("Neuf", listOf("x", "x")).last().sources)
    }
}
