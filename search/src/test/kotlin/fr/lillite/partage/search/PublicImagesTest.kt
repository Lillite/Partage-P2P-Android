package fr.lillite.partage.search

import fr.lillite.partage.core.files.deleteTree
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** PF-F1: posters kept on disk as long as the site allows; PF-F2: nothing private is ever kept. */
class PublicImagesTest {
    private lateinit var dir: File

    @Before fun install() {
        dir = Files.createTempDirectory("images").toFile()
        PublicImages.install(dir)
    }

    @After fun back() {
        PublicImages.reset()
        dir.deleteTree()
    }

    private fun fetch(url: String, vararg headers: Pair<String, String>): String =
        PublicImages.client.newCall(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build())
            .execute().use { it.body.string() }

    private fun image() = MockResponse.Builder().body("img").addHeader("Cache-Control", "public, max-age=3600").build()

    @Test fun onlyThePicturesClientHasACache() {
        assertNull(Http.client.cache)
        assertTrue(PublicImages.client.cache != null)
    }

    @Test fun aPublicPictureIsFetchedOnceAPrivateOneEveryTime() {
        MockWebServer().use { server ->
            repeat(6) { server.enqueue(image()) }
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

    /** A public address that redirects to a signed one: the hop with the key is not kept either. */
    @Test fun aRedirectionToAKeyIsNotKept() {
        MockWebServer().use { server ->
            repeat(2) {
                server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/signee.jpg?token=secret").build())
                server.enqueue(image())
            }
            server.start()
            fetch(server.url("/affiche.jpg").toString())
            fetch(server.url("/affiche.jpg").toString())
            assertEquals(4, server.requestCount)
        }
    }

    /** An answer that sets a cookie, a site the user opened in the app (its cookies sent): not kept. */
    @Test fun cookiesAreNeverKept() {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body("img").addHeader("Cache-Control", "public, max-age=3600").addHeader("Set-Cookie", "s=1").build()) }
            repeat(2) { server.enqueue(image()) }
            server.start()
            fetch(server.url("/c.jpg").toString())
            fetch(server.url("/c.jpg").toString())
            assertEquals(2, server.requestCount)
            SiteAccess.save(server.hostName, "session=abc", "UA")
            try {
                fetch(server.url("/d.jpg").toString())
                fetch(server.url("/d.jpg").toString())
                assertEquals(4, server.requestCount)
            } finally {
                SiteAccess.forget(server.hostName)
            }
        }
    }

    /** Nothing of a past session survives a start (the addresses say which works were looked up). */
    @Test fun emptiedAtEachStart() {
        // An earlier test may have installed (and so emptied away) the folder already
        dir.mkdirs()
        File(dir, "reste").writeText("x")
        PublicImages.install(dir)
        assertFalse(File(dir, "reste").exists())
    }

    /** Only the posters use the pictures' client: searches, RSS and trackers never get a cache. */
    @Test fun onlyPostersUseIt() {
        val racine = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val users = listOf("app", "core", "search", "net-ed2k", "net-bittorrent", "net-i2p").flatMap { m ->
            File(racine, "$m/src/main").walkTopDown().filter { it.extension == "kt" && it.readText().contains("PublicImages.client") }.map { it.name }.toList()
        }
        assertEquals(listOf("PosterCache.kt"), users)
    }

    @Test fun whatMayBeKept() {
        fun r(url: String) = Request.Builder().url(url).build()
        assertTrue(PublicImages.mayKeep(r("https://image.example.org/p/w500/a.jpg")))
        assertFalse(PublicImages.mayKeep(r("https://image.example.org/a.jpg?key=1")))
        assertFalse(PublicImages.mayKeep(r("http://site.i2p/a.jpg")))
        assertFalse(PublicImages.mayKeep(Request.Builder().url("https://a.example.org/a.jpg").header("Cookie", "x=1").build()))
    }
}
