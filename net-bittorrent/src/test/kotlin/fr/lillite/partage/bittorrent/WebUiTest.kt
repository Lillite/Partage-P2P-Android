package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files

class WebUiTest {
    private val port = TestPorts.free()

    private fun req(base: String, path: String, method: String = "GET", body: String? = null, cookie: String? = null): HttpURLConnection {
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.requestMethod = method
        cookie?.let { c.setRequestProperty("Cookie", it) }
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        return c
    }

    @Test fun loginListAddAndGuards() {
        val root = Files.createTempDirectory("webui").toFile()
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false))
        try {
            engine.start()
            val shares = fr.lillite.partage.bittorrent.web.WebShares(File(root, "liens.bin"))
            WebUiServer(engine, 0, "motdepasse", bindAll = false, guestPassword = "invite123", shares = shares).use { srv ->
                val base = "http://127.0.0.1:${srv.port}"
                assertEquals(401, req(base, "/api/torrents").responseCode)
                assertTrue(req(base, "/").inputStream.readBytes().decodeToString().contains("Mot de passe"))
                assertEquals("/?erreur", req(base, "/login", "POST", "password=faux").getHeaderField("Location"))
                val ok = req(base, "/login", "POST", "password=motdepasse")
                assertEquals(303, ok.responseCode)
                val cookie = ok.getHeaderField("Set-Cookie").substringBefore(';')
                assertTrue(cookie.startsWith("sid="))

                val hash = "c12fe1c06bba254a9dc9f519b335aa7c1367a88a"
                val add = req(base, "/api/add", "POST", "link=" + java.net.URLEncoder.encode("magnet:?xt=urn:btih:$hash&dn=x", "UTF-8"), cookie)
                assertEquals(200, add.responseCode)
                Thread.sleep(2500)
                val list = req(base, "/api/torrents", cookie = cookie).inputStream.readBytes().decodeToString()
                assertTrue(list, list.contains(hash))
                // HttpURLConnection will not send Origin: speak HTTP directly, as a browser on another site would.
                val raw = java.net.Socket("127.0.0.1", srv.port).use { s ->
                    val b = "id=$hash&do=pause"
                    s.getOutputStream().write("POST /api/action HTTP/1.1\r\nHost: 127.0.0.1:${srv.port}\r\nOrigin: http://evil.example\r\nCookie: $cookie\r\nContent-Length: ${b.length}\r\n\r\n$b".toByteArray())
                    s.getInputStream().readBytes().decodeToString()
                }
                assertTrue(raw, raw.startsWith("HTTP/1.1 403"))
                assertEquals(200, req(base, "/api/action", "POST", "id=$hash&do=pause", cookie).responseCode)
                // DNS rebinding: a page on another name that resolves to us is refused.
                val rebound = java.net.Socket("127.0.0.1", srv.port).use { s ->
                    s.getOutputStream().write("GET /api/torrents HTTP/1.1\r\nHost: evil.example:${srv.port}\r\nCookie: $cookie\r\n\r\n".toByteArray())
                    s.getInputStream().readBytes().decodeToString()
                }
                assertTrue(rebound, rebound.startsWith("HTTP/1.1 421"))
                // An endless stream of headers is cut off instead of filling the memory.
                val flood = java.net.Socket("127.0.0.1", srv.port).use { s ->
                    val head = StringBuilder("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n")
                    repeat(500) { head.append("X-$it: y\r\n") }
                    s.getOutputStream().write(head.append("\r\n").toString().toByteArray())
                    s.getInputStream().readBytes().decodeToString()
                }
                assertTrue(flood, flood.startsWith("HTTP/1.1 431"))
                assertEquals(404, req(base, "/api/action", "POST", "id=0000&do=pause", cookie).responseCode)
                // Guest: reads the list, changes nothing.
                val g = req(base, "/login", "POST", "password=invite123")
                assertEquals(303, g.responseCode)
                val guest = g.getHeaderField("Set-Cookie").substringBefore(';')
                val seen = req(base, "/api/torrents", cookie = guest).inputStream.readBytes().decodeToString()
                assertTrue(seen, seen.contains(hash) && seen.contains("\"admin\":false"))
                assertEquals(403, req(base, "/api/action", "POST", "id=$hash&do=resume", guest).responseCode)
                assertEquals(403, req(base, "/api/add", "POST", "link=x", guest).responseCode)
                // LE-35: a link is a key to a file: a guest never sees one, and never makes one
                shares.create(File(root, "a.bin").apply { writeBytes(ByteArray(10)) }, "", 3_600_000, 0, anyNetwork = false)
                assertEquals(403, req(base, "/api/ui/shares", cookie = guest).responseCode)
                assertEquals(200, req(base, "/api/ui/shares", cookie = cookie).responseCode)
                assertEquals(403, req(base, "/api/ui/shares/create", "POST", "hash=$hash&file=0", guest).responseCode)
                repeat(5) { req(base, "/login", "POST", "password=faux").responseCode }
                assertEquals(429, req(base, "/login", "POST", "password=motdepasse").responseCode)
            }
        } finally { engine.close() }
    }

    /** CF-84: a one-time code after the password, and every attempt reported (address, outcome). */
    @Test fun oneTimeCodeAndLoginLog() {
        val root = Files.createTempDirectory("webui2").toFile()
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false))
        val secret = fr.lillite.partage.core.security.Totp.newSecret()
        val events = java.util.concurrent.CopyOnWriteArrayList<fr.lillite.partage.core.security.LoginEvent>()
        try {
            WebUiServer(engine, 0, "motdepasse", bindAll = false, totpSecret = secret, onLogin = { events += it }).use { srv ->
                val base = "http://127.0.0.1:${srv.port}"
                assertTrue(req(base, "/").inputStream.readBytes().decodeToString().contains("name=\"code\""))
                // right password, no code or a wrong one: refused
                assertEquals("/?erreur", req(base, "/login", "POST", "password=motdepasse").getHeaderField("Location"))
                val stale = fr.lillite.partage.core.security.Totp.codeAt(secret, System.currentTimeMillis() - 600_000)
                assertEquals("/?erreur", req(base, "/login", "POST", "password=motdepasse&code=$stale").getHeaderField("Location"))
                val code = fr.lillite.partage.core.security.Totp.codeAt(secret, System.currentTimeMillis())
                val ok = req(base, "/login", "POST", "password=motdepasse&code=$code")
                assertEquals("/", ok.getHeaderField("Location"))
                // the same code cannot be used again
                assertEquals("/?erreur", req(base, "/login", "POST", "password=motdepasse&code=$code").getHeaderField("Location"))
                assertEquals("/?erreur", req(base, "/login", "POST", "password=faux&code=$code").getHeaderField("Location"))
                val outcomes = events.map { it.outcome.name }
                assertTrue(outcomes.toString(), outcomes.containsAll(listOf("BAD_CODE", "OK", "BAD_PASSWORD")))
                assertTrue(events.all { it.address == "127.0.0.1" })
            }
        } finally { engine.close() }
    }
}
