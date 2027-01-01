package fr.lillite.partage.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-147 (the servers of a result of the eMule search) and RS-144 (a wider eMule search, what exists). */
class SearchServersTest {
    private val md4 = "0123456789abcdef0123456789abcdef"

    private fun source(name: String, network: NetworkId = NetworkId.ED2K, block: suspend (SearchQuery) -> List<SearchHit>) =
        object : SearchSource {
            val asked = mutableListOf<String>()
            override val name = name
            override val network = network
            override val maxTitles = SearchSource.CAREFUL_TITLES
            override fun search(query: SearchQuery): Flow<SearchHit> = flow {
                asked += query.text
                block(query).forEach { emit(it) }
            }
        }

    private fun hit(origin: String, vararg via: String, network: NetworkId = NetworkId.ED2K) = SearchHit(
        "voyage.mkv", 700, "ed2k://|file|voyage.mkv|700|$md4|/", network, origin, ContentId.Ed2kHash(md4), 3, via = via.toList(),
    )

    @Test fun rs147TheSameFileFromTwoServersIsOneResultThatNamesBoth() = runTest {
        val answers = listOf(hit("Serveur eD2k", "1.2.3.4:4661"), hit("Serveur eD2k", "5.6.7.8:4242"), hit("Serveur eD2k", "1.2.3.4:4661"))
        val last = UnifiedSearch(listOf(source("Serveur eD2k") { answers })).run(SearchQuery("voyage")).last()
        val one = last.hits.single()
        assertEquals(1, one.links.size)
        assertEquals(listOf("1.2.3.4:4661", "5.6.7.8:4242"), one.links.single().via)
        // one result counted for the source, not one per server
        assertEquals(1, (last.sources.getValue("Serveur eD2k") as SourceState.Done).hits)
    }

    @Test fun rs147TheServersOfAResultAreBounded() = runTest {
        val many = (0 until LIVE_FEED_MAX_VIA + 5).map { hit("Serveur eD2k", "10.0.0.$it:4661") }
        val last = UnifiedSearch(listOf(source("Serveur eD2k") { many })).run(SearchQuery("voyage")).last()
        assertEquals(LIVE_FEED_MAX_VIA, last.hits.single().links.single().via.size)
    }

    @Test fun rs144TheEmuleResultsOfEverySourceAreOneResultByTheirHash() = runTest {
        val last = UnifiedSearch(listOf(
            source("Index eMule local", NetworkId.KAD) { listOf(hit("Index eMule local", network = NetworkId.KAD)) },
            source("Serveur eD2k") { listOf(hit("Serveur eD2k", "1.2.3.4:4661")) },
            source("Kad", NetworkId.KAD) { listOf(hit("Kad", network = NetworkId.KAD)) },
        )).run(SearchQuery("voyage")).last()
        val one = last.hits.single()
        assertEquals(setOf("Index eMule local", "Serveur eD2k", "Kad"), one.origins)
    }

    @Test fun rs144TheOtherTitlesOfAWorkReachTheEmuleSourcesWithinTheirBudget() = runTest {
        val server = source("Serveur eD2k") { q ->
            val md4 = "%032x".format(q.text.hashCode())
            listOf(hit("Serveur eD2k", "1.2.3.4:4661").copy(title = q.text + ".mkv", link = "ed2k://|file|${q.text}|700|$md4|/", id = ContentId.Ed2kHash(md4)))
        }
        UnifiedSearch(listOf(server)).run(SearchQuery("le voyage", variants = listOf("the journey", "el viaje", "die reise", "il viaggio"))).last()
        // the main title, then the other titles, within the careful budget of the eD2k sources
        assertEquals(listOf("le voyage", "the journey", "el viaje"), server.asked)
        assertTrue(server.asked.size <= SearchSource.CAREFUL_TITLES)
    }
}
