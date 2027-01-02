package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
import java.util.concurrent.atomic.AtomicReference

/**
 * An eMule download survives what happens to a phone: storage full, file gone, folder out of
 * reach, app killed by Android at the worst moment, file of the app damaged by a power cut.
 */
class PannesEmuleTest {
    private val root: File = Files.createTempDirectory("pannes-emule").toFile()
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

    // ---- storage full ----

    @Test fun aStorageCompletelyFullKeepsDownloadsPausedAndTheyComeBackWithTheSpace() {
        var free = 10L shl 30
        val e = engine(free = { free })
        e.start()
        val id = runBlocking { e.add(link("a.bin", 1)) }
        free = 100L shl 20
        waitFor("pause sous l'espace minimal") { e.diskFull }
        free = 0
        Thread.sleep(11_000) // two checks (every 5 s)
        assertTrue("le téléchargement a repris alors qu'il ne reste plus un octet", e.diskFull)
        assertTrue(e.pausedForTest(id))
        waitFor("raison affichée sur la ligne") { e.dl(id)?.error != null }
        // one more, added while the storage is full: it waits too
        val late = runBlocking { e.add(link("b.bin", 2)) }
        waitFor("ajout en attente de place", 12_000) { e.pausedForTest(late) }
        free = 10L shl 30
        waitFor("reprise avec l'espace") { !e.diskFull && !e.pausedForTest(id) && !e.pausedForTest(late) }
        assertEquals(DownloadStatus.ACTIVE, e.dl(id)?.status)
        waitFor("plus d'avertissement") { e.dl(id)?.error == null }
    }

    /** A phone almost full (2.5 GB left, 2 GB kept): a small file downloads as usual, a big one is told at once. */
    @Test fun onAnAlmostFullPhoneOnlyAFileThatCannotFitIsTold() {
        val e = engine(free = { 2_560L shl 20 })
        val told = java.util.concurrent.CopyOnWriteArrayList<Ed2kEvent.NoRoom>()
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { e.events.collect { if (it is Ed2kEvent.NoRoom) told += it } }
        e.start()
        val small = runBlocking { e.add(link("petit.bin", 3, 100L shl 20)) }
        val big = runBlocking { e.add(link("grand.bin", 4, 4_000L shl 20)) }
        waitFor("avertissement") { told.isNotEmpty() }
        assertEquals(listOf("grand.bin"), told.map { it.name })
        Thread.sleep(6_000) // one check of the free space
        assertFalse(e.diskFull)
        assertFalse(e.pausedForTest(small))
        assertFalse(e.pausedForTest(big))
        scope.cancel()
    }

    @Test fun aWriteErrorIsForgottenAndTheDownloadGoesOnOnceTheStorageWorksAgain() {
        assumeTrue("adresses 10.77.0.2-3 absentes : test ignoré", listOf(A, B).all { a -> runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess })
        assumeTrue("/dev/full absent : test ignoré", File("/dev/full").exists())
        val bytes = content(700_000)
        val share = File(root, "partage").apply { mkdirs() }
        File(share, "film.mkv").writeBytes(bytes)
        val seed = engine(File(root, "b"), share, B).also { it.start() }
        waitFor("fichier partagé") { seed.shared.files.value.isNotEmpty() }
        val k = seed.shared.files.value.single().known
        val e = engine(address = A)
        e.start()
        val id = runBlocking { e.add(ParsedLink.Ed2kFile(ContentId.Ed2kHash(k.md4Hex.lowercase()), "film.mkv", k.size, emptyList(), null), AddOptions(paused = true)) }
        // every write answers « no space left on device »
        val target = File(dl, "film.mkv")
        target.delete()
        Files.createSymbolicLink(target.toPath(), File("/dev/full").toPath())
        e.resume(id)
        e.addSources(id, listOf("$B:${seed.options.tcpPort}"))
        waitFor("erreur d'écriture vue", 60_000, { e.downloads.value }) { e.dl(id)?.error != null }
        Files.delete(target.toPath())
        waitFor("téléchargement fini une fois le stockage revenu", 120_000, { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertEquals(null, e.dl(id)?.error)
        assertArrayEquals(bytes, target.readBytes())
    }

    // ---- file or folder gone ----

    @Test fun aPartialFileDeletedOrCutIsDownloadedAgainNeverDeclaredComplete() {
        var e = engine()
        e.start()
        val bytes = content(2 * PART.toInt() + 500_000)
        val id = import(e, "gros.bin", bytes, 2)
        val gone = import(e, "parti.bin", content(PART.toInt() + 500_000, 2), 1)
        waitFor("parties importées") { e.dl(id)?.parts?.count { it == 2.toByte() } == 2 && e.dl(gone)?.parts?.count { it == 2.toByte() } == 1 }
        e.stop()
        java.io.RandomAccessFile(File(dl, "gros.bin"), "rw").use { it.setLength(PART + 1000) } // the second part is no longer whole
        assertTrue(File(dl, "parti.bin").delete())

        e = engine()
        e.start()
        waitFor("reprise") { e.dl(id) != null && e.dl(gone) != null }
        assertEquals(listOf<Byte>(2, 0, 0), e.dl(id)!!.parts)
        assertEquals("parties d'un fichier effacé déclarées reçues", listOf<Byte>(0, 0), e.dl(gone)!!.parts)
    }

    @Test fun aFolderOutOfReachAtStartNeverLosesTheDownload() {
        var e = engine()
        e.start()
        val id = import(e, "carte.bin", content(PART.toInt() + 500_000), 1)
        waitFor("import") { e.dl(id) != null }
        e.stop()
        // the storage is not there yet: the app starts on its fallback folder, as Engines.usable does
        val away = File(root, "ailleurs")
        assertTrue(dl.renameTo(away))
        val fallback = File(root, "secours").apply { mkdirs() }
        e = engine(folder = fallback)
        e.start()
        val meanwhile = runBlocking { e.add(link("secours.bin", 7)) }
        Thread.sleep(1_000)
        e.stop()
        assertTrue(away.renameTo(dl))

        e = engine()
        e.start()
        waitFor("le téléchargement est toujours là") { e.dl(id)?.parts?.firstOrNull() == 2.toByte() }
        assertTrue("ajouté sur le dossier de secours, puis perdu", e.dl(meanwhile) != null)
    }

    @Test fun aStorageThatComesBackWhileRunningGivesItsDownloadsBack() {
        var e = engine()
        e.start()
        val id = import(e, "carte.bin", content(PART.toInt() + 500_000), 1)
        waitFor("import") { e.dl(id) != null }
        e.stop()
        val away = File(root, "ailleurs")
        assertTrue(dl.renameTo(away))
        e = engine(folder = File(root, "secours").apply { mkdirs() })
        e.start()
        Thread.sleep(1_000)
        waitFor("toujours affiché, avec la raison") { e.dl(id)?.error != null }
        // the user gives the same link again: what was received is not written over
        runBlocking { e.add(ParsedLink.Ed2kFile(ContentId.Ed2kHash(id), "carte.bin", PART + 500_000, emptyList(), null)) }
        assertTrue(away.renameTo(dl))
        waitFor("repris sans redémarrage", 40_000) { e.dl(id)?.parts?.firstOrNull() == 2.toByte() }
    }

    @Test fun aCardRemovedDuringADownloadForgetsNothingOfIt() {
        val e = engine()
        e.start()
        val id = import(e, "carte.bin", content(PART.toInt() + 500_000), 1)
        waitFor("import") { e.dl(id)?.parts?.firstOrNull() == 2.toByte() }
        val away = File(root, "ailleurs")
        assertTrue(dl.renameTo(away))
        e.writeErrorForTest(id)
        Thread.sleep(6_000) // one try, the card still away
        assertTrue("réessayé sans la carte", e.dl(id)?.error != null)
        assertTrue(away.renameTo(dl))
        assertEquals("parties oubliées", 2.toByte(), e.dl(id)?.parts?.firstOrNull())
        e.writeErrorForTest(id)
        waitFor("reprise") { e.dl(id)?.error == null }
        assertEquals(2.toByte(), e.dl(id)?.parts?.firstOrNull())
    }

    // ---- app killed at the end of a download ----

    @Test fun aDownloadCompleteWhenTheAppDiedIsFinishedAtTheNextStart() {
        val bytes = content(PART.toInt() + 500_000)
        var e = engine()
        e.start()
        val id = import(e, "fini.bin", bytes, 2) // every part is there, nothing has run its end yet
        e.stop()
        assertEquals("la fin a déjà eu lieu : le test ne prouve rien", emptyList<HistoryEntry>(), e.history.value)
        e = engine()
        e.start()
        waitFor("fin du téléchargement", detail = { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertArrayEquals(bytes, File(dl, "fini.bin").readBytes())
        assertEquals(1, e.history.value.size)
        assertFalse(File(data, "resume/$id.atp").exists())
    }

    @Test fun aDownloadThatEndsOnAFullStorageIsNeverForgotten() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        e.finishRetryMs = 500
        val id = import(e, "plein.bin", bytes, 2)
        // not one more file can be written in the app's own folder
        val notes = File(data, "downloads")
        assertTrue(notes.deleteTree())
        notes.writeText("")
        Thread.sleep(8_000)
        assertFalse(e.dl(id)!!.finishedAt > 0)
        assertTrue("état de reprise effacé alors que la fin n'est écrite nulle part", File(data, "resume/$id.atp").isFile)
        assertTrue(notes.delete())
        waitFor("fin enregistrée une fois la place revenue", 90_000, { e.downloads.value }) { e.dl(id)?.let { it.finishedAt > 0 } == true }
        assertEquals(1, e.history.value.size)
        assertArrayEquals(bytes, File(dl, "plein.bin").readBytes())
    }

    @Test fun aHugeCopyCutByAKillDoesNotStayHiddenOnThePhone() {
        val cut = File(dl, ".~a123.tmp").apply { writeText("4 Go") }
        cut.setLastModified(System.currentTimeMillis() - 60_000)
        engine().start()
        waitFor("copie coupée effacée") { !cut.exists() }
    }

    @Test fun aKillRightAfterTheMoveKeepsTheFinishedFileAndNoEmptyCopy() {
        val bytes = content(PART.toInt() + 500_000)
        val before = File(root, "data-tuee")
        val seen = AtomicReference<File>()
        val e = engine()
        e.start()
        val cat = e.saveCategory(Ed2kCategory(0, "Films", folder = "Films"))
        e.afterMove = { f ->
            // what is on the disk if Android kills the app now
            if (seen.compareAndSet(null, f)) data.copyRecursively(before)
        }
        val id = import(e, "film.bin", bytes, 1)
        e.setCategory(id, cat.id)
        e.stop()
        // the last part arrives, then the end of the download runs
        val again = engine()
        again.afterMove = e.afterMove
        again.start()
        again.remove(id, true)
        waitFor("retiré") { again.dl(id) == null }
        val whole = import(again, "film.bin", bytes, 2)
        again.setCategory(whole, cat.id)
        waitFor("fin", detail = { again.downloads.value }) { again.dl(whole)?.let { it.finishedAt > 0 } == true }
        again.stop()
        val moved = seen.get()

        val restarted = engine(before)
        restarted.start()
        waitFor("fichier fini retrouvé", detail = { restarted.downloads.value }) { restarted.dl(whole)?.let { it.finishedAt > 0 } == true }
        assertEquals(moved.absolutePath, restarted.finishedFile(whole)?.absolutePath)
        assertArrayEquals(bytes, moved.readBytes())
        assertEquals("un seul fichier au total", listOf(moved.absolutePath), dl.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toList())
        assertEquals(1, restarted.history.value.size)
        // « Mes fichiers »: in the list, then taken off it, never a file of the user beside it
        File(moved.parentFile, "à moi.txt").writeText("x")
        assertEquals(listOf(moved.absolutePath), restarted.finishedFiles().map { it.absolutePath })
        restarted.rename(whole, "propre.bin")
        restarted.setFolder(whole, "Rangé")
        val tidy = restarted.finishedFile(whole)!!
        assertEquals("propre.bin", tidy.name)
        restarted.clearFinished()
        assertEquals("renommé puis rangé, l'historique suit", listOf(tidy.absolutePath), restarted.finishedFiles().map { it.absolutePath })
        tidy.appendText("x")
        assertEquals("autre taille : un autre fichier", emptyList<File>(), restarted.finishedFiles())
    }

    /** Removed, then added again at once: the removal under way does not take the new download with it. */
    @Test fun aDownloadAddedAgainRightAfterItsRemovalStays() {
        val e = engine()
        e.start()
        val id = runBlocking { e.add(link("encore.bin", 9)) }
        waitFor("ajout") { e.dl(id) != null }
        repeat(3) {
            e.remove(id, true)
            assertEquals(id, runBlocking { e.add(link("encore.bin", 9)) })
        }
        Thread.sleep(2_500)
        assertTrue(e.dl(id) != null)
        val part = import(e, "importe.bin", content(PART.toInt() + 500_000), 1)
        e.remove(part, true)
        assertEquals(part, import(e, "importe.bin", content(PART.toInt() + 500_000), 1))
    }

    /** The link of a download in progress, opened while eMule starts: what was received stays. */
    @Test fun aLinkOpenedDuringTheStartKeepsTheProgress() {
        val e = engine()
        e.start()
        val bytes = content(PART.toInt() + 500_000)
        val id = import(e, "avance.bin", bytes, 1)
        waitFor("import") { (e.dl(id)?.done ?: 0) >= PART }
        e.stop()
        // the protections are read before the downloads come back: a slow phone
        val again = engine(security = { SecurityConfig().also { Thread.sleep(1_500) } })
        val start = Thread { again.start() }.apply { start() }
        while (!again.sessionOpen) Thread.onSpinWait()
        val same = ParsedLink.Ed2kFile(ContentId.Ed2kHash(id), "avance.bin", bytes.size.toLong(), emptyList(), null)
        assertEquals(id, runBlocking { again.add(same) })
        start.join()
        waitFor("repris", detail = { again.downloads.value }) { (again.dl(id)?.done ?: 0) >= PART }
        assertEquals(1, dl.walkTopDown().count { it.isFile })
    }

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
        e.syncFile = { throw java.io.IOException("No space left on device") }
        val id = import(e, "doute.bin", bytes, 2)
        waitFor("doute noté") { File(data, "resume/$id.doute").isFile }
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

    /** One file of the backup that cannot be put back does not leave the others to be written over. */
    @Test fun aBackupPutBackInPartIsKeptToo() {
        val before = engine(File(root, "autre"))
        before.community.addFriend("Ancien", "192.0.2.1", 4662)
        val backup = linkedMapOf("amis.txt" to before.backupFiles().getValue("amis.txt"), "identite.txt" to "rien".toByteArray())
        val e = engine()
        e.community.addFriend("Nouveau", "192.0.2.2", 4662)
        assertTrue(runCatching { e.restoreFiles(backup) }.isFailure)
        assertEquals(listOf("Ancien"), e.community.friends.value.map { it.name })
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

    /** What the app keeps in memory does not take the place of what was put back. */
    @Test fun aRestoredBackupIsNotUndoneByTheNextSave() {
        val (fake, noted) = "%032x".format(31) to "%032x".format(32)
        val before = engine(File(root, "autre"))
        before.community.addFriend("Ancien", "192.0.2.1", 4662)
        before.fakes.add(fake, 5, "faux.bin")
        before.metClients.setNote(noted, "gentil")
        before.stats.fileFinished()
        before.saveCategory(Ed2kCategory(0, "Gardée"))
        val backup = before.backupFiles()
        val e = engine()
        e.community.addFriend("Nouveau", "192.0.2.2", 4662)
        repeat(3) { e.stats.fileFinished() }
        e.restoreFiles(backup)
        assertEquals(1L, e.stats.snapshot().total.finished)
        e.stats.save()
        e.community.addFriend("Ajouté", "192.0.2.3", 4662)
        e.fakes.add("%032x".format(33), 6, "autre.bin")
        e.metClients.setNote("%032x".format(34), "autre")
        e.saveCategory(Ed2kCategory(0, "Neuve"))
        val again = engine()
        assertEquals(1L, again.stats.snapshot().total.finished)
        assertEquals(setOf("Ancien", "Ajouté"), again.community.friends.value.map { it.name }.toSet())
        assertTrue(again.fakes.contains(fake))
        assertEquals("gentil", again.metClients.notes.value[noted])
        again.start()
        assertEquals(listOf("Gardée", "Neuve"), again.categories.value.filter { it.id != 0 }.map { it.name })
    }

    /** Its own name or its own folder asked again: nothing moves; on a storage full to the last byte, nothing is lost. */
    @Test fun aFinishedFileKeepsItsNameWhenNothingChangesOrCanBeWritten() {
        val bytes = content(PART.toInt() + 500_000)
        val e = engine()
        e.start()
        val id = import(e, "nom.bin", bytes, 2)
        waitFor("fin") { e.dl(id)?.let { it.finishedAt > 0 } == true }
        e.rename(id, "nom.bin")
        e.setFolder(id, null)
        assertEquals(listOf("nom.bin"), dl.list()!!.toList())
        val notes = File(data, "downloads")
        val kept = File(data, "downloads-gardés")
        assertTrue(notes.renameTo(kept))
        notes.writeText("") // not one more file can be written there
        e.rename(id, "autre.bin")
        e.setFolder(id, "Rangé")
        assertTrue(notes.delete() && kept.renameTo(notes))
        assertEquals(File(dl, "nom.bin").absolutePath, e.finishedFile(id)?.absolutePath)
        e.stop()
        val again = engine()
        again.start()
        assertEquals(File(dl, "nom.bin").absolutePath, again.finishedFile(id)?.absolutePath)
    }

    /** An older backup put back: the files for some people only of both sides stay so, at once and after a restart. */
    @Test fun aBackupNeverOpensAPrivateFile() {
        val (old, recent) = "%032x".format(21) to "%032x".format(22)
        val before = engine(File(root, "autre"))
        before.community.privateFiles.allow(old, emptyList())
        val backup = before.backupFiles()
        val e = engine()
        e.community.privateFiles.setFriendsOnly(recent, true)
        e.restoreFiles(backup)
        for (marks in listOf(e.community.privateFiles, PrivateFiles(File(data, PrivateFiles.NAME)))) {
            assertTrue(marks.isPrivate(old))
            assertEquals(setOf(PrivateFiles.FRIENDS), marks.allowed(recent))
        }
        // a message with an impossible attachment leaves no mark
        e.start()
        val odd = fr.lillite.partage.core.chat.Attachment("a.bin", 200L shl 40, "%032x".format(23), "")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { e.downloadAttachment("127.0.0.1", 4662, odd) } }
        assertFalse(e.community.privateFiles.isPrivate(odd.hash))
    }

    /** A size no file has, from a link or a state saved by an earlier version: refused, never opened. */
    @Test fun anImpossibleSizeIsRefused() {
        val huge = 200L shl 40
        val e = engine()
        e.start()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { e.add(link("enorme.bin", 11, huge)) } }
        val id = runBlocking { e.add(link("normal.bin", 12)) }
        e.stop()
        val states = data.walkTopDown().first { it.name == "$id.atp" }.parentFile
        val hash = org.dkf.jed2k.protocol.Hash.fromString("%032X".format(13))
        val atp = org.dkf.jed2k.AddTransferParams(hash, 1, huge, File(dl, "enorme.bin"), false)
        val state = java.nio.ByteBuffer.allocate(atp.bytesCount()).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { atp.put(it) }.array()
        val saved = File(states, "%032x.atp".format(13)).apply { writeBytes(state) }
        val again = engine()
        again.start()
        waitFor("normal repris") { again.dl(id) != null }
        assertEquals(null, again.dl("%032x".format(13)))
        assertFalse(saved.exists())
    }

    // ---- the app's own files ----

    @Test fun aPausedDownloadStaysInTheListAndPausedWhenOneOfItsFilesIsDamaged() {
        var e = engine()
        e.start()
        val resume = runBlocking { e.add(link("un.bin", 5)) }
        val state = runBlocking { e.add(link("deux.bin", 6)) }
        val both = runBlocking { e.add(link("trois.bin", 8)) }
        listOf(resume, state, both).forEach { e.pause(it) }
        val zeros = import(e, "zeros.bin", content(PART.toInt() + 500_000), 1)
        waitFor("import") { e.dl(zeros) != null }
        e.pause(zeros)
        e.stop()
        // the blocks were never written: a file full of zeros, its spare copy whole
        File(data, "resume/$zeros.atp").let {
            it.copyTo(File(data, "resume/$zeros.bak"), overwrite = true)
            it.writeBytes(ByteArray(it.length().toInt()))
        }
        // a power cut left an empty file: the rename reached the disk, not the content
        File(data, "resume/$resume.atp").writeText("")
        File(data, "downloads/$state.properties").writeText("")
        listOf("atp", "bak").forEach { File(data, "resume/$both.$it").writeText("") }
        e = engine()
        e.start()
        waitFor("toujours dans la liste") { listOf(resume, state, both).all { e.dl(it) != null } }
        assertEquals("copie de secours ignorée", 2.toByte(), e.dl(zeros)?.parts?.firstOrNull())
        assertEquals(DownloadStatus.PAUSED, e.dl(resume)!!.status)
        assertEquals(DownloadStatus.PAUSED, e.dl(state)!!.status)
        assertEquals(DownloadStatus.PAUSED, e.dl(both)!!.status)
    }

    @Test fun aRemovedDownloadIsNotWrittenBackByALateSave() {
        var e = engine()
        e.start()
        val ids = (1..30).map { n -> runBlocking { e.add(link("f$n.bin", 100 + n)) } }
        // a pause asks for the resume data; the removal comes before the answer is read
        ids.forEach {
            e.pause(it)
            e.remove(it, true)
        }
        Thread.sleep(1_500)
        assertEquals(emptyList<String>(), File(data, "resume").list().orEmpty().toList())
        e.stop()
        e = engine()
        e.start()
        Thread.sleep(1_000)
        assertEquals(emptyList<Ed2kDownload>(), e.downloads.value)
    }

    @Test fun aDownloadRemovedWhileTheEngineIsStoppedDoesNotComeBack() {
        var e = engine()
        e.start()
        val id = import(e, "retire.bin", content(PART.toInt() + 500_000), 1)
        waitFor("import") { e.dl(id) != null }
        e.stop()
        e.remove(id, true)
        assertFalse(File(dl, "retire.bin").exists())
        e = engine()
        e.start()
        Thread.sleep(1_000)
        assertEquals(emptyList<Ed2kDownload>(), e.downloads.value)
    }

    @Test fun aHistoryLineCutByAKillDoesNotEatTheNextOne() {
        val store = DownloadStore(data)
        store.addHistory(HistoryEntry("a".repeat(32), "un", 1, 1, 1, 0, "/un"))
        File(data, "history.tsv").appendText("bbbbbbbb\tdeu") // killed in the middle of the line
        store.addHistory(HistoryEntry("c".repeat(32), "trois", 3, 3, 3, 0, "/trois"))
        assertEquals(listOf("un", "trois"), store.history().map { it.name })
    }

    private companion object {
        const val PART = 9_728_000L
        const val A = "10.77.0.2"
        const val B = "10.77.0.3"
    }

    @Test fun aDamagedServerListIsKeptAsideBeforeTheAppsOwnIsTaken() {
        val f = File(Files.createTempDirectory("serveurs").toFile(), "server.met")
        val damaged = byteArrayOf(0x42, 1, 2, 3, 4, 5)
        f.writeBytes(damaged)
        val l = ServerList(f, { emptyList() })
        l.load()
        val aside = f.parentFile.listFiles().orEmpty().single { it.name.startsWith("server.met.illisible-") }
        assertTrue(damaged.contentEquals(aside.readBytes()))
        assertTrue("the list goes on", f.isFile && f.length() > 5)
        f.parentFile.deleteTree()
    }

    /** PN-2, PN-5: moved to another phone once eMule is stopped, a download goes on with its own file and touches no other. */
    @Test fun aMovedDownloadGoesOnWithItsOwnFile() {
        val content = kotlin.random.Random(5).nextBytes(PART.toInt() + 1000)
        val e = engine().also { it.start() }
        val id = import(e, "x.bin", content, 1)
        e.stop()
        val mine = e.savedUnfinishedFiles().single()
        e.close()

        val here = File(root, "ici").apply { mkdirs() }
        File(here, "x.bin").writeText("à moi")
        val placed = mine.copyTo(File(here, "x (1).bin"))
        val there = mine.path
        mine.delete()
        val states = File(data, "resume").listFiles()!!.filter { MovedDownloads.isState("resume/" + it.name) }
        assertTrue(states.isNotEmpty())
        states.forEach { it.writeBytes(MovedDownloads.attach(it.readBytes(), mapOf(there to placed)) { f -> f }) }
        val moved = engine(folder = here).also { it.start() }
        waitFor("reprise", detail = { moved.downloads.value }) { (moved.dl(id)?.done ?: 0) >= PART }
        assertEquals(placed.path, moved.savedUnfinishedFiles().single().path)
        assertEquals("à moi", File(here, "x.bin").readText())
        assertArrayEquals(byteArrayOf(1, 2), MovedDownloads.attach(byteArrayOf(1, 2), emptyMap()) { it })
    }

    /** PN-16: an old backup put back over a download finished since would download it all again. */
    @Test fun anOldBackupDoesNotTakeBackADownloadFinishedSince() {
        val bytes = content((2 * PART).toInt())
        val e = engine().also { it.start() }
        val id = import(e, "film.bin", bytes, 1)
        waitFor("reprise écrite") { File(data, "resume/$id.atp").isFile }
        e.stop()
        val old = listOf("resume/$id.atp", "downloads/$id.properties").associateWith { File(data, it).readBytes() }
        // the same download, finished since
        data.deleteTree()
        dl.listFiles().orEmpty().forEach { it.deleteTree() }
        val later = engine().also { it.start() }
        assertEquals(id, import(later, "film.bin", bytes, 2))
        waitFor("fini", 60_000, { later.downloads.value }) { later.dl(id)?.let { it.finishedAt > 0 } == true }
        assertTrue(id in later.ownDownloads())
        later.stop()
        // what the restore did before: nothing says any more that it is here
        old.forEach { (n, b) -> File(data, n).writeBytes(b) }
        val again = engine().also { it.start() }
        waitFor("reprise de l'ancienne sauvegarde") { again.dl(id) != null }
        assertEquals("the old state is what makes it download again", 0L, again.dl(id)!!.finishedAt)
    }

    /** PN-22: written while eMule goes on, so a phone that turns off a moment later loses nothing. */
    @Test fun everythingIsWrittenWhileEmuleGoesOn() {
        val e = engine().also { it.start() }
        val id = import(e, "enregistre.bin", ByteArray(3 * PART.toInt() / 2) { it.toByte() }, complete = 1)
        waitFor("téléchargement repris") { e.dl(id) != null }
        val before = data.walkTopDown().filter { it.isFile }.associateWith { it.lastModified() }
        Thread.sleep(1_100)
        assertTrue("réponses attendues", e.saveNow(5_000))
        assertTrue("eMule arrêté", e.status.value.running)
        assertTrue("rien d'écrit", data.walkTopDown().any { it.isFile && it.lastModified() > (before[it] ?: 0) })
        assertTrue(File(data, "known.met").isFile)
    }

    /** CM-3: the app is told which files of its folder it downloaded, a renamed folder included. */
    @Test fun whatWasDownloadedIsToldFromWhatWasPutThere() {
        val seen = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        val e = engine(own = { l, mine -> l.onEach { seen[it.name] = mine(it) }.filter(mine) }).also { it.start() }
        val content = ByteArray(200_000) { it.toByte() }
        val id = import(e, "telecharge.pdf", content, complete = 1)
        waitFor("téléchargement fini", detail = { e.dl(id) }) { e.history.value.any { it.name == "telecharge.pdf" } }
        File(dl, "impots.pdf").writeText("personnel")
        e.shared.rescan()
        assertEquals(false, seen["impots.pdf"])
        assertEquals(true, seen["telecharge.pdf"])
        waitFor("partage") { e.shared.files.value.map { it.known.name } == listOf("telecharge.pdf") }
        // the history erased: still a download, never a personal document
        e.clearFinished()
        e.clearHistory()
        e.shared.rescan()
        assertEquals(true, seen["telecharge.pdf"])
        assertEquals(listOf("telecharge.pdf"), e.shared.files.value.map { it.known.name })
    }
}
