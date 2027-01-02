package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SearchHistoryTest {
    private fun file() = File(Files.createTempDirectory("hist").toFile(), "historique.tsv")

    @Test fun newestFirstWithoutDuplicatesAndKeptOnDisk() {
        val f = file()
        val h = SearchHistory(f)
        h.add(PastSearch("one piece", at = 1))
        h.add(PastSearch("Dune", SearchKind.WORKS, at = 2))
        h.add(PastSearch("One  Piece ", emule = false, at = 3))
        assertEquals(listOf("One  Piece", "Dune"), h.items.value.map { it.text })
        assertEquals(false, h.items.value.first().emule)
        val again = SearchHistory(f)
        assertEquals(h.items.value, again.items.value)
    }

    @Test fun removeOneClearAllAndOff() {
        val f = file()
        val h = SearchHistory(f)
        h.add(PastSearch("a\tb\nc"))
        h.add(PastSearch("dune"))
        assertEquals("a b c", h.items.value[1].text)
        h.remove(h.items.value.first())
        assertEquals(listOf("a b c"), h.items.value.map { it.text })
        h.clear()
        assertTrue(h.items.value.isEmpty())
        assertTrue(SearchHistory(f).items.value.isEmpty())
        h.enabled = false
        h.add(PastSearch("secret"))
        assertTrue(h.items.value.isEmpty())
    }

    @Test fun suggestionsOfTheSameKindFirst() {
        val h = SearchHistory(null)
        h.add(PastSearch("dune part two"))
        h.add(PastSearch("dune", SearchKind.WORKS))
        h.add(PastSearch("the dune"))
        assertEquals(listOf("dune part two", "the dune", "dune"), h.suggest("dune", SearchKind.FILES).map { it.text })
        assertEquals("dune", h.suggest("du", SearchKind.WORKS).first().text)
        assertEquals(3, h.suggest("", SearchKind.FILES).size)
    }

    @Test fun rs143SearchesLeavingAreToldBeforeTheyAreGoneFromTheFile() {
        val f = file()
        val h = SearchHistory(f, max = 2)
        val told = mutableListOf<List<String>>()
        val stillThere = mutableListOf<Boolean>()
        // what the file and the list hold at the moment it is told: still the searches leaving (checked below:
        // a failure in here would be caught by the history)
        h.onForget = { gone ->
            told += gone.map { it.text }
            val texts = gone.map { it.text }
            stillThere += SearchHistory(f).items.value.map { it.text }.containsAll(texts) && h.items.value.map { it.text }.containsAll(texts)
        }
        h.add(PastSearch("Dune", SearchKind.WORKS, at = 1))
        h.add(PastSearch("Astérix", SearchKind.WORKS, at = 2))
        // asked again: not leaving
        h.add(PastSearch("Dune", SearchKind.WORKS, at = 3))
        assertTrue(told.isEmpty())
        // pushed out by a newer one, taken out, cleared
        h.add(PastSearch("Tintin", SearchKind.WORKS, at = 4))
        h.remove(PastSearch("Tintin", SearchKind.WORKS))
        h.clear()
        assertEquals(listOf(listOf("Astérix"), listOf("Tintin"), listOf("Dune")), told)
        assertEquals(listOf(true, true, true), stillThere)
        // a failure of the listener never keeps the user's choice from being done
        h.add(PastSearch("Lucky Luke", SearchKind.WORKS, at = 5))
        h.onForget = { error("base") }
        h.clear()
        assertTrue(SearchHistory(f).items.value.isEmpty())
    }
}
