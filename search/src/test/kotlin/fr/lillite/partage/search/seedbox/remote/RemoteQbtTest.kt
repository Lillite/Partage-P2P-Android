package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * LE-38..LE-41: the qBittorrent remote against a fake server answering as the WebUI API documents
 * it (4.x and 5.x). The real qbittorrent-nox is driven by [RemoteInteropTest] in the CI.
 */
class RemoteQbtTest {
    private val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()

    /** A fake qBittorrent of Web API [webApi]; every request is kept. */
    private class Fake(val webApi: String) : Dispatcher() {
        val seen = CopyOnWriteArrayList<RecordedRequest>()
        var altMode = "0"

        override fun dispatch(request: RecordedRequest): MockResponse {
            seen += request
            val path = request.url.encodedPath.removePrefix("/api/v2/")
            if (path == "auth/login") return MockResponse.Builder().code(200).body("Ok.").addHeader("Set-Cookie", "SID=s1; HttpOnly; path=/").build()
            if (path == "transfer/toggleSpeedLimitsMode") altMode = if (altMode == "1") "0" else "1"
            val body = when (path) {
                "app/webapiVersion" -> webApi
                "transfer/speedLimitsMode" -> altMode
                else -> ANSWERS[path].orEmpty()
            }
            return MockResponse.Builder().code(200).body(body).build()
        }

        companion object {
            val ANSWERS = mapOf(
                "app/version" to "v5.1.2",
                "transfer/info" to """{"dl_info_speed":1200,"up_info_speed":300,"dl_rate_limit":0,"up_rate_limit":51200}""",
                "sync/maindata" to """{"server_state":{"free_space_on_disk":987654321}}""",
                "torrents/info" to """[{"hash":"aa","name":"Film","size":1000,"progress":0.5,"dlspeed":100,"upspeed":5,"state":"downloading","eta":8640000,
                    "num_leechs":2,"num_seeds":3,"ratio":0.1,"added_on":1700000000,"category":"films"},
                    {"hash":"bb","name":"Disque","size":20,"progress":1,"dlspeed":0,"upspeed":0,"state":"stoppedUP","eta":0}]""",
                "torrents/files" to """[{"index":0,"name":"Film/a.mkv","size":900,"progress":0.5,"priority":1},{"index":1,"name":"Film/b.nfo","size":100,"progress":0,"priority":0}]""",
                "torrents/trackers" to """[{"url":"** [DHT] **","status":2},{"url":"udp://t.example:6969/announce","status":4,"num_peers":7,"num_seeds":1,"msg":"timeout"}]""",
                "sync/torrentPeers" to """{"peers":{"1.2.3.4:51413":{"client":"qBittorrent 5.1","progress":0.25,"dl_speed":10,"up_speed":20,"flags":"D X"}}}""",
            )
        }

        fun posted(path: String) = seen.filter { it.url.encodedPath == "/api/v2/$path" }.map { it.body?.utf8().orEmpty() }
    }

    private fun client(s: MockWebServer) = Remotes.client(SeedboxConfig("1", "NAS", SeedboxKind.QBITTORRENT, s.url("/").toString(), "admin", "secret"), http = http)!!

    @Test fun theListAndTheStatusAreRead() = runTest {
        val fake = Fake("2.11.4")
        serve(fake).use { s ->
            val c = client(s)
            val st = c.status()
            assertEquals("qBittorrent v5.1.2", st.version)
            assertEquals(1200L, st.down)
            assertEquals(51200L, st.upLimit)
            assertEquals(987654321L, st.freeSpace)
            val list = c.torrents()
            assertEquals(listOf("aa", "bb"), list.map { it.hash })
            assertEquals(RemoteState.DOWNLOADING, list[0].state)
            assertEquals(null, list[0].eta) // qBittorrent's « infinite »
            assertEquals("films", list[0].category)
            assertEquals(RemoteState.STOPPED, list[1].state)
            assertTrue(list[1].complete)
            // signed in once, the session cookie and a Referer on every call (the WebUI's CSRF check)
            assertEquals(1, fake.seen.count { it.url.encodedPath == "/api/v2/auth/login" })
            fake.seen.filter { it.url.encodedPath != "/api/v2/auth/login" }.forEach {
                assertEquals("SID=s1", it.headers["Cookie"])
                assertTrue(it.headers["Referer"]!!.startsWith(s.url("/").toString()))
            }
        }
    }

    @Test fun startAndStopFollowTheWebApiVersion() = runTest {
        // qBittorrent 5.0 (Web API 2.11) renamed pause and resume
        for ((version, start, stop) in listOf(Triple("2.11.0", "torrents/start", "torrents/stop"), Triple("2.9.3", "torrents/resume", "torrents/pause"))) {
            val fake = Fake(version)
            serve(fake).use { s ->
                val c = client(s)
                c.start(listOf("aa", "bb"))
                c.stop(listOf("aa"))
                assertEquals(listOf("hashes=aa%7Cbb"), fake.posted(start))
                assertEquals(listOf("hashes=aa"), fake.posted(stop))
            }
        }
    }

    @Test fun everyActionSaysWhatTheApiExpects() = runTest {
        val fake = Fake("2.11.4")
        serve(fake).use { s ->
            val c = client(s)
            c.remove(listOf("aa"), deleteFiles = true)
            c.recheck(listOf("aa"))
            c.reannounce(listOf("aa"))
            c.setTorrentLimits(listOf("aa"), 100_000, 0)
            c.setGlobalLimits(0, 20_000)
            c.setPriority("aa", listOf(1), RemotePriority.HIGH)
            assertEquals(listOf("hashes=aa&deleteFiles=true"), fake.posted("torrents/delete"))
            assertEquals(listOf("hashes=aa"), fake.posted("torrents/recheck"))
            assertEquals(listOf("hashes=aa"), fake.posted("torrents/reannounce"))
            assertEquals(listOf("hashes=aa&limit=100000"), fake.posted("torrents/setDownloadLimit"))
            assertEquals(listOf("hashes=aa&limit=0"), fake.posted("torrents/setUploadLimit"))
            assertEquals(listOf("limit=0"), fake.posted("transfer/setDownloadLimit"))
            assertEquals(listOf("limit=20000"), fake.posted("transfer/setUploadLimit"))
            assertEquals(listOf("hash=aa&id=1&priority=6"), fake.posted("torrents/filePrio"))
        }
    }

    @Test fun theTurtleIsSetNotToggledBlindly() = runTest {
        val fake = Fake("2.11.4")
        serve(fake).use { s ->
            val c = client(s)
            c.setAltSpeed(true)
            c.setAltSpeed(true)
            assertEquals("1", fake.altMode)
            assertEquals(1, fake.posted("transfer/toggleSpeedLimitsMode").size)
            c.setAltSpeed(false)
            assertEquals("0", fake.altMode)
        }
    }

    @Test fun theDetailIsRead() = runTest {
        serve(Fake("2.11.4")).use { s ->
            val c = client(s)
            val files = c.files("aa")
            assertEquals(listOf(RemotePriority.NORMAL, RemotePriority.SKIP), files.map { it.priority })
            val trackers = c.trackers("aa")
            assertEquals(1, trackers.size) // DHT is not a tracker
            assertEquals(RemoteTrackerState.NOT_WORKING, trackers[0].status)
            assertEquals("timeout", trackers[0].message)
            val peers = c.peers("aa")
            assertEquals("1.2.3.4:51413", peers.single().address)
            assertEquals(20L, peers.single().up)
        }
    }

    @Test fun anApiKeyIsSentInsteadOfSigningIn() = runTest {
        val fake = Fake("2.13.0")
        serve(fake).use { s ->
            val c = Remotes.client(SeedboxConfig("1", "NAS", SeedboxKind.QBITTORRENT, s.url("/").toString(), "", "qbt_cle"), http = http)!!
            c.torrents()
            assertEquals(0, fake.seen.count { it.url.encodedPath == "/api/v2/auth/login" })
            assertEquals("Bearer qbt_cle", fake.seen.last().headers["Authorization"])
        }
    }

    @Test fun aRefusalIsSaidAsSuchNotAsUnreadable() = runTest {
        serve(object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.url.encodedPath == "/api/v2/auth/login") {
                    MockResponse.Builder().body("Ok.").addHeader("Set-Cookie", "SID=x; path=/").build()
                } else {
                    MockResponse.Builder().code(403).build()
                }
        }).use { s ->
            val e = runCatching { client(s).torrents() }.exceptionOrNull()
            assertTrue(e?.message, e?.message?.contains("illisible") == false && e.message!!.isNotBlank())
        }
    }

    @Test fun qbittorrentHasNoLowPriority() {
        serve(Fake("2.11.4")).use { s -> assertEquals(listOf(RemotePriority.SKIP, RemotePriority.NORMAL, RemotePriority.HIGH), client(s).priorities) }
    }

    @Test fun versionsCompareByNumber() {
        assertTrue(compareVersions(listOf(2, 11, 0), listOf(2, 11)) == 0)
        assertTrue(compareVersions(listOf(2, 9, 3), listOf(2, 11)) < 0)
        assertTrue(compareVersions(listOf(3), listOf(2, 11)) > 0)
    }
}
