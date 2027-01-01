package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.index.ListUpdates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.nio.file.Files

/** RS-103: an unchanged list is not read again (ETag, date); a new edition is. On a real local HTTP server. */
class ListDownloadTest {
    private lateinit var server: HttpServer
    private lateinit var dir: File

    @Volatile private var etag: String? = "\"v1\""

    @Volatile private var modified = "Wed, 30 Dec 2026 10:00:00 GMT"

    @Volatile private var body = "infohash;name\n"

    private var reads = 0

    private fun count(input: java.io.InputStream): Int {
        reads++
        return input.readBytes().size
    }

    /** The server's answer: unchanged when its ETag (or, without one, its date) is the one asked. */
    private fun unchanged(inm: String?, ims: String?) = if (etag != null) inm == etag else ims == modified

    private val asked = mutableListOf<Pair<String?, String?>>()

    @Before fun start() {
        dir = Files.createTempDirectory("listes").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/liste.csv") { x ->
            val inm = x.requestHeaders.getFirst("If-None-Match")
            val ims = x.requestHeaders.getFirst("If-Modified-Since")
            synchronized(asked) { asked += inm to ims }
            etag?.let { x.responseHeaders.add("ETag", it) }
            x.responseHeaders.add("Last-Modified", modified)
            if (unchanged(inm, ims)) {
                x.sendResponseHeaders(HttpURLConnection.HTTP_NOT_MODIFIED, -1)
            } else {
                val b = body.toByteArray()
                x.sendResponseHeaders(HttpURLConnection.HTTP_OK, b.size.toLong())
                x.responseBody.use { it.write(b) }
            }
            x.close()
        }
        server.start()
    }

    @After fun stop() {
        server.stop(0)
        dir.deleteTree()
    }

    private val url get() = "http://127.0.0.1:${server.address.port}/liste.csv"

    @Test fun rs103AnUnchangedListIsNotReadAgain() {
        val updates = ListUpdates(File(dir, "m.json"))
        val d = ListDownload(updates) { it.openConnection() as HttpURLConnection }
        val first = d.fetch(url, "liste", onlyIfChanged = true, now = 1_000) { input, key ->
            assertTrue(key != null)
            count(input)
        }
        assertEquals(body.length, first.value)
        assertEquals("\"v1\"", first.edition!!.etag)
        updates.put(url, first.edition!!)
        val again = d.fetch(url, "liste", onlyIfChanged = true, now = 2_000) { input, _ -> count(input) }
        assertTrue("inchangée", again.unchanged)
        assertEquals("rien relu, donc rien écrit", 1, reads)
        assertEquals("\"v1\"" to null as String?, asked.last().first to null)
        assertEquals(2_000L, updates.get(url)!!.checked)
        assertEquals("date du dernier import gardée", 1_000L, updates.get(url)!!.imported)
        // a new edition is read again
        etag = "\"v2\""
        body = "infohash;name\n" + "a".repeat(40) + ";Nouveau\n"
        val changed = d.fetch(url, "liste", onlyIfChanged = true, now = 3_000) { input, _ -> count(input) }
        assertFalse(changed.unchanged)
        assertEquals(2, reads)
    }

    @Test fun rs103ByDateWhenTheServerGivesNoEtagAndAlwaysReadWhenAsked() {
        etag = null
        val updates = ListUpdates(File(dir, "m.json"))
        val d = ListDownload(updates) { it.openConnection() as HttpURLConnection }
        val first = d.fetch(url, "liste", onlyIfChanged = true) { input, _ -> count(input) }
        updates.put(url, first.edition!!)
        assertTrue(d.fetch(url, "liste", onlyIfChanged = true) { input, _ -> count(input) }.unchanged)
        assertTrue("demandé par la date", asked.last().second != null)
        assertEquals(1, reads)
        val manual = d.fetch(url, "liste", onlyIfChanged = false) { input, _ -> count(input) }
        assertFalse("import demandé à la main : toujours relu", manual.unchanged)
        assertNull(asked.last().first)
        assertNull(asked.last().second)
        assertEquals(2, reads)
    }

    @Test fun rs103AServerIgnoringTheQuestionButServingTheSameEditionIsNotReadAgain() {
        val updates = ListUpdates(File(dir, "m.json"))
        updates.put(url, ListUpdates.Mark(etag = "\"v1\"", imported = 5, checked = 5))
        // the server answers 200 whatever is asked (a CDN), with the same ETag
        etag = "\"v1\""
        val d = ListDownload(updates) { u -> (u.openConnection() as HttpURLConnection).also { it.setRequestProperty("X-Ignore", "1") } }
        server.removeContext("/liste.csv")
        server.createContext("/liste.csv") { x ->
            x.responseHeaders.add("ETag", "\"v1\"")
            val b = body.toByteArray()
            x.sendResponseHeaders(HttpURLConnection.HTTP_OK, b.size.toLong())
            x.responseBody.use { it.write(b) }
            x.close()
        }
        assertTrue(d.fetch(url, "liste", onlyIfChanged = true, now = 9) { input, _ -> count(input) }.unchanged)
        assertEquals(0, reads)
        assertEquals(9L, updates.get(url)!!.checked)
    }

    @Test fun rs103AnUpdateNeverImportedWholeReadsTheList() {
        val updates = ListUpdates(File(dir, "m.json"))
        // looked at, but never imported whole (stopped for space): read again, from its resume line
        updates.put(url, ListUpdates.Mark(etag = "\"v1\"", imported = 0, checked = 5))
        val d = ListDownload(updates) { it.openConnection() as HttpURLConnection }
        assertFalse(d.fetch(url, "liste", onlyIfChanged = true) { input, _ -> count(input) }.unchanged)
        assertEquals(1, reads)
    }
}
