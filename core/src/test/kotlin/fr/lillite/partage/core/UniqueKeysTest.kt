package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** PN-32: two rows never share a key, whatever the network sends. */
class UniqueKeysTest {
    @Test fun differentRowsKeepTheirOwnKey() {
        assertEquals(listOf("a", "b", "c"), uniqueKeys(listOf("a", "b", "c")) { it })
    }

    @Test fun theSameNicknameTwiceGivesTwoKeys() {
        val keys = uniqueKeys(listOf("eMule User", "Ana", "eMule User", "eMule User")) { "u$it" }
        assertEquals(4, keys.toSet().size)
        assertEquals("ueMule User", keys[0])
        assertEquals("uAna", keys[1])
    }

    @Test fun aNicknameThatLooksLikeANumberedKeyIsNotTakenTwice() {
        val keys = uniqueKeys(listOf("a\u00002", "a", "a", "a\u00002", "a")) { it }
        assertEquals(5, keys.toSet().size)
    }

    @Test fun manyEqualRowsStayFast() {
        val start = System.nanoTime()
        assertEquals(50_000, uniqueKeys(List(50_000) { "x" }) { it }.toSet().size)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
    }
}
