package fr.lillite.partage.bittorrent.web

import fr.lillite.partage.bittorrent.web.WebTestKit.get
import fr.lillite.partage.bittorrent.web.WebTestKit.http
import fr.lillite.partage.bittorrent.web.WebTestKit.send
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket

/** What the independent review of lot 4a asked for: the server outlives hostile or slow clients (LE-1, LE-4, LE-5, LE-6). */
class WebServerHardeningTest {
    private val cr = 13.toChar().toString()

    private fun server(access: WebAccess = WebAccess("motdepasse"), tls: WebTls? = null, limits: HttpLimits = HttpLimits(), errors: MutableList<Throwable> = mutableListOf()): WebServer {
        val auth = WebAuth(access)
        val routes = listOf(
            Route(Router.GET, "/public", Right.PUBLIC) { _, _ -> HttpResponse.text(200, "ok") },
            Route(Router.POST, "/public", Right.PUBLIC) { r, _ -> HttpResponse.text(200, "${r.body.size}") },
            Route(Router.POST, "/write", Right.WRITE) { r, _ -> HttpResponse.text(200, "${r.body.size}") },
            Route(Router.GET, "/read", Right.READ) { _, _ -> HttpResponse.text(200, "ok") },
        )
        return WebServer(0, bindAll = false, auth = auth, router = Router(routes), tls = tls, limits = limits, onError = { _, e -> errors += e })
    }

    @Test fun aControlCharacterInTheTargetIsRefusedAndTheServerLives() {
        val ctx = WebTestKit.testTls()
        server(tls = WebTls(ctx)).use { srv ->
            // a lone CR would have gone into the Location of the HTTPS redirect
            assertEquals(400, send(srv.port, http("GET /a" + cr + "b HTTP/1.1", "Host: 127.0.0.1", "Connection: close")).code)
            assertEquals(400, send(srv.port, http("GET /public HTTP/1.1", "Host: 127.0.0.1", "X-A: b\u0001c", "Connection: close")).code)
            assertEquals(308, send(srv.port, get("/public")).code)
        }
    }

    @Test fun theBodyIsReadOnlyAfterTheCallerIsKnown() = server().use { srv ->
        Socket("127.0.0.1", srv.port).use { s ->
            s.soTimeout = 10_000
            // 16 MiB announced, nothing sent: refused at once, without waiting for the body
            s.getOutputStream().write(http("POST /write HTTP/1.1", "Host: 127.0.0.1", "Content-Length: 16000000").toByteArray())
            val a = WebTestKit.read(s.getInputStream())
            assertEquals(401, a.code)
            assertEquals("close", a.headers["connection"])
        }
        // without a session, a public route takes 64 KiB at most
        val big = "x".repeat(WebServer.PUBLIC_BODY + 1)
        assertEquals(413, send(srv.port, http("POST /public HTTP/1.1", "Host: 127.0.0.1", "Connection: close", "Content-Length: ${big.length}", body = big)).code)
        assertEquals("5", send(srv.port, http("POST /public HTTP/1.1", "Host: 127.0.0.1", "Connection: close", "Content-Length: 5", body = "abcde")).body)
    }

    @Test fun aHeadThatTricklesInIsCut() = server(limits = HttpLimits(headMs = 300)).use { srv ->
        Socket("127.0.0.1", srv.port).use { s ->
            s.soTimeout = 10_000
            val out = s.getOutputStream()
            // the server answers and closes while the client still writes: its last writes may fail
            runCatching {
                "GET /public HTTP/1.1\r\nHost: 1".forEach {
                    out.write(it.code)
                    out.flush()
                    Thread.sleep(20)
                }
            }
            val a = WebTestKit.read(s.getInputStream())
            assertEquals(408, a.code)
        }
    }

    @Test fun oneAddressHoldsSixteenConnectionsAtMost() = server().use { srv ->
        val held = (1..WebServer.MAX_PER_ADDRESS).map { Socket("127.0.0.1", srv.port) }
        try {
            Thread.sleep(200)
            Socket("127.0.0.1", srv.port).use { extra ->
                extra.soTimeout = 5_000
                // closed without an answer
                assertEquals(-1, runCatching { extra.getInputStream().read() }.getOrDefault(-1))
            }
        } finally {
            held.forEach { it.close() }
        }
        Thread.sleep(200)
        assertEquals(200, send(srv.port, get("/public")).code)
    }

    @Test fun namesBesidesAddressesOnlyWhenListed() {
        server().use { srv -> assertEquals(421, send(srv.port, get("/public").replace("Host: 127.0.0.1", "Host: nas.lan:8080")).code) }
        server(WebAccess("motdepasse", hosts = listOf("*.lan", "phone.example"))).use { srv ->
            assertEquals(200, send(srv.port, get("/public").replace("Host: 127.0.0.1", "Host: nas.lan:8080")).code)
            assertEquals(200, send(srv.port, get("/public").replace("Host: 127.0.0.1", "Host: phone.example")).code)
            assertEquals(421, send(srv.port, get("/public").replace("Host: 127.0.0.1", "Host: lan")).code)
            assertEquals(421, send(srv.port, get("/public").replace("Host: 127.0.0.1", "Host: evil.example")).code)
        }
    }

    @Test fun keysChangedOnTheRunningServerCountAtOnce() {
        val key = WebAccess.newKey()
        val auth = WebAuth(WebAccess("motdepasse", apiKeys = listOf(ApiKey(key, full = true))))
        WebServer(0, bindAll = false, auth = auth, router = Router(listOf(Route(Router.GET, "/read", Right.READ) { _, _ -> HttpResponse.text(200, "ok") }))).use { srv ->
            assertEquals(200, send(srv.port, get("/read", "X-Api-Key: $key")).code)
            val other = WebAccess.newKey()
            auth.access = auth.access.copy(apiKeys = listOf(ApiKey(other, full = true)))
            assertTrue(send(srv.port, get("/read", "X-Api-Key: $key")).code in setOf(401, 403))
            assertEquals(200, send(srv.port, get("/read", "X-Api-Key: $other")).code)
        }
    }

    @Test fun closingCutsTheOpenConnections() {
        val srv = server()
        Socket("127.0.0.1", srv.port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(http("GET /public HTTP/1.1", "Host: 127.0.0.1").toByteArray())
            assertEquals(200, WebTestKit.read(s.getInputStream()).code)
            srv.close()
            // the keep-alive connection is closed by the server, not answered with old passwords
            assertEquals(-1, runCatching { s.getInputStream().read() }.getOrDefault(-1))
        }
    }
}
