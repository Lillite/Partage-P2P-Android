package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.index.ArchiveHarvest
import fr.lillite.partage.core.index.ArchiveState
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.nio.file.Files

/** RS-101: a fake Internet Archive on a real local HTTP server, harvested into a real index. */
class ArchiveFetchTest {
    private lateinit var server: HttpServer
    private lateinit var dir: File

    @Volatile private var code = 200
    private val times = mutableListOf<Long>()

    @Before fun start() {
        dir = Files.createTempDirectory("iaf").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/services/search/v1/scrape") { x ->
            synchronized(times) { times += System.nanoTime() }
            val second = x.requestURI.rawQuery.contains("cursor=")
            val items = if (second) """{"identifier":"b","btih":"${"2".repeat(40)}","title":"Concert"}""" else """{"identifier":"a","btih":"${"1".repeat(40)}","title":"Film libre"}"""
            val body = """{"items":[$items]${if (second) "" else ""","cursor":"suite""""}}""".toByteArray()
            x.sendResponseHeaders(code, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After fun stop() {
        server.stop(0)
        dir.deleteTree()
    }

    private fun local(url: String) = url.replace("https://archive.org", "http://127.0.0.1:${server.address.port}")

    private fun read(url: String) = ArchiveFetch.read(local(url)) { it.openConnection() as HttpURLConnection }

    @Test fun rs101TheHarvestEntersTheIndexUnderItsListAtOneCallASecond() {
        val index = DhtIndex(File(dir, "i.jsonl"), disk = SqliteTorrentStore.open(File(dir, "i.db")))
        val ia = ArchiveHarvest(::read, ArchiveState(File(dir, "s.json")))
        var added = 0
        for (page in ia.pages("feature_films")) added += index.importAll(page.torrents.asSequence(), origin = ArchiveHarvest.ORIGIN)
        assertEquals(2, added)
        assertEquals(listOf(ArchiveHarvest.ORIGIN), index.origins().map { it.name })
        val gap = (times[1] - times[0]) / 1_000_000
        assertTrue("écart mesuré $gap ms", gap >= ArchiveHarvest.GAP_MS - 5)
    }

    @Test fun rs101ASlowDownAnswerStopsTheHarvest() {
        code = 429
        val failure = runCatching { read("https://archive.org/services/search/v1/scrape?q=x") }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message.orEmpty().contains("429"))
    }
}
