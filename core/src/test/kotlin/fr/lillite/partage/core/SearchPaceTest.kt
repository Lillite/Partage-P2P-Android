package fr.lillite.partage.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** PF-C16: the search orders its results only when they changed, at a pace that follows the cost. */
class SearchPaceTest {
    private fun h(n: Int) = "%040x".format(n)
    private fun hit(origin: String, title: String, n: Int, size: Long = 1000) =
        SearchHit(title, size, "magnet:?xt=urn:btih:${h(n)}", NetworkId.BITTORRENT, origin, ContentId.BtInfoHash(h(n)), 10)

    @Test fun thePaceStaysTheSameWhileOrderingIsCheap() {
        assertEquals(300, UnifiedSearch.publishPace(300, 0))
        assertEquals(300, UnifiedSearch.publishPace(300, 60))
    }

    @Test fun thePaceFollowsTheCostOfOrderingUpToItsLimit() {
        assertEquals(400, UnifiedSearch.publishPace(300, 80))
        assertEquals(1_000, UnifiedSearch.publishPace(300, 200))
        assertEquals(UnifiedSearch.MAX_PACE_MILLIS, UnifiedSearch.publishPace(300, 5_000))
    }

    @Test fun theListIsOrderedAgainOnlyAfterAChange() {
        val m = Merger(SearchQuery("voyage"), 100)
        m.add(hit("A", "Le voyage 1080p", 1))
        m.add(hit("B", "Le voyage 720p", 2))
        val first = m.sorted()
        // nothing new: the same list, not a new ordering of the same results
        assertSame(first, m.sorted())
        // the same report again changes nothing either
        m.add(hit("A", "Le voyage 1080p", 1))
        assertSame(first, m.sorted())
        // a new report of a known file, and a new file: a new list with them
        m.add(hit("C", "Le voyage 1080p", 1))
        val second = m.sorted()
        assertNotSame(first, second)
        assertEquals(listOf("A", "C"), second.first { it.key == first.first { f -> f.title == "Le voyage 1080p" }.key }.origins.sorted())
        m.add(hit("A", "Le voyage 2160p", 3))
        assertEquals(3, m.sorted().size)
    }

    @Test fun aVersionJoiningItsGroupOrdersTheListAgain() {
        val m = Merger(SearchQuery("voyage"), 100)
        m.add(hit("A", "Le voyage 1080p", 1))
        m.add(hit("A", "Le voyage 720p", 2))
        val before = m.sorted()
        assertEquals(2, before.size)
        // RS-62: the index names one content for both hashes: they become one result
        m.add(hit("I", "Le voyage 1080p", 1).copy(groupKey = "oeuvre:voyage"))
        m.add(hit("I", "Le voyage 720p", 2).copy(groupKey = "oeuvre:voyage"))
        val after = m.sorted()
        assertNotSame(before, after)
        assertEquals(1, after.size)
    }

    @Test fun snapshotsOfASourceStateAloneReuseTheOrderedList() = runBlocking {
        // every title of a work is asked in turn: each step sends a snapshot for the source's state
        val source = object : SearchSource {
            override val name = "A"
            override val network = NetworkId.BITTORRENT
            override val liveEveryMillis: Long? = null
            override fun search(query: SearchQuery): Flow<SearchHit> = flow {
                if (query.text == "Le voyage") emit(hit("A", "Le voyage 1080p", 1))
            }
        }
        val q = SearchQuery("Le voyage", variants = listOf("Le voyage de Chihiro", "Spirited Away", "Sen to Chihiro"))
        val snaps = UnifiedSearch(listOf(source)).run(q).toList()
        val withHit = snaps.filter { it.hits.isNotEmpty() }
        assertTrue("${snaps.size} instantanés", withHit.size >= 2)
        // the other titles brought nothing: their snapshots carry the very same list
        withHit.zipWithNext().forEach { (a, b) -> assertSame(a.hits, b.hits) }
        assertEquals(listOf("Le voyage 1080p"), snaps.last().hits.map { it.title })
    }

    @Test fun aListReusedKeepsTheCostOfTheLastOrdering() {
        val m = Merger(SearchQuery("voyage"), 20_000)
        repeat(3_000) { m.add(hit("S$it", "Le voyage $it 1080p", it)) }
        m.sorted()
        assertEquals(1, m.orderings)
        val cost = m.orderingMillis
        // a snapshot for a source's state alone: the list reused, the pace still follows the real cost
        m.sorted()
        m.sorted()
        assertEquals(1, m.orderings)
        assertEquals(cost, m.orderingMillis)
        assertEquals(UnifiedSearch.publishPace(300, cost), UnifiedSearch.publishPace(300, m.orderingMillis))
        m.add(hit("Z", "Le voyage neuf", 99_999))
        m.sorted()
        assertEquals(2, m.orderings)
    }
}
