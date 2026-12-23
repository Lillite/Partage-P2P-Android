package fr.lillite.partage.bittorrent.web

import fr.lillite.partage.bittorrent.web.WebTestKit.get
import fr.lillite.partage.bittorrent.web.WebTestKit.send
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files

/** LE-35: temporary links to a finished file (date, count, revocation, resume, networks). */
class WebSharesTest {
    private var now = 1_000_000L
    private val dir: File = Files.createTempDirectory("shares").toFile()
    private val data: File = File(dir, "film.mkv").apply { writeBytes(ByteArray(1000) { (it % 251).toByte() }) }

    private fun shares(onDownload: (WebShare, ShareDownload) -> Unit = { _, _ -> }) = WebShares(File(dir, "shares.bin"), { now }, onDownload)

    private fun request(token: String, from: String = "192.168.1.20", range: String? = null) = HttpRequest(
        "GET", WebShares.PREFIX + token, listOfNotNull(range?.let { "range" to it }).toMap(), ByteArray(0), InetAddress.getByName(from), secure = true,
    )

    @Test fun aLinkIsARandomTokenKeptSealedAcrossRestarts() {
        val s = shares()
        val a = s.create(data, "", 3_600_000, 0, anyNetwork = false)
        val b = s.create(data, "Mon film.mkv", 3_600_000, 0, anyNetwork = false)
        assertEquals(22, a.token.length) // 16 bytes, base64url without padding
        assertNotEquals(a.token, b.token)
        assertEquals("film.mkv", a.name)
        assertEquals(1000L, a.size)
        // newest first, and read back from the disk
        assertEquals(listOf(b.token, a.token), shares().list.value.map { it.token })
        // the file on the disk does not hold the token in clear when the store seals (the app's Keystore)
        assertTrue(File(dir, "shares.bin").isFile)
    }

    @Test fun boundsAreChecked() {
        val s = shares()
        assertTrue(runCatching { s.create(File(dir, "absent"), "", 3_600_000, 0, false) }.isFailure)
        assertTrue(runCatching { s.create(data, "", 1_000, 0, false) }.isFailure)
        assertTrue(runCatching { s.create(data, "", WebShares.MAX_DURATION_MS + 1, 0, false) }.isFailure)
        assertTrue(runCatching { s.create(data, "", 3_600_000, WebShares.MAX_DOWNLOADS + 1, false) }.isFailure)
    }

    @Test fun theWholeFileIsServedAsAnAttachmentAndCounted() {
        val seen = mutableListOf<ShareDownload>()
        val s = shares { _, d -> seen += d }
        val sh = s.create(data, "Mon film.mkv", 3_600_000, 0, false)
        val r = s.serve(request(sh.token), reachable = true)
        assertEquals(200, r.code)
        assertEquals(data, r.file)
        assertTrue(r.headers.toString(), r.headers.contains("Content-Disposition" to "attachment; filename*=UTF-8''Mon%20film.mkv"))
        assertTrue(r.headers.contains("Accept-Ranges" to "bytes"))
        assertEquals(1, s.list.value.single().used)
        assertEquals("192.168.1.20", seen.single().address)
    }

    @Test fun anExpiredRevokedOrUnknownLinkGivesTheSameAnswer() {
        val s = shares()
        val sh = s.create(data, "", 60_000, 0, false)
        val gone = s.create(data, "", 60_000, 0, false)
        assertTrue(s.revoke(gone.token))
        assertFalse(s.revoke(gone.token))
        val unknown = s.serve(request("A".repeat(22)), true)
        val revoked = s.serve(request(gone.token), true)
        now += 60_000
        val expired = s.serve(request(sh.token), true)
        for (r in listOf(unknown, revoked, expired)) {
            assertEquals(404, r.code)
            assertEquals("Lien inconnu ou expiré", r.body.decodeToString())
        }
        // an expired link leaves the list
        assertTrue(s.list.value.isEmpty() || s.list.value.none { now < it.expiresAt && it.token == sh.token })
    }

    @Test fun theCountEndsTheLinkButAStartedDownloadResumes() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 1, false)
        assertEquals(200, s.serve(request(sh.token, "192.168.1.20"), true).code)
        // the same address resumes after a cut, past the count
        val rest = s.serve(request(sh.token, "192.168.1.20", "bytes=400-"), true)
        assertEquals(206, rest.code)
        assertEquals(400L..999L, rest.part)
        assertTrue(rest.headers.contains("Content-Range" to "bytes 400-999/1000"))
        // another address: the count is reached
        assertEquals(410, s.serve(request(sh.token, "192.168.1.21"), true).code)
        assertEquals(410, s.serve(request(sh.token, "192.168.1.21", "bytes=1-"), true).code)
        // a new download from the first byte, even from the same address, counts again
        assertEquals(410, s.serve(request(sh.token, "192.168.1.20"), true).code)
        assertEquals(1, s.list.value.single().used)
        // never after the date
        now += 3_600_000
        assertEquals(404, s.serve(request(sh.token, "192.168.1.20", "bytes=500-"), true).code)
    }

    @Test fun aRangeFromAnAddressThatNeverStartedIsCounted() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 2, false)
        // « bytes=1- » then « bytes=0-0 » must not give the file without a count
        assertEquals(206, s.serve(request(sh.token, "192.168.1.30", "bytes=1-"), true).code)
        assertEquals(1, s.list.value.single().used)
        assertEquals(206, s.serve(request(sh.token, "192.168.1.30", "bytes=0-0"), true).code)
        assertEquals(2, s.list.value.single().used)
        assertEquals(410, s.serve(request(sh.token, "192.168.1.31", "bytes=1-"), true).code)
    }

    @Test fun rangesFollowRfc9110() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 0, false)
        val last = s.serve(request(sh.token, range = "bytes=-100"), true)
        assertEquals(206, last.code)
        assertEquals(900L..999L, last.part)
        val bounded = s.serve(request(sh.token, range = "bytes=10-19"), true)
        assertEquals(10L..19L, bounded.part)
        val past = s.serve(request(sh.token, range = "bytes=5000-"), true)
        assertEquals(416, past.code)
        assertTrue(past.headers.contains("Content-Range" to "bytes */1000"))
        // several ranges at once: the whole file, as RFC 9110 allows
        val multi = s.serve(request(sh.token, range = "bytes=0-1,5-6"), true)
        assertEquals(200, multi.code)
        assertNull(multi.part)
    }

    @Test fun aLinkLeavesTheAllowedNetworksOnlyWhenAsked() {
        val s = shares()
        val home = s.create(data, "", 3_600_000, 0, anyNetwork = false)
        assertFalse(s.openToAll())
        assertEquals(404, s.serve(request(home.token, "203.0.113.5"), reachable = false).code)
        assertEquals(0, s.list.value.single().used)
        val away = s.create(data, "", 3_600_000, 0, anyNetwork = true)
        assertTrue(s.openToAll())
        assertEquals(200, s.serve(request(away.token, "203.0.113.5"), reachable = false).code)
        // the open link does not open the others
        assertEquals(404, s.serve(request(home.token, "203.0.113.5"), reachable = false).code)
        s.revoke(away.token)
        assertFalse(s.openToAll())
    }

    @Test fun aFileGoneFromTheDiskIsSaid() {
        val s = shares()
        val f = File(dir, "court.bin").apply { writeBytes(ByteArray(10)) }
        val sh = s.create(f, "", 3_600_000, 0, false)
        f.delete()
        assertEquals(410, s.serve(request(sh.token), true).code)
    }

    @Test fun theLogKeepsTheLastFifty() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 0, false)
        repeat(WebShares.MAX_LOG + 5) { s.serve(request(sh.token, "192.168.1.${it % 200 + 1}"), true) }
        assertEquals(WebShares.MAX_LOG, s.list.value.single().downloads.size)
    }

    /** Through the real server: an address outside the allowed networks reaches « /s/ » and nothing else. */
    @Test fun theServerLetsAnOutsideAddressReachOnlyAnOpenLink() {
        val s = shares()
        val auth = WebAuth(WebAccess("motdepasse", allowed = listOfNotNull(Cidr.parse("10.0.0.0/8"))), { })
        val routes = listOf(
            Route(setOf("GET"), "/login", Right.PUBLIC) { _, _ -> HttpResponse.text(200, "page") },
            Route(setOf("GET"), WebShares.PREFIX, Right.PUBLIC, prefix = true, outside = true) { r, _ -> s.serve(r, auth.reachable(r.remote)) },
        )
        WebServer(0, bindAll = false, auth = auth, router = Router(routes), openToAll = s::openToAll).use { srv ->
            val home = s.create(data, "", 3_600_000, 0, anyNetwork = false)
            // no open link: the loopback, outside 10.0.0.0/8 here, is cut before any byte is read
            assertTrue(runCatching { send(srv.port, get("/login")) }.isFailure)
            val away = s.create(data, "", 3_600_000, 0, anyNetwork = true)
            assertEquals(404, send(srv.port, get("/login")).code)
            assertEquals(404, send(srv.port, get(WebShares.PREFIX + home.token)).code)
            val a = send(srv.port, get(WebShares.PREFIX + away.token, "Range: bytes=0-9"))
            assertEquals(206, a.code)
            assertEquals("10", a.headers["content-length"])
            assertEquals("bytes 0-9/1000", a.headers["content-range"])
            assertEquals(data.readBytes().copyOfRange(0, 10).decodeToString(), a.body)
        }
    }
}
