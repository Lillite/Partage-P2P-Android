package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.SendOptions
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * LE-42: Transmission, both protocols. The fake answers like Transmission 4.1 (JSON-RPC 2.0,
 * snake_case, version header on the 409) or 4.0 (older protocol, camelCase and kebab-case).
 * Real daemons of both versions are driven by [RemoteInteropTest] in the CI.
 */
class RemoteTransmissionTest {
    private val http = OkHttpClient()

    private class Fake(val modern: Boolean, val token: String = "tok1") : Dispatcher() {
        val calls = CopyOnWriteArrayList<JsonObject>()
        val seen = CopyOnWriteArrayList<RecordedRequest>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            seen += request
            if (request.headers["X-Transmission-Session-Id"] != token) {
                val b = MockResponse.Builder().code(409).addHeader("X-Transmission-Session-Id", token)
                if (modern) b.addHeader("X-Transmission-Rpc-Version", "6.0.0")
                return b.build()
            }
            val o = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
            calls += o
            val method = o["method"]!!.jsonPrimitive.content
            val result = if (modern) modernResult(method) else legacyResult(method)
            val body = if (modern) """{"jsonrpc":"2.0","id":${o["id"]},"result":$result}""" else """{"result":"success","arguments":$result}"""
            return MockResponse.Builder().code(200).body(body).build()
        }

        fun modernResult(m: String) = MODERN[m] ?: "{}"

        fun legacyResult(m: String) = LEGACY[m] ?: "{}"

        companion object {
            val MODERN = mapOf(
                "session_get" to """{"version":"4.1.0 (abc)","alt_speed_enabled":false,"speed_limit_down_enabled":true,"speed_limit_down":500,"speed_limit_up_enabled":false,"speed_limit_up":10,"download_dir_free_space":4242}""",
                "session_stats" to """{"download_speed":1000,"upload_speed":200}""",
                "torrent_get" to """{"torrents":[{"hash_string":"aa","name":"Film","size_when_done":1000,"percent_done":0.25,"rate_download":10,"rate_upload":1,"status":4,
                    "error":0,"eta":-1,"peers_getting_from_us":1,"peers_sending_to_us":2,"upload_ratio":-1,"added_date":5,"labels":["films"],"metadata_percent_complete":1,
                    "files":[{"name":"Film/a.mkv","length":900,"bytes_completed":900},{"name":"Film/b.nfo","length":100,"bytes_completed":0}],
                    "file_stats":[{"wanted":true,"priority":1},{"wanted":false,"priority":0}],
                    "tracker_stats":[{"announce":"udp://t.example:6969","has_announced":true,"last_announce_succeeded":true,"leecher_count":-1,"seeder_count":4,"last_announce_result":"Success"},
                    {"announce":"udp://u.example:6969","has_announced":false,"last_announce_succeeded":false,"leecher_count":-1,"seeder_count":-1,"last_announce_result":""}],
                    "peers":[{"address":"1.2.3.4","port":51413,"client_name":"Transmission 4.1","progress":0.5,"rate_to_client":7,"rate_to_peer":8,"flag_str":"DE"}]}]}""",
                "torrent_add" to """{"torrent_added":{"hash_string":"cc"}}""",
            )

            val LEGACY = mapOf(
                "session-get" to """{"version":"4.0.5 (a6fe2a64aa)","alt-speed-enabled":true,"alt-speed-down":50,"alt-speed-up":20,"speed-limit-down-enabled":false,"speed-limit-down":0,"download-dir-free-space":77}""",
                "session-stats" to """{"downloadSpeed":3,"uploadSpeed":4}""",
                "torrent-get" to """{"torrents":[{"hashString":"bb","name":"Disque","sizeWhenDone":20,"percentDone":1,"rateDownload":0,"rateUpload":0,"status":6,"error":0,
                    "eta":-2,"uploadRatio":1.5,"addedDate":6,"labels":[],"metadataPercentComplete":1}]}""",
                "torrent-add" to """{"torrent-duplicate":{"hashString":"bb"}}""",
            )
        }

        fun params(method: String): JsonObject? = calls.lastOrNull { it["method"]!!.jsonPrimitive.content == method }?.let { (it["params"] ?: it["arguments"]) as JsonObject }
    }

    private fun client(s: MockWebServer, user: String = "", pass: String = "") =
        Remotes.client(SeedboxConfig("t", "PC", SeedboxKind.TRANSMISSION, s.url("/").toString(), user, pass), http = http)!!

    @Test fun jsonRpc2IsSpokenWhenTheServerSaysSo() = runTest {
        val fake = Fake(modern = true)
        serve(fake).use { s ->
            val c = client(s, "moi", "mdp")
            val st = c.status()
            assertEquals("Transmission 4.1.0", st.version)
            assertEquals("JSON-RPC 2.0", st.protocol)
            assertEquals(500_000L, st.downLimit) // kB/s
            assertEquals(0L, st.upLimit) // limit set but off
            assertEquals(4242L, st.freeSpace)
            val t = c.torrents().single()
            assertEquals("aa", t.hash)
            assertEquals(RemoteState.DOWNLOADING, t.state)
            assertNull(t.eta)
            assertEquals(0.0, t.ratio, 0.0)
            assertEquals("films", t.category)
            assertTrue(fake.calls.all { it["jsonrpc"]!!.jsonPrimitive.content == "2.0" && it["method"]!!.jsonPrimitive.content.contains('_') })
            assertTrue(fake.seen.all { it.url.encodedPath == "/transmission/rpc" })
            assertTrue(fake.seen.all { it.headers["Authorization"]!!.startsWith("Basic ") })
        }
    }

    @Test fun theOlderProtocolIsSpokenToTransmission40() = runTest {
        val fake = Fake(modern = false)
        serve(fake).use { s ->
            val c = client(s)
            val st = c.status()
            assertEquals("Transmission 4.0.5", st.version)
            assertEquals("RPC", st.protocol)
            assertTrue(st.altSpeed)
            assertEquals(50_000L, st.downLimit) // the turtle's limit is the one in force
            val t = c.torrents().single()
            assertEquals(RemoteState.SEEDING, t.state)
            assertTrue(t.complete)
            assertEquals(1.5, t.ratio, 0.0)
            // the asked fields were renamed for the old server
            val fields = fake.params("torrent-get")!!["fields"].toString()
            assertTrue(fields, "hashString" in fields && "percentDone" in fields && "hash_string" !in fields)
            assertTrue(fake.calls.none { it.containsKey("jsonrpc") })
            c.addMagnet("magnet:?xt=urn:btih:bb", SendOptions())
        }
    }

    @Test fun actionsUseTheRightNamesInBothProtocols() = runTest {
        for (modern in listOf(true, false)) {
            val fake = Fake(modern)
            serve(fake).use { s ->
                val c = client(s)
                c.remove(listOf("aa"), deleteFiles = true)
                c.setTorrentLimits(listOf("aa"), 1500, 0)
                c.setGlobalLimits(0, 2000)
                c.setPriority("aa", listOf(1), RemotePriority.SKIP)
                c.setPriority("aa", listOf(0), RemotePriority.HIGH)
                fun m(x: String) = if (modern) x else x.replace('_', '-')
                assertEquals("true", fake.params(m("torrent_remove"))!![if (modern) "delete_local_data" else "delete-local-data"]!!.jsonPrimitive.content)
                val set = fake.calls.filter { it["method"]!!.jsonPrimitive.content == m("torrent_set") }.map { (it["params"] ?: it["arguments"]) as JsonObject }
                assertEquals("2", set[0][if (modern) "download_limit" else "downloadLimit"]!!.jsonPrimitive.content) // 1500 B/s rounded up to 2 kB/s
                assertEquals("false", set[0][if (modern) "upload_limited" else "uploadLimited"]!!.jsonPrimitive.content)
                assertTrue(set[1].containsKey(if (modern) "files_unwanted" else "files-unwanted"))
                assertTrue(set[2].containsKey(if (modern) "priority_high" else "priority-high"))
                val sess = fake.params(m("session_set"))!!
                if (modern) {
                    assertEquals("false", sess["speed_limit_down_enabled"]!!.jsonPrimitive.content)
                    assertEquals("2", sess["speed_limit_up"]!!.jsonPrimitive.content)
                } else {
                    // the 4.0 fake has « tortue » on: its alternative limits are the ones set, as qBittorrent does
                    assertEquals("2", sess["alt-speed-up"]!!.jsonPrimitive.content)
                    assertFalse(sess.containsKey("speed-limit-down-enabled"))
                }
            }
        }
    }

    @Test fun theDetailIsRead() = runTest {
        serve(Fake(modern = true)).use { s ->
            val c = client(s)
            val f = c.files("aa")
            assertEquals(listOf(RemotePriority.HIGH, RemotePriority.SKIP), f.map { it.priority })
            assertEquals(1.0, f[0].progress, 0.0)
            val (tr, never) = c.trackers("aa")
            assertEquals(RemoteTrackerState.WORKING, tr.status)
            // never announced yet: not « not working »
            assertEquals(RemoteTrackerState.NOT_CONTACTED, never.status)
            assertEquals(0, tr.peers) // -1 = unknown
            assertEquals("1.2.3.4:51413", c.peers("aa").single().address)
        }
    }

    @Test fun aRenewedTokenIsTakenAgain() = runTest {
        val fake = Fake(modern = true)
        serve(fake).use { s ->
            val c = client(s)
            c.torrents()
            val second = Fake(modern = true, token = "tok2")
            s.dispatcher = second
            c.torrents() // 409 with a new token, then the call again
            assertEquals(2, second.seen.size)
        }
    }

    @Test fun anErrorOfTheServerIsSaid() = runTest {
        MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.headers["X-Transmission-Session-Id"] == null) {
                        MockResponse.Builder().code(409).addHeader("X-Transmission-Session-Id", "t").addHeader("X-Transmission-Rpc-Version", "6.0.0").build()
                    } else {
                        MockResponse.Builder().body("""{"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"Invalid params","data":{"error_string":"invalid or corrupt torrent file"}}}""").build()
                    }
            }
            start()
        }.use { s ->
            val e = runCatching { client(s).addTorrent(byteArrayOf(1), "x.torrent", SendOptions()) }.exceptionOrNull()
            assertTrue(e?.message, e?.message?.contains("invalid or corrupt torrent file") == true)
        }
    }

    @Test fun pureHelpers() {
        assertTrue(speaksJsonRpc("6.0.0"))
        assertFalse(speaksJsonRpc("5.4.0"))
        assertFalse(speaksJsonRpc(null))
        assertEquals(RemoteState.METADATA, trState(4, 0.5))
        assertEquals(RemoteState.CHECKING, trState(2, 1.0))
        assertEquals(RemoteState.QUEUED, trState(5, 1.0))
        // a label or a hash is never renamed, only keys and asked fields
        val legacy = toLegacy(Json.parseToJsonElement("""{"labels":["hash_string"],"fields":["hash_string"],"ids":["percent_done"]}""")).toString()
        assertEquals("""{"labels":["hash_string"],"fields":["hashString"],"ids":["percent_done"]}""", legacy)
    }
}
