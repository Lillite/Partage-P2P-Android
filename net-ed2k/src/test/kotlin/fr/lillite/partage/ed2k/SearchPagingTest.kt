package fr.lillite.partage.ed2k

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.PagedSearchSource
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files

/**
 * The connected server's « more results » (OP_QUERY_MORE_RESULT): page after page as long as the
 * server has more, and back to the right place when another search took the server in between.
 */
class SearchPagingTest {
    private val root: File = Files.createTempDirectory("pages").toFile()
    private var engine: Ed2kEngine? = null
    private var fake: FakeEd2kServer? = null
    private val fakes = ArrayList<FakeEd2kServer>()

    @After fun tearDown() {
        engine?.close()
        fake?.close()
        fakes.forEach { it.close() }
        root.deleteTree()
    }

    @Test fun serverPagesUntilTheServerHasNoMore() = runBlocking {
        val srv = FakeEd2kServer("S", searchPages = 7, searchPageSize = 25).also { fake = it }
        val list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Serveur S", "127.0.0.1", srv.port, priority = ServerPriority.HIGH))
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 0, udpSources = false) },
        )
        engine = e
        e.start()
        val source = e.serverSearch as PagedSearchSource

        val got = ArrayList<SearchHit>()
        val pager = source.pager(SearchQuery("film"))
        // more than eMule's old 5 automatic pages
        repeat(6) { assertTrue("page ${it + 1}", pager.next { h -> got += h }) }
        assertEquals(150, got.size)
        assertEquals(1, srv.searches.get())
        assertEquals(5, srv.moreRequests.get())

        // another search takes the server: ours starts again and skips back to page 7
        val other = source.pager(SearchQuery("autre"))
        other.next { }
        assertFalse(pager.next { h -> got += h })
        assertEquals(175, got.size)
        assertEquals(175, got.map { it.link }.toSet().size)
        assertEquals(3, srv.searches.get())
        assertEquals(5 + 5 + 1, srv.moreRequests.get())
    }

    /** RS-185: a server that stays silent is said so, and the same page is asked again, none is skipped. */
    @Test fun aSilentServerIsAskedTheSamePageAgain() = runBlocking {
        val (e, servers) = twoServers(allServers = false)
        val got = ArrayList<SearchHit>()
        val pager = (e.serverSearch as PagedSearchSource).pager(SearchQuery("film"))
        assertTrue(pager.next { got += it })
        servers.forEach { it.mute = true }
        assertTrue("le silence se dit", runCatching { pager.next { got += it } }.isFailure)
        servers.forEach { it.mute = false }
        assertFalse(pager.next { got += it })
        assertEquals(50, got.map { it.link }.toSet().size)
        assertEquals(50, got.size)
    }

    private fun twoServers(allServers: Boolean, sameFiles: Boolean = false): Pair<Ed2kEngine, List<FakeEd2kServer>> {
        val a = FakeEd2kServer("A", searchPages = 2, searchPageSize = 25)
        val b = FakeEd2kServer("B", searchPages = 2, searchPageSize = 25, fileBase = if (sameFiles) 0 else 1_000)
        fakes += a
        fakes += b
        val list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Serveur A", "127.0.0.1", a.port, priority = ServerPriority.HIGH))
        list.add(ServerEntry("Serveur B", "127.0.0.1", b.port, priority = ServerPriority.HIGH))
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 1, udpSources = false, globalSearch = false) },
            kadConfig = { KadConfig(harvest = HarvestConfig(kad = false, servers = false), search = SearchTuning(allServers = allServers)) },
        )
        engine = e
        e.start()
        val until = System.currentTimeMillis() + 30_000
        while (e.state.value.secondary.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(100)
        assertTrue("serveur secondaire connecté", e.state.value.secondary.isNotEmpty())
        return e to listOf(a, b)
    }

    /** RS-1: the secondary server is searched too, with its own « Plus » pages, its files added to the primary's. */
    @Test fun everyConnectedServerIsSearchedWithItsOwnPages() = runBlocking {
        val (e, servers) = twoServers(allServers = true)
        val got = ArrayList<SearchHit>()
        val pager = (e.serverSearch as PagedSearchSource).pager(SearchQuery("film"))
        assertTrue(pager.next { h -> got += h })
        // page 1 of both servers: 25 files each, none twice
        assertEquals(50, got.map { it.link }.toSet().size)
        assertEquals(listOf(1, 1), servers.map { it.searches.get() })
        // page 2: each server's « Plus » (the secondary one 10 s after its first search at least)
        assertFalse(pager.next { h -> got += h })
        assertEquals(100, got.map { it.link }.toSet().size)
        assertEquals(listOf(1, 1), servers.map { it.moreRequests.get() })
        assertEquals(50L, e.searchGains.secondaryServers.get())
    }

    /** RS-147: the same files on both servers: each file once as new, told again with the second server. */
    @Test fun aFileOfBothServersNamesBoth() = runBlocking {
        val (e, servers) = twoServers(allServers = true, sameFiles = true)
        val got = ArrayList<SearchHit>()
        (e.serverSearch as PagedSearchSource).pager(SearchQuery("film")).next { h -> got += h }
        val ids = servers.map { "127.0.0.1:${it.port}" }.toSet()
        val byLink = got.groupBy { it.link }.mapValues { (_, hs) -> hs.flatMap { it.via }.toSet() }
        assertEquals(25, byLink.size)
        assertTrue(byLink.values.all { it == ids })
        // each (file, server) told once
        assertEquals(50, got.size)
        assertEquals(0L, e.searchGains.secondaryServers.get())
    }

    /** RS-1 off (the search of before): the primary server alone. */
    @Test fun withoutAllServersOnlyThePrimaryOneIsSearched() = runBlocking {
        val (e, servers) = twoServers(allServers = false)
        val got = ArrayList<SearchHit>()
        (e.serverSearch as PagedSearchSource).pager(SearchQuery("film")).next { h -> got += h }
        assertEquals(25, got.size)
        assertEquals(1, servers.sumOf { it.searches.get() })
    }

    /** Kad's next page: the start position goes in the request, with the expression flag on top. */
    @Test fun kadStartPositionIsSent() {
        fun bytes(start: Int, expr: org.dkf.jed2k.protocol.Serializable?): ByteArray {
            val r = org.dkf.jed2k.protocol.kad.Kad2SearchKeysReq()
            r.target = org.dkf.jed2k.protocol.kad.KadId(org.dkf.jed2k.protocol.Hash.random(false))
            r.startPos = org.dkf.jed2k.protocol.UInt16(start)
            r.setExpression(expr)
            val b = java.nio.ByteBuffer.allocate(r.bytesCount()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            r.put(b)
            return b.array()
        }
        fun pos(a: ByteArray) = (a[16].toInt() and 0xFF) or ((a[17].toInt() and 0xFF) shl 8)
        assertEquals(300, pos(bytes(300, null)))
        val expr = Ed2kEngine.kadQuery(SearchQuery("film vacances"))!!.expression
        assertEquals(0x8000 or 600, pos(bytes(600, expr)))
    }
}
