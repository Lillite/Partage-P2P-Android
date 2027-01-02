package fr.lillite.partage.search

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.ExtendablePager
import fr.lillite.partage.core.NumberedPager
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** RS-185, RS-186: the pages of the sites, resumed by « Chercher encore plus ». */
class EncorePlusTest {
    private fun hit(i: Int) = SearchHit(title = "t$i", size = 1L, link = "https://example.org/$i", network = NetworkId.BITTORRENT, origin = "Site")

    @Test
    fun theAppPageLimitIsLiftedOnlyWhenAllowed() = runBlocking {
        val open = NumberedPager(2, extendable = true) { p -> listOf(hit(p)) }
        assertFalse((open as ExtendablePager).canExtend)
        assertTrue(open.next { })
        assertFalse(open.next { })
        assertTrue(open.extend())
        assertTrue(open.next { })
        // a limit that is a rule of the site stays
        val ruled = NumberedPager(1) { p -> listOf(hit(p)) }
        assertFalse(ruled.next { })
        assertFalse(ruled.extend())
        // the site itself had nothing more: nothing to lift
        val over = NumberedPager(2, extendable = true) { p -> if (p == 0) listOf(hit(0)) else emptyList() }
        over.next { }
        over.next { }
        assertFalse(over.extend())
    }

    /** A page of a site that fails is the one asked again; the page past the last one ends the list. */
    @Test
    fun aFailedSitePageIsAskedAgain() = runBlocking {
        val asked = java.util.Collections.synchronizedList(ArrayList<Int>())
        var broken = true
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val p = ex.requestURI.query.substringAfter("p=").toInt()
            asked += p
            val (code, body) = when {
                p == 2 && broken -> 500 to "panne"
                p > 3 -> 404 to "fin"
                else -> 200 to "<a href=\"magnet:?xt=urn:btih:${"%040d".format(p)}&dn=Film$p\">m</a>"
            }
            ex.sendResponseHeaders(code, body.length.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            val pager = MagnetPageSource("Site", "http://127.0.0.1:${server.address.port}/?q={q}&p={p}").pager(SearchQuery("film"))
            val got = ArrayList<String>()
            assertTrue(pager.next { got += it.title })
            assertTrue("la panne se dit", runCatching { pager.next { got += it.title } }.isFailure)
            broken = false
            assertTrue(pager.next { got += it.title })
            assertTrue(pager.next { got += it.title })
            assertFalse(pager.next { got += it.title })
            assertEquals(listOf("Film1", "Film2", "Film3"), got)
            assertEquals(listOf(1, 2, 2, 3, 4), asked.toList())
        } finally {
            server.stop(0)
        }
    }
}
