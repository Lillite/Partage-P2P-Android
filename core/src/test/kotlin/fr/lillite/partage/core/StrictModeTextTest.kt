package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-7 : le trafic pair-à-pair en clair est attendu, seul le web en clair est une anomalie. */
class StrictModeTextTest {
    private fun dump(bytes: String) = "Detected cleartext network traffic from UID 1 to /192.0.2.1\n" +
        bytes.trim().split(Regex("\\s+")).chunked(16).mapIndexed { i, c -> "0x%08x ".format(i * 16) + c.joinToString(" ") + " ...." }.joinToString("\n")

    /** PF-D1 : débogage toujours ; version optimisée seulement avec le Journal détaillé. */
    @Test fun strictModeInDebugAndInTheOptimisedBuildWithTheDetailedLog() {
        assertTrue(StrictModeText.wanted(debuggable = true, detailedLog = false))
        assertTrue(StrictModeText.wanted(debuggable = true, detailedLog = true))
        assertTrue(StrictModeText.wanted(debuggable = false, detailedLog = true))
        assertFalse(StrictModeText.wanted(debuggable = false, detailedLog = false))
    }

    @Test fun udpDhtIsExpected() {
        // IPv4 + UDP to port 6881 (0x1AE1).
        val p = StrictModeText.packet(dump("45 00 00 8B 21 A9 40 00 40 11 6C A0 C0 00 02 05 C6 33 64 07 F4 DF 1A E1 00 77 AC A1 64 31 3A 61"))
        assertEquals(StrictModeText.Packet("UDP", 6881), p)
        assertFalse(StrictModeText.isPlainWeb(p))
    }

    @Test fun ssdpIsExpected() {
        val p = StrictModeText.packet(dump("45 00 00 80 F6 04 40 00 01 11 D3 6B C0 00 00 02 EF FF FF FA CB 43 07 6C 00 6C B0 7A"))
        assertEquals(StrictModeText.Packet("UDP", 1900), p)
    }

    @Test fun tcpHttpIsPlainWeb() {
        val p = StrictModeText.packet(dump("45 00 00 3C 00 00 40 00 40 06 00 00 C0 00 02 05 C0 00 02 06 C3 50 00 50 00 00 00 00"))
        assertEquals(StrictModeText.Packet("TCP", 80), p)
        assertTrue(StrictModeText.isPlainWeb(p))
    }

    @Test fun ipv6Udp() {
        val header = "60 00 00 00 00 20 11 40 " + "20 01 0D B8 " + "00 ".repeat(11) + "01 " + "20 01 0D B8 " + "00 ".repeat(11) + "02 "
        val p = StrictModeText.packet(dump(header + "C3 50 11 A3 00 20 00 00"))
        assertEquals(StrictModeText.Packet("UDP", 4515), p)
    }

    @Test fun noDump() {
        assertNull(StrictModeText.packet(null))
        assertNull(StrictModeText.packet("Detected cleartext network traffic"))
    }

    @Test fun labelsFitTheViolation() {
        assertEquals("ressource non fermée ou fuite", StrictModeText.meaning("LeakedClosableViolation"))
        assertEquals("trafic web non chiffré", StrictModeText.meaning("CleartextNetworkViolation"))
        assertEquals("mauvaise pratique signalée par Android", StrictModeText.meaning("QuelqueChoseViolation"))
    }

    @Test fun randomPeerPortsShareOneLine() {
        assertEquals("UDP/6881", StrictModeText.throttleKey(StrictModeText.Packet("UDP", 6881)))
        assertEquals("UDP/autre", StrictModeText.throttleKey(StrictModeText.Packet("UDP", 51234)))
        assertEquals(StrictModeText.throttleKey(StrictModeText.Packet("UDP", 40001)), StrictModeText.throttleKey(StrictModeText.Packet("UDP", 60002)))
        assertEquals("?", StrictModeText.throttleKey(null))
    }

    @Test fun throttleOncePerMinute() {
        var now = 0L
        val t = StrictModeText.Throttle(60_000) { now }
        assertTrue(t.allow("UDP/6881"))
        assertFalse(t.allow("UDP/6881"))
        assertTrue(t.allow("UDP/1900"))
        now = 60_000
        assertTrue(t.allow("UDP/6881"))
    }

    /** PF-D1 : Android 9 redémarre sur un signalement de trafic en clair tardif : détection dès Android 10. */
    @Test fun traficEnClairSurveilleDesAndroid10() {
        assertFalse(StrictModeText.cleartextCheck(28))
        assertTrue(StrictModeText.cleartextCheck(29))
        assertTrue(StrictModeText.cleartextCheck(37))
    }

    private fun http(request: String, port: String = "00 50"): String {
        val ip = "45 00 00 3C 00 00 40 00 40 06 00 00 C0 00 02 05 C0 00 02 06 "
        val tcp = "C3 50 $port 00 00 00 00 00 00 00 00 80 18 00 00 00 00 00 00 01 01 08 0A 00 00 00 00 00 00 00 00 "
        return dump(ip + tcp + request.toByteArray().joinToString(" ") { "%02X".format(it) })
    }

    /** DG-38 : l'annonce à un tracker HTTP est attendue, une page web en clair reste une anomalie. */
    @Test fun httpTrackerIsExpected() {
        val end = listOf("%01%02&port=6881 HTTP/1.1", "Host: tracker.example.org", "", "").joinToString("\r\n")
        for (r in listOf("GET /announce?info_hash=$end", "GET /cle/announce.php?a=1&info_hash=$end", "GET /scrape?info_hash=$end")) {
            val p = StrictModeText.packet(http(r))
            assertEquals(r, StrictModeText.Packet("TCP", 80, tracker = true), p)
            assertFalse(StrictModeText.isPlainWeb(p))
            assertEquals("tracker", StrictModeText.throttleKey(p))
        }
        for (r in listOf("GET /index.html HTTP/1.1\r\n", "GET /announce HTTP/1.1\r\nReferer: /announce?info_hash=1", "POST /announce?info_hash=1 HTTP/1.1", "")) {
            assertTrue(r, StrictModeText.isPlainWeb(StrictModeText.packet(http(r))))
        }
    }

    /** DG-57 : un pair qui écoute sur le port 80 ou 8080 n'est pas du web en clair. */
    @Test fun aPeerOnAWebPortIsExpected() {
        for (port in listOf("00 50", "1F 90")) {
            for (r in listOf("\u0013BitTorrent protocol", "\u0001\u0002\u0003\u0004\u0005")) {
                val p = StrictModeText.packet(http(r, port))
                assertTrue(p!!.peer)
                assertFalse(StrictModeText.isPlainWeb(p))
                assertEquals("TCP/autre", StrictModeText.throttleKey(p))
            }
            assertTrue(StrictModeText.isPlainWeb(StrictModeText.packet(http("GET / HTTP/1.1\r\n", port))))
        }
    }
}
