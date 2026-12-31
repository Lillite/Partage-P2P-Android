package fr.lillite.partage.bittorrent.web

import fr.lillite.partage.bittorrent.web.WebTestKit.get
import fr.lillite.partage.bittorrent.web.WebTestKit.send
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.nio.file.Files

/** LE-35: temporary links to a finished file (date, count of what is really sent, revocation, networks). */
class WebSharesTest {
    private var now = 1_000_000L
    private val dir: File = Files.createTempDirectory("shares").toFile()
    private val data: File = File(dir, "film.mkv").apply { writeBytes(ByteArray(1000) { (it % 251).toByte() }) }

    private fun shares(onDownload: (WebShare, ShareDownload) -> Unit = { _, _ -> }) = WebShares(File(dir, "shares.bin"), { now }, onDownload)

    private fun request(token: String, from: String = "192.168.1.20", range: String? = null, method: String = "GET") = HttpRequest(
        method, WebShares.PREFIX + token, listOfNotNull(range?.let { "range" to it }).toMap(), ByteArray(0), InetAddress.getByName(from), secure = true,
    )

    @Test
    fun aLinkRevokedOnAFullPhoneIsClosedAndStaysListedUntilItIsWritten() {
        val folder = File(dir, "liens")
        val s = WebShares(File(folder, "shares.bin"), { now })
        val link = s.create(data, "film.mkv", 3_600_000, 0, anyNetwork = true)
        // the folder becomes a plain file: nothing can be written there any more
        folder.deleteTree()
        folder.writeText("x")
        assertTrue(runCatching { s.revoke(link.token) }.isFailure)
        assertEquals(404, s.serve(request(link.token), reachable = true).code)
        assertEquals("still listed, to be revoked again", listOf(link.token), s.list.value.map { it.token })
        folder.delete()
        assertTrue(s.revoke(link.token))
        assertEquals(emptyList<WebShare>(), s.list.value)
    }

    /** The answer written as the server writes it: what really leaves is what is counted. */
    private fun deliver(r: HttpResponse, head: Boolean = false, out: OutputStream = ByteArrayOutputStream()): HttpResponse {
        HttpResponse.Writer(out, secure = true).write(r, keepAlive = false, head = head)
        return r
    }

    /** A connection cut after [bytes] bytes of the body. */
    private fun cutAfter(bytes: Int) = object : OutputStream() {
        var head = true
        var body = 0
        val seen = StringBuilder()
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (head) {
                seen.append(String(b, off, len, Charsets.ISO_8859_1))
                if (seen.contains("\r\n\r\n")) head = false
                return
            }
            if (body + len > bytes) throw java.io.IOException("coupée")
            body += len
        }
    }

    private fun get(s: WebShares, token: String, from: String = "192.168.1.20", range: String? = null) = deliver(s.serve(request(token, from, range), true))

    private fun used(s: WebShares) = s.list.value.single().used

    @Test fun aLinkIsARandomTokenKeptAcrossRestarts() {
        val s = shares()
        val a = s.create(data, "", 3_600_000, 0, anyNetwork = false)
        val b = s.create(data, "Mon film.mkv", 3_600_000, 0, anyNetwork = false)
        assertEquals(22, a.token.length) // 16 bytes, base64url without padding
        assertNotEquals(a.token, b.token)
        assertEquals("film.mkv", a.name)
        assertEquals(1000L, a.size)
        // newest first, and read back from the disk (sealed there by the app's Keystore)
        assertEquals(listOf(b.token, a.token), shares().list.value.map { it.token })
    }

    @Test fun boundsAreChecked() {
        val s = shares()
        assertTrue(runCatching { s.create(File(dir, "absent"), "", 3_600_000, 0, false) }.isFailure)
        assertTrue(runCatching { s.create(data, "", 1_000, 0, false) }.isFailure)
        assertTrue(runCatching { s.create(data, "", WebShares.MAX_DURATION_MS + 1, 0, false) }.isFailure)
        assertTrue(runCatching { s.create(data, "", 3_600_000, WebShares.MAX_DOWNLOADS + 1, false) }.isFailure)
    }

    @Test fun theWholeFileIsServedAsAnAttachmentAndCountedOnceSent() {
        val seen = mutableListOf<ShareDownload>()
        val s = shares { _, d -> seen += d }
        val sh = s.create(data, "Mon film.mkv", 3_600_000, 0, false)
        val r = s.serve(request(sh.token), reachable = true)
        assertEquals(200, r.code)
        assertEquals(data, r.file)
        assertTrue(r.headers.toString(), r.headers.contains("Content-Disposition" to "attachment; filename*=UTF-8''Mon%20film.mkv"))
        assertTrue(r.headers.contains("Accept-Ranges" to "bytes"))
        // nothing counted before the bytes left
        assertEquals(0, used(s))
        deliver(r)
        assertEquals(1, used(s))
        assertEquals("192.168.1.20", seen.single().address)
    }

    @Test fun aHeadAPreviewOrARefusedRangeCountNothing() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 1, false)
        deliver(s.serve(request(sh.token, method = "HEAD"), true), head = true)
        // a link preview reads a few bytes and leaves
        assertTrue(runCatching { deliver(s.serve(request(sh.token, "203.0.113.9"), true), out = cutAfter(100)) }.isFailure)
        assertEquals(416, get(s, sh.token, range = "bytes=5000-").code)
        assertEquals(0, used(s))
        // the one download is still there for the person the link was sent to
        assertEquals(200, get(s, sh.token, "192.168.1.30").code)
        assertEquals(1, used(s))
        // the number is reached: nobody gets a byte more
        assertEquals(-410, bodyOf(s, sh.token, "192.168.1.31"))
    }

    @Test fun aDownloadInPiecesCountsOnceAndAResumeFinishesIt() {
        val s = shares()
        // big enough for several 64 KiB writes: a cut connection has sent some of them
        val big = File(dir, "gros.bin").apply { writeBytes(ByteArray(300_000) { (it % 7).toByte() }) }
        val sh = s.create(big, "", 3_600_000, 1, false)
        val cut = 2 * 65_536
        assertTrue(runCatching { deliver(s.serve(request(sh.token, range = "bytes=0-"), true), out = cutAfter(cut)) }.isFailure)
        assertEquals(0, used(s))
        assertEquals(cut.toLong(), s.list.value.single().partial["192.168.1.20"])
        val rest = get(s, sh.token, range = "bytes=$cut-")
        assertEquals(206, rest.code)
        assertEquals(cut.toLong()..299_999L, rest.part)
        assertTrue(rest.headers.contains("Content-Range" to "bytes $cut-299999/300000"))
        assertEquals(1, used(s))
        assertTrue(s.list.value.single().partial.isEmpty())
        assertEquals(-410, bodyOf(s, sh.token, "192.168.1.21"))
        assertEquals(-410, bodyOf(s, sh.token))
    }

    /** The bytes of the file that left for one request (the connection is cut after a limited answer). */
    private fun bodyOf(s: WebShares, token: String, from: String = "192.168.1.20", range: String? = null): Int {
        val out = ByteArrayOutputStream()
        val r = s.serve(request(token, from, range), true)
        runCatching { deliver(r, out = out) }
        if (r.file == null) return -r.code
        val text = out.toString(Charsets.ISO_8859_1.name())
        return text.length - text.indexOf("\r\n\r\n") - 4
    }

    private fun spent(s: WebShares) = s.list.value.single().spent

    @Test fun repeatedRangesFromOneAddressCannotGetAroundTheCount() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 2, false)
        // 2 downloads of 1000 bytes and a margin under one file: 2999 bytes at most, however asked
        assertEquals(2999L, sh.budget())
        repeat(3) { assertEquals(999, bodyOf(s, sh.token, range = "bytes=1-")) }
        assertEquals(2, used(s))
        assertEquals(-410, bodyOf(s, sh.token, range = "bytes=1-"))
        assertEquals(-410, bodyOf(s, sh.token, "192.168.1.21"))
        assertEquals(2997L, spent(s))
    }

    @Test fun previewsSpendOnlyTheirBytesAndBlockNobody() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 1, false)
        // five messaging apps read the first 100 bytes each
        (1..5).forEach { assertEquals(100, bodyOf(s, sh.token, "10.0.0.$it", "bytes=0-99")) }
        assertEquals(0, used(s))
        // the person the link was sent to still gets the whole file
        assertEquals(1000, bodyOf(s, sh.token, "192.168.1.30"))
        assertEquals(1, used(s))
        // the number is reached: closed, whatever is left of the margin
        assertEquals(-410, bodyOf(s, sh.token, "192.168.1.31"))
        assertEquals(1, used(s))
        assertFalse(s.list.value.single().open(now))
    }

    @Test fun simultaneousRequestsCannotGoPastTheBudget() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 1, false)
        // answers made but not yet written: their bytes are spent before they leave
        val a = s.serve(request(sh.token, "192.168.1.20"), true)
        val b = s.serve(request(sh.token, "192.168.1.21"), true)
        assertEquals(410, s.serve(request(sh.token, "192.168.1.22"), true).code)
        deliver(a)
        assertTrue(runCatching { deliver(b) }.isFailure) // cut at 999 bytes: not a whole copy
        assertEquals(1, used(s))
    }

    @Test fun parallelPiecesFromOneAddressMakeOneDownload() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 1, false)
        val first = s.serve(request(sh.token, range = "bytes=0-499"), true)
        val second = s.serve(request(sh.token, range = "bytes=500-"), true)
        assertEquals(206, first.code)
        assertEquals(206, second.code)
        deliver(second)
        deliver(first)
        assertEquals(1, used(s))
    }

    @Test fun whatACutAnswerDidNotSendGoesBackToTheBudget() {
        val s = shares()
        val big = File(dir, "gros2.bin").apply { writeBytes(ByteArray(300_000)) }
        val sh = s.create(big, "", 3_600_000, 1, false)
        assertTrue(runCatching { deliver(s.serve(request(sh.token), true), out = cutAfter(65_536)) }.isFailure)
        assertEquals(65_536L, spent(s))
        assertEquals(206, get(s, sh.token, range = "bytes=65536-").code)
        assertEquals(1, used(s))
    }

    @Test fun theBudgetIsWrittenBeforeTheBytesLeave() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 1, false)
        s.serve(request(sh.token), true) // the app dies while sending
        // after a restart, those bytes are spent: a crash counts too much, never too little
        assertEquals(1000L, shares().list.value.single().spent)
    }

    @Test fun aLinkSavedBeforeTheBudgetKeepsWhatAlreadyLeft() {
        val old = WebShare("t", data.path, "f", 1000, 0, Long.MAX_VALUE, maxDownloads = 2, used = 1, partial = mapOf("a" to 300L))
        assertEquals(1300L, old.withSpentKnown().spent)
        assertEquals(0L, old.copy(maxDownloads = 0).withSpentKnown().spent)
    }

    @Test fun anEmptyFileCountsEachAnswerUpToTheNumber() {
        val s = shares()
        val f = File(dir, "vide.bin").apply { writeBytes(ByteArray(0)) }
        val sh = s.create(f, "", 3_600_000, 2, false)
        assertEquals(200, get(s, sh.token).code)
        assertEquals(200, get(s, sh.token, "192.168.1.21").code)
        assertEquals(2, used(s))
        assertEquals(2, s.list.value.single().downloads.size)
        assertEquals(410, s.serve(request(sh.token), true).code)
        assertEquals(410, s.serve(request(sh.token, method = "HEAD"), true).code)
    }

    @Test fun aFileThatChangedIsNoLongerServed() {
        val s = shares()
        val f = File(dir, "change.bin").apply { writeBytes(ByteArray(0)) }
        val sh = s.create(f, "", 3_600_000, 1, false)
        f.writeBytes(ByteArray(500))
        assertEquals(410, s.serve(request(sh.token), true).code)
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
        // even a download in progress stops at the date
        assertEquals(404, s.serve(request(sh.token, range = "bytes=500-"), true).code)
    }

    @Test fun rangesFollowRfc9110() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 0, false)
        val last = s.serve(request(sh.token, range = "bytes=-100"), true)
        assertEquals(206, last.code)
        assertEquals(900L..999L, last.part)
        assertEquals(10L..19L, s.serve(request(sh.token, range = "bytes=10-19"), true).part)
        val past = s.serve(request(sh.token, range = "bytes=5000-"), true)
        assertEquals(416, past.code)
        assertTrue(past.headers.contains("Content-Range" to "bytes */1000"))
        // several ranges, or an end before the start: ignored, the whole file (RFC 9110 14.2)
        for (range in listOf("bytes=0-1,5-6", "bytes=9-5")) {
            val whole = s.serve(request(sh.token, range = range), true)
            assertEquals(range, 200, whole.code)
            assertNull(whole.part)
        }
        // an empty file has no byte to range over
        val empty = s.create(File(dir, "vide.txt").apply { writeBytes(ByteArray(0)) }, "", 3_600_000, 0, false)
        assertEquals(200, s.serve(request(empty.token, range = "bytes=0-"), true).code)
    }

    @Test fun aLinkLeavesTheAllowedNetworksOnlyWhenAsked() {
        val s = shares()
        val home = s.create(data, "", 3_600_000, 0, anyNetwork = false)
        assertFalse(s.openToAll())
        assertEquals(404, s.serve(request(home.token, "203.0.113.5"), reachable = false).code)
        val away = s.create(data, "", 3_600_000, 0, anyNetwork = true)
        assertTrue(s.openToAll())
        assertEquals(200, deliver(s.serve(request(away.token, "203.0.113.5"), reachable = false)).code)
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

    @Test fun theLogKeepsTheLastFiftyButTheCountKeepsAll() {
        val s = shares()
        val sh = s.create(data, "", 3_600_000, 0, false)
        repeat(WebShares.MAX_LOG + 5) { get(s, sh.token, "192.168.1.${it % 200 + 1}") }
        assertEquals(WebShares.MAX_LOG, s.list.value.single().downloads.size)
        assertEquals(WebShares.MAX_LOG + 5, used(s))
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
            // nothing learnt about the routes: not a 405 for a wrong method, not a 421 for a name
            assertEquals(404, send(srv.port, WebTestKit.post("/login", "x=1")).code)
            assertEquals(404, send(srv.port, WebTestKit.http("GET /login HTTP/1.1", "Host: ailleurs.example", "Connection: close")).code)
            assertEquals(404, send(srv.port, get(WebShares.PREFIX + home.token)).code)
            // a link sent outside is opened under the home's public name
            val a = send(srv.port, WebTestKit.http("GET ${WebShares.PREFIX}${away.token} HTTP/1.1", "Host: maison.example.net", "Range: bytes=0-9", "Connection: close"))
            assertEquals(206, a.code)
            assertEquals("10", a.headers["content-length"])
            assertEquals("bytes 0-9/1000", a.headers["content-range"])
            assertEquals(data.readBytes().copyOfRange(0, 10).decodeToString(), a.body)
        }
    }

    /** LE-35: the addresses let in for a link have their own few places, and never take the home's. */
    @Test fun outsideAddressesHaveTheirOwnFewPlaces() {
        val s = shares()
        val auth = WebAuth(WebAccess("motdepasse", allowed = listOfNotNull(Cidr.parse("10.0.0.0/8"))), { })
        val routes = listOf(Route(setOf("GET"), WebShares.PREFIX, Right.PUBLIC, prefix = true, outside = true) { r, _ -> s.serve(r, auth.reachable(r.remote)) })
        val away = s.create(data, "", 3_600_000, 0, anyNetwork = true)
        WebServer(0, bindAll = false, auth = auth, router = Router(routes), openToAll = s::openToAll).use { srv ->
            // two idle connections hold the loopback's places; a third is cut at once
            val held = List(WebServer.MAX_OUTSIDE_PER_ADDRESS) { java.net.Socket("127.0.0.1", srv.port) }
            try {
                Thread.sleep(300)
                assertTrue(runCatching { send(srv.port, get(WebShares.PREFIX + away.token)) }.isFailure)
            } finally {
                held.forEach { it.close() }
            }
            Thread.sleep(300)
            assertEquals(200, send(srv.port, get(WebShares.PREFIX + away.token)).code)
        }
    }
}
