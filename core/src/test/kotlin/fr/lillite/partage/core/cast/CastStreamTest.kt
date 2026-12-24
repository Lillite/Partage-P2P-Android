package fr.lillite.partage.core.cast

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** LG-14: the stream for a TV answers that TV only, behind its token, and ends with the session. */
class CastStreamTest {
    private val lo: InetAddress = InetAddress.getByName("127.0.0.1")

    private fun get(url: String, range: String? = null): Triple<Int, Map<String, String>, ByteArray> {
        val c = java.net.URI(url).toURL().openConnection() as HttpURLConnection
        range?.let { c.setRequestProperty("Range", it) }
        val code = c.responseCode
        val h = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.first() }
        val body = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return Triple(code, h, body)
    }

    @Test
    fun aFileOnDiskWithRangesAndTheHeadersTvsNeed() {
        val f = kotlin.io.path.createTempFile("film", ".mkv").toFile()
        f.writeBytes(ByteArray(10_000) { (it % 251).toByte() })
        CastStream(lo, lo, lanOnly = false).use { s ->
            val url = s.add("f1", "Mon film.mkv", CastStream.Item.OnDisk(f, "video/x-matroska"))
            assertTrue(url, url.endsWith("/f1/Mon%20film.mkv"))
            val (code, h, body) = get(url, "bytes=100-199")
            assertEquals(206, code)
            assertEquals("bytes 100-199/10000", h["content-range"])
            assertEquals(100, body.size)
            assertEquals((100 % 251).toByte(), body[0])
            assertEquals("*", h["access-control-allow-origin"])
            assertEquals("Streaming", h["transfermode.dlna.org"])
            assertEquals(10_000, get(url).third.size)
            assertEquals(416, get(url, "bytes=20000-").first)
        }
        f.delete()
    }

    @Test
    fun aSubtitleAsTextAndAStillDownloadingFileRelayedFromTheLoopbackStream() {
        val upstream = HttpServer.create(InetSocketAddress(lo, 0), 0)
        upstream.createContext("/jeton/abc/0/film.mkv") { x ->
            val r = x.requestHeaders.getFirst("Range")
            x.responseHeaders.add("Content-Range", "bytes 5-9/50")
            val b = "56789".toByteArray()
            x.sendResponseHeaders(if (r == "bytes=5-9") 206 else 500, b.size.toLong())
            x.responseBody.use { it.write(b) }
        }
        upstream.start()
        try {
            CastStream(lo, lo, lanOnly = false).use { s ->
                val sub = s.add("st", "film.vtt", CastStream.Item.Text("WEBVTT\n\n", "text/vtt; charset=utf-8"))
                assertEquals("WEBVTT\n\n", get(sub).third.decodeToString())
                val rel = s.add("f", "film.mkv", CastStream.Item.Relayed("http://127.0.0.1:${upstream.address.port}/jeton/abc/0/film.mkv", "video/x-matroska"))
                val (code, h, body) = get(rel, "bytes=5-9")
                assertEquals(206, code)
                assertEquals("bytes 5-9/50", h["content-range"])
                assertEquals("56789", body.decodeToString())
                assertTrue(runCatching { s.add("x", "x", CastStream.Item.Relayed("http://192.168.1.5/x", "video/mp4")) }.isFailure)
            }
        } finally {
            upstream.stop(0)
        }
    }

    @Test
    fun aWrongTokenOrAnotherAddressGetsNothingAndCloseEndsIt() {
        CastStream(lo, lo, lanOnly = false).use { s ->
            val url = s.add("st", "a.srt", CastStream.Item.Text("1\n", "text/plain"))
            assertEquals(404, get(url.replace(Regex("/[0-9a-f]{32}/"), "/" + "0".repeat(32) + "/")).first)
            // another device of the network (here 127.0.0.2) is cut before any byte is read
            Socket().use { c ->
                // Linux answers on all of 127/8; elsewhere (macOS) the check is skipped, not failed
                org.junit.Assume.assumeTrue(runCatching { c.bind(InetSocketAddress(InetAddress.getByName("127.0.0.2"), 0)) }.isSuccess)
                c.connect(InetSocketAddress(lo, s.port))
                c.getOutputStream().write("GET ${java.net.URI(url).path} HTTP/1.1\r\n\r\n".toByteArray())
                assertEquals(-1, c.getInputStream().read())
            }
            assertEquals(1, s.refused)
            s.close()
            assertTrue(runCatching { get(url) }.isFailure)
        }
    }

    @Test
    fun aFileOpenedAtAnOffsetLikeAContentUri() {
        val data = ByteArray(5_000) { (it % 97).toByte() }
        val opened = ArrayList<Long>()
        CastStream(lo, lo, lanOnly = false).use { s ->
            val url = s.add("c", "doc.mp4", CastStream.Item.Seekable(data.size.toLong(), "video/mp4") { off -> data.inputStream(off.toInt(), data.size - off.toInt()).also { opened += off } })
            val (code, h, body) = get(url, "bytes=4000-")
            assertEquals(206, code)
            assertEquals("bytes 4000-4999/5000", h["content-range"])
            assertEquals(1_000, body.size)
            assertEquals((4000 % 97).toByte(), body[0])
            assertEquals(listOf(4000L), opened)
        }
    }

    @Test
    fun theAppsConstructorRefusesATvOutsideTheLocalNetwork() {
        assertTrue(runCatching { CastStream(lo, InetAddress.getByName("8.8.8.8")) }.isFailure)
        assertTrue(runCatching { CastStream(lo, lo) }.isFailure)
    }
}
