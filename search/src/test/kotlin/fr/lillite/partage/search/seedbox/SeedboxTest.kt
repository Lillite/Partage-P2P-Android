package fr.lillite.partage.search.seedbox

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * Each client against a fake server speaking the formats of the official documentation
 * (qBittorrent WebUI API, Transmission RPC spec, Deluge JSON-RPC). Real seedboxes are not
 * reachable from the CI.
 */
class SeedboxTest {
    private val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()
    private val torrent = "d4:infod4:name1:a6:lengthi1e12:piece lengthi16384e6:pieces20:ABCDEFGHIJKLMNOPQRSTee".toByteArray()

    private fun server(vararg responses: MockResponse) = MockWebServer().apply { responses.forEach { enqueue(it) }; start() }
    private fun ok(body: String = "", vararg headers: Pair<String, String>) =
        MockResponse.Builder().code(200).body(body).apply { headers.forEach { addHeader(it.first, it.second) } }.build()
    private fun code(c: Int, vararg headers: Pair<String, String>) =
        MockResponse.Builder().code(c).apply { headers.forEach { addHeader(it.first, it.second) } }.build()
    private fun cfg(kind: SeedboxKind, s: MockWebServer, user: String = "utilisateur", secret: String = "motdepasse") =
        SeedboxConfig("1", "Test", kind, s.url("/").toString(), user, secret)

    /** The value of one field of a multipart form. */
    private fun part(body: String, name: String): String? =
        Regex("name=\"" + name + "\"\r\n(?:[^\r\n]+\r\n)*\r\n([^\r]*)\r\n").find(body)?.groupValues?.get(1)

    // ---- qBittorrent ----

    @Test fun qbittorrentLogsInThenSendsTheFileWithItsOptions() = runTest {
        server(ok("Ok.", "Set-Cookie" to "QBT_SID_8080=abc123; HttpOnly; path=/"), ok("Ok.")).use { s ->
            val r = Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s), http)
                .sendTorrent(torrent, "a.torrent", SendOptions(folder = "/data/films", label = "films", paused = true, sequential = true))
            assertEquals(SendResult.Added, r)
            val login = s.takeRequest()
            assertEquals("/api/v2/auth/login", login.url.encodedPath)
            assertEquals("username=utilisateur&password=motdepasse", login.body!!.utf8())
            assertTrue(login.headers["Referer"]!!.startsWith(s.url("/").toString().trimEnd('/')))
            val add = s.takeRequest()
            assertEquals("/api/v2/torrents/add", add.url.encodedPath)
            assertEquals("QBT_SID_8080=abc123", add.headers["Cookie"])
            val body = add.body!!.utf8()
            assertTrue(body.contains("name=\"torrents\"; filename=\"a.torrent\""))
            assertTrue(body.contains(String(torrent)))
            assertEquals("/data/films", part(body, "savepath"))
            assertEquals("films", part(body, "category"))
            assertEquals("true", part(body, "stopped"))
            assertEquals("true", part(body, "paused"))
            assertEquals("true", part(body, "sequentialDownload"))
        }
    }

    @Test fun qbittorrentApiKeyNeedsNoLogin() = runTest {
        server(ok("Ok.")).use { s ->
            val r = Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s, user = "", secret = "qbt_0123456789abcdefghijklmnopqr"), http)
                .sendMagnet("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", SendOptions())
            assertEquals(SendResult.Added, r)
            val add = s.takeRequest()
            assertEquals("/api/v2/torrents/add", add.url.encodedPath)
            assertEquals("Bearer qbt_0123456789abcdefghijklmnopqr", add.headers["Authorization"])
            assertTrue(add.body!!.utf8().contains("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"))
        }
    }

    @Test fun qbittorrentWrongPasswordIsSaidPlainly() = runTest {
        server(ok("Fails.")).use { s ->
            val e = assertThrows(SeedboxException::class.java) {
                kotlinx.coroutines.runBlocking { Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s), http).test() }
            }
            assertTrue(e.message!!.contains("mot de passe"))
        }
    }

    @Test fun qbittorrentLogsInAgainWhenTheSessionExpired() = runTest {
        server(
            ok("Ok.", "Set-Cookie" to "SID=one"), ok("v5.1.2"), code(403),
            ok("Ok.", "Set-Cookie" to "SID=two"), ok("/downloads"), ok("{\"films\":{\"name\":\"films\",\"savePath\":\"/data/films\"}}"),
        ).use { s ->
            val info = Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s), http).test()
            assertEquals("qBittorrent v5.1.2", info.version)
            assertEquals("/downloads", info.defaultFolder)
            assertEquals(listOf("/downloads", "/data/films"), info.folders)
            assertEquals(listOf("films"), info.labels)
        }
    }

    @Test fun aRedirectionIsNeverFollowed() = runTest {
        server(code(302, "Location" to "https://ailleurs.example/")).use { s ->
            val e = assertThrows(SeedboxException::class.java) {
                kotlinx.coroutines.runBlocking { Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s), http).test() }
            }
            assertTrue(e.message!!.contains("redirige"))
            assertEquals(1, s.requestCount)
        }
    }

    @Test fun qbittorrentKeepsItsOwnCookieBehindAProxy() = runTest {
        server(
            MockResponse.Builder().code(200).body("Ok.").addHeader("Set-Cookie", "lb=node2; Path=/").addHeader("Set-Cookie", "SID=xyz; HttpOnly").build(),
            ok("v5.0.0"), ok(""), ok("{}"),
        ).use { s ->
            Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s), http).test()
            s.takeRequest()
            assertEquals("SID=xyz; lb=node2", s.takeRequest().headers["Cookie"])
        }
    }

    @Test fun qbittorrentConflictIsADuplicateOnlyWhenItSaysSo() = runTest {
        server(MockResponse.Builder().code(409).body("Torrent already exists").build()).use { s ->
            val c = Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s, secret = "qbt_0123456789abcdefghijklmnopqr"), http)
            assertEquals(SendResult.Duplicate, c.sendMagnet("magnet:?xt=urn:btih:00", SendOptions()))
        }
        server(MockResponse.Builder().code(409).body("Invalid category").build()).use { s ->
            val c = Seedboxes.client(cfg(SeedboxKind.QBITTORRENT, s, secret = "qbt_0123456789abcdefghijklmnopqr"), http)
            val e = assertThrows(SeedboxException::class.java) { kotlinx.coroutines.runBlocking { c.sendMagnet("magnet:?xt=urn:btih:00", SendOptions()) } }
            assertTrue(e.message!!.contains("Invalid category"))
        }
    }

    // ---- Transmission ----

    @Test fun transmissionWebPageAddressLeadsToTheRpc() = runTest {
        server(ok("""{"result":"success","arguments":{"version":"4.0.6","download-dir":"/d"}}""")).use { s ->
            val c = SeedboxConfig("1", "T", SeedboxKind.TRANSMISSION, s.url("/transmission/web/").toString())
            Seedboxes.client(c, http).test()
            assertEquals("/transmission/rpc", s.takeRequest().url.encodedPath)
        }
    }

    @Test fun transmissionTakesTheSessionTokenThenAdds() = runTest {
        server(
            code(409, TransmissionClient.SESSION to "jeton42"),
            ok("""{"result":"success","arguments":{"torrent-added":{"id":1,"name":"a","hashString":"x"}}}"""),
        ).use { s ->
            val r = Seedboxes.client(cfg(SeedboxKind.TRANSMISSION, s), http)
                .sendTorrent(torrent, "a.torrent", SendOptions(folder = "/films", label = "hd", paused = true))
            assertEquals(SendResult.Added, r)
            val first = s.takeRequest()
            assertEquals("/transmission/rpc", first.url.encodedPath)
            assertEquals(okhttp3.Credentials.basic("utilisateur", "motdepasse"), first.headers["Authorization"])
            val second = s.takeRequest()
            assertEquals("jeton42", second.headers[TransmissionClient.SESSION])
            val json = Json.parseToJsonElement(second.body!!.utf8()).jsonObject
            assertEquals("torrent-add", json["method"]!!.jsonPrimitive.content)
            val a = json["arguments"]!!.jsonObject
            assertEquals(Base64.getEncoder().encodeToString(torrent), a["metainfo"]!!.jsonPrimitive.content)
            assertEquals("/films", a["download-dir"]!!.jsonPrimitive.content)
            assertEquals("true", a["paused"]!!.jsonPrimitive.content)
            assertEquals("hd", a["labels"]!!.jsonArray[0].jsonPrimitive.content)
        }
    }

    @Test fun transmissionDuplicateIsASuccess() = runTest {
        server(ok("""{"result":"success","arguments":{"torrent-duplicate":{"id":1}}}""")).use { s ->
            val r = Seedboxes.client(cfg(SeedboxKind.TRANSMISSION, s), http).sendMagnet("magnet:?xt=urn:btih:00", SendOptions())
            assertEquals(SendResult.Duplicate, r)
            val a = Json.parseToJsonElement(s.takeRequest().body!!.utf8()).jsonObject["arguments"]!!.jsonObject
            assertEquals("magnet:?xt=urn:btih:00", a["filename"]!!.jsonPrimitive.content)
        }
    }

    @Test fun transmissionReadsItsDefaultFolder() = runTest {
        server(ok("""{"result":"success","arguments":{"version":"4.1.0","download-dir":"/srv/dl"}}""")).use { s ->
            val info = Seedboxes.client(cfg(SeedboxKind.TRANSMISSION, s, user = "", secret = ""), http).test()
            assertEquals("Transmission 4.1.0", info.version)
            assertEquals("/srv/dl", info.defaultFolder)
            assertEquals(null, s.takeRequest().headers["Authorization"])
        }
    }

    @Test fun transmissionWrongPassword() = runTest {
        server(code(401)).use { s ->
            val e = assertThrows(SeedboxException::class.java) {
                kotlinx.coroutines.runBlocking { Seedboxes.client(cfg(SeedboxKind.TRANSMISSION, s), http).test() }
            }
            assertTrue(e.message!!.contains("mot de passe"))
        }
    }

    // ---- Deluge ----

    private fun rpc(result: String) = ok("""{"result":$result,"error":null,"id":1}""")

    @Test fun delugeLogsInConnectsTheDaemonAndAdds() = runTest {
        server(
            ok("""{"result":true,"error":null,"id":1}""", "Set-Cookie" to "_session_id=s3ss; Path=/json"),
            rpc("false"), rpc("""[["hostid1","127.0.0.1",58846,"localclient"]]"""), rpc("""["core.add_torrent_file"]"""),
            rpc("\"abcdef\""), rpc("null"), rpc("null"),
        ).use { s ->
            val r = Seedboxes.client(cfg(SeedboxKind.DELUGE, s, user = ""), http)
                .sendTorrent(torrent, "a.torrent", SendOptions(folder = "/dl", label = "films", paused = true))
            assertEquals(SendResult.Added, r)
            val login = Json.parseToJsonElement(s.takeRequest().body!!.utf8()).jsonObject
            assertEquals("auth.login", login["method"]!!.jsonPrimitive.content)
            assertEquals("motdepasse", login["params"]!!.jsonArray[0].jsonPrimitive.content)
            assertEquals("_session_id=s3ss", s.takeRequest().headers["Cookie"])
            s.takeRequest()
            val connect = Json.parseToJsonElement(s.takeRequest().body!!.utf8()).jsonObject
            assertEquals("web.connect", connect["method"]!!.jsonPrimitive.content)
            assertEquals("hostid1", connect["params"]!!.jsonArray[0].jsonPrimitive.content)
            val add = Json.parseToJsonElement(s.takeRequest().body!!.utf8()).jsonObject
            assertEquals("core.add_torrent_file", add["method"]!!.jsonPrimitive.content)
            val p = add["params"]!!.jsonArray
            assertEquals("a.torrent", p[0].jsonPrimitive.content)
            assertEquals(Base64.getEncoder().encodeToString(torrent), p[1].jsonPrimitive.content)
            assertEquals("/dl", p[2].jsonObject["download_location"]!!.jsonPrimitive.content)
            assertEquals("true", p[2].jsonObject["add_paused"]!!.jsonPrimitive.content)
            val labelAdd = Json.parseToJsonElement(s.takeRequest().body!!.utf8()).jsonObject
            assertEquals("label.add", labelAdd["method"]!!.jsonPrimitive.content)
            val label = Json.parseToJsonElement(s.takeRequest().body!!.utf8()).jsonObject
            assertEquals("label.set_torrent", label["method"]!!.jsonPrimitive.content)
            assertEquals("films", label["params"]!!.jsonArray[1].jsonPrimitive.content)
        }
    }

    @Test fun delugeWrongPassword() = runTest {
        server(rpc("false")).use { s ->
            val e = assertThrows(SeedboxException::class.java) {
                kotlinx.coroutines.runBlocking { Seedboxes.client(cfg(SeedboxKind.DELUGE, s), http).test() }
            }
            assertTrue(e.message!!.contains("mot de passe"))
        }
    }

    @Test fun delugeDuplicateIsASuccess() = runTest {
        server(
            ok("""{"result":true,"error":null,"id":1}""", "Set-Cookie" to "_session_id=x"), rpc("true"),
            ok("""{"result":null,"error":{"message":"Torrent already in session (abc).","code":4},"id":3}"""),
        ).use { s ->
            val r = Seedboxes.client(cfg(SeedboxKind.DELUGE, s), http).sendMagnet("magnet:?xt=urn:btih:00", SendOptions())
            assertEquals(SendResult.Duplicate, r)
        }
    }

    // ---- rTorrent ----

    private fun xml(value: String) = ok("<?xml version=\"1.0\"?><methodResponse><params><param><value>$value</value></param></params></methodResponse>")

    @Test fun rtorrentLoadsTheRawTorrentWithFolderAndLabel() = runTest {
        server(xml("<i4>0</i4>")).use { s ->
            val c = SeedboxConfig("1", "R", SeedboxKind.RTORRENT, s.url("/RPC2").toString(), "utilisateur", "motdepasse")
            assertEquals(SendResult.Added, Seedboxes.client(c, http).sendTorrent(torrent, "a.torrent", SendOptions(folder = "/home/films", label = "HD")))
            val r = s.takeRequest()
            assertEquals("/RPC2", r.url.encodedPath)
            assertEquals(okhttp3.Credentials.basic("utilisateur", "motdepasse", Charsets.UTF_8), r.headers["Authorization"])
            val body = r.body!!.utf8()
            assertTrue(body.contains("<methodName>load.raw_start</methodName>"))
            assertTrue(body.contains("<param><value><string></string></value></param>"))
            assertTrue(body.contains("<base64>" + Base64.getEncoder().encodeToString(torrent) + "</base64>"))
            assertTrue(body.contains("<string>d.directory.set=\"/home/films\"</string>"))
            assertTrue(body.contains("<string>d.custom1.set=\"HD\"</string>"))
        }
    }

    @Test fun rtorrentMagnetPausedAndFaults() = runTest {
        server(
            xml("<i4>0</i4>"),
            ok("<?xml version=\"1.0\"?><methodResponse><fault><value><struct><member><name>faultCode</name><value><i4>-503</i4></value></member><member><name>faultString</name><value><string>Could not find info-hash.</string></value></member></struct></value></fault></methodResponse>"),
        ).use { s ->
            val c = Seedboxes.client(SeedboxConfig("1", "R", SeedboxKind.RTORRENT, s.url("/RPC2").toString()), http)
            c.sendMagnet("magnet:?xt=urn:btih:00&dn=a&b", SendOptions(paused = true))
            val body = s.takeRequest().body!!.utf8()
            assertTrue(body.contains("<methodName>load.normal</methodName>"))
            assertTrue(body.contains("magnet:?xt=urn:btih:00&amp;dn=a&amp;b"))
            val e = assertThrows(SeedboxException::class.java) { kotlinx.coroutines.runBlocking { c.test() } }
            assertTrue(e.message!!.contains("Could not find info-hash."))
        }
    }

    @Test fun rtorrentValuesCannotEscapeTheirQuotes() = runTest {
        server(xml("<i4>0</i4>")).use { s ->
            val c = Seedboxes.client(SeedboxConfig("1", "R", SeedboxKind.RTORRENT, s.url("/RPC2").toString()), http)
            c.sendMagnet("magnet:?xt=urn:btih:00", SendOptions(folder = "C:\\dl\\", label = "a\\\"b"))
            val body = s.takeRequest().body!!.utf8()
            assertTrue(body, body.contains("<string>d.directory.set=\"C:\\\\dl\\\\\"</string>"))
            assertTrue(body, body.contains("<string>d.custom1.set=\"a\\\\\\\"b\"</string>"))
            assertThrows(SeedboxException::class.java) { kotlinx.coroutines.runBlocking { c.sendMagnet("magnet:?xt=urn:btih:00", SendOptions(folder = "a\nb")) } }
        }
    }

    // ---- aria2 ----

    @Test fun aria2SendsTheTokenFirst() = runTest {
        server(ok("""{"jsonrpc":"2.0","id":"partage","result":"2089b05ecca3d829"}""")).use { s ->
            val c = SeedboxConfig("1", "A", SeedboxKind.ARIA2, s.url("/").toString(), secret = "s3cret")
            Seedboxes.client(c, http).sendTorrent(torrent, "a.torrent", SendOptions(folder = "/dl", paused = true))
            val r = s.takeRequest()
            assertEquals("/jsonrpc", r.url.encodedPath)
            val j = Json.parseToJsonElement(r.body!!.utf8()).jsonObject
            assertEquals("aria2.addTorrent", j["method"]!!.jsonPrimitive.content)
            val p = j["params"]!!.jsonArray
            assertEquals("token:s3cret", p[0].jsonPrimitive.content)
            assertEquals(Base64.getEncoder().encodeToString(torrent), p[1].jsonPrimitive.content)
            assertEquals("/dl", p[3].jsonObject["dir"]!!.jsonPrimitive.content)
            assertEquals("true", p[3].jsonObject["pause"]!!.jsonPrimitive.content)
        }
    }

    @Test fun aria2WrongToken() = runTest {
        server(ok("""{"jsonrpc":"2.0","id":"partage","error":{"code":1,"message":"Unauthorized"}}""")).use { s ->
            val c = Seedboxes.client(SeedboxConfig("1", "A", SeedboxKind.ARIA2, s.url("/jsonrpc").toString(), secret = "x"), http)
            val e = assertThrows(SeedboxException::class.java) { kotlinx.coroutines.runBlocking { c.sendMagnet("magnet:?xt=urn:btih:00", SendOptions()) } }
            assertTrue(e.message!!.contains("jeton"))
        }
    }

    // ---- Flood ----

    @Test fun floodAuthenticatesThenAddsUrls() = runTest {
        server(
            ok("""{"success":true,"username":"utilisateur","level":10}""", "Set-Cookie" to "jwt=tok; Path=/; HttpOnly"),
            ok("[\"ABCDEF\"]"),
            MockResponse.Builder().code(202).body("[]").build(),
        ).use { s ->
            val c = Seedboxes.client(cfg(SeedboxKind.FLOOD, s), http)
            assertEquals(SendResult.Added, c.sendMagnet("magnet:?xt=urn:btih:00", SendOptions(folder = "/dl", label = "films", paused = true)))
            val auth = Json.parseToJsonElement(s.takeRequest().body!!.utf8()).jsonObject
            assertEquals("utilisateur", auth["username"]!!.jsonPrimitive.content)
            val add = s.takeRequest()
            assertEquals("/api/torrents/add-urls", add.url.encodedPath)
            assertEquals("jwt=tok", add.headers["Cookie"])
            val j = Json.parseToJsonElement(add.body!!.utf8()).jsonObject
            assertEquals("/dl", j["destination"]!!.jsonPrimitive.content)
            assertEquals("false", j["start"]!!.jsonPrimitive.content)
            assertEquals("films", j["tags"]!!.jsonArray[0].jsonPrimitive.content)
            assertThrows(SeedboxException::class.java) { kotlinx.coroutines.runBlocking { c.sendTorrent(torrent, "a.torrent", SendOptions()) } }
            assertEquals("/api/torrents/add-files", s.takeRequest().url.encodedPath)
        }
    }

    // ---- Synology ----

    @Test fun synologyLogsInWithoutCredentialsInTheAddressThenUploads() = runTest {
        server(
            // DSM 7: the APIs live in entry.cgi, as SYNO.API.Info says.
            ok("""{"data":{"SYNO.API.Auth":{"path":"entry.cgi","minVersion":1,"maxVersion":7},"SYNO.DownloadStation.Task":{"path":"DownloadStation/task.cgi","minVersion":1,"maxVersion":3}},"success":true}"""),
            ok("""{"data":{"sid":"SID42"},"success":true}"""),
            ok("""{"success":true}"""),
            ok("""{"success":true}"""),
        ).use { s ->
            val c = Seedboxes.client(cfg(SeedboxKind.SYNOLOGY, s), http)
            assertEquals(SendResult.Added, c.sendTorrent(torrent, "a.torrent", SendOptions(folder = "/downloads/films")))
            assertEquals("/webapi/query.cgi", s.takeRequest().url.encodedPath)
            val login = s.takeRequest()
            assertEquals("/webapi/entry.cgi", login.url.encodedPath)
            assertEquals(null, login.url.query)
            val form = login.body!!.utf8()
            assertTrue(form.contains("account=utilisateur") && form.contains("passwd=motdepasse") && form.contains("session=DownloadStation") && form.contains("format=sid"))
            val task = s.takeRequest()
            assertEquals("/webapi/DownloadStation/task.cgi", task.url.encodedPath)
            val body = task.body!!.utf8()
            assertEquals("SID42", part(body, "_sid"))
            assertEquals("downloads/films", part(body, "destination"))
            assertTrue(body.indexOf("name=\"file\"") > body.indexOf("name=\"destination\""))
            // The session is closed afterwards, so that they never pile up on the NAS.
            val logout = s.takeRequest()
            assertEquals("/webapi/entry.cgi", logout.url.encodedPath)
            assertTrue(logout.body!!.utf8().contains("method=logout") && logout.body!!.utf8().contains("_sid=SID42"))
        }
    }

    @Test fun synologyExplainsItsErrorCodes() = runTest {
        server(code(404), ok("""{"error":{"code":400},"success":false}""")).use { s ->
            val e = assertThrows(SeedboxException::class.java) { kotlinx.coroutines.runBlocking { Seedboxes.client(cfg(SeedboxKind.SYNOLOGY, s), http).test() } }
            assertTrue(e.message!!.contains("mot de passe"))
        }
        server(code(404), ok("""{"data":{"sid":"S"},"success":true}"""), ok("""{"error":{"code":403},"success":false}"""), ok("""{"success":true}""")).use { s ->
            val e = assertThrows(SeedboxException::class.java) {
                kotlinx.coroutines.runBlocking { Seedboxes.client(cfg(SeedboxKind.SYNOLOGY, s), http).sendMagnet("magnet:?xt=urn:btih:00", SendOptions(folder = "x")) }
            }
            assertTrue(e.message!!.contains("dossier"))
        }
    }

    // ---- Addresses ----

    @Test fun addressesAreCompletedAndPlainHttpStaysLocal() {
        assertEquals("https://box.example:8080/", Seedboxes.baseUrl("box.example:8080").toString())
        assertEquals("http://192.168.1.10:8080/", Seedboxes.baseUrl("192.168.1.10:8080").toString())
        assertEquals("http://192.168.1.20:9091/", Seedboxes.baseUrl("http://192.168.1.20:9091").toString())
        assertThrows(SeedboxException::class.java) { Seedboxes.baseUrl("http://box.example:8080") }
        assertThrows(SeedboxException::class.java) { Seedboxes.baseUrl("pas une adresse") }
        assertEquals("/qbt/api/v2/app/version", Seedboxes.resolve(Seedboxes.baseUrl("https://h.example/qbt/"), "api/v2/app/version").encodedPath)
        assertFalse(Seedboxes.resolve(Seedboxes.baseUrl("https://h.example/"), "json").encodedPath.contains("//"))
    }
}
