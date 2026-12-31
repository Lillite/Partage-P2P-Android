package fr.lillite.partage.core.backup

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

/** Moving to a new phone: a long passage is not cut, no file of the new phone is lost, nothing is left behind. */
class PannesPassageTest {
    private val dir: File = Files.createTempDirectory("passage").toFile()
    private val home = InetAddress.getLoopbackAddress()
    private val clock = AtomicLong()

    @After fun tearDown() { dir.deleteTree() }

    private fun server(vararg names: String, open: (String) -> InputStream? = { it.byteInputStream() }, maxMs: Long = 12 * 3600_000L) =
        Handover.Server({ names.map { Handover.Item(it, 5_000_000) } }, open, bind = home, maxMs = maxMs, now = clock::get, checkMs = 5)

    private fun waitFor(ok: () -> Boolean): Boolean {
        repeat(400) {
            if (ok()) return true
            Thread.sleep(10)
        }
        return ok()
    }

    private fun Handover.Client.text(item: Handover.Item, i: Int) = ByteArrayOutputStream().also { fetch(item, i, it) }.toString("UTF-8")

    private val minute = 60_000L

    private fun pass(a: Socket, b: Socket, said: ByteArrayOutputStream) {
        val both = object : java.io.OutputStream() {
            override fun write(byte: Int) = error("by blocks")
            override fun write(bytes: ByteArray, off: Int, len: Int) {
                synchronized(said) { said.write(bytes, off, len) }
                b.getOutputStream().write(bytes, off, len)
            }
        }
        val up = Thread { runCatching { a.getInputStream().copyTo(both) } }.apply { isDaemon = true }
        up.start()
        b.getInputStream().copyTo(a.getOutputStream())
        a.shutdownOutput()
        up.join(200)
    }

    /** What is said on the network by [ask], through a relay that listens. */
    private fun heard(port: Int, offer: Handover.Offer, ask: (Handover.Client) -> Unit): String {
        val said = ByteArrayOutputStream()
        java.net.ServerSocket(0, 5, home).use { relay ->
            Thread {
                runCatching {
                    while (true) {
                        relay.accept().use { a -> Socket(home, port).use { b -> pass(a, b, said) } }
                    }
                }
            }.apply { isDaemon = true }.start()
            ask(Handover.Client(offer.copy(port = relay.localPort)))
        }
        return synchronized(said) { said.toString("UTF-8") }
    }

    @Test fun aLongPassageIsNotCut() {
        server("a", "b", "c").use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            val list = c.list()
            list.forEachIndexed { i, item ->
                clock.addAndGet(10 * minute)
                assertEquals(item.name, c.text(item, i))
            }
            assertFalse(s.closed)
        }
    }

    @Test fun aSingleLongFileIsNotCut() {
        // 4 MiB, a chunk every six minutes
        val slow = object : InputStream() {
            var left = 4 shl 20
            override fun read() = error("by blocks")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left == 0) return -1
                clock.addAndGet(6 * minute)
                Thread.sleep(30) // the time to be noticed
                return minOf(len, left).also { left -= it }
            }
        }
        server("film", open = { slow }).use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            assertEquals(4L shl 20, c.fetch(c.list()[0], 0, ByteArrayOutputStream()))
            assertFalse(s.closed)
        }
    }

    @Test fun anOfferNobodyUsesEndsAndSaysSo() {
        server("a").use { s ->
            var told = 0
            var finished = false
            s.onExpired = { told++ }
            s.onFinished = { finished = true }
            clock.addAndGet(14 * minute)
            Thread.sleep(50)
            assertFalse(s.closed)
            clock.addAndGet(2 * minute)
            assertTrue(waitFor { told == 1 })
            assertTrue(s.closed && s.expired)
            assertFalse(finished)
        }
    }

    @Test fun anOfferHasAnEndHoweverLong() {
        server("a", maxMs = 60 * minute).use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            repeat(6) {
                clock.addAndGet(10 * minute)
                c.list()
            }
            clock.addAndGet(minute)
            assertTrue(waitFor { s.expired })
        }
    }

    /** Only the device that read the code ends the offer or makes it last. */
    @Test fun onlyTheDeviceThatReadTheCodeCounts() {
        server("transferts/bt/un nom.mkv").use { s ->
            val offer = s.offer("127.0.0.1", "move")
            var told = false
            s.onFinished = { told = true }
            val said = heard(s.port, offer) { c -> assertEquals("transferts/bt/un nom.mkv", c.text(c.list()[0], 0)) }
            assertTrue(said.contains("GET /f?a="))
            assertFalse(said.contains("nom"))
            assertFalse(said.contains(offer.token))
            // the server's last word on that file may come after its last byte
            assertTrue(waitFor { s.served == 1 })

            clock.addAndGet(14 * minute)
            val again = said.lineSequence().first { it.startsWith("GET /f?a=") }.substringAfter("GET ").substringBefore(" HTTP")
            assertTrue(raw(s.port, again).contains("403"))
            assertTrue(raw(s.port, "/fin").contains("403"))
            assertTrue(raw(s.port, "/fin?t=faux").contains("403"))
            assertTrue(raw(s.port, "/fin?a=" + again.substringAfter("a=")).contains("403"))
            assertTrue(runCatching { Handover.Client(offer.copy(key = ByteArray(32))).list() }.isFailure)
            assertFalse(s.closed || told)
            clock.addAndGet(2 * minute)
            assertTrue(waitFor { s.expired })
        }
    }

    private fun raw(port: Int, path: String): String = Socket(home, port).use { k ->
        k.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
        k.getInputStream().bufferedReader().readLine().orEmpty()
    }

    /** Whoever opens connections and says nothing does not keep the other phone out. */
    @Test fun silentConnectionsDoNotKeepThePhoneOut() {
        server("a").use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            val list = c.list()
            val other = InetAddress.getByName("127.0.0.2")
            val idle = List(100) { Socket(home, s.port, other, 0) }
            assertEquals("a", c.text(list[0], 0))
            assertTrue("others sent away at once", waitFor { runCatching { idle.last().apply { soTimeout = 1_000 }.getInputStream().read() }.getOrDefault(-1) == -1 })
            idle.forEach { it.close() }
        }
    }

    /** The two phones rarely have the same version of the app. */
    @Test fun aPhoneWithAnEarlierVersionStillWorks() {
        val offer = Handover.Offer("192.168.1.2", 4000, "jeton", ByteArray(32) { 1 }, "move")
        assertEquals(Handover.VERSION, Handover.Offer.parse(offer.link())!!.version)
        assertEquals(1, Handover.Offer.parse(offer.link().substringBefore("&v="))!!.version)
        server("a").use { s ->
            var done = false
            s.onFinished = { done = true }
            val c = Handover.Client(s.offer("127.0.0.1", "move").copy(version = 1))
            assertEquals("a", c.text(c.list()[0], 0))
            assertTrue(c.finish())
            assertTrue(waitFor { done && s.closed })
        }
    }

    /** Closed on the old phone, the offer stops what it was sending: its networks may start again. */
    @Test fun closingStopsWhatWasBeingSent() {
        val endless = object : InputStream() {
            override fun read() = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { Thread.sleep(1) }
        }
        server("film", open = { endless }).use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            val item = c.list()[0].copy(size = Long.MAX_VALUE)
            var over = false
            val t = Thread { runCatching { c.fetch(item, 0, OutputStreamNowhere) }.onFailure { over = true } }.apply { start() }
            Thread.sleep(100)
            s.close()
            t.join(5_000)
            assertTrue(over)
        }
    }

    private object OutputStreamNowhere : java.io.OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    private val marker = File(dir, "app/recus.txt")
    private val base = File(dir, "Download").apply { mkdirs() }

    private fun names() = base.walkTopDown().filter { it.isFile }.map { it.relativeTo(base).path }.sorted().toList()

    @Test fun aFileOfThisPhoneIsNeverReplaced() {
        File(base, "film.mkv").writeText("à moi")
        File(base, "pack").mkdirs()
        val a = Arrivals(marker)
        listOf("film.mkv", "pack/un.bin", "autre").forEach { a.waiting("x/$it", File(base, it), base).writeText("reçu") }
        assertEquals("nothing seen before the end", listOf("film.mkv"), names().filterNot { it.startsWith(Arrivals.FOLDER) })
        val placed = a.settle()
        a.done()
        a.clear()
        assertEquals(File(base, "film (1).mkv"), placed["x/film.mkv"])
        assertEquals(listOf("autre", "film (1).mkv", "film.mkv", "pack/un.bin"), names())
        assertEquals("à moi", File(base, "film.mkv").readText())
        assertFalse(marker.exists())
    }

    /** Killed once the files are in their place but before the downloads are put back: nothing knows them, they go. */
    @Test fun filesPlacedButNotYetUsedAreNotForgotten() {
        File(base, "a").writeText("à moi")
        fun placed() = Arrivals(marker).also { a ->
            a.waiting("x", File(base, "a"), base).writeText("reçu")
            a.settle()
        }
        placed()
        assertEquals(2, base.list()!!.count { !it.startsWith(Arrivals.FOLDER) })
        Arrivals.clean(marker)
        assertEquals(listOf("a"), names())
        placed().done()
        Arrivals.clean(marker)
        assertEquals("used from then on", listOf("a", "a (1)"), names())
        assertEquals("à moi", File(base, "a").readText())
    }

    /** What was deleted is forgotten even while something else cannot be: a file of the user may take that name later. */
    @Test fun aNameOnceDeletedIsForgotten() {
        val card = File(dir, "carte/a")
        marker.apply { parentFile?.mkdirs() }.writeText(listOf(card, File(base, "a")).joinToString("") { it.path + "\n" })
        File(base, "a").writeText("reçu")
        Arrivals.clean(marker)
        assertFalse(File(base, "a").exists())
        File(base, "a").writeText("à moi")
        card.apply { parentFile?.mkdirs() }.writeText("reçu")
        Arrivals.clean(marker)
        assertEquals("à moi", File(base, "a").readText())
        assertFalse(card.exists() || marker.exists())
    }

    @Test fun filesOfTheOfferNeverShareAName() {
        val other = File(dir, "ailleurs").apply { mkdirs() }
        fun f(d: File, n: String) = File(d, n).apply { parentFile?.mkdirs() }.also { it.writeText(it.path) }
        val here = f(base, "film.avi")
        val there = f(other, "film.avi")
        val twins = listOf(f(other, "x/a.bin"), f(other, "y/a.bin"))
        val n = OfferNames()
        n.add("ed2k", base, listOf(there to "film.avi"))
        n.add("ed2k", base, listOf(here to "film.avi"))
        n.add("ed2k", base, listOf(here to "film.avi"))
        n.add("bt", base, twins.map { it to it.name } + (f(base, "s/b.bin") to "b.bin"))
        val expected = mapOf(
            "transferts/ed2k/film.avi" to there, "transferts/ed2k/2/film.avi" to here,
            "transferts/bt/a.bin" to twins[0], "transferts/bt/2/a.bin" to twins[1], "transferts/bt/s/b.bin" to File(base, "s/b.bin"),
        )
        assertEquals(expected, n.all)
    }

    @Test fun namesLeftFree() {
        File(base, "a.mkv").writeText("")
        File(base, "a (1).mkv.!pp").writeText("")
        // unfinished here, it becomes « a.mkv » once complete
        assertEquals("a (2).mkv.!pp", Arrivals.freeName(File(base, "a.mkv.!pp"), ".!pp").name)
        assertEquals("b.mkv.!pp", Arrivals.freeName(File(base, "b.mkv.!pp"), ".!pp").name)
        File(base, ".cache").writeText("")
        assertEquals(".cache (1)", Arrivals.freeName(File(base, ".cache")).name)
    }

    @Test fun aFileKnownByItsNameKeepsItAndThatOfThisPhoneStays() {
        File(base, ".x.parts").writeText("à moi")
        val a = Arrivals(marker)
        a.waiting("p", File(base, ".x.parts"), base).writeText("reçu")
        a.settle { it.name == ".x.parts" }
        a.done()
        a.clear()
        assertEquals("reçu", File(base, ".x.parts").readText())
        assertEquals("à moi", File(base, ".x (1).parts").readText())
    }

    @Test fun aPassageCutOrKilledLeavesNothing() {
        val broken = object : InputStream() { override fun read(): Int = throw IOException("cut") }
        server("film", open = { broken }).use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            val a = Arrivals(marker)
            val item = c.list()[0]
            assertTrue(runCatching { c.fetchToFile(item, 0, a.waiting(item.name, File(base, "film"), base)) }.isFailure)
            assertTrue(base.list()!!.isNotEmpty())
            // killed here: the next start of the app
            Arrivals.clean(marker)
            assertEquals(emptyList<String>(), base.list()!!.toList())
            assertFalse(marker.exists())
        }
        // never anything but such a folder
        File(base, "photos").mkdirs()
        File(base, "photos/a").writeText("")
        marker.writeText(File(base, "photos").path + "\n")
        Arrivals.clean(marker)
        assertTrue(File(base, "photos/a").exists())
    }

    @Test fun aFailureWhilePlacingTakesBackWhatWasPlaced() {
        val a = Arrivals(marker)
        a.waiting("un", File(base, "un"), base).writeText("1")
        File(base, "fixe").writeText("à moi")
        a.waiting("fixe", File(base, "fixe"), base).writeText("3")
        a.waiting("deux", File(dir, "ailleurs/deux"), base).writeText("2")
        assertTrue(runCatching { a.settle { it.name == "fixe" } }.isFailure)
        a.clear()
        assertEquals(listOf("fixe"), names())
        assertEquals("its name back", "à moi", File(base, "fixe").readText())
        assertFalse(File(dir, "ailleurs/deux").exists())
    }

    @Test fun whatDoesNotFitIsKnownBefore() {
        val other = File(dir, "eMule").apply { mkdirs() }
        val free = Arrivals.MARGIN + 100
        val a = Arrivals(marker) { free }
        assertEquals(0, a.missing(mapOf(base to 100L)))
        assertEquals(50, a.missing(mapOf(base to 150L, other to 100L)))
        assertEquals("the same storage", 150, a.missing(mapOf(base to 150L, other to 100L)) { "phone" })
    }

    @Test fun aPassageWithoutTransfersHasNothingToPlace() {
        val a = Arrivals(marker)
        assertEquals(emptyMap<String, File>(), a.settle())
        a.done()
        a.clear()
        assertFalse(marker.exists())
    }

    @Test fun aRequestIsForItsRouteOnly() {
        val key = Handover.newKey()
        val sealed = HandoverRequest.seal(key, "GET", "/f", "a\nb")
        assertEquals("a\nb", HandoverRequest.open(key, "GET", "/f", sealed))
        assertNull(HandoverRequest.open(key, "GET", "/fin", sealed))
        assertNull(HandoverRequest.open(Handover.newKey(), "GET", "/f", sealed))
        assertNull(HandoverRequest.open(key, "GET", "/f", "xx"))
    }

    /** PN-15: the big parts of the backup go apart only to a version that asks for them so. */
    @Test fun theOtherVersionIsKnownFromWhatItAsks() {
        val asked = ArrayList<Boolean>()
        Handover.Server({ apart ->
            asked += apart
            emptyList()
        }, { null }, bind = home).use { s ->
            val offer = s.offer("127.0.0.1", "move")
            Handover.Client(offer).list()
            Handover.Client(offer.copy(version = 1)).list()
        }
        assertEquals(listOf(true, false), asked)
    }

    /** PN-3: the app ended once the restore was ready: the files received are those of its downloads. */
    @Test fun theFilesOfAReadyRestoreAreNotLeftovers() {
        val base = File(dir, "pret").apply { mkdirs() }
        val marker = File(dir, "recus-pret.txt")
        val a = Arrivals(marker)
        a.waiting("x", File(base, "x.bin"), base).writeText("x")
        a.settle()
        Arrivals.keepPlaced(marker)
        Arrivals.clean(marker)
        assertEquals(listOf("x.bin"), base.list()!!.toList())
    }
}
