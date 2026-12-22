package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-61 to RS-63: what the local index says of a result reaches the merged result of the search. */
class IndexHitsMergeTest {
    private fun hex(i: Int) = "%040x".format(i)
    private fun hit(i: Int, sources: Int = 0, check: HitCheck = HitCheck(), group: String? = null) = SearchHit(
        title = "Sintel $i", size = 900L shl 20, link = "magnet:?xt=urn:btih:${hex(i)}", network = NetworkId.BITTORRENT,
        origin = "Index DHT local", id = Links.btih(hex(i)), sources = sources, check = check, groupKey = group,
    )

    @Test fun rs62VersionsWithOneKeyAreOneResult() {
        val m = Merger(SearchQuery("sintel"), 100)
        val key = hit(1).id!!.key
        m.add(hit(1, sources = 5, group = key))
        m.add(hit(2, sources = 9, group = key))
        m.add(hit(3)) // another content, alone
        val all = m.sorted()
        assertEquals(2, all.size)
        val grouped = all.single { it.links.size == 2 }
        assertEquals(setOf(hex(1), hex(2)), grouped.links.map { it.link.substringAfterLast(':') }.toSet())
    }

    @Test fun rs62AVersionReportedOnItsOwnJoinsItsGroup() {
        val key = hit(1).id!!.key
        // the site's report of version 2 first, then the index's group (head 1, version 2)
        val m = Merger(SearchQuery("sintel"), 100)
        m.add(hit(2, sources = 3).copy(origin = "Un site"))
        m.add(hit(1, sources = 5, group = key))
        m.add(hit(2, sources = 9, group = key))
        assertEquals(1, m.sorted().size)
        assertEquals(3, m.sorted().single().links.size)
        // and the other way round
        val n = Merger(SearchQuery("sintel"), 100)
        n.add(hit(1, sources = 5, group = key))
        n.add(hit(2, sources = 9, group = key))
        n.add(hit(2, sources = 3).copy(origin = "Un site"))
        assertEquals(1, n.sorted().size)
        assertEquals(3, n.sorted().single().links.size)
    }

    @Test fun rs61SuspectAndRs63DeadReachTheMergedResult() {
        val m = Merger(SearchQuery("sintel"), 100)
        m.add(hit(1, check = HitCheck(setOf(HitMark.SUSPECT), listOf("programme caché"))))
        m.add(hit(2, check = HitCheck(setOf(HitMark.DEAD), listOf("mort depuis"), listOf("vu la première fois"))))
        m.add(hit(3, sources = 1))
        val all = m.sorted()
        val suspect = all.single { HitMark.SUSPECT in it.check.marks }
        assertTrue("programme caché" in suspect.check.reasons)
        val dead = all.single { HitMark.DEAD in it.check.marks }
        assertEquals(listOf("vu la première fois"), dead.check.notes)
        // The living first, the dead below, the suspect last.
        assertEquals(listOf("Sintel 3", "Sintel 2", "Sintel 1"), all.map { it.title })
    }

    @Test fun rs63NotDeadWhenAnotherReportHasSources() {
        val m = Merger(SearchQuery("sintel"), 100)
        val key = hit(1).id!!.key
        m.add(hit(1, check = HitCheck(setOf(HitMark.DEAD), dead = "mort depuis"), group = key))
        m.add(hit(2, sources = 4, group = key))
        val one = m.sorted().single()
        assertTrue(HitMark.DEAD !in one.check.marks)
        assertEquals(null, one.check.dead)
    }
}
