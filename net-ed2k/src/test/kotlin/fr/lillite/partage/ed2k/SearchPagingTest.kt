package fr.lillite.partage.ed2k

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.PagedSearchSource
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

    @After fun tearDown() {
        engine?.close()
        fake?.close()
        root.deleteRecursively()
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
