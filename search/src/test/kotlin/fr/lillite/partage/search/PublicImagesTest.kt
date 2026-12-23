package fr.lillite.partage.search

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** PF-F1: posters kept on disk as long as the site allows; PF-F2: nothing private is ever kept. */
class PublicImagesTest {
    private fun fetch(url: String, vararg headers: Pair<String, String>): String =
        PublicImages.client.newCall(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build())
            .execute().use { it.body.string() }

    @Test fun onlyThePicturesClientHasACache() {
        assertNull(Http.client.cache)
    }

    @Test fun aPublicPictureIsFetchedOnceAPrivateOneEveryTime() {
        PublicImages.install(Files.createTempDirectory("images").toFile())
        assertTrue(PublicImages.client.cache != null)
        MockWebServer().use { server ->
            repeat(6) { server.enqueue(MockResponse.Builder().body("img").addHeader("Cache-Control", "public, max-age=3600").build()) }
            server.start()
            assertEquals("img", fetch(server.url("/affiche.jpg").toString()))
            assertEquals("img", fetch(server.url("/affiche.jpg").toString()))
            assertEquals(1, server.requestCount)
            // a key in the address, credentials: asked again every time, never written to disk
            fetch(server.url("/a.jpg?api_key=secret").toString())
            fetch(server.url("/a.jpg?api_key=secret").toString())
            fetch(server.url("/b.jpg").toString(), "Authorization" to "Bearer x")
            fetch(server.url("/b.jpg").toString(), "Authorization" to "Bearer x")
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun whatMayBeKept() {
        fun r(url: String) = Request.Builder().url(url).build()
        assertTrue(PublicImages.mayKeep(r("https://image.example.org/p/w500/a.jpg")))
        assertFalse(PublicImages.mayKeep(r("https://image.example.org/a.jpg?key=1")))
        assertFalse(PublicImages.mayKeep(r("http://site.i2p/a.jpg")))
        assertFalse(PublicImages.mayKeep(Request.Builder().url("https://a.example.org/a.jpg").header("Cookie", "x=1").build()))
    }
}
