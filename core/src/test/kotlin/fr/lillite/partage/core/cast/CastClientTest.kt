package fr.lillite.partage.core.cast

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** LG-13: the in-house Chromecast sender against a fake receiver speaking CASTV2 in TLS. */
class CastClientTest {
    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("attendu : $what")
            Thread.sleep(20)
        }
    }

    private fun payloads(r: FakeCastReceiver, ns: String) = r.got.filter { it.namespace == ns }.map { Json.parseToJsonElement(it.payload) as JsonObject }

    @Test
    fun launchesTheDefaultReceiverLoadsWithVttAndDrivesIt() {
        FakeCastReceiver().use { tv ->
            CastClient("127.0.0.1", tv.port, CastTrust(null)).use { c ->
                c.connect()
                val track = CastClient.Track(1, "http://192.168.1.10:8080/t/abc/sous-titres.vtt", "fr", "Français")
                c.load("http://192.168.1.10:8080/t/abc/film.mkv", "video/x-matroska", "Film", 42.0, listOf(track), showFirst = true)
                assertEquals("PLAYING", c.state.playerState)
                assertEquals(120.5, c.state.durationS!!, 0.0)
                val launch = payloads(tv, CastChannel.RECEIVER_NS).first()
                assertEquals("LAUNCH", launch["type"]!!.jsonPrimitive.content)
                assertEquals(CastClient.DEFAULT_MEDIA_RECEIVER, launch["appId"]!!.jsonPrimitive.content)
                // the media app is reached on its own transport, after a CONNECT to it
                assertTrue(tv.got.any { it.namespace == CastChannel.CONNECTION && it.destination == "web-1" })
                val load = payloads(tv, CastChannel.MEDIA).first { it["type"]!!.jsonPrimitive.content == "LOAD" }
                assertEquals(42.0, load["currentTime"]!!.jsonPrimitive.content.toDouble(), 0.0)
                val t = load["media"]!!.jsonObject["tracks"]!!.jsonArray.single().jsonObject
                assertEquals("text/vtt", t["trackContentType"]!!.jsonPrimitive.content)
                assertEquals("1", load["activeTrackIds"]!!.jsonArray.single().jsonPrimitive.content)

                c.pause()
                assertEquals("PAUSED", c.state.playerState)
                c.seek(90.0)
                assertEquals(90.0, c.state.positionS, 0.0)
                c.subtitles(null)
                val edit = payloads(tv, CastChannel.MEDIA).last()
                assertEquals("EDIT_TRACKS_INFO", edit["type"]!!.jsonPrimitive.content)
                assertEquals(0, edit["activeTrackIds"]!!.jsonArray.size)
                assertEquals("7", edit["mediaSessionId"]!!.jsonPrimitive.content)
                c.volume(1.7)
                val vol = payloads(tv, CastChannel.RECEIVER_NS).last()
                assertEquals(1.0, vol["volume"]!!.jsonObject["level"]!!.jsonPrimitive.content.toDouble(), 0.0)
                c.play()
                assertEquals("PLAYING", c.state.playerState)
            }
            waitFor("STOP de l'appli à la fermeture") { payloads(tv, CastChannel.RECEIVER_NS).any { it["type"]?.jsonPrimitive?.content == "STOP" } }
        }
    }

    @Test
    fun answersTheReceiversHeartbeat() {
        FakeCastReceiver().use { tv ->
            CastClient("127.0.0.1", tv.port, CastTrust(null)).use { c ->
                c.connect()
                waitFor("CONNECT") { tv.got.isNotEmpty() }
                tv.ping()
                waitFor("PONG") { payloads(tv, CastChannel.HEARTBEAT).any { it["type"]?.jsonPrimitive?.content == "PONG" } }
            }
        }
    }

    @Test
    fun aRefusedFileIsSaid() {
        FakeCastReceiver().use { tv ->
            tv.refuseLoad = true
            CastClient("127.0.0.1", tv.port, CastTrust(null)).use { c ->
                c.connect()
                val e = runCatching { c.load("http://192.168.1.10/f.mkv", "video/x-matroska", "f", 0.0, emptyList(), false) }.exceptionOrNull()
                assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("LOAD_FAILED"))
            }
        }
    }

    @Test
    fun theFirstCertificateIsKeptAndAChangedOneRefused() {
        val ks = CastTestTls.keyStore()
        FakeCastReceiver(ks).use { tv ->
            val trust = CastTrust(null)
            CastClient("127.0.0.1", tv.port, trust).use { it.connect() }
            assertEquals(CastTestTls.fingerprint(ks), trust.seen)
        }
        val renewed = CastTestTls.keyStore()
        FakeCastReceiver(renewed).use { tv ->
            val e = runCatching { CastClient("127.0.0.1", tv.port, CastTrust(CastTestTls.fingerprint(ks))).use { it.connect() } }.exceptionOrNull()
            assertNotNull(e)
            assertTrue(e!!.message.orEmpty(), e.message.orEmpty().contains("changé"))
            // the new fingerprint is given, for the person to keep it or not
            assertEquals(CastTestTls.fingerprint(renewed), (e as CastTrust.Changed).fingerprint)
            // kept: the same TV is reached again
            FakeCastReceiver(renewed).use { again -> CastClient("127.0.0.1", again.port, CastTrust(e.fingerprint)).use { it.connect() } }
        }
    }

    @Test
    fun aHostThatSaysNothingInTlsDoesNotHoldTheThread() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { mute ->
            val t0 = System.currentTimeMillis()
            val e = runCatching { CastClient("127.0.0.1", mute.localPort, CastTrust(null)).use { it.connect() } }.exceptionOrNull()
            assertTrue(e is java.io.IOException)
            assertTrue(System.currentTimeMillis() - t0 < 12_000)
        }
    }
}
