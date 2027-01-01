package fr.lillite.partage.search

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** The data dumps (hundreds of MB): a stop is a stop, and nothing is left on the phone. */
class BigDownloadTest {
    private fun with(answer: MockResponse, check: suspend kotlinx.coroutines.CoroutineScope.(String, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("gros").toFile()
        try {
            MockWebServer().use { server ->
                server.enqueue(answer)
                server.start()
                check(server.url("/gros").toString(), File(dir, "base.gz"))
            }
        } finally {
            dir.deleteTree()
        }
    }

    /** The transfer went on to its end after being cancelled, holding whoever waited for it. */
    @Test fun aCancelledDownloadStopsAtOnce() {
        val slow = MockResponse.Builder().body("x".repeat(400)).throttleBody(10, 500, TimeUnit.MILLISECONDS).build()
        with(slow) { url, target ->
            val part = File(target.path + ".part")
            val job = launch(Dispatchers.Default) { Http.download(OkHttpClient(), url, target) }
            withTimeoutOrNull(10_000) { while (!part.exists()) delay(20) }
            assertNotNull("annulation sans effet", withTimeoutOrNull(5_000) { job.cancelAndJoin() })
            assertEquals(emptyList<String>(), target.parentFile.list().orEmpty().toList())
        }
    }

    @Test fun aCutDownloadLeavesNoPartAndKeepsTheGoodCopy() {
        val cut = MockResponse.Builder().body("x".repeat(400_000)).onResponseBody(mockwebserver3.SocketEffect.CloseSocket()).build()
        with(cut) { url, target ->
            target.writeText("bonne copie")
            assertTrue(runCatching { Http.download(OkHttpClient(), url, target) }.isFailure)
            assertEquals(listOf(target.name), target.parentFile.list().orEmpty().toList())
            assertEquals("bonne copie", target.readText())
        }
    }
}
