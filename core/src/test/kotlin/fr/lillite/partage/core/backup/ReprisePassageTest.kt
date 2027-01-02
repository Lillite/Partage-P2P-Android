package fr.lillite.partage.core.backup

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** PN-25: moving to a new phone goes on where the Wi-Fi was cut, file by file and in the middle of one. */
class ReprisePassageTest {
    private val dir: File = Files.createTempDirectory("reprise").toFile()
    private val home = InetAddress.getLoopbackAddress()
    private val old = File(dir, "ancien").apply { mkdirs() }
    private val base = File(dir, "nouveau").apply { mkdirs() }
    private val list = File(dir, "app/reprise.jsonl")
    private val marker = File(dir, "app/recus.txt")
    private val mib = 1 shl 20

    @After fun tearDown() { dir.deleteTree() }

    private fun file(name: String, mibs: Int, seed: Int = mibs) = File(old, name).apply { writeBytes(Random(seed).nextBytes(mibs * mib + 123)) }

    private fun items() = old.listFiles()!!.sorted().map { Handover.Item(it.name, it.length(), it.lastModified()) }

    private fun server(ttlMs: Long = 15 * 60_000L) = Handover.Server({ items() }, { File(old, it).inputStream() }, bind = home, checkMs = 5, ttlMs = ttlMs)

    /** A Wi-Fi that stops after so many bytes, for each connection that carries a file. */
    private class Cut(private val port: Int, private val cuts: MutableList<Int>) : AutoCloseable {
        private val relay = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val localPort get() = relay.localPort
        val carried = AtomicLong()

        init {
            Thread {
                runCatching { while (true) relay.accept().let { a -> Thread { runCatching { a.use(::carry) } }.start() } }
            }.apply { isDaemon = true }.start()
        }

        private fun carry(a: Socket) = Socket(InetAddress.getLoopbackAddress(), port).use { b ->
            val head = ByteArray(8192)
            val n = a.getInputStream().read(head)
            b.getOutputStream().write(head, 0, n)
            val piece = String(head, 0, n).startsWith("GET /r")
            var left = if (piece) synchronized(cuts) { cuts.removeFirstOrNull() } ?: Int.MAX_VALUE else Int.MAX_VALUE
            val buf = ByteArray(8192)
            while (left > 0) {
                val r = b.getInputStream().read(buf, 0, minOf(buf.size, left))
                if (r < 0) break
                a.getOutputStream().write(buf, 0, r)
                left -= r
                if (piece) carried.addAndGet(r.toLong())
            }
        }

        override fun close() = relay.close()
    }

    private fun receive(offer: Handover.Offer, kept: KeptParts = KeptParts(list), patienceMs: Long = 60_000, waits: MutableList<Boolean> = ArrayList(), unsure: Long = 2 * Blocks.SYNC): Arrivals {
        val c = Handover.Client(offer)
        val r = Reception(c, kept, patienceMs = patienceMs, closedMs = patienceMs, unsure = unsure, sleep = { Thread.sleep(1) }).apply { onWaiting = { if (it != waits.lastOrNull()) waits += it } }
        val a = Arrivals(marker, kept)
        val items = r.again(c::list)
        kept.only { p -> items.any { it.name == p.name } && p.base == base.path }
        items.forEachIndexed { i, item ->
            a.waiting(item, File(base, item.name), base)
            r.fetch(item, i)
        }
        return a
    }

    private fun assertSame(placed: Map<String, File>) = old.listFiles()!!.forEach { assertArrayEquals(it.name, it.readBytes(), placed.getValue(it.name).readBytes()) }

    @Test fun aPassageCutTenTimesEndsWithoutStartingAgain() {
        file("a.mkv", 24)
        file("b.mkv", 9)
        file("vide", 0).writeBytes(ByteArray(0))
        val cuts = (1..10).map { it * 300_000 + 1_000_000 }.toMutableList()
        server().use { s ->
            Cut(s.port, cuts).use { wifi ->
                val waits = ArrayList<Boolean>()
                val a = receive(s.offer("127.0.0.1", "move").copy(port = wifi.localPort), waits = waits)
                assertTrue("every cut happened", cuts.isEmpty())
                assertEquals(10, waits.count { it })
                // at most the chunk being sent is lost at each cut
                val total = old.listFiles()!!.sumOf { it.length() }
                assertTrue("${wifi.carried.get()} for $total", wifi.carried.get() < total + 11L * (mib + 100_000))
                assertSame(a.settle())
                // counted just after its last byte left
                repeat(200) { if (s.served < 3) Thread.sleep(10) }
                assertEquals(3, s.served)
            }
        }
    }

    /** The app killed on the new phone, and a new code shown on the old one. */
    @Test fun aLaterPassageGoesOnFromWhatCame() {
        file("a.mkv", 5)
        file("b.mkv", 20)
        server().use { s ->
            Cut(s.port, mutableListOf(Int.MAX_VALUE, 12 * mib)).use { wifi ->
                val failed = runCatching { receive(s.offer("127.0.0.1", "move").copy(port = wifi.localPort), patienceMs = 0) }
                assertTrue(failed.exceptionOrNull() is IOException)
            }
        }
        // the start of the app
        val kept = KeptParts(list)
        Arrivals.clean(marker, kept.folders)
        assertTrue(kept.bytes > 15L * mib)
        assertTrue(kept["a.mkv"]!!.whole && !kept["b.mkv"]!!.whole)
        server().use { s ->
            Cut(s.port, mutableListOf()).use { wifi ->
                val a = receive(s.offer("127.0.0.1", "move").copy(port = wifi.localPort), kept, unsure = 2L * mib)
                // neither « a.mkv » nor the start of « b.mkv »; what was written last may have been lost by a power cut, it comes again
                assertTrue("${wifi.carried.get()} came again", wifi.carried.get() in 9L * mib..12L * mib)
                assertSame(a.settle())
                a.done()
                a.clear()
            }
        }
        assertEquals(listOf("a.mkv", "b.mkv"), base.list()!!.sorted())
        assertFalse(list.exists() || marker.exists())
    }

    /** The downloads of the old phone went on between the two: only the blocks that changed come again. */
    @Test fun aFileThatChangedMeanwhileIsRepairedByBlocks() {
        val a = file("a.part", 40)
        val b = file("b.part", 20)
        server().use { s ->
            Cut(s.port, mutableListOf(Int.MAX_VALUE, 9 * mib)).use { wifi ->
                assertTrue(runCatching { receive(s.offer("127.0.0.1", "move").copy(port = wifi.localPort), patienceMs = 0) }.isFailure)
            }
        }
        listOf(a to 17, b to 2).forEach { (f, at) ->
            java.io.RandomAccessFile(f, "rw").use {
                it.seek(at.toLong() * mib)
                it.write(ByteArray(mib) { 7 })
            }
            f.setLastModified(f.lastModified() + 5_000)
        }
        server().use { s ->
            Cut(s.port, mutableListOf(mib + 500_000)).use { wifi ->
                val done = receive(s.offer("127.0.0.1", "move").copy(port = wifi.localPort))
                // one block of each, one of them twice, and the end of « b »
                assertTrue("${wifi.carried.get()}", wifi.carried.get() < 27L * mib)
                assertSame(done.settle())
            }
        }
    }

    /** Shorter or longer than before: never a file that mixes the two. */
    @Test fun aFileOfAnotherSizeIsRightToo() {
        val f = file("a", 6)
        server().use { receive(it.offer("127.0.0.1", "move")) }
        f.writeBytes(Random(99).nextBytes(3 * mib))
        f.setLastModified(5_000_000)
        server().use { receive(it.offer("127.0.0.1", "move")) }
        assertArrayEquals(f.readBytes(), KeptParts(list)["a"]!!.file.readBytes())
        f.writeBytes(f.readBytes() + Random(98).nextBytes(6 * mib))
        f.setLastModified(9_000_000)
        server().use { assertSame(receive(it.offer("127.0.0.1", "move")).settle()) }
    }

    /** The old phone came back with another address: the same offer, its code read again. */
    @Test fun theOldPhoneMayComeBackUnderAnotherAddress() {
        file("a", 3)
        file("b", 3)
        server().use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            val kept = KeptParts(list)
            val arrivals = Arrivals(marker, kept)
            val items = c.list()
            var tries = 0
            val r = Reception(c, kept, sleep = {
                if (tries++ == 2) c.offer = s.offer("127.0.0.3", "move")
                Thread.sleep(5)
            })
            items.forEachIndexed { i, item ->
                arrivals.waiting(item, File(base, item.name), base)
                r.fetch(item, i)
                if (i == 0) assertTrue(s.move(InetAddress.getByName("127.0.0.3")))
            }
            assertTrue(tries > 2)
            assertSame(arrivals.settle())
            assertTrue(c.finish())
        }
    }

    /** The new phone came back with another address: it is known by its own name, nobody else is let in. */
    @Test fun onlyTheSamePhoneMayComeBackFromElsewhere() {
        file("a", 1)
        server().use { s ->
            fun from(address: String, device: String): Result<List<Handover.Item>> = ServerSocket(0, 5, home).use { relay ->
                Thread {
                    runCatching {
                        while (true) {
                            relay.accept().use { a ->
                                Socket(home, s.port, InetAddress.getByName(address), 0).use { b ->
                                    val buf = ByteArray(8192)
                                    b.getOutputStream().write(buf, 0, a.getInputStream().read(buf))
                                    b.getInputStream().copyTo(a.getOutputStream())
                                }
                            }
                        }
                    }
                }.apply { isDaemon = true }.start()
                runCatching { Handover.Client(s.offer("127.0.0.1", "move").copy(port = relay.localPort), device = device).list() }
            }
            assertTrue(from("127.0.0.4", "nouveau").isSuccess)
            assertTrue(from("127.0.0.5", "autre").exceptionOrNull()!!.message!!.contains("403"))
            assertTrue(from("127.0.0.5", "nouveau").isSuccess)
            assertTrue("the offer followed it", from("127.0.0.4", "autre").isFailure)
        }
    }

    /** A file the old phone cannot read, a phone that is not there any more: said, not waited for without end. */
    @Test fun whatCannotComeIsSaid() {
        file("a", 1)
        val broken = object : java.io.InputStream() { override fun read(): Int = throw IOException("illisible") }
        for (open in listOf<(String) -> java.io.InputStream?>({ null }, { throw IOException("absent") }, { broken })) {
            Handover.Server({ items() }, open, bind = home).use { s -> assertTrue(runCatching { receive(s.offer("127.0.0.1", "move")) }.isFailure) }
        }
        val gone = server().let { s -> s.offer("127.0.0.1", "move").also { s.close() } }
        var clock = 0L
        val r = Reception(Handover.Client(gone), KeptParts(list), now = { clock }, sleep = { clock += it })
        assertTrue(runCatching { r.again { Handover.Client(gone).list() } }.exceptionOrNull() is java.net.ConnectException)
        assertTrue("never answered: waited $clock ms", clock in 30_000..40_000)
    }

    /** The Wi-Fi was away for minutes: one refusal when it comes back is not the end of the offer. */
    @Test fun aRefusalRightAfterALongCutIsNotTheEnd() {
        file("a", 1)
        server().use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            c.list()
            var clock = 0L
            val r = Reception(c, KeptParts(list), now = { clock }, sleep = { clock += it })
            val failures = ArrayDeque(List(5) { java.net.SocketTimeoutException() } + List(3) { java.net.ConnectException("Connection refused") })
            val got = r.again {
                failures.removeFirstOrNull()?.let {
                    if (it is java.net.SocketTimeoutException) clock += 30_000
                    throw it
                }
                "ok"
            }
            assertEquals("ok", got)
            // its offer really closed: a minute, not fourteen
            val from = clock
            assertTrue(runCatching { r.again { throw java.net.ConnectException("Connection refused") } }.isFailure)
            assertTrue("${clock - from}", clock - from in 60_000..70_000)
        }
    }

    /** An earlier version on the old phone: nothing is noted, yet each file keeps its own place. */
    @Test fun filesOfAnEarlierVersionStayApart() {
        file("a", 1)
        file("b", 2)
        server().use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move").copy(version = 2))
            val a = Arrivals(marker, KeptParts(list))
            c.list().forEachIndexed { i, item -> c.fetchToFile(item, i, a.waiting(item.name, File(base, item.name), base)) }
            assertSame(a.settle())
        }
    }

    /** A power cut lost the line of a file, not the file: it is never taken for the start of another. */
    @Test fun aForgottenFileIsNotMixedWithAnother() {
        file("a", 2)
        server().use { receive(it.offer("127.0.0.1", "move")) }
        val waiting = KeptParts(list)["a"]!!.file
        assertEquals("0", waiting.name)
        // « b » had « 1 »; its line is gone
        File(waiting.parentFile, "1").writeBytes(ByteArray(mib) { 7 })
        file("b", 2, seed = 50)
        server().use { assertSame(receive(it.offer("127.0.0.1", "move")).settle()) }
    }

    /** The storage too full to note that the files went back: no name free again stays noted as one to delete. */
    @Test fun anOldListNeverDeletesAFileOfThisPhone() {
        file("a", 1)
        val a = Arrivals(marker, KeptParts(list), write = { _, _ -> throw java.io.IOException("No space left on device") })
        a.waiting(Handover.Item("a", 3, 1), File(base, "a"), base).writeText("abc")
        a.settle()
        assertTrue(File(base, "a").isFile)
        a.undo()
        File(base, "a").writeText("à moi")
        Arrivals.clean(marker, KeptParts(list).folders)
        assertEquals("à moi", File(base, "a").readText())
        // taken back by a start: the same
        val b = Arrivals(marker, KeptParts(list))
        b.waiting(Handover.Item("a", 3, 1), File(base, "b"), base)
        b.settle()
        Arrivals.takeBack(marker, KeptParts(list))
        File(base, "b").writeText("à moi")
        Arrivals.clean(marker, KeptParts(list).folders)
        assertEquals("à moi", File(base, "b").readText())
    }

    /** The card taken out for a while: what it holds still waits when it is back. */
    @Test fun aCardTakenOutKeepsWhatCame() {
        file("a", 1)
        server().use { receive(it.offer("127.0.0.1", "move")) }
        val out = File(dir, "retirée")
        assertTrue(base.renameTo(out))
        val without = KeptParts(list)
        assertEquals(0L, without.bytes)
        assertFalse(without.empty)
        Arrivals.clean(marker, without.folders)
        without.only { true }
        assertTrue(out.renameTo(base))
        assertTrue(KeptParts(list)["a"]!!.whole)
        assertTrue(marker.readText().isNotEmpty())
    }

    /** Stopped, nothing more is asked, whatever the moment; the end is still told. */
    @Test fun nothingIsAskedOnceStopped() {
        file("a", 20)
        server().use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move").copy(version = 2))
            val r = Reception(c, KeptParts(list))
            val item = c.list()[0]
            val target = File(dir, "recu-0")
            val waits = ArrayList<Boolean>()
            r.onWaiting = {
                waits += it
                r.stop()
            }
            assertTrue(runCatching { r.fetchWhole(item, 0, target) }.exceptionOrNull() is Reception.Stopped)
            assertFalse("said at its first bytes", waits.first())
            assertTrue(target.length() < 20L * mib)
            assertTrue(runCatching { c.list() }.exceptionOrNull() is java.io.IOException)
            assertTrue(c.finish())
        }
    }

    @Test fun stoppedByTheUserWhatCameStays() {
        file("a", 30)
        server().use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move"))
            val kept = KeptParts(list)
            val a = Arrivals(marker, kept)
            val r = Reception(c, kept)
            var got = 0L
            r.onBytes = {
                got += it
                if (got > 10L * mib) r.stop()
            }
            val item = c.list()[0]
            a.waiting(item, File(base, "a"), base)
            assertTrue(runCatching { r.fetch(item, 0) }.exceptionOrNull() is Reception.Stopped)
            a.leave()
            assertTrue(KeptParts(list).bytes > 10L * mib)
        }
    }

    @Test fun whatWaitsTooLongGoes() {
        file("a", 1)
        server().use { receive(it.offer("127.0.0.1", "move")).leave() }
        assertTrue(KeptParts(list).bytes > 0)
        val later = KeptParts(list, now = { System.currentTimeMillis() + KeptParts.KEPT_MS + 60_000 })
        assertEquals(emptySet<File>(), later.folders)
        Arrivals.clean(marker, later.folders)
        assertEquals(emptyList<String>(), base.list()!!.toList())
    }

    /** The restore failed: the files received wait again, they do not have to come a second time. */
    @Test fun aFailureAfterTheEndKeepsWhatCame() {
        file("a", 2)
        File(base, "a").writeText("à moi")
        server().use { s ->
            val a = receive(s.offer("127.0.0.1", "move"))
            a.settle()
            a.undo()
            a.leave()
        }
        assertEquals("à moi", File(base, "a").readText())
        assertEquals(1, base.list()!!.count { !it.startsWith(Arrivals.FOLDER) })
        val kept = KeptParts(list)
        assertTrue(kept["a"]!!.whole)
        server().use { s -> assertSame(receive(s.offer("127.0.0.1", "move"), kept).settle()) }
    }

    /** The app killed once the files took their place, before the restore was ready: they wait again. */
    @Test fun killedWhilePlacing() {
        file("a", 1)
        File(base, "a").writeText("à moi")
        server().use { receive(it.offer("127.0.0.1", "move")).settle() }
        val kept = KeptParts(list)
        Arrivals.takeBack(marker, kept)
        Arrivals.clean(marker, kept.folders)
        assertEquals("à moi", base.listFiles()!!.single { it.isFile }.readText())
        server().use { s ->
            Cut(s.port, ArrayList()).use { wifi ->
                assertSame(receive(s.offer("127.0.0.1", "move").copy(port = wifi.localPort), kept).settle())
                assertEquals("came again", 0L, wifi.carried.get())
            }
        }
        // the restore ready, they are those of the downloads
        Arrivals.keepPlaced(marker)
        val after = KeptParts(list)
        Arrivals.takeBack(marker, after)
        assertNull(after["a"])
        assertTrue(File(base, "a (1)").isFile)
    }

    /** An offer of an earlier version has no pieces: nothing it does not know is asked. */
    @Test fun anEarlierVersionIsAskedAsBefore() {
        file("a", 1)
        server().use { s ->
            val c = Handover.Client(s.offer("127.0.0.1", "move").copy(version = 2))
            assertFalse(c.pieces)
            assertEquals(listOf(Handover.Item("a", mib + 123L, 0)), c.list())
            assertEquals(mib + 123L, c.fetch(c.list()[0], 0, java.io.ByteArrayOutputStream()))
        }
    }
}
