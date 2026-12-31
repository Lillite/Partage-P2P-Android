package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress

class InstanceFetchTest {
    @Test
    fun rs102TheCallSendsItsBodyAndPasswordAndATurnedDownPasswordIsTold() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var auth: String? = null
        var body = ""
        server.createContext("/graphql") { x ->
            auth = x.requestHeaders.getFirst("Authorization")
            body = x.requestBody.readBytes().decodeToString()
            val ok = auth == "Basic " + java.util.Base64.getEncoder().encodeToString("moi:secret".toByteArray())
            val answer = (if (ok) ANSWER else "").toByteArray()
            x.sendResponseHeaders(if (ok) 200 else 401, if (answer.isEmpty()) -1 else answer.size.toLong())
            x.responseBody.use { it.write(answer) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/graphql"
            val open = { u: java.net.URL -> u.openConnection() as HttpURLConnection }
            assertEquals(ANSWER, InstanceFetch.read(url, QUERY, "moi", "secret", open))
            assertEquals(QUERY, body)
            val refused = runCatching { InstanceFetch.read(url, "{}", "moi", "faux", open) }.exceptionOrNull()
            assertTrue(refused is IOException && refused.message!!.contains("401"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rs102TheOwnNetworkIsReachedDirectlyAndAPasswordNeverGoesInClearElsewhere() {
        listOf("http://192.168.1.20:3333", "http://10.0.0.2", "http://127.0.0.1:8080", "http://nas.local:3333", "http://[fd00::1]:3333").forEach {
            assertTrue(it, InstanceFetch.onLocalNetwork(it))
        }
        // a name is never looked up (no DNS before the proxy rule): treated as outside
        listOf("http://exemple.org", "https://8.8.8.8", "http://192.168.1.example.org").forEach { assertFalse(it, InstanceFetch.onLocalNetwork(it)) }
        assertTrue(InstanceFetch.passwordSafe("http://192.168.1.20:8080", "secret"))
        assertTrue(InstanceFetch.passwordSafe("https://exemple.org", "secret"))
        assertTrue(InstanceFetch.passwordSafe("http://exemple.org", ""))
        assertFalse(InstanceFetch.passwordSafe("http://exemple.org", "secret"))
    }

    private companion object {
        const val ANSWER = """{"data":{}}"""
        const val QUERY = """{"query":"q"}"""
    }
}
