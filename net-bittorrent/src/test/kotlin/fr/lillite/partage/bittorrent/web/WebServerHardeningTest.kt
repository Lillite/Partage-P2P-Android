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

    @Test fun aPeekedFirstByteLeavesTheSocketWhole() {
        val ctx = WebTestKit.testTls()
        val errors = mutableListOf<Throwable>()
        // the phone peeks (MSG_PEEK) and layers TLS on the socket itself; here the peek is told the answer
        server(tls = WebTls(ctx, peek = { _, _ -> 'G'.code }), errors = errors).use { srv ->
            val plain = send(srv.port, get("/public"))
            assertEquals(308, plain.code)
            assertEquals("https://127.0.0.1/public", plain.headers["location"])
            // the diagnostic tells how the connection ended
            assertEquals(listOf("HTTP en clair (premier octet 71)"), srv.recentConnections)
        }
        server(tls = WebTls(ctx, peek = { _, _ -> 0x16 }), errors = errors).use { srv ->
            val trustAll = arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>, a: String) = Unit
                override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>, a: String) = Unit
                override fun getAcceptedIssuers() = arrayOf<java.security.cert.X509Certificate>()
            })
            val client = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
            (client.socketFactory.createSocket("127.0.0.1", srv.port) as javax.net.ssl.SSLSocket).use { s ->
                s.soTimeout = 10_000
                s.getOutputStream().write(get("/public").toByteArray())
                assertEquals(200, WebTestKit.read(s.inputStream).code)
            }
        }
        // nothing came before the delay: the connection is closed without an answer
        server(tls = WebTls(ctx, peek = { _, _ -> -1 }), errors = errors).use { srv ->
            Socket("127.0.0.1", srv.port).use { s ->
                s.soTimeout = 10_000
                assertEquals(-1, s.getInputStream().read())
            }
        }
        assertTrue(errors.toString(), errors.isEmpty())
    }

    /** LE-4: an HTTPS that fails before or during the handshake is always said, whatever the read error. */
    @Test fun aTlsSetupErrorIsAlwaysSaid() {
        val ctx = WebTestKit.testTls()
        // filled by the server's threads, read here
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        server(tls = WebTls(ctx, peek = { _, _ -> throw java.io.IOException("poll refusé") }), errors = errors).use { srv ->
            Socket("127.0.0.1", srv.port).use { s ->
                s.soTimeout = 10_000
                assertEquals(-1, s.getInputStream().read())
            }
        }
        // a record that starts like TLS and then is not: the handshake fails on the server, which says so
        server(tls = WebTls(ctx, peek = { _, _ -> 0x16 }), errors = errors).use { srv ->
            Socket("127.0.0.1", srv.port).use { s ->
                s.soTimeout = 10_000
                s.getOutputStream().write(byteArrayOf(0x16, 0x03, 0x03, 0x00, 0x05, 0x01, 0x00, 0x00, 0x01, 0x7F))
                s.getOutputStream().flush()
                // nothing more comes: a server still waiting for bytes sees the end at once, never its 30 s timeout
                runCatching { s.shutdownOutput() }
                runCatching { while (s.getInputStream().read() >= 0) Unit }
            }
            // waited with the server still open: a stopping server keeps quiet the errors of the sockets it
            // closes itself, so closing it first could silence the error this test waits for (#249)
            val start = System.currentTimeMillis()
            while (errors.size < 2 && System.currentTimeMillis() - start < 10_000) Thread.sleep(20)
        }
        assertEquals(errors.toString(), "poll refusé", errors.first().message)
        assertTrue(errors.toString(), errors.drop(1).any { it is java.io.IOException })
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

    @Test fun oneAddressHoldsSixteenConnectionsAtMost() {
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        server(errors = errors).use { srv ->
            val held = (1..WebServer.MAX_PER_ADDRESS).map { Socket("127.0.0.1", srv.port) }
            try {
                Thread.sleep(200)
                repeat(2) {
                    Socket("127.0.0.1", srv.port).use { extra ->
                        extra.soTimeout = 5_000
                        // closed without an answer
                        assertEquals(-1, runCatching { extra.getInputStream().read() }.getOrDefault(-1))
                    }
                }
            } finally {
                held.forEach { it.close() }
            }
            Thread.sleep(200)
            assertEquals(200, send(srv.port, get("/public")).code)
        }
        // the refusal is said, once for the address however many times it knocks
        assertEquals(errors.toString(), 1, errors.count { it is WebRefused })
        assertTrue(errors.toString(), errors.single { it is WebRefused }.message.orEmpty().endsWith("trop de connexions"))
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
