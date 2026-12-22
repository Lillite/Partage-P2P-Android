package fr.lillite.partage.ui

import fr.lillite.partage.core.HitCheck
import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.search.ResultSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CF-37 and CF-38 as the screen applies them: owned results hidden on demand, then the chosen order. */
class HitListTest {
    private fun hit(title: String, size: Long, sources: Int, vararg marks: HitMark) =
        MergedHit(title, title, size, emptyList(), setOf(NetworkId.BITTORRENT), emptySet(), sources, 0, 0.0, HitCheck(marks.toSet()))

    private val hits = listOf(
        hit("b", 30, 5),
        hit("a", 10, 50, HitMark.DOWNLOADED),
        hit("c", 20, 9, HitMark.DELETED),
        hit("d", 40, 1, HitMark.SHARED),
        hit("e", 50, 2, HitMark.DOWNLOADING),
        hit("f", 60, 3, HitMark.FAKE),
    )

    @Test fun hidesEverythingAlreadyHereOnlyWhenAsked() {
        assertEquals(listOf("b", "f"), shownHits(hits, ResultSort.RELEVANCE, hideOwned = true).map { it.title })
        assertEquals(hits.map { it.title }, shownHits(hits, ResultSort.RELEVANCE, hideOwned = false).map { it.title })
    }

    @Test fun ordersWhatIsLeft() {
        assertEquals(listOf("f", "b"), shownHits(hits, ResultSort.SIZE_DESC, hideOwned = true).map { it.title })
        assertEquals(listOf("a", "c", "b", "f", "e", "d"), shownHits(hits, ResultSort.SOURCES, hideOwned = false).map { it.title })
    }

    @Test fun offTheMainThreadTheListIsTheSame() {
        // PF-C13: worked out off the main thread, the list is exactly the one shown before.
        val keeps: (MergedHit) -> Boolean = { it.size >= 20 }
        for (sort in ResultSort.entries) {
            for (hide in listOf(false, true)) {
                assertEquals(shownHits(hits, sort, hide), showHits(hits, null, sort, hide, names = true))
                assertEquals(shownHits(hits.filter(keeps), sort, hide), showHits(hits, keeps, sort, hide, names = false))
            }
        }
    }

    @Test fun theScreenWorksTheListOutOffTheMainThread() {
        val src = java.io.File("src/main/kotlin/fr/lillite/partage/ui/HitList.kt").readText()
        val body = src.substringAfter("fun rememberShownHits(")
        assertTrue("le tri et les filtres doivent quitter le fil principal", "Dispatchers.Default" in body)
        val screen = java.io.File("src/main/kotlin/fr/lillite/partage/ui/SearchScreen.kt").readText()
        assertTrue("rememberShownHits(" in screen && "shownHits(filtered" !in screen)
        // Suggestions de l'historique : calculées hors du fil principal à chaque lettre.
        val sugg = screen.substringAfter("val suggestions").substringBefore("val focus")
        assertTrue("produceState" in sugg && "Dispatchers.Default" in sugg)
    }
}
