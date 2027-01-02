package fr.lillite.partage.search

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The protection filter of names applies to every RSS feed and site read, before anything keeps or shows them. */
class RssProtectionTest {
    // the same name the classifier's own test refuses
    private val refused = "something pthc something"
    private val rss = """<?xml version="1.0"?><rss version="2.0"><channel><title>Flux</title>""" +
        listOf(refused, "Big.Buck.Bunny.1080p").mapIndexed { n, t ->
            "<item><title>$t</title><guid>g$n</guid><link>magnet:?xt=urn:btih:${"%040x".format(n + 1)}</link></item>"
        }.joinToString("") + "</channel></rss>"

    @Test fun aFilteredNameIsNeverKeptFromAFeed() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body(rss).build())
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("protection").toFile(), "rss.json"), OkHttpClient())
            val f = a.addFeed(server.url("/public.xml").toString(), "Public", refreshMinutes = 5)
            a.refresh(force = true)
            assertEquals(listOf("Big.Buck.Bunny.1080p"), a.items[f.url].orEmpty().map { it.title })
            // nor handed to the Flux
            assertEquals(listOf("Big.Buck.Bunny.1080p"), RssFeedConnector(a).latest().map { it.title })
        }
    }

    @Test fun aFilteredNameIsNeverInAPreview() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body(rss).build())
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("apercu").toFile(), "rss.json"), OkHttpClient())
            assertEquals(listOf("Big.Buck.Bunny.1080p"), a.preview(server.url("/rss").toString()).items.map { it.title })
        }
    }
}
