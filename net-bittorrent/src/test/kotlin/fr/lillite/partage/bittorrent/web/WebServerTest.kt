package fr.lillite.partage.bittorrent.web

import fr.lillite.partage.bittorrent.web.WebTestKit.get
import fr.lillite.partage.bittorrent.web.WebTestKit.http
import fr.lillite.partage.bittorrent.web.WebTestKit.post
import fr.lillite.partage.bittorrent.web.WebTestKit.send
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress

class WebServerTest {
    private val events = mutableListOf<WebLogin>()

    private fun server(access: WebAccess = WebAccess("motdepasse"), tls: WebTls? = null, limits: HttpLimits = HttpLimits()): WebServer {
        val auth = WebAuth(access, { events += it })
        return WebServer(0, bindAll = false, auth = auth, router = Router(routes(auth)), tls = tls, limits = limits)
    }

    private fun signIn(port: Int, pass: String = "motdepasse"): String {
        val a = send(port, post("/login", "password=$pass"))
        assertEquals(204, a.code)
        return a.headers.getValue("set-cookie").substringBefore(';')
    }

    @Test fun le1ParsesKeepAliveChunkedAndMultipart() = server().use { srv ->
        java.net.Socket("127.0.0.1", srv.port).use { s ->
            val out = s.getOutputStream()
            val input = s.getInputStream()
            // two requests on one connection, the second with a chunked body
            out.write(http("GET /echo?a=1&a=2 HTTP/1.1", "Host: 127.0.0.1").toByteArray())
            val one = WebTestKit.read(input)
            assertEquals("GET a=[1, 2] body=", one.body)
            assertEquals("keep-alive", one.headers["connection"])
            val chunks = listOf("4", "b=xy", "3", "%7A", "0", "", "").joinToString(WebTestKit.CRLF)
            out.write(http("POST /echo HTTP/1.1", "Host: 127.0.0.1", "Transfer-Encoding: chunked", "Content-Type: application/x-www-form-urlencoded", body = chunks).toByteArray())
            assertEquals("POST a=[] body=b=xy%7A form={b=[xyz]}", WebTestKit.read(input).body)
        }
        val boundary = "----partage"
        val body = listOf(
            "--$boundary", """Content-Disposition: form-data; name="savepath"""", "", "/x",
            "--$boundary", """Content-Disposition: form-data; name="torrents"; filename="a.torrent"""", "Content-Type: application/x-bittorrent", "", "d4:infoe",
            "--$boundary--", "",
        ).joinToString(WebTestKit.CRLF)
        val a = send(srv.port, post("/echo", body, type = "multipart/form-data; boundary=$boundary"))
        assertTrue(a.body, a.body.contains("form={savepath=[/x]} files=a.torrent:8"))
    }

    @Test fun le1BoundsEveryPart() {
        server(limits = HttpLimits(headBytes = 2048, headers = 5, bodyBytes = 10)).use { srv ->
            assertEquals(413, send(srv.port, post("/echo", "a=12345678901")).code)
            assertEquals(431, send(srv.port, get("/echo", *(1..6).map { "X-$it: y" }.toTypedArray())).code)
            assertEquals(431, send(srv.port, get("/echo", "X-Long: ${"y".repeat(3000)}")).code)
            assertEquals(400, send(srv.port, http("NONSENSE")).code)
        }
    }

    @Test fun le1ParserRejectsCutBodies() {
        val cut = http("POST /x HTTP/1.1", "Host: h", "Content-Length: 9", body = "abc")
        val e = runCatching { HttpParser(ByteArrayInputStream(cut.toByteArray()), WebTestKit.LOOP, false).next() }.exceptionOrNull()
        assertEquals(400, (e as HttpError).code)
        assertNull(HttpParser(ByteArrayInputStream(ByteArray(0)), WebTestKit.LOOP, false).next())
    }

    @Test fun le2RoutesHaveMethodsAndRights() = server().use { srv ->
        val wrong = send(srv.port, get("/login"))
        assertEquals(405, wrong.code)
        assertEquals("POST", wrong.headers["allow"])
        assertEquals(404, send(srv.port, get("/rien")).code)
        assertEquals(401, send(srv.port, get("/read")).code)
        assertEquals(401, send(srv.port, post("/write", "")).code)
        val sid = signIn(srv.port)
        assertEquals(200, send(srv.port, get("/read", "Cookie: $sid")).code)
        assertEquals(200, send(srv.port, post("/admin", "", "Cookie: $sid")).code)
        // HEAD is answered by the GET route, without the body
        val head = send(srv.port, http("HEAD /public HTTP/1.1", "Host: 127.0.0.1", "Connection: close"))
        assertEquals(200, head.code)
    }

    @Test fun le5ApiKeyInEveryFormAndReadOnlyKeys() {
        val full = WebAccess.newKey()
        val ro = WebAccess.newKey()
        server(WebAccess("motdepasse", apiKeys = listOf(ApiKey(full, true), ApiKey(ro, false)))).use { srv ->
            assertEquals(200, send(srv.port, post("/write", "", "Authorization: Bearer $full")).code)
            assertEquals(200, send(srv.port, post("/write", "", "X-Api-Key: $full")).code)
            assertEquals(200, send(srv.port, post("/write?apikey=$full", "")).code)
            assertEquals(200, send(srv.port, get("/read", "X-Api-Key: $ro")).code)
            assertEquals(403, send(srv.port, post("/write", "", "X-Api-Key: $ro")).code)
            assertEquals(401, send(srv.port, get("/read", "X-Api-Key: ${"0".repeat(64)}")).code)
            assertEquals(WebLogin.Outcome.BAD_KEY, events.last().outcome)
            // a key is never asked to prove its origin: no browser can send it for another site
            assertEquals(200, send(srv.port, post("/write", "", "X-Api-Key: $full", "Origin: http://ailleurs.example")).code)
        }
        assertEquals(64, WebAccess.newKey().length)
    }

    /** Web API 2.15.0: the password with Basic, no session; a wrong one counts towards the lockout; never when a code is asked. */
    @Test fun le14BasicAuthWithoutSession() {
        fun basic(pass: String) = "Authorization: Basic " + java.util.Base64.getEncoder().encodeToString("admin:$pass".toByteArray())
        server(WebAccess("motdepasse", guestPassword = "invite123")).use { srv ->
            assertEquals(200, send(srv.port, post("/write", "", basic("motdepasse"))).code)
            assertEquals(200, send(srv.port, get("/read", basic("invite123"))).code)
            assertEquals(403, send(srv.port, post("/write", "", basic("invite123"))).code)
            val a = send(srv.port, get("/read", basic("faux")))
            assertEquals(401, a.code)
            assertNull("no session from Basic", a.headers["set-cookie"])
            assertEquals(WebLogin.Outcome.BAD_PASSWORD, events.last().outcome)
            // a browser sending Basic for another site is stopped like a cookie
            assertEquals(403, send(srv.port, post("/write", "", basic("motdepasse"), "Origin: http://ailleurs.example")).code)
        }
        server(WebAccess("motdepasse", codeCheck = { _, _ -> true })).use { srv ->
            assertEquals(401, send(srv.port, get("/read", basic("motdepasse"))).code)
        }
        // the app's way: hashes only; a Basic password checked once is remembered, a wrong one never
        server(WebAccess(passwordHash = PasswordHash.of("motdepasse"), guestHash = PasswordHash.of("invite123"))).use { srv ->
            repeat(3) { assertEquals(200, send(srv.port, post("/write", "", basic("motdepasse"))).code) }
            assertEquals(403, send(srv.port, post("/write", "", basic("invite123"))).code)
            repeat(2) { assertEquals(401, send(srv.port, get("/read", basic("faux-mdp"))).code) }
            // an empty password is a wrong one: 401, never a dropped connection
            assertEquals(401, send(srv.port, get("/read", basic(""))).code)
        }
    }

    @Test fun le6OnlyAllowedNetworksAreServed() {
        assertTrue(Cidr.parse("192.168.0.0/16")!!.contains(InetAddress.getByName("192.168.4.2")))
        assertTrue(!Cidr.parse("192.168.0.0/16")!!.contains(InetAddress.getByName("192.169.0.1")))
        assertTrue(Cidr.parse("fd00::/8")!!.contains(InetAddress.getByName("fd12::1")))
        assertTrue(Cidr.parse("10.0.0.0/8")!!.contains(InetAddress.getByName("::ffff:10.1.2.3")))
        assertNull(Cidr.parse("exemple.com"))
        assertNull(Cidr.parse("10.0.0.0/33"))
        assertTrue(Cidr.LOCAL.any { it.contains(InetAddress.getByName("172.20.1.1")) })
        assertTrue(Cidr.LOCAL.none { it.contains(InetAddress.getByName("8.8.8.8")) })
        // the loopback address is outside this list: the connection is closed without an answer
        server(WebAccess("motdepasse", allowed = listOf(Cidr.parse("10.0.0.0/8")!!))).use { srv ->
            val r = runCatching { send(srv.port, get("/read")) }
            assertTrue("aucune réponse attendue", r.isFailure)
        }
    }

    @Test fun le7TrustedNetworksSignInWithoutPasswordButNeverAsAdmin() =
        server(WebAccess("motdepasse", trusted = listOf(Cidr.parse("127.0.0.0/8")!!))).use { srv ->
            assertEquals(200, send(srv.port, get("/read")).code)
            assertEquals(200, send(srv.port, post("/write", "", "Origin: http://127.0.0.1")).code)
            assertEquals(403, send(srv.port, post("/admin", "")).code)
            // a trusted address is a browser too: another site cannot make it act
            assertEquals(403, send(srv.port, post("/write", "", "Origin: http://ailleurs.example")).code)
        }

    @Test fun le9SecurityHeadersOnEveryAnswer() = server().use { srv ->
        for (a in listOf(send(srv.port, get("/rien")), send(srv.port, get("/public")))) {
            assertEquals("DENY", a.headers["x-frame-options"])
            assertEquals("nosniff", a.headers["x-content-type-options"])
            assertEquals("no-referrer", a.headers["referrer-policy"])
            assertTrue(a.headers.getValue("content-security-policy").contains("frame-ancestors 'none'"))
            assertEquals("no-store", a.headers["cache-control"])
        }
    }

    @Test fun le10CookieWritesNeedTheSameOrigin() = server().use { srv ->
        val sid = signIn(srv.port)
        assertEquals(403, send(srv.port, post("/write", "", "Cookie: $sid", "Origin: http://ailleurs.example")).code)
        assertEquals(403, send(srv.port, post("/write", "", "Cookie: $sid", "Referer: http://ailleurs.example/page")).code)
        assertEquals(200, send(srv.port, post("/write", "", "Cookie: $sid", "Origin: http://127.0.0.1")).code)
        assertEquals(200, send(srv.port, post("/write", "", "Cookie: $sid", "Referer: http://127.0.0.1/")).code)
        assertEquals(403, send(srv.port, post("/login", "password=motdepasse", "Origin: http://ailleurs.example")).code)
        assertEquals(421, send(srv.port, http("GET /public HTTP/1.1", "Host: piege.example", "Connection: close")).code)
        assertEquals(200, send(srv.port, http("GET /public HTTP/1.1", "Host: partage.local:8080", "Connection: close")).code)
    }

    @Test fun le11LockoutAndLogNameTheMethod() = server(WebAccess("motdepasse", guestPassword = "invite123")).use { srv ->
        repeat(5) { assertEquals(401, send(srv.port, post("/login", "password=faux$it")).code) }
        assertEquals(403, send(srv.port, post("/login", "password=motdepasse")).code)
        assertEquals(WebLogin.Outcome.LOCKED, events.last().outcome)
        assertTrue(events.take(5).all { it.outcome == WebLogin.Outcome.BAD_PASSWORD && it.method == AuthMethod.PASSWORD })
    }

    @Test fun le11GuestIsReadOnly() = server(WebAccess("motdepasse", guestPassword = "invite123")).use { srv ->
        val sid = signIn(srv.port, "invite123")
        assertEquals(200, send(srv.port, get("/read", "Cookie: $sid")).code)
        assertEquals(403, send(srv.port, post("/write", "", "Cookie: $sid")).code)
        assertTrue(events.last().guest)
        assertEquals(AuthMethod.PASSWORD, events.last().method)
    }

    @Test fun le3le4HttpsAndRedirectOnTheSamePort() {
        val ctx = WebTestKit.testTls()
        server(tls = WebTls(ctx)).use { srv ->
            val plain = send(srv.port, get("/public"))
            assertEquals(308, plain.code)
            assertEquals("https://127.0.0.1/public", plain.headers["location"])
            val trustAll = arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>, a: String) = Unit
                override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>, a: String) = Unit
                override fun getAcceptedIssuers() = arrayOf<java.security.cert.X509Certificate>()
            })
            val client = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
            (client.socketFactory.createSocket("127.0.0.1", srv.port) as javax.net.ssl.SSLSocket).use { s ->
                s.enabledProtocols = arrayOf("TLSv1.3")
                s.getOutputStream().write(get("/public").toByteArray())
                val a = WebTestKit.read(s.inputStream)
                assertEquals(200, a.code)
                assertEquals("max-age=86400", a.headers["strict-transport-security"])
                assertEquals("TLSv1.3", s.session.protocol)
            }
            // TLS 1.1 is refused
            val old = runCatching {
                (client.socketFactory.createSocket("127.0.0.1", srv.port) as javax.net.ssl.SSLSocket).use { s ->
                    s.enabledProtocols = arrayOf("TLSv1.1")
                    s.startHandshake()
                }
            }
            assertTrue(old.isFailure)
        }
        server(tls = WebTls(ctx, redirect = false)).use { srv ->
            assertEquals(400, send(srv.port, get("/public")).code)
        }
    }

    /** LE-3: a key that stays where it is (as in the Keystore) and its own certificate, checked by name and pinned. */
    @Test fun le3HttpsOnAKeptKeyTrustedByItsCertificate() {
        val kp = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val cert = fr.lillite.partage.core.security.SelfSignedCert.build(
            kp.public, fr.lillite.partage.core.security.SelfSignedCert.Alg.ECDSA_SHA256, "partage.local", listOf("partage.local"),
            listOf(java.net.InetAddress.getByName("127.0.0.1")), now - 60_000, now + 86_400_000, java.math.BigInteger.TEN,
        ) { tbs ->
            val s = java.security.Signature.getInstance("SHA256withECDSA")
            s.initSign(kp.private)
            s.update(tbs)
            s.sign()
        }
        val fp = fr.lillite.partage.core.security.SelfSignedCert.fingerprint(cert)
        server(tls = WebTls.of(kp.private, listOf(cert), fingerprint = fp)).use { srv ->
            assertEquals(fp, srv.fingerprint)
            // the client trusts this one certificate only, and checks that it names 127.0.0.1
            val trust = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("web", cert)
            }
            val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
            val client = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
            val c = java.net.URI("https://127.0.0.1:${srv.port}/public").toURL().openConnection() as javax.net.ssl.HttpsURLConnection
            c.sslSocketFactory = client.socketFactory
            assertEquals(200, c.responseCode)
            assertEquals(fp, fr.lillite.partage.core.security.SelfSignedCert.fingerprint(c.serverCertificates[0]))
            assertEquals("ok", c.inputStream.readBytes().decodeToString())
        }
    }

    private companion object {
        fun routes(auth: WebAuth) = listOf(
            Route(Router.GET_POST, "/echo", Right.PUBLIC) { r, _ ->
                val files = r.files.joinToString(",") { "${it.fileName}:${it.bytes.size}" }
                HttpResponse.text(200, "${r.method} a=${r.query["a"].orEmpty()} body=${r.body.decodeToString().takeIf { r.parts.isEmpty() }.orEmpty()}" +
                    (if (r.form.isNotEmpty() && r.parts.isEmpty()) " form=${r.form}" else "") + (if (r.parts.isNotEmpty()) "form=${r.form} files=$files" else ""))
            },
            Route(Router.GET, "/public", Right.PUBLIC) { _, _ -> HttpResponse.text(200, "ok") },
            Route(Router.GET, "/read", Right.READ) { _, _ -> HttpResponse.text(200, "ok") },
            Route(Router.POST, "/write", Right.WRITE) { _, _ -> HttpResponse.text(200, "ok") },
            Route(Router.POST, "/admin", Right.ADMIN) { _, _ -> HttpResponse.text(200, "ok") },
            Route(Router.POST, "/login", Right.PUBLIC) { r, _ ->
                when (val l = auth.login(r.remote, r.param("password").orEmpty(), r.param("code"))) {
                    is WebAuth.Login.Ok -> HttpResponse.empty(204).with("Set-Cookie", "SID=${l.sid}; HttpOnly; SameSite=Strict; Path=/")
                    WebAuth.Login.Wrong -> HttpResponse.text(401, "non")
                    is WebAuth.Login.Locked -> HttpResponse.text(403, "bloqué")
                }
            },
        )
    }
}
