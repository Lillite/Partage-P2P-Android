package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.TestPorts
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.bittorrent.web.WebAccess
import fr.lillite.partage.bittorrent.web.WebAuth
import fr.lillite.partage.bittorrent.web.WebServer
import fr.lillite.partage.bittorrent.web.WebTestKit
import fr.lillite.partage.bittorrent.web.WebTestKit.CRLF
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.Socket
import java.nio.file.Files
import kotlin.random.Random

/** The qBittorrent API over real HTTP, on the real engine (LE-14..LE-25). CI only: needs the native engine. */
class QbtApiEngineTest {
    private lateinit var root: File
    private lateinit var engine: TorrentEngine
    private lateinit var server: WebServer
    private var saved: BtSettings? = null
    private lateinit var sid: String

    /** The user's own settings when a test gives them, as the app does; the engine may run on others. */
    @Volatile private var user: BtSettings? = null

    private val hooks = object : QbtHooks {
        override fun settingsChanged(s: BtSettings) {
            saved = s
        }

        override val userSettings: BtSettings? get() = user

        override fun changeUserSettings(change: (BtSettings) -> BtSettings) {
            user = change(user!!)
        }
    }

    @Before fun up() {
        root = Files.createTempDirectory("qbtapi").toFile()
        engine = TorrentEngine(
            File(root, "data"),
            File(root, "dl"),
            BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false),
        )
        engine.start()
        val auth = WebAuth(WebAccess("motdepasse", guestPassword = "invite123"))
        val api = QbtApi(QbtContext(engine, hooks, File(root, "state")), auth)
        server = WebServer(0, bindAll = false, auth = auth, router = Router(api.routes))
        sid = login("motdepasse")
    }

    @After fun down() {
        server.close()
        engine.stop()
        root.deleteTree()
    }

    private fun login(pass: String): String {
        val a = WebTestKit.send(server.port, WebTestKit.post("/api/v2/auth/login", "username=admin&password=$pass"))
        assertEquals(a.body, 200, a.code)
        assertEquals("Ok.", a.body)
        return a.headers.getValue("set-cookie").substringBefore(';')
    }

    private fun get(path: String, cookie: String = sid) = WebTestKit.send(server.port, WebTestKit.get(path, "Cookie: $cookie"))

    private fun post(path: String, body: String = "", cookie: String = sid) =
        WebTestKit.send(server.port, WebTestKit.post(path, body, "Cookie: $cookie"))

    private fun json(path: String) = Json.parseToJsonElement(get(path).also { assertEquals(it.body, 200, it.code) }.body)

    /** Web API 2.14: torrents/add answers counts in JSON (200, 202 while pending, 409 when all fail). */
    private fun assertAddedOne(a: WebTestKit.Answer) {
        assertTrue(a.body, a.code == 200 || a.code == 202)
        val o = Json.parseToJsonElement(a.body).jsonObject
        assertEquals(a.body, 1, o["success_count"]!!.jsonPrimitive.int + o["pending_count"]!!.jsonPrimitive.int)
        assertEquals(a.body, 0, o["failure_count"]!!.jsonPrimitive.int)
    }

    /** multipart/form-data with a binary .torrent, as qbittorrent-api sends it. */
    private fun addFile(bytes: ByteArray, vararg fields: Pair<String, String>): WebTestKit.Answer {
        val b = "----qbt"
        val head = buildString {
            fields.forEach { (k, v) -> append("--$b$CRLF").append("""Content-Disposition: form-data; name="$k"""").append("$CRLF$CRLF$v$CRLF") }
            append("--$b$CRLF").append("""Content-Disposition: form-data; name="torrents"; filename="x.torrent"""").append(CRLF)
            append("Content-Type: application/x-bittorrent$CRLF$CRLF")
        }.toByteArray()
        val body = head + bytes + "$CRLF--$b--$CRLF".toByteArray()
        val req = WebTestKit.http(
            "POST /api/v2/torrents/add HTTP/1.1", "Host: 127.0.0.1", "Connection: close", "Cookie: $sid",
            "Content-Type: multipart/form-data; boundary=$b", "Content-Length: ${body.size}",
        ).toByteArray() + body
        return Socket("127.0.0.1", server.port).use { s ->
            s.soTimeout = 10_000
            s.getOutputStream().apply {
                write(req)
                flush()
            }
            WebTestKit.read(s.getInputStream())
        }
    }

    private fun torrent(): Pair<String, ByteArray> {
        val dir = File(root, "src/pack").apply { mkdirs() }
        File(dir, "a.bin").writeBytes(Random(3).nextBytes(300_000))
        File(dir, "b.bin").writeBytes(Random(4).nextBytes(100_000))
        val bytes = TorrentBuilder().path(dir).generate().entry().bencode()
        val v1 = org.libtorrent4j.TorrentInfo(bytes).infoHashes().v1.toHex()
        return v1 to bytes
    }

    private fun waitFor(seconds: Int, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(250)
        }
        throw AssertionError("Délai dépassé : $what")
    }

    private fun info(hash: String): JsonObject = json("/api/v2/torrents/info?hashes=$hash").jsonArray.single().jsonObject

    /** LE-14, LE-15: login, versions, preferences read and written (and saved by the app), refused without a session. */
    @Test fun le14Le15AuthAppAndPreferences() {
        assertEquals("v5.3.1", get("/api/v2/app/version").body)
        assertEquals("2.16.2", get("/api/v2/app/webapiVersion").body)
        assertEquals(401, WebTestKit.send(server.port, WebTestKit.post("/api/v2/auth/login", "password=faux")).code)
        // like qBittorrent: 403 without a session, so that clients sign in again
        assertEquals(403, WebTestKit.send(server.port, WebTestKit.get("/api/v2/app/version")).code)
        val prefs = json("/api/v2/app/preferences").jsonObject
        assertTrue(prefs.containsKey("listen_port"))
        assertEquals(200, post("/api/v2/app/setPreferences", "json=" + java.net.URLEncoder.encode("""{"dht":true,"dl_limit":4096}""", "UTF-8")).code)
        assertEquals(true, engine.settings.dht)
        assertEquals(4096, engine.settings.downloadLimit)
        assertEquals(4096, saved?.downloadLimit)
        // a guest reads but never writes
        val guest = login("invite123")
        assertEquals(200, get("/api/v2/torrents/info", guest).code)
        assertEquals(403, post("/api/v2/app/setPreferences", "json=%7B%7D", guest).code)
        assertEquals(200, post("/api/v2/auth/logout").code)
        assertEquals(403, get("/api/v2/torrents/info").code)
    }

    /** The engine slowed down for the moment (poor link, mobile data): a change saves only what it changes. */
    @Test fun settingsOfTheMomentAreNeverSaved() {
        val mine = engine.settings.copy(downloadLimit = 7_000, connectionsLimit = 900, altSpeed = false)
        user = mine
        engine.apply(mine.copy(altSpeed = true, connectionsLimit = 60, downloadLimit = 1_000))
        assertEquals(7_000, json("/api/v2/app/preferences").jsonObject["dl_limit"]!!.jsonPrimitive.int)
        // what a client reads, and may send back unchanged, is the saved limit
        engine.apply(engine.settings.copy(altSpeed = false))
        assertEquals("7000", get("/api/v2/transfer/downloadLimit").body)
        engine.apply(engine.settings.copy(altSpeed = true))
        // the turtle that the client sees turned on is turned off
        assertEquals(200, post("/api/v2/transfer/toggleSpeedLimitsMode").code)
        assertEquals(mine, user)
        assertEquals(200, post("/api/v2/app/setPreferences", "json=" + java.net.URLEncoder.encode("""{"dht":true}""", "UTF-8")).code)
        assertEquals(mine.copy(dht = true), user)
    }

    /** A hybrid torrent has padding files between its files: the file chosen by the client is the one changed. */
    @Test fun theChosenFileIsTheOneChanged() {
        val (hash, bytes) = torrent()
        assertAddedOne(addFile(bytes, "stopped" to "true", "filePriorities" to "1,0"))
        fun priorities() = json("/api/v2/torrents/files?hash=$hash").jsonArray.associate { f ->
            f.jsonObject["name"]!!.jsonPrimitive.content.substringAfterLast('/') to f.jsonObject["priority"]!!.jsonPrimitive.int
        }
        waitFor(30, "priorités de l'ajout") { priorities() == mapOf("a.bin" to 1, "b.bin" to 0) }
        val files = json("/api/v2/torrents/files?hash=$hash").jsonArray.associate { f ->
            f.jsonObject["name"]!!.jsonPrimitive.content.substringAfterLast('/') to f.jsonObject["index"]!!.jsonPrimitive.int
        }
        assertTrue("$files : pas de fichier de remplissage, l'essai ne prouve rien", files.getValue("b.bin") > 1)
        assertEquals(200, post("/api/v2/torrents/filePrio", "hash=$hash&id=${files["b.bin"]}&priority=6").code)
        // at once after: the first change is not undone by the second
        assertEquals(200, post("/api/v2/torrents/filePrio", "hash=$hash&id=${files["a.bin"]}&priority=0").code)
        waitFor(30, "priorités changées") { priorities() == mapOf("a.bin" to 0, "b.bin" to 6) }
    }

    /** LE-18..LE-21: add a .torrent with options, read it back in every form, act on it, categories and tags. */
    @Test fun le18Le21TorrentLifecycle() {
        val (hash, bytes) = torrent()
        assertEquals(200, post("/api/v2/torrents/createCategory", "category=films&savePath=" + File(root, "films").absolutePath).code)
        assertEquals(409, post("/api/v2/torrents/createCategory", "category=films").code)
        assertEquals(400, post("/api/v2/torrents/createCategory", "category=a//b").code)
        val add = addFile(bytes, "category" to "films", "tags" to "x,y", "stopped" to "true", "rename" to "Mon nom", "savepath" to File(root, "src").absolutePath)
        assertAddedOne(add)
        waitFor(30, "torrent visible") { info(hash)["hash"]!!.jsonPrimitive.content == hash }
        val row = info(hash)
        assertEquals("Mon nom", row["name"]!!.jsonPrimitive.content)
        assertEquals("films", row["category"]!!.jsonPrimitive.content)
        assertEquals("x, y", row["tags"]!!.jsonPrimitive.content)
        assertTrue(row["state"]!!.jsonPrimitive.content.startsWith("stopped") || row["state"]!!.jsonPrimitive.content.startsWith("checking"))
        assertEquals(1, json("/api/v2/torrents/info?category=films").jsonArray.size)
        assertEquals(0, json("/api/v2/torrents/info?tag=z").jsonArray.size)
        val props = json("/api/v2/torrents/properties?hash=$hash").jsonObject
        assertEquals(hash, props["infohash_v1"]!!.jsonPrimitive.content)
        val files = json("/api/v2/torrents/files?hash=$hash").jsonArray
        assertEquals(2, files.size)
        // a new name never leaves the torrent's folder, a folder never goes into the app's data
        assertEquals(400, post("/api/v2/torrents/renameFile", "hash=$hash&oldPath=pack/a.bin&newPath=../../x.bin").code)
        assertEquals(400, post("/api/v2/torrents/setLocation", "hashes=$hash&location=" + "a%0Ab").code)
        // PN-34: nothing of the user's is replaced, by a move or by a new name
        val mine = File(root, "pris/pack/a.bin").also { it.parentFile!!.mkdirs() }.apply { writeText("à moi") }
        assertEquals(409, post("/api/v2/torrents/setLocation", "hashes=$hash&location=" + File(root, "pris").absolutePath).code)
        assertEquals(409, post("/api/v2/torrents/renameFile", "hash=$hash&oldPath=pack/a.bin&newPath=pack/b.bin").code)
        assertEquals("à moi", mine.readText())
        val trackers = json("/api/v2/torrents/trackers?hash=$hash").jsonArray
        assertEquals("** [DHT] **", trackers[0].jsonObject["url"]!!.jsonPrimitive.content)
        assertTrue(json("/api/v2/torrents/pieceHashes?hash=$hash").jsonArray.isNotEmpty())
        assertEquals(200, get("/api/v2/torrents/export?hash=$hash").code)
        // start: the data is already there, so it checks then seeds
        assertEquals(200, post("/api/v2/torrents/start", "hashes=$hash").code)
        waitFor(60, "seeding") { engine.torrents.value.any { it.v1Hash == hash && it.state == TransferState.SEEDING } }
        assertTrue(json("/api/v2/torrents/pieceStates?hash=$hash").jsonArray.all { it.jsonPrimitive.int == 2 })
        assertEquals(200, post("/api/v2/torrents/stop", "hashes=$hash").code)
        waitFor(20, "stopped") { info(hash)["state"]!!.jsonPrimitive.content == "stoppedUP" }
        assertEquals(200, post("/api/v2/torrents/addTags", "hashes=all&tags=z").code)
        assertEquals(1, json("/api/v2/torrents/info?tag=z").jsonArray.size)
        assertEquals(200, post("/api/v2/torrents/deleteTags", "tags=z").code)
        assertTrue("z" !in json("/api/v2/torrents/tags").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(200, post("/api/v2/torrents/setDownloadLimit", "hashes=$hash&limit=1000").code)
        waitFor(10, "limit") { json("/api/v2/torrents/downloadLimit?hashes=$hash").jsonObject[hash]!!.jsonPrimitive.int == 1000 }
        assertEquals(200, post("/api/v2/torrents/filePrio", "hash=$hash&id=0&priority=0").code)
        waitFor(10, "priority") { json("/api/v2/torrents/files?hash=$hash").jsonArray.any { it.jsonObject["priority"]!!.jsonPrimitive.int == 0 } }
        assertEquals(409, post("/api/v2/torrents/filePrio", "hash=$hash&id=9&priority=1").code)
        assertEquals(200, post("/api/v2/torrents/removeCategories", "categories=films").code)
        waitFor(10, "category gone") { info(hash)["category"]!!.jsonPrimitive.content.isEmpty() }
        assertEquals(200, post("/api/v2/torrents/delete", "hashes=$hash&deleteFiles=false").code)
        waitFor(20, "deleted") { json("/api/v2/torrents/info").jsonArray.isEmpty() }
        assertTrue("files kept", File(root, "src/pack/a.bin").isFile)
    }

    /** LE-17, LE-22, LE-25: sync/maindata full then diff, the log, an unknown method logged and refused. */
    @Test fun le17Le22Le25SyncLogAndUnknown() {
        val first = json("/api/v2/sync/maindata").jsonObject
        assertEquals("true", first["full_update"]!!.jsonPrimitive.content)
        assertTrue(first["server_state"]!!.jsonObject.containsKey("connection_status"))
        val (hash, bytes) = torrent()
        assertAddedOne(addFile(bytes, "stopped" to "true"))
        waitFor(30, "added") { engine.torrents.value.any { it.v1Hash == hash } }
        val next = json("/api/v2/sync/maindata?rid=" + first["rid"]!!.jsonPrimitive.int).jsonObject
        assertEquals(null, next["full_update"])
        assertTrue(next["torrents"]!!.jsonObject.containsKey(hash))
        val peers = json("/api/v2/sync/torrentPeers?hash=$hash").jsonObject
        assertEquals("true", peers["full_update"]!!.jsonPrimitive.content)
        assertTrue(json("/api/v2/log/main").jsonArray.isNotEmpty())
        assertTrue(json("/api/v2/log/main?normal=false&info=false&warning=false&critical=false").jsonArray.isEmpty())
        assertEquals(JsonArray(emptyList()), json("/api/v2/log/peers"))
        assertEquals(404, get("/api/v2/torrents/nimportequoi").code)
        assertTrue(fr.lillite.partage.core.Journal.ring().any { "torrents/nimportequoi" in it.message })
        assertEquals(405, get("/api/v2/torrents/stop?hashes=all").code)
        // no RSS hook in this test: a clear 409, never a crash
        assertEquals(409, get("/api/v2/rss/items").code)
    }

    /** The creator neither reads nor writes inside the app's own data. */
    @Test fun aCreatedTorrentIsNeverWrittenInTheAppData() {
        val source = File(root, "dl/film.bin").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(20_000))
        }
        val auth = WebAuth(WebAccess("motdepasse"))
        val private = object : QbtHooks by hooks {
            override val privateDirs = listOf(File(root, "data"))
        }
        WebServer(0, bindAll = false, auth = auth, router = Router(QbtApi(QbtContext(engine, private, File(root, "state2")), auth).routes)).use { s ->
            val login = WebTestKit.send(s.port, WebTestKit.post("/api/v2/auth/login", "username=admin&password=motdepasse"))
            val cookie = login.headers.getValue("set-cookie").substringBefore(';')
            fun create(out: File) = WebTestKit.send(
                s.port,
                WebTestKit.post("/api/v2/torrentcreator/addTask", "sourcePath=${source.path}&torrentFilePath=${out.path}", "Cookie: $cookie"),
            ).code
            assertEquals(403, create(File(root, "data/reglages.json")))
            assertEquals(200, create(File(root, "dl/film.torrent")))
        }
    }
}
