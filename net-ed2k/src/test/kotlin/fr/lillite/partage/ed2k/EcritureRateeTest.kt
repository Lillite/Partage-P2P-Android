package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.dkf.jed2k.protocol.Hash
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * A flush that fails tells of bytes that may be gone, and only once: the file is proven whole before it is called
 * complete, and what is missing is received again.
 */
class EcritureRateeTest {
    private val root: File = Files.createTempDirectory("ecriture-emule").toFile()
    private val data = File(root, "data")
    private val dl = File(root, "recus").apply { mkdirs() }
    private val engines = mutableListOf<Ed2kEngine>()

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private fun freeTcp(a: String) = ServerSocket(0, 1, InetAddress.getByName(a)).use { it.localPort }
    private fun freeUdp(a: String) = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    private fun engine(
        dataDir: File = data,
        folder: File = dl,
        address: String = "127.0.0.1",
        config: () -> DownloadConfig = { DownloadConfig() },
        free: () -> Long = { 1L shl 40 },
        own: (List<ShareSource>, (ShareSource) -> Boolean) -> List<ShareSource> = { l, _ -> l },
        security: () -> SecurityConfig = { SecurityConfig() },
    ) = Ed2kEngine(
        dataDir, folder, serverList = ServerList(File(dataDir, "server.met"), { emptyList() }), bundledNodes = { null },
        options = Ed2kOptions(tcpPort = freeTcp(address), kadPort = freeUdp(address), kad = false, portMapping = false),
        bindAddress = { InetAddress.getByName(address) }, downloadConfig = config, ownShares = own, security = security,
    ).also {
        it.freeSpaceOf = { free() }
        engines += it
    }

    private fun link(name: String, hash: Int, size: Long = 1_048_576) =
        ParsedLink.Ed2kFile(ContentId.Ed2kHash("%032x".format(hash)), name, size, emptyList(), null)

    private fun waitFor(what: String, ms: Long = 20_000, detail: () -> Any? = { "" }, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (ok()) return
            Thread.sleep(50)
        }
        throw AssertionError("$what : délai dépassé. ${detail()}")
    }

    private fun Ed2kEngine.dl(id: String) = downloads.value.firstOrNull { it.id == id }

    /** A download in progress: [content] with its first [complete] parts checked, taken in through eMule's own files. */
    private fun import(e: Ed2kEngine, name: String, content: ByteArray, complete: Int): String {
        val part = File(dl, "$name.import").apply { writeBytes(content) }
        val h = java.nio.channels.FileChannel.open(part.toPath()).use { Ed2kHasher.hash(it, content.size.toLong()) }
        val gapFrom = complete * PART
        val met = partMet(h.md4, h.parts, name, content.size.toLong(), if (gapFrom < content.size) gapFrom else null)
        return runBlocking { e.importPart(met, part) }
    }

    /** eMule's NNN.part.met, version 0xE0. */
    private fun partMet(hash: ByteArray, parts: List<ByteArray>, name: String, size: Long, gapFrom: Long?): ByteArray {
        val b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xE0.toByte()).putInt(0).put(hash).putShort(parts.size.toShort())
        parts.forEach { b.put(it) }
        b.putInt(if (gapFrom == null) 2 else 4)
        b.put(0x82.toByte()).put(1).putShort(name.length.toShort()).put(name.toByteArray())
        b.put(0x83.toByte()).put(2).putInt(size.toInt())
        if (gapFrom != null) {
            b.put(3).putShort(2).put(9).put('0'.code.toByte()).putInt(gapFrom.toInt())
            b.put(3).putShort(2).put(10).put('0'.code.toByte()).putInt(size.toInt())
        }
        return b.array().copyOf(b.position())
    }

    private fun content(size: Int, seed: Long = 1) = ByteArray(size).also { java.util.Random(seed).nextBytes(it) }

    /** The system tells a lost write once: the next flush succeeds, the file is not whole for all that. */
    @Test fun aFileWithALostWriteIsNeverDeclaredComplete() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val failed = java.util.concurrent.atomic.AtomicInteger()
        val part = File(dl, "perdu.bin")
        e.syncFile = { ch ->
            if (failed.getAndIncrement() == 0) {
                // what the system had not written yet, in the second part, is gone
                java.io.RandomAccessFile(part, "rw").use {
                    it.seek(PART + 1_000)
                    it.write(ByteArray(4_096))
                }
                throw java.io.IOException("No space left on device")
            }
            ch.force(true)
        }
        val id = import(e, part.name, bytes, 2)
        waitFor("seconde partie à recevoir de nouveau", detail = { e.downloads.value }) { failed.get() > 1 && e.dl(id)?.let { it.finishedAt == 0L && it.done < bytes.size } == true }
        assertEquals("la première partie reste", PART, e.dl(id)!!.done)
        assertEquals(emptyList<HistoryEntry>(), e.history.value)
        // killed before the resume data without that part is written: the older ones still count it
        val killed = File(root, "tue")
        data.copyRecursively(killed)
        assertTrue("le doute reste noté", File(killed, "resume/$id.doute").isFile)
    }

    /** Nor after a restart, from resume data that count all the parts. */
    @Test fun aDoubtOutlivesTheApp() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        val failed = java.util.concurrent.atomic.AtomicInteger()
        e.syncFile = {
            failed.incrementAndGet()
            throw java.io.IOException("No space left on device")
        }
        val id = import(e, "doute.bin", bytes, 2)
        waitFor("écriture ratée") { failed.get() > 0 }
        e.stop()
        java.io.RandomAccessFile(File(dl, "doute.bin"), "rw").use {
            it.seek(PART + 1_000)
            it.write(ByteArray(4_096))
        }
        val again = engine()
        again.finishRetryMs = 500
        again.start()
        waitFor("seconde partie à recevoir de nouveau", detail = { again.downloads.value }) { again.dl(id)?.let { it.finishedAt == 0L && it.done == PART } == true }
        assertEquals(emptyList<HistoryEntry>(), again.history.value)
    }

    /** The same with nothing lost: it ends as usual. */
    @Test fun aFileWholeAfterAFailedFlushEnds() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val calls = java.util.concurrent.atomic.AtomicInteger()
        e.syncFile = { if (calls.getAndIncrement() == 0) throw java.io.IOException("No space left on device") else it.force(true) }
        val id = import(e, "entier.bin", bytes, 2)
        waitFor("fin", detail = { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertArrayEquals(bytes, File(dl, "entier.bin").readBytes())
        assertEquals(emptyList<String>(), File(data, "resume").list().orEmpty().filter { id in it })
    }

    /** From one end to the other: what was lost is received again from a source, then the download ends. */
    @Test fun whatALostWriteTookIsReceivedAgain() {
        assumeTrue("adresses 10.77.0.2-3 absentes : test ignoré", listOf(A, B).all { a -> runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess })
        val bytes = content(PART.toInt() + 500_000)
        val share = File(root, "partage").apply { mkdirs() }
        File(share, "film.mkv").writeBytes(bytes)
        val seed = engine(File(root, "b"), share, B).also { it.start() }
        waitFor("fichier partagé") { seed.shared.files.value.isNotEmpty() }
        val k = seed.shared.files.value.single().known
        val e = engine(address = A)
        e.finishRetryMs = 500
        val target = File(dl, "film.mkv")
        val lost = java.util.concurrent.atomic.AtomicBoolean()
        e.syncFile = { ch ->
            val whole = !lost.get() && target.length() == k.size && target.readBytes().contentEquals(bytes)
            if (whole && lost.compareAndSet(false, true)) {
                damage(target)
                throw java.io.IOException("No space left on device")
            }
            ch.force(true)
        }
        e.start()
        val id = runBlocking { e.add(ParsedLink.Ed2kFile(ContentId.Ed2kHash(k.md4Hex.lowercase()), "film.mkv", k.size, emptyList(), null)) }
        e.addSources(id, listOf("$B:${seed.options.tcpPort}"))
        waitFor("fin", 120_000, { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertTrue("aucune écriture perdue : le test ne prouve rien", lost.get())
        assertArrayEquals(bytes, target.readBytes())
    }

    /** The card taken out before the check: nothing of the file is forgotten, and it is not shown as finished. */
    @Test fun aDoubtfulFileOnACardTakenOutIsKept() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val away = File(root, "ailleurs")
        val calls = java.util.concurrent.atomic.AtomicInteger()
        e.syncFile = {
            if (calls.getAndIncrement() == 0) {
                assertTrue(dl.renameTo(away))
                throw java.io.IOException("Input/output error")
            }
            it.force(true)
        }
        val id = import(e, "carte.bin", bytes, 2)
        waitFor("carte retirée") { away.isDirectory }
        waitFor("pas annoncé terminé") { e.dl(id)?.finished == false && e.transfers.value.single { it.id == id }.let { it.state == fr.lillite.partage.core.TransferState.CHECKING && it.progress < 1f } }
        Thread.sleep(5_000) // several tries, the card still away
        assertEquals("parties oubliées", listOf<Byte>(2, 2), e.dl(id)!!.parts.toList())
        assertTrue("affiché à 100 %", e.dl(id)!!.done < bytes.size)
        assertTrue(away.renameTo(dl))
        waitFor("fin une fois la carte revenue", 60_000, { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertArrayEquals(bytes, File(dl, "carte.bin").readBytes())
    }

    /** The card taken out before anything failed: the end waits for it. */
    @Test fun aCompleteFileOnACardTakenOutIsNotFinishedWithoutIt() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val id = import(e, "sortie.bin", bytes, 2)
        val away = File(root, "ailleurs")
        assertTrue(dl.renameTo(away))
        Thread.sleep(6_000) // its end is asked for, the card still away
        assertEquals(emptyList<HistoryEntry>(), e.history.value)
        assertEquals(0L, e.dl(id)!!.finishedAt)
        dl.list()?.let { assertEquals(emptyList<String>(), it.toList()) }
        dl.delete()
        assertTrue(away.renameTo(dl))
        waitFor("fin une fois la carte revenue", 60_000, { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertArrayEquals(bytes, File(dl, "sortie.bin").readBytes())
    }

    /** Moved to its folder, its end not noted (storage full), then that folder out of reach: the whole file is there, it is waited for. */
    @Test fun aFileMovedToACardThenTakenOutIsWaitedFor() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val (folder, away) = File(dl, "Range") to File(root, "ailleurs")
        val (notes, kept) = File(data, "downloads") to File(data, "downloads-gardés")
        val moved = java.util.concurrent.atomic.AtomicBoolean()
        e.afterMove = {
            if (moved.compareAndSet(false, true)) {
                assertTrue(notes.renameTo(kept))
                notes.writeText("") // not one more file can be written there
                assertTrue(folder.renameTo(away))
            }
        }
        val id = import(e, "range.bin", bytes, 2)
        e.setFolder(id, "Range")
        waitFor("rangé puis hors d'atteinte") { away.isDirectory }
        Thread.sleep(6_000) // tried again, still out of reach
        assertEquals("parties oubliées", listOf<Byte>(2, 2), e.dl(id)!!.parts.toList())
        assertTrue(notes.delete() && kept.renameTo(notes) && away.renameTo(folder))
        waitFor("fin une fois la carte revenue", 60_000, { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertArrayEquals(bytes, File(folder, "range.bin").readBytes())
    }

    /** The same when the app restarts without that card: nothing is received again. */
    @Test fun aFileMovedToACardIsWaitedForAfterARestartToo() {
        val bytes = content(PART.toInt() + 500_000)
        val card = File(root, "carte").apply { mkdirs() }
        val away = File(root, "ailleurs")
        val (notes, kept) = File(data, "downloads") to File(data, "downloads-gardes")
        val e = engine()
        e.start()
        e.afterMove = { if (notes.isDirectory && notes.renameTo(kept)) notes.writeText("") }
        val id = import(e, "range.bin", bytes, 2)
        e.downloadDir = card
        waitFor("rangé sur la carte") { File(card, "range.bin").isFile && notes.isFile }
        Thread.sleep(500)
        e.stop()
        assertTrue(notes.delete() && kept.renameTo(notes) && card.renameTo(away))
        val again = engine()
        again.finishRetryMs = 500
        again.start()
        Thread.sleep(4_000)
        assertTrue("repris à zéro", !File(dl, "range.bin").exists())
        assertEquals("annoncé hors d'atteinte", 0L, again.dl(id)!!.finishedAt)
        assertTrue(away.renameTo(card))
        waitFor("fin une fois la carte revenue", 60_000, { again.downloads.value }) { again.dl(id)?.let { it.finishedAt > 0 } == true }
        assertArrayEquals(bytes, File(card, "range.bin").readBytes())
    }

    /** A write refused by the storage: what was written just before may be gone too. */
    @Test fun aWriteErrorMakesTheFileDoubtful() {
        val e = engine()
        e.start()
        val id = import(e, "erreur.bin", content(PART.toInt() + 500_000), 1)
        val alert = org.dkf.jed2k.alert.TransferDiskIOErrorAlert(Hash.fromString(id.uppercase()), org.dkf.jed2k.exception.ErrorCode.IO_EXCEPTION)
        Ed2kEngine::class.java.getDeclaredMethod("handleAlert", org.dkf.jed2k.alert.Alert::class.java).apply { isAccessible = true }.invoke(e, alert)
        assertTrue(File(data, "resume/$id.doute").isFile)
    }

    /** Part hashes of another file: no part could ever be right, the import is refused. */
    @Test fun aPartMetWithTheHashesOfAnotherFileIsRefused() {
        val bytes = content(PART.toInt() + 500_000)
        val part = File(dl, "autre.import").apply { writeBytes(bytes) }
        val h = java.nio.channels.FileChannel.open(part.toPath()).use { Ed2kHasher.hash(it, bytes.size.toLong()) }
        val e = engine()
        e.start()
        val met = partMet(h.md4, h.parts.reversed(), "autre.bin", bytes.size.toLong(), null)
        assertTrue(runCatching { runBlocking { e.importPart(met, part) } }.exceptionOrNull() is IllegalArgumentException)
        assertTrue("fichier d'eMule touché", part.readBytes().contentEquals(bytes))
    }

    /** A flush that fails while the file is being proven: what was read then proves nothing, it is checked again. */
    @Test fun aFailureDuringTheProofKeepsTheDoubt() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val calls = java.util.concurrent.atomic.AtomicInteger()
        var kept = false
        e.syncFile = { ch ->
            when (calls.getAndIncrement()) {
                0 -> throw java.io.IOException("No space left on device")
                1 -> e.doubtForTest(File(data, "resume").list()!!.first { it.endsWith(".doute") }.removeSuffix(".doute"))
                else -> kept = kept || File(data, "resume").list()!!.any { it.endsWith(".doute") }
            }
            ch.force(true)
        }
        val id = import(e, "pendant.bin", bytes, 2)
        waitFor("fin", 60_000, { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertTrue("terminé sans nouveau contrôle", kept)
    }

    /** Bad parts of a download paused by the user wait for them. */
    @Test fun aPausedDoubtfulDownloadStaysPaused() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val calls = java.util.concurrent.atomic.AtomicInteger()
        e.syncFile = {
            if (calls.getAndIncrement() == 0) {
                damage(File(dl, "pause.bin"))
                throw java.io.IOException("No space left on device")
            }
            it.force(true)
        }
        val id = import(e, "pause.bin", bytes, 2)
        e.pause(id)
        waitFor("seconde partie oubliée", detail = { e.downloads.value }) { e.dl(id)?.done == PART }
        Thread.sleep(500)
        assertTrue(e.pausedForTest(id))
    }

    /** A hash counted without eMule's empty last part, for a size that is a multiple of the part's: every part is right, it ends. */
    @Test fun aFileWithoutTheEmptyLastPartEnds() {
        val bytes = content(2 * PART.toInt())
        val parts = listOf(bytes.copyOfRange(0, PART.toInt()), bytes.copyOfRange(PART.toInt(), bytes.size)).map { md4(it) }
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val calls = java.util.concurrent.atomic.AtomicInteger()
        e.syncFile = { if (calls.getAndIncrement() == 0) throw java.io.IOException("No space left on device") else it.force(true) }
        val part = File(dl, "multiple.import").apply { writeBytes(bytes) }
        val id = runBlocking { e.importPart(partMet(md4(parts[0] + parts[1]), parts, "multiple.bin", bytes.size.toLong(), null), part) }
        waitFor("fin", detail = { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertTrue(calls.get() > 1)
        assertArrayEquals(bytes, File(dl, "multiple.bin").readBytes())
    }

    private fun md4(b: ByteArray): ByteArray = org.dkf.jed2k.hash.MD4().digest(b)

    /** What the system had not written yet, in the second part, is gone. */
    private fun damage(f: File) = java.io.RandomAccessFile(f, "rw").use {
        it.seek(PART + 1_000)
        it.write(ByteArray(4_096))
    }

    private companion object {
        const val PART = 9_728_000L
        const val A = "10.77.0.2"
        const val B = "10.77.0.3"
    }
}
