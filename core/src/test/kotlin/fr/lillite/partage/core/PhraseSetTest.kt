package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** JD-31: the private values found in one pass, as the case-insensitive pattern found them, or more. */
class PhraseSetTest {
    private fun hide(set: PhraseSet, text: String) = set.replace(text) { "#" }

    @Test fun findsEveryPhraseCaseIgnoredAsUnicode() {
        val set = PhraseSet(listOf("Été Indien", "film"))
        assertEquals("# et # puis #", hide(set, "ÉTÉ INDIEN et été indien puis FILM"))
    }

    @Test fun overlappingPhrasesLeaveNothingVisible() {
        val set = PhraseSet(listOf("Film 2", "2 suite", "abcd", "cdefgh"))
        // « Film 2 » and « 2 suite » overlap: one span, nothing of either left
        assertEquals("voir #", hide(set, "voir Film 2 suite"))
        assertEquals("x#y", hide(set, "xabcdefghy"))
        // touching but not overlapping: two spans
        assertEquals("##", hide(set, "abcdabcd"))
    }

    @Test fun wholeWordsOnlyWhenAsked() {
        val words = PhraseSet(listOf("abc"), wholeWords = true)
        assertEquals("abcdef # x-#", hide(words, "abcdef abc x-abc"))
        assertEquals("2abc abc² #.", hide(words, "2abc abc² abc."))
        assertEquals("#def", hide(PhraseSet(listOf("abc")), "abcdef"))
    }

    @Test fun phrasesAddedLaterAreFoundAndCounted() {
        val set = PhraseSet()
        assertEquals("rien ici", hide(set, "rien ici"))
        set.add("ici")
        set.add("ICI")
        assertEquals(1, set.size)
        assertEquals("rien #", hide(set, "rien ici"))
    }

    @Test fun searchesWhileAnotherThreadAdds() {
        val set = PhraseSet(listOf("début"))
        val adder = Thread { repeat(5_000) { set.add("valeur $it") } }.apply { start() }
        repeat(2_000) { assertEquals("# et texte", hide(set, "début et texte")) }
        adder.join()
        assertEquals("#", hide(set, "valeur 4999"))
    }

    @Test fun lettersBeyondTheFirst65536FoldToo() {
        // Deseret: U+10428 is the small form of U+10400, as a case-insensitive regex knows it
        val set = PhraseSet(listOf("ab\uD801\uDC28"))
        assertEquals("voir #", hide(set, "voir AB\uD801\uDC00"))
        assertEquals("#", hide(set, "ab\uD801\uDC28"))
        // a phrase never starts on the second half of a pair
        val lone = PhraseSet(listOf("\uDC28x"))
        assertEquals("\uD801\uDC28x", hide(lone, "\uD801\uDC28x"))
    }

    @Test fun signsThatFoldLikeLettersAreFound() {
        // the Kelvin sign and the long s fold to « k » and « s », as Unicode case folding does
        val set = PhraseSet(listOf("kass"))
        assertEquals("#", hide(set, "\u212Aa\u017Fs"))
    }
}
