package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** Full storage, a kill, a missing card, damaged files: no torrent, no choice and no progress is lost. */
class PannesBitTorrentTest {
    private lateinit var root: File
    private lateinit var data: File
    private lateinit var dl: File
    private var engine: TorrentEngine? = null

    @Before fun setUp() {
        root = Files.createTempDirectory("btpannes").toFile()
        data = File(root, "data")
        dl = File(root, "dl").apply { mkdirs() }
    }

    @After fun tearDown() {
        engine?.close()
        root.deleteTree()
    }

    private fun opts() = BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false)

    private fun start(folder: File = dl, s: BtSettings = opts(), before: (TorrentEngine) -> Unit = {}): TorrentEngine =
        TorrentEngine(data, folder, s).also {
            before(it)
            it.start()
            engine = it
        }

    /** The app is killed: nothing more is written than what already was. */
    private fun kill() {
        engine?.abandonLikeACrash()
        engine = null
    }

    /** Three files of 300 000 bytes in [folder], and their .torrent (v1: no padding files between them). */
    private fun torrent(folder: File, name: String = "pack"): ByteArray {
        val dir = File(folder, name).apply { mkdirs() }
        listOf("a.bin", "b.bin", "c.bin").forEachIndexed { i, n -> File(dir, n).writeBytes(Random(i).nextBytes(300_000)) }
        return TorrentBuilder().path(dir).flags(TorrentBuilder.V1_ONLY).generate().entry().bencode()
    }

    /** A torrent of files made elsewhere: nothing of it is in the download folder. */
    private fun missing(name: String = "pack") = torrent(File(root, "ailleurs"), name)

    private fun waitFor(ms: Long = 15_000, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (runCatching(ok).getOrDefault(false)) return true
            Thread.sleep(100)
        }
        return ok()
    }

    private fun row(id: String) = engine!!.torrents.value.firstOrNull { it.id == id }

    private fun resumeOf(id: String) = File(data, "resume/$id.resume")

    private fun add(bytes: ByteArray, o: AddOptions = AddOptions()) = runBlocking { engine!!.addTorrentBytes(bytes, o) }.also { id ->
        assertTrue("saved", waitFor { resumeOf(id).isFile && row(id) != null })
    }

    @Test fun aKillAfterResumeDoesNotBringItBackPaused() {
        start()
        val id = add(missing(), AddOptions(startPaused = true))
        assertTrue(waitFor { row(id)?.state == TransferState.PAUSED })
        engine!!.resume(id)
        assertTrue(waitFor { row(id)?.state != TransferState.PAUSED })
        Thread.sleep(1_000)
        kill()
        start()
        assertTrue(waitFor { row(id) != null })
        assertTrue("paused again", waitFor { row(id)?.state != TransferState.PAUSED && row(id)?.autoManaged == true })
    }

    @Test fun aKillKeepsTheFilesChosenAndThePause() {
        start()
        val id = add(missing())
        engine!!.setFilePriorities(id, listOf(FilePriority.NORMAL, FilePriority.SKIP, FilePriority.SKIP))
        // the pieces of one file of three
        val chosen = { (row(id)?.totalWanted ?: 0) in 300_000L..400_000L }
        assertTrue(waitFor(ok = chosen))
        Thread.sleep(6_000)
        kill()
        start()
        assertTrue("files chosen lost: ${row(id)}", waitFor(ok = chosen))
        engine!!.pause(id)
        Thread.sleep(1_000)
        kill()
        start()
        assertTrue("pause lost", waitFor { row(id)?.state == TransferState.PAUSED })
    }

    /** The pause reached the disk, its resume data did not: a kill right after it, or a full storage. */
    @Test fun aPauseIsKeptWhenItsResumeDataWasNotWritten() {
        start()
        val id = add(missing())
        val other = add(missing("autre"))
        assertTrue(waitFor { row(id)?.autoManaged == true })
        Thread.sleep(1_000)
        val before = resumeOf(id).readBytes()
        engine!!.pause(id)
        Thread.sleep(1_000)
        kill()
        resumeOf(id).writeBytes(before)
        start()
        assertTrue(waitFor { row(other)?.state == TransferState.DOWNLOADING || row(other)?.autoManaged == true })
        Thread.sleep(2_000)
        assertEquals("pause lost", TransferState.PAUSED, row(id)?.state)
        engine!!.resume(id)
        assertTrue(waitFor { row(id)?.state != TransferState.PAUSED })
    }

    @Test fun damagedResumeDataIsRebuiltAndTheProgressFoundAgain() {
        val whole = torrent(dl)
        val half = missing("moitie")
        start()
        val seed = add(whole)
        val part = add(half)
        // one file of three is there
        // … under the name of an unfinished file, and the seed was moved since it was added
        File(root, "ailleurs/moitie/a.bin").copyTo(File(dl, "moitie/a.bin" + PartSuffix.SUFFIX), true)
        assertTrue(waitFor { (row(seed)?.progress ?: 0f) >= 1f })
        val moved = File(root, "films").apply { mkdirs() }
        engine!!.move(seed, moved.path)
        assertTrue(waitFor { row(seed)?.savePath == moved.path && File(moved, "pack/a.bin").isFile })
        engine!!.setCategory(part, "Films")
        kill()
        resumeOf(seed).writeBytes(ByteArray(0))
        resumeOf(part).writeBytes(ByteArray(5_000))
        start()
        assertTrue("the seed goes on", waitFor { row(seed)?.state == TransferState.SEEDING })
        assertTrue("progress lost: ${row(part)}", waitFor { (row(part)?.wantedDone ?: 0) > 250_000 })
        assertTrue(waitFor { row(part)?.state == TransferState.PAUSED })
        assertEquals(Texts.get("bt.resume.rebuilt"), row(part)?.error)
        assertEquals("Films", row(part)?.category)
        assertTrue("the damaged file is kept aside", File(data, "resume/$part.resume.bad").isFile)
        engine!!.resume(part)
        assertTrue(waitFor { row(part)?.state != TransferState.PAUSED && row(part)?.error == null })
    }

    /** A card that can be pulled out: a file in place of its folder stands for a mount point that is gone. */
    private inner class Card {
        val dir = File(root, "carte").apply { mkdirs() }
        private val out = File(root, "carte-retiree")

        fun pull() {
            assertTrue(dir.renameTo(out))
            dir.writeText("")
        }

        fun back() {
            dir.delete()
            assertTrue(out.renameTo(dir))
        }
    }

    @Test fun aCardMissingAtTheStartKeepsTheTorrentAndItsProgress() {
        val card = Card()
        val whole = torrent(card.dir)
        start()
        val id = add(whole, AddOptions(savePath = card.dir.path))
        assertTrue(waitFor { (row(id)?.progress ?: 0f) >= 1f })
        engine!!.close()
        val saved = resumeOf(id).readBytes()
        card.pull()
        start()
        assertTrue("not in the list", waitFor { row(id) != null })
        assertEquals(TransferState.QUEUED, row(id)?.state)
        assertEquals(Texts.get("bt.storage.away"), row(id)?.error)
        assertEquals("progress", 1f, row(id)!!.progress)
        assertTrue("already there", runBlocking { engine!!.addTorrentBytesEx(whole) }.duplicate)
        engine!!.close()
        assertTrue("resume data touched", saved.contentEquals(resumeOf(id).readBytes()))
        start()
        assertTrue(waitFor { row(id) != null })
        card.back()
        assertTrue("not back by itself", waitFor(25_000) { row(id)?.state == TransferState.SEEDING && row(id)?.error == null })
        assertEquals(1f, row(id)!!.progress)
    }

    @Test fun theUsersChoiceOnATorrentWhoseCardIsMissingIsKept() {
        val card = Card()
        start()
        val a = add(torrent(card.dir), AddOptions(savePath = card.dir.path))
        val b = add(torrent(card.dir, "autre"), AddOptions(savePath = card.dir.path))
        engine!!.close()
        card.pull()
        start()
        assertTrue(waitFor { row(a) != null && row(b) != null })
        engine!!.pause(a)
        engine!!.remove(b, deleteFiles = true)
        assertTrue(waitFor { row(a)?.state == TransferState.PAUSED && row(b) == null })
        kill()
        card.back()
        start()
        assertTrue(waitFor { row(a) != null })
        Thread.sleep(1_500)
        assertTrue("started against the user's pause: ${row(a)}", row(a)!!.state == TransferState.PAUSED || row(a)!!.state == TransferState.FINISHED)
        assertNull("removed, and back", row(b))
        assertTrue("files of the card", File(card.dir, "autre/a.bin").isFile)
    }

    @Test fun aCardPulledOutWhileRunningStopsAndStartsAgainByItself() {
        val card = Card()
        start()
        val id = add(torrent(card.dir), AddOptions(savePath = card.dir.path))
        assertTrue(waitFor { row(id)?.state == TransferState.SEEDING })
        card.pull()
        assertTrue("says nothing", waitFor(25_000) { row(id)?.error == Texts.get("bt.storage.away") })
        Thread.sleep(1_500)
        kill()
        card.back()
        start()
        assertTrue("left paused by the app", waitFor(25_000) { row(id)?.state == TransferState.SEEDING && row(id)?.error == null })
    }

    /** Pulled out during a download, then back with the app still running; what is asked meanwhile waits for it. */
    @Test fun aCardBackDuringTheRunStartsItsDownloadsAgain() {
        val card = Card()
        val o = AddOptions(savePath = card.dir.path)
        start()
        val left = add(missing("un"), o)
        val asked = add(missing("deux"), o)
        val paused = add(missing("trois"), o)
        val ids = listOf(left, asked, paused)
        assertTrue(waitFor { ids.all { row(it)?.state !in listOf(null, TransferState.CHECKING, TransferState.PAUSED) } })
        card.pull()
        val away = Texts.get("bt.storage.away")
        assertTrue("says nothing", waitFor(25_000) { ids.all { row(it)?.error == away } })
        engine!!.resume(left)
        engine!!.forceStart(asked)
        engine!!.pause(paused)
        Thread.sleep(2_000)
        assertEquals("started without its card", listOf(false, false), listOf(left, asked).map { engine!!.runs(it) })
        assertEquals(listOf(away, away, null), ids.map { row(it)?.error })
        card.back()
        assertTrue("not back: ${row(left)}", waitFor(25_000) { listOf(left, asked).all { row(it)?.error == null && row(it)?.state != TransferState.PAUSED } })
        assertEquals("place in the queue", listOf(true, false), listOf(left, asked).map { row(it)?.autoManaged })
        assertEquals("started against the user's pause", TransferState.PAUSED, row(paused)?.state)
    }

    /** Card missing since the start and storage full: the choice made then cannot be written in the resume file. */
    @Test fun aChoiceThatCannotBeWrittenIsKeptWhenTheCardIsBack() {
        val card = Card()
        val o = AddOptions(savePath = card.dir.path)
        start()
        val stopped = add(missing("un"), o)
        val started = add(missing("deux"), o.copy(startPaused = true))
        engine!!.close()
        card.pull()
        start()
        assertTrue(waitFor { row(stopped) != null && row(started) != null })
        val resume = File(data, "resume")
        val aside = File(root, "resume-pleine")
        assertTrue(resume.renameTo(aside))
        resume.writeText("")
        engine!!.pause(stopped)
        engine!!.resume(started)
        resume.delete()
        assertTrue(aside.renameTo(resume))
        card.back()
        assertTrue("not started", waitFor(25_000) { row(started)?.error == null && row(started)?.state != TransferState.PAUSED })
        assertTrue(waitFor { row(stopped)?.error == null })
        assertEquals("pause lost", TransferState.PAUSED, row(stopped)?.state)
    }

    /** PN-22: written while the session goes on; the next start after a cut finds the torrent as it was. */
    @Test fun everythingIsWrittenWhileTheSessionGoesOn() {
        start()
        val id = add(torrent(dl))
        assertTrue(waitFor { row(id)?.state == TransferState.SEEDING })
        assertTrue(engine!!.saveNow(5_000))
        assertTrue("session stopped", engine!!.status.value.running)
        engine!!.abandonLikeACrash()
        start()
        assertTrue("not there", waitFor { row(id)?.state == TransferState.SEEDING })
    }

    /** After a second close crash everything comes back paused, a torrent whose card comes later too. */
    @Test fun aSafeStartHoldsTheTorrentsOfAMissingCardToo() {
        val card = Card()
        start()
        val id = add(missing(), AddOptions(savePath = card.dir.path))
        engine!!.close()
        card.pull()
        start { it.startPaused = true }
        assertTrue(waitFor { row(id)?.error == Texts.get("bt.storage.away") })
        card.back()
        assertTrue("not held", waitFor(25_000) { row(id)?.state == TransferState.PAUSED && row(id)?.error == null })
        assertEquals(1, engine!!.safeModePaused)
    }

    @Test fun aPauseMadeWhileTheCardIsOutIsNotUndoneByItsReturn() {
        val card = Card()
        start()
        val id = add(torrent(card.dir), AddOptions(savePath = card.dir.path))
        assertTrue(waitFor { row(id)?.state == TransferState.SEEDING })
        card.pull()
        assertTrue(waitFor(25_000) { row(id)?.error == Texts.get("bt.storage.away") })
        engine!!.pause(id)
        // two more looks at the storage, then the card is back for two
        Thread.sleep(21_000)
        card.back()
        Thread.sleep(21_000)
        assertTrue("started against the user's pause: ${row(id)}", row(id)?.state in listOf(TransferState.PAUSED, TransferState.FINISHED))
        assertFalse(row(id)!!.autoManaged)
    }

    @Test fun aPausedTorrentWhoseResumeDataIsDamagedStaysPaused() {
        start()
        val id = add(torrent(dl))
        assertTrue(waitFor { row(id)?.state == TransferState.SEEDING })
        engine!!.pause(id)
        assertTrue(waitFor { row(id)?.autoManaged == false })
        kill()
        resumeOf(id).writeBytes(ByteArray(0))
        start()
        assertTrue("files not found again: ${row(id)}", waitFor { row(id)?.progress == 1f && row(id)?.state == TransferState.FINISHED })
        assertNull(row(id)?.error)
        // the damaged file was replaced, not only put aside
        assertTrue(waitFor { resumeOf(id).length() > 0 })
    }

    @Test fun aFolderNotMadeYetIsMeasuredWhereItWillBe() {
        start()
        assertEquals(engine!!.freeSpace(dl.path) shr 30, engine!!.freeSpace(File(dl, "films/2026").path) shr 30)
        assertTrue(engine!!.freeSpace(File(dl, "films/2026").path) > 0)
    }

    @Test fun aFullStorageHoldsTheDownloadSaysSoAndLetsGoWithAMargin() {
        val min = 512L * 1024 * 1024
        var free = 4 * min
        start { it.freeSpaceOf = { free } }
        val id = add(missing())
        free = min - 1
        assertTrue("not held", waitFor(35_000) { row(id)?.error == Texts.get("bt.storage.full") })
        kill()
        start { it.freeSpaceOf = { free } }
        assertTrue("forgotten by the restart", waitFor(35_000) { row(id)?.error == Texts.get("bt.storage.full") })
        free = min + 1
        Thread.sleep(5_000)
        assertEquals("let go without a margin", Texts.get("bt.storage.full"), row(id)?.error)
        free = 4 * min
        assertTrue("still held", waitFor { row(id)?.error == null })
    }

    @Test fun aTorrentTooLargeForTheRoomLeftIsTold() = runBlocking {
        start { it.freeSpaceOf = { 512L * 1024 * 1024 + 400_000 } }
        val told = async { withTimeoutOrNull(5_000) { engine!!.noRoom.first() } }
        kotlinx.coroutines.yield()
        // one file chosen fits
        engine!!.addTorrentBytes(missing("petit"), AddOptions(filePriorities = listOf(FilePriority.NORMAL, FilePriority.SKIP, FilePriority.SKIP)))
        engine!!.addTorrentBytes(missing("grand"))
        assertEquals("grand", told.await()?.name)
    }

    /** BU-78: a card in FAT32, for the download folder or for the final one; files left out do not count. */
    @Test fun aFileTheCardCannotHoldIsTold(): Unit = runBlocking {
        val card = File(root, "carte")
        val s = opts().let { it.copy(organize = it.organize.copy(incompleteFolder = File(root, "encours").path)) }
        start(s = s) { it.largestFile = { f -> 1_000L.takeIf { _ -> f == card } } }
        val told = java.util.concurrent.CopyOnWriteArrayList<TooLarge>()
        val listening = launch(kotlinx.coroutines.Dispatchers.Default, kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { engine!!.tooLarge.collect { told += it } }
        fun only(i: Int) = List(3) { if (it == i) FilePriority.NORMAL else FilePriority.SKIP }
        engine!!.addTorrentBytes(missing("telephone"))
        engine!!.addTorrentBytes(missing("rien"), AddOptions(savePath = card.path, filePriorities = only(-1)))
        // the order of the files in the torrent is the one of the folder, which differs from a machine to another
        val large = missing("grand")
        val files = org.libtorrent4j.TorrentInfo(large).files()
        val id = add(large, AddOptions(savePath = card.path, filePriorities = only(1)))
        assertTrue(waitFor { told.isNotEmpty() })
        assertEquals(listOf(TooLarge(files.fileName(1), 300_000, 1_000)), told.toList())
        // chosen later
        engine!!.setFilePriorities(id, only(2))
        assertTrue(waitFor { told.size == 2 })
        assertEquals(files.fileName(2), told.last().file)
        listening.cancel()
    }

    /** A move never takes the place of a file already there (PN-34), nor starts towards a card that cannot hold it (BU-78). */
    @Test fun aMoveNeverReplacesAFileOfTheUser(): Unit = runBlocking {
        val card = File(root, "carte")
        start { it.largestFile = { f -> 1_000L.takeIf { _ -> f == card } } }
        val id = add(torrent(dl))
        assertTrue(waitFor(30_000) { (row(id)?.progress ?: 0f) >= 1f })
        // the order of the files in the torrent is the one of the folder, which differs from a machine to another
        val middle = engine!!.detail(id)!!.files.first { it.path.endsWith("b.bin") }.index
        val taken = File(root, "pris")
        val mine = File(taken, "pack/b.bin").also { it.parentFile!!.mkdirs() }.apply { writeText("à moi") }
        val refused = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(5_000) { engine!!.moveRefused.first() } }
        engine!!.move(id, taken.path)
        assertEquals(taken.path, refused.await()?.folder)
        assertFalse(engine!!.moveFile(id, middle, mine.parent!!))
        engine!!.move(id, card.path)
        Thread.sleep(1_000)
        assertEquals("à moi", mine.readText())
        assertEquals(dl.path, row(id)?.savePath)
        assertEquals(300_000L, File(dl, "pack/b.bin").length())
        assertFalse(card.exists())
        // the copies of a move cut short are its own; an older file, or one without its original, is not
        val cut = File(root, "coupe")
        File(cut, "pack").mkdirs()
        // as libtorrent leaves it: its full size, and zeros where it had no time to write
        val whole = File(dl, "pack/a.bin").readBytes()
        val copy = File(cut, "pack/a.bin").apply { writeBytes(whole.copyOf(150_000).copyOf(whole.size)) }
        val older = File(cut, "pack/c.bin").apply { writeText("à moi") }
        assertTrue(older.setLastModified(System.currentTimeMillis() - 3_600_000))
        engine!!.noteMoving(id, cut.path, System.currentTimeMillis() - 60_000)
        assertFalse(engine!!.move(id, cut.path))
        assertFalse("its own copy stayed", copy.exists())
        assertEquals("à moi", older.readText())
        assertTrue(older.delete())
        // the same for a rename: never over a file of the user, nor over another file of the torrent
        val beside = File(dl, "pack/mien.bin").apply { writeText("à moi") }
        assertFalse(engine!!.renameFile(id, middle, "pack/mien.bin"))
        assertFalse(engine!!.renameFile(id, middle, "pack/a.bin"))
        Thread.sleep(500)
        assertEquals("à moi", beside.readText())
        assertEquals(300_000L, File(dl, "pack/b.bin").length())
        // a free folder: moved
        val free = cut
        engine!!.move(id, free.path)
        assertTrue(waitFor { File(free, "pack/b.bin").length() == 300_000L && !File(dl, "pack/b.bin").exists() })
    }

    /** To another storage the files are copied: a move that cannot fit is not begun. */
    @Test fun aMoveThatCannotFitIsNotBegun(): Unit = runBlocking {
        start()
        val id = add(torrent(dl))
        assertTrue(waitFor(30_000) { (row(id)?.progress ?: 0f) >= 1f })
        val card = File(root, "carte")
        val e = engine!!
        e.freeSpaceOf = { 1_000 }
        e.sameStorage = { _, _ -> false }
        val refused = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(5_000) { e.moveRefused.first() } }
        assertFalse(e.move(id, card.path))
        assertTrue((refused.await()?.missing ?: 0) > 300_000)
        assertFalse(card.exists())
        // its final folder is kept: the move is asked for again at the next end
        e.meta.update(id) { it.copy(finalPath = card.path) }
        val again = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(20_000) { e.moveRefused.first() } }
        e.recheck(id)
        assertTrue("refusé de nouveau", again.await() != null)
        Thread.sleep(500)
        assertEquals(card.path, e.meta[id].finalPath)
        e.meta.update(id) { it.copy(finalPath = "") }
        // the same storage: only renamed, no room needed
        e.sameStorage = { _, _ -> true }
        assertTrue(e.move(id, card.path))
        assertTrue(waitFor { File(card, "pack/b.bin").length() == 300_000L })
        // the real answer, and none for what the system does not tell
        assertEquals(true, StorageReach.sameStorage(card, File(root, "pas/encore/la")))
    }

    /** PN-34: a file as recent as the cut copies, but with something of its own, is the user's. */
    @Test fun onlyTheCopyOfACutMoveIsTakenForOne() {
        val original = File(root, "original.bin").apply { writeBytes(ByteArray(2_000_000) { (it % 250 + 1).toByte() }) }
        val bytes = original.readBytes()
        val since = System.currentTimeMillis() - 60_000
        fun left(name: String, content: ByteArray) = File(root, name).apply { writeBytes(content) }
        assertTrue(StorageReach.isCutCopy(left("coupe.bin", bytes.copyOf(700_000).copyOf(bytes.size)), original, since))
        assertTrue(StorageReach.isCutCopy(left("vide.bin", ByteArray(0)), original, since))
        assertFalse(StorageReach.isCutCopy(left("autre.bin", "à moi".toByteArray()), original, since))
        assertFalse(StorageReach.isCutCopy(left("fin.bin", bytes.clone().also { it[it.size - 1] = 0x7F }), original, since))
        assertFalse(StorageReach.isCutCopy(left("long.bin", bytes + 1), original, since))
        assertFalse("the same file", StorageReach.isCutCopy(original, original, since))
        assertFalse("older", StorageReach.isCutCopy(left("vieux.bin", bytes).also { it.setLastModified(since - 60_000) }, original, since))
    }

    /** PN-34: the app killed during the move to the final folder, which left a cut copy there: the move is done at the next start. */
    @Test fun aFinalMoveCutByAKillIsDoneAgain() {
        start()
        add(torrent(dl, "autre")) // another torrent, back at the same time
        val id = add(torrent(dl))
        assertTrue(waitFor(30_000) { (row(id)?.progress ?: 0f) >= 1f })
        // the end already told of this first run is over before the final folder is written
        waitFor(3_000) { engine!!.endSettled(id) }
        val final = File(root, "final")
        val copy = File(final, "pack/a.bin").also { it.parentFile!!.mkdirs() }
        copy.writeBytes(File(dl, "pack/a.bin").readBytes().copyOf(100_000).copyOf(300_000))
        engine!!.meta.update(id) { it.copy(finalPath = final.path, movingTo = final.path, movingSince = System.currentTimeMillis() - 60_000) }
        kill()
        start()
        assertTrue("not moved", waitFor(30_000) { File(final, "pack/c.bin").length() == 300_000L && !File(dl, "pack/a.bin").exists() })
        assertTrue(copy.readBytes().contentEquals(Random(0).nextBytes(300_000)))
        assertTrue(waitFor { row(id)?.savePath == final.path && engine!!.meta[id].finalPath.isBlank() })
    }

    /** PN-34: what another torrent uses is never taken for a cut copy. */
    @Test fun theFileOfAnotherTorrentIsNotACutCopy() {
        start()
        val id = add(torrent(dl))
        val there = File(root, "la")
        val other = TorrentBuilder().path(File(there, "pack").also { File(dl, "pack").copyRecursively(it) }).pieceSize(32_768).flags(TorrentBuilder.V1_ONLY).generate().entry().bencode()
        val second = add(other, AddOptions(savePath = there.path))
        assertTrue(waitFor(30_000) { listOf(id, second).all { (row(it)?.progress ?: 0f) >= 1f } })
        engine!!.noteMoving(id, there.path, System.currentTimeMillis() - 60_000)
        assertFalse(engine!!.move(id, there.path))
        assertEquals(300_000L, File(there, "pack/a.bin").length())
    }

    /** PN-34: BitTorrent stopped in the middle of a move, whose answer never comes: the next move is not refused for it. */
    @Test fun aStopDuringAMoveDoesNotRefuseTheNextOne() {
        start()
        val id = add(torrent(dl))
        assertTrue(waitFor(30_000) { (row(id)?.progress ?: 0f) >= 1f })
        assertTrue(engine!!.move(id, File(root, "un").path))
        engine!!.stop()
        engine!!.start()
        assertTrue(waitFor(30_000) { row(id) != null })
        assertTrue(waitFor(10_000) { engine!!.move(id, File(root, "deux").path) })
    }

    @Test fun aResumeFileThatCannotBeWrittenKeepsTheOldOneAndIsWrittenLater() {
        val dir = File(root, "ecriture").apply { mkdirs() }
        val lock = Any()
        val w = ResumeWriter(dir, lock) { emptyList() }
        fun put(text: String) {
            w.put("x", text.toByteArray(), emptySet(), 0, true)
            w.await(System.currentTimeMillis() + 5_000)
        }
        put("un")
        assertEquals("un", File(dir, "x.resume").readText())
        // the folder gone and a file in its place: every write fails
        val aside = File(root, "aside")
        assertTrue(dir.renameTo(aside))
        dir.writeText("")
        put("deux")
        assertEquals("un", File(aside, "x.resume").readText())
        dir.delete()
        assertTrue(aside.renameTo(dir))
        w.retry()
        w.await(System.currentTimeMillis() + 5_000)
        assertEquals("deux", File(dir, "x.resume").readText())
        w.forget(setOf("x"))
        w.retry()
        w.await(System.currentTimeMillis() + 5_000)
        assertFalse("removed, and written again", File(dir, "x.resume").exists())
        assertEquals("nothing left behind", emptyList<String>(), dir.list().orEmpty().toList())
    }

    @Test fun oneDamagedValueLosesNeitherTheOtherTorrentsNorTheirProtection() {
        val f = File(root, "torrents-meta.json")
        f.writeText("""{"a":{"category":"Films","inPlace":true},"b":{"category":"Jeux","tags":7},"c":{"awayPause":"PLUS_TARD","category":"Musique"}}""")
        val m = MetaStore(f)
        assertTrue("files of someone else no longer protected", m["a"].inPlace)
        assertEquals("Jeux", m["b"].category)
        assertEquals("Musique", m["c"].category)
        assertNotNull("no copy kept", root.listFiles()?.firstOrNull { it.name.startsWith("torrents-meta.json.illisible-") })
        m.update("b") { it.copy(tags = setOf("x")) }
        assertEquals(setOf("x"), MetaStore(f)["b"].tags)
    }

    @Test fun aFolderOutOfReachIsToldFromOneToMake() {
        assertTrue(StorageReach.reachable(dl))
        assertTrue("deleted by the user, made again", StorageReach.reachable(File(dl, "films/2026")))
        val mount = File(root, "point").apply { writeText("") }
        assertFalse(StorageReach.reachable(File(mount, "films")))
    }

    @Test fun anAddOnAFullStorageIsNoFailure() {
        start()
        val copies = File(data, "torrents")
        copies.deleteTree()
        copies.writeText("")
        val id = add(missing())
        assertNotNull(row(id))
    }

    /** PN-17: on a new phone, or once its files were deleted, a complete torrent never downloads everything again by itself. */
    @Test fun aCompleteTorrentWithoutItsFilesWaitsForTheUser() {
        val bytes = torrent(dl)
        start()
        val id = add(bytes)
        assertTrue("complete", waitFor { row(id)?.wantedDone == 900_000L })
        engine!!.close()
        File(dl, "pack").deleteTree()
        start()
        assertTrue("held", waitFor { row(id)?.let { it.state == TransferState.PAUSED && it.error == Texts.get("bt.files.gone") } ?: false })
        assertFalse(engine!!.runs(id))
        engine!!.resume(id)
        assertTrue("the user's choice", waitFor { engine!!.runs(id) && row(id)?.error == null })
    }

    /** Its files copied back, « check » finds them without starting it. */
    @Test fun aTorrentHeldWithoutItsFilesFindsThemAgain() {
        val bytes = torrent(dl)
        start()
        val id = add(bytes)
        assertTrue("complete", waitFor { row(id)?.wantedDone == 900_000L })
        engine!!.close()
        File(dl, "pack").renameTo(File(root, "aside"))
        start()
        assertTrue("held", waitFor { row(id)?.error == Texts.get("bt.files.gone") })
        File(root, "aside").renameTo(File(dl, "pack"))
        engine!!.recheck(id)
        assertTrue("found", waitFor { row(id)?.let { it.wantedDone == 900_000L && it.error == null } ?: false && !engine!!.runs(id) })
    }

    /** Extracted then deleted, an archive no longer wanted is not a missing file. */
    @Test fun aTorrentWhoseFilesWereLetGoIsNotSaidMissing() {
        val bytes = torrent(dl)
        start()
        val id = add(bytes)
        assertTrue("complete", waitFor { row(id)?.wantedDone == 900_000L })
        assertTrue(engine!!.letGo(listOf("a.bin", "b.bin", "c.bin").mapTo(HashSet()) { File(dl, "pack/$it").absolutePath }))
        File(dl, "pack").deleteTree()
        engine!!.close()
        start()
        assertTrue(waitFor { row(id) != null })
        assertNull(row(id)!!.error)
    }

    /** One file complete, another begun, the third not yet: [folder]'s torrent as a stopped phone leaves it. */
    private fun halfDone(): Pair<String, ByteArray> {
        val bytes = missing()
        File(dl, "pack").mkdirs()
        val from = File(root, "ailleurs/pack")
        File(from, "a.bin").copyTo(File(dl, "pack/a.bin"))
        File(dl, "pack/b.bin").writeBytes(File(from, "b.bin").readBytes().copyOf(200_000))
        start()
        val id = add(bytes)
        assertTrue("begun", waitFor { (row(id)?.wantedDone ?: 0) in 400_000L..600_000L && row(id)?.state != TransferState.CHECKING })
        engine!!.stop()
        return id to resumeOf(id).readBytes()
    }

    /** PN-2: received beside files of the same name, a torrent goes on with its own, and touches no other. */
    @Test fun aMovedTorrentGoesOnWithItsOwnFilesAndLeavesTheOthers() {
        val (id, state) = halfDone()
        val sent = engine!!.savedUnfinishedFiles()
        // the torrent lists its files in the order the storage gives them, not the same on every machine
        assertEquals(setOf("pack/a.bin", "pack/b.bin"), sent.map { it.path }.toSet())
        val done = row(id)!!.wantedDone
        engine!!.close()

        // the new phone, with another folder and files of its own
        val here = File(root, "ici").apply { mkdirs() }
        listOf("a.bin", "b.bin", "c.bin").forEach { File(here, "pack/$it").apply { parentFile?.mkdirs() }.writeText("à moi") }
        fun free(f: File) = File(f.parentFile, f.nameWithoutExtension + " (1)." + f.extension)
        val placed = sent.associate { u -> u.file.path to u.file.copyTo(free(File(here, u.path))) }
        File(dl, "pack").deleteTree()
        data.deleteTree()
        resumeOf(id).apply { parentFile?.mkdirs() }.writeBytes(MovedTorrents.attach(state, placed) { f, _ -> if (f.exists()) free(f) else f })
        start(here)
        assertTrue("progress kept", waitFor { row(id)?.let { it.wantedDone == done && it.state != TransferState.CHECKING } ?: false })
        assertEquals(here.path, row(id)!!.savePath)
        engine!!.close()
        listOf("a.bin", "b.bin", "c.bin").forEach { assertEquals("à moi", File(here, "pack/$it").readText()) }
        val names = MovedTorrents.names(resumeOf(id).readBytes())
        assertEquals("a name free for the file not begun", MovedTorrents.names(state).map { it.replace(".bin", " (1).bin") }, names)
    }

    /** PN-2: copied to the new phone by the user, the files of a complete torrent are found where they are. */
    @Test fun aCompleteTorrentKeepsTheFilesAlreadyOnTheNewPhone() {
        val bytes = torrent(dl)
        start()
        val id = add(bytes)
        assertTrue(waitFor { row(id)?.wantedDone == 900_000L })
        engine!!.stop()
        assertEquals(emptyList<Any>(), engine!!.savedUnfinishedFiles())
        val state = resumeOf(id).readBytes()
        val moved = MovedTorrents.attach(state, emptyMap()) { f, _ -> File(f.path + "x") }
        assertEquals(setOf("pack/a.bin", "pack/b.bin", "pack/c.bin"), MovedTorrents.names(moved).toSet())
        assertEquals(MovedTorrents.names(state), MovedTorrents.names(moved))
        assertTrue("unreadable: as it was", MovedTorrents.attach(byteArrayOf(1, 2), emptyMap()) { f, _ -> f }.contentEquals(byteArrayOf(1, 2)))
    }

    /** PN-26: the files of a complete torrent sent too, the sharing goes on at once on the new phone. */
    @Test fun aCompleteTorrentIsSharedAgainFromTheNewPhone() {
        val bytes = torrent(dl)
        start()
        val id = add(bytes)
        assertTrue(waitFor { row(id)?.wantedDone == 900_000L })
        engine!!.stop()
        val sent = engine!!.savedFinishedFiles()
        assertEquals(setOf("pack/a.bin", "pack/b.bin", "pack/c.bin"), sent.map { it.path }.toSet())
        val state = resumeOf(id).readBytes()
        engine!!.close()
        val here = File(root, "ici").apply { mkdirs() }
        val placed = sent.associate { u -> u.file.path to u.file.copyTo(File(here, u.path)) }
        File(dl, "pack").deleteTree()
        data.deleteTree()
        resumeOf(id).apply { parentFile?.mkdirs() }.writeBytes(MovedTorrents.attach(state, placed) { f, _ -> f })
        start(here)
        assertTrue("shared", waitFor { row(id)?.let { it.wantedDone == 900_000L && it.state == TransferState.SEEDING } ?: false })
        // stopped by the user: no longer shared, not sent
        engine!!.pause(id)
        assertTrue(waitFor { engine!!.savedFinishedFiles().isEmpty() })
    }

    /** PN-2: neither « a.bin » nor « a (1).bin » of the torrent begun, « a.bin » here: each still has its own name. */
    @Test fun twoFilesOfATorrentNeverGetTheSameName() {
        val dir = File(root, "ailleurs/pack").apply { mkdirs() }
        listOf("a (1).bin", "a.bin").forEachIndexed { i, n -> File(dir, n).writeBytes(Random(i).nextBytes(50_000)) }
        start()
        val id = add(TorrentBuilder().path(dir).flags(TorrentBuilder.V1_ONLY).generate().entry().bencode())
        engine!!.stop()
        File(dl, "pack").mkdirs()
        File(dl, "pack/a.bin").writeText("à moi")
        fun free(f: File, taken: (File) -> Boolean) = generateSequence(0) { it + 1 }
            .map { n -> if (n == 0) f else File(f.parentFile, f.nameWithoutExtension + " ($n)." + f.extension) }.first { !it.exists() && !taken(it) }
        val names = MovedTorrents.names(MovedTorrents.attach(resumeOf(id).readBytes(), emptyMap(), ::free))
        assertEquals(setOf("pack/a (1).bin", "pack/a (2).bin"), names.toSet())
    }

    /** PN-16: an older backup changes nothing of what this phone says of its own torrents. */
    @Test fun anOldBackupKeepsWhatThisPhoneSaysOfItsTorrents() {
        val mine = File.createTempFile("meta", null)
        mine.writeText("""{"a":{"completedAt":5},"gone":{"category":"x"}}""")
        val saved = """{"a":{"completedAt":0},"b":{"category":"films"}}""".toByteArray()
        assertEquals("""{"b":{"category":"films"},"a":{"completedAt":5}}""", String(MovedTorrents.keepOwn("meta.json", saved, mine, setOf("a"))))
        mine.writeText("a")
        assertEquals("b\na", String(MovedTorrents.keepOwn("suspendus-espace.txt", "b\nc".toByteArray(), mine, setOf("a", "c"))))
        assertEquals("illisible", String(MovedTorrents.keepOwn("meta.json", "illisible".toByteArray(), mine, setOf("a"))))
        mine.delete()
    }

    /** PN-8 : les totaux abîmés sont gardés à côté avant que la session n'écrive les siens. */
    @Test fun damagedTotalsAreKeptAside() {
        data.mkdirs()
        File(data, "stats.json").writeText("{\"allTimeDownload\":12")
        start()
        assertEquals("{\"allTimeDownload\":12", data.listFiles().orEmpty().single { it.name.startsWith("stats.json.illisible-") }.readText())
    }
}
