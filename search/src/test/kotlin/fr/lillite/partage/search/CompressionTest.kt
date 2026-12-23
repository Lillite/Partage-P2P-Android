package fr.lillite.partage.search

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** PF-F4: Brotli and gzip asked for and decoded; a range of a file is never asked compressed. */
class CompressionTest {
    @Test fun brotliAnswersAreDecoded() {
        MockWebServer().use { server ->
            // « bonjour brotli » in one uncompressed Brotli block (checked with org.brotli:dec)
            val br = Buffer().write("d00010626f6e6a6f75722062726f746c6903".decodeHex())
            server.enqueue(MockResponse.Builder().body(br).addHeader("Content-Encoding", "br").build())
            server.enqueue(MockResponse.Builder().body("fichier").build())
            server.start()
            val text = Http.client.newCall(Request.Builder().url(server.url("/a")).build()).execute().use { it.body.string() }
            assertEquals("bonjour brotli", text)
            assertEquals("br,gzip", server.takeRequest().headers["Accept-Encoding"])
            Http.client.newCall(Request.Builder().url(server.url("/f")).header("Range", "bytes=10-").build()).execute().close()
            // OkHttp's own bridge leaves a ranged request uncompressed too
            assertNull(server.takeRequest().headers["Accept-Encoding"])
        }
    }
}
