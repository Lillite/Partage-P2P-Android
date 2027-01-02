package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** Lot 3a in the real engine: two libtorrent sessions on this machine. */
class OrganizeEngineTest {
    private val seedPort = TestPorts.free()
    private val leechPort = TestPorts.free()
    private fun options(port: Int, organize: BtOrganizeSettings = BtOrganizeSettings()) = BtSettings(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        organize = organize,
    )

    /** libtorrent counts what came once a second: slowed down, or the whole pack would arrive between two counts. */
    private fun BtSettings.slowed() = copy(downloadLimit = 400 * 1024, limitLanPeers = true)

    /** A folder torrent « pack » with two data files and a .txt, seeded. */
    private class Pack(root: File, v1: Boolean = false) {
        val dir = File(root, "seed/dl").apply { mkdirs() }
        val a = Random(1).nextBytes(1024 * 1024 + 7)
        val b = Random(2).nextBytes(512 * 1024 + 3)
        val bytes: ByteArray
        init {
            val pack = File(dir, "pack").apply { mkdirs() }
            File(pack, "a.bin").writeBytes(a)
            File(pack, "b.bin").writeBytes(b)
            File(pack, "notes.txt").writeText("lisez-moi")
            bytes = TorrentBuilder().path(pack).let { if (v1) it.flags(TorrentBuilder.V1_ONLY) else it }.generate().entry().bencode()
        }
    }

    /** LC-2, LC-4, LC-5, LC-6, LC-8: incomplete folder, exclusion, « .!pp » suffix, copy at finish, pause at the end. */
    @Test fun lc2Lc4Lc5Lc6Lc8MagnetGoesThroughTheIncompleteFolder() = runBlocking {
        val root = Files.createTempDirectory("bt3a").toFile()
        val pack = Pack(root)
        val inc = File(root, "incomplets"); val copies = File(root, "copies"); val dl = File(root, "leech/dl")
        val cfg = BtOrganizeSettings(
            incompleteFolder = inc.absolutePath, excludePatterns = listOf("*.txt"), partSuffix = true,
            copyTorrentOnFinish = copies.absolutePath, finishAction = EndAction.PAUSE,
        )
        val seeder = TorrentEngine(File(root, "seed/data"), pack.dir, options(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), dl, options(leechPort, cfg).slowed())
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(pack.bytes)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            // added paused: on localhost the pack would finish and move before the first status refresh
            // the port the seeder really listens on (its planned one may have been taken meanwhile)
            waitFor(10) { seeder.listenPort() > 0 }
            val port = seeder.listenPort()
            val r = leecher.addMagnet("magnet:?xt=urn:btih:$id&dn=pack&x.pe=127.0.0.1:$port", AddOptions(startPaused = true))
            waitFor(30) { leecher.torrents.value.any { it.id == r.id && it.savePath.isNotBlank() } }
            assertEquals(inc.absolutePath, File(leecher.torrents.value.first { it.id == r.id }.savePath).absolutePath)
            leecher.resume(r.id)
            leecher.connectPeer(r.id, "127.0.0.1", port)
            val state = {
                leecher.transfers.value.filter { it.id == id }.toString() + " savePath=" + leecher.torrents.value.filter { it.id == id }.map { it.savePath } +
                    " incomplets=" + inc.walk().filter { it.isFile }.map { it.relativeTo(root).path }.toList() +
                    " final=" + dl.walk().filter { it.isFile }.map { it.relativeTo(root).path }.toList() +
                    // the engine's own view: names, bytes done, priorities, and its log (renames…)
                    " moteur=" + leecher.detail(id)?.files?.map { "${it.index}:${it.path}:${it.done}/${it.size}:${it.priority}" } +
                    " journal=" + leecher.torrentLog.of(id).map { it.text }
            }
            waitFor(120, state) { File(dl, "pack/a.bin").isFile && File(dl, "pack/b.bin").isFile }
            waitFor(30) { leecher.transfers.value.any { it.id == id && (it.state == TransferState.PAUSED || it.state == TransferState.FINISHED) } }
            assertArrayEquals(pack.a, File(dl, "pack/a.bin").readBytes())
            assertArrayEquals(pack.b, File(dl, "pack/b.bin").readBytes())
            assertFalse("exclu", File(dl, "pack/notes.txt").let { it.isFile && it.length() == 9L })
            assertTrue("aucun suffixe", dl.walk().none { it.name.endsWith(PartSuffix.SUFFIX) })
            waitFor(10) { File(copies, "pack.torrent").isFile }
            assertEquals(id, org.libtorrent4j.TorrentInfo(File(copies, "pack.torrent").readBytes()).infoHashes().best.toHex())
            // the list of torrents is refreshed by the status poll: the move to the final folder shows there a moment later
            waitFor(10, state) { File(leecher.torrents.value.first { it.id == id }.savePath).absolutePath == dl.absolutePath }
            // « Restes inutilisés »: what was downloaded and left is noted where it really is; a seeded own file never is
            waitFor(10) { leecher.torrents.value.any { it.id == id && it.downloadedTotal > 0 } }
            leecher.remove(id, deleteFiles = false)
            val left = leecher.history[id]!!.left
            assertEquals(setOf(File(dl, "pack/a.bin").absolutePath, File(dl, "pack/b.bin").absolutePath), left.map { it.path }.toSet())
            seeder.remove(id, deleteFiles = false)
            assertEquals(emptyList<BtLeftFile>(), seeder.history[id]!!.left)
        } finally {
            seeder.close(); leecher.close()
            root.deleteTree()
        }
    }

    /** LC-3, LC-9, LC-11, LC-14: a rule gives the category, its folder is used, « stop at metadata », magnet « as= » web seed. */
    @Test fun lc3Lc9Lc11Lc14RuleCategoryFolderAndStop() = runBlocking {
        val root = Files.createTempDirectory("bt3a").toFile()
        val pack = Pack(root)
        val films = File(root, "Films")
        val cfg = BtOrganizeSettings(
            rules = listOf(BtRule("films", nameContains = "pack", setCategory = "Films", addTags = setOf("auto"))),
            categoryFolders = mapOf("Films" to films.absolutePath),
            stopCondition = StopCondition.METADATA,
        )
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), options(leechPort, cfg))
        try {
            engine.start()
            val id = engine.addTorrentBytes(pack.bytes)
            waitFor(30) { engine.torrents.value.any { it.id == id } }
            val t = engine.torrents.value.first { it.id == id }
            assertEquals("Films", t.category)
            assertEquals(setOf("auto"), t.tags)
            assertEquals(films.absolutePath, File(t.savePath).absolutePath)
            waitFor(30) { engine.transfers.value.any { it.id == id && it.state == TransferState.PAUSED } }
            // LC-14: « as= » becomes a web seed of a public magnet
            val other = "0123456789abcdef0123456789abcdef01234567"
            engine.addMagnet("magnet:?xt=urn:btih:$other&dn=x&as=https%3A%2F%2Fmiroir.example%2Fx")
            waitFor(30) { engine.detail(other)?.webSeeds?.contains("https://miroir.example/x") == true }
        } finally {
            engine.close()
            root.deleteTree()
        }
    }

    /** One file to the trash, then back: the torrent waits without it, then goes on. */
    private suspend fun oneFileToTheTrashThenBack(leecher: TorrentEngine, id: String, b: File, trash: File, listed: () -> Boolean) {
        val waits = { leecher.transfers.value.any { it.id == id && (it.state == TransferState.PAUSED || it.state == TransferState.FINISHED) } }
        val seeds = { leecher.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } && listed() }
        fun drop() {
            leecher.releaseFile(b.absolutePath)
            java.nio.file.Files.move(b.toPath(), trash.toPath())
        }
        fun undo() { java.nio.file.Files.move(trash.toPath(), b.toPath()) }
        drop()
        waitFor(20, { leecher.transfers.value.toString() }) { waits() }
        assertFalse(listed())
        undo()
        leecher.takeBack(b.absolutePath)
        waitFor(30, { leecher.transfers.value.toString() }) { seeds() }
        // the user pauses it meanwhile: it stays paused
        drop()
        leecher.pause(id)
        undo()
        leecher.takeBack(b.absolutePath)
        delay(3_000)
        assertTrue(waits())
        leecher.resume(id)
        waitFor(30, { leecher.transfers.value.toString() }) { seeds() }
        // back while BitTorrent is stopped
        drop()
        waitFor(20) { waits() }
        leecher.stop()
        // not that one: a file of the user's own put there meanwhile is never written over
        b.writeText("à moi")
        leecher.start()
        waitFor(60) { leecher.detail(id) != null && waits() }
        leecher.resume(id)
        delay(3_000)
        assertEquals("à moi", b.readText())
        assertFalse(listed())
        leecher.stop()
        b.delete()
        undo()
        leecher.start()
        waitFor(60) { leecher.detail(id) != null }
        leecher.resume(id)
        waitFor(60, { leecher.transfers.value.toString() }) { seeds() }
    }

    /** PN-35: the user's own files put there after the add, or found where the user says the data is. */
    @Test fun filesTheUserBringsLaterStayTheirs() = runBlocking {
        val root = Files.createTempDirectory("bt3a").toFile()
        val pack = Pack(root, v1 = true)
        val seeder = TorrentEngine(File(root, "seed/data"), pack.dir, options(seedPort))
        try {
            seeder.start()
            val id = seeder.addTorrentBytes(pack.bytes)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } && seeder.listenPort() > 0 }
            for (elsewhere in listOf(false, true)) {
                val dl = File(root, "leech-$elsewhere/dl")
                val there = if (elsewhere) File(root, "ailleurs") else dl
                val leecher = TorrentEngine(File(root, "leech-$elsewhere/data"), dl, options(leechPort).slowed())
                try {
                    leecher.start()
                    leecher.addTorrentBytes(pack.bytes, AddOptions(startPaused = true))
                    waitFor(30) { leecher.transfers.value.any { it.id == id } }
                    delay(1_000)
                    File(there, "pack/a.bin").apply { parentFile.mkdirs() }.writeBytes(pack.a)
                    if (elsewhere) leecher.relocate(id, there.path) else leecher.recheck(id)
                    delay(1_500)
                    leecher.resume(id)
                    leecher.connectPeer(id, "127.0.0.1", seeder.listenPort())
                    waitFor(120, { leecher.transfers.value.toString() }) { leecher.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
                    waitFor(20) { leecher.finishedFiles().any { it.name == "b.bin" } }
                    assertFalse("ailleurs : $elsewhere", leecher.finishedFiles().any { it.name == "a.bin" })
                } finally {
                    leecher.close()
                }
            }
        } finally {
            seeder.close()
            root.deleteTree()
        }
    }

    /** PN-35: without padding, the piece across the user's file and the next one is written again in both; the first stays the user's. */
    @Test fun aFileTheUserHadStaysTheirsWhenASharedPieceIsWrittenAgain() = runBlocking {
        val root = Files.createTempDirectory("bt3a").toFile()
        val pack = Pack(root, v1 = true)
        val dl = File(root, "leech/dl")
        val mine = File(dl, "pack/a.bin").apply { parentFile.mkdirs() }.apply { writeBytes(pack.a) }
        val old = System.currentTimeMillis() - 86_400_000
        mine.setLastModified(old)
        val seeder = TorrentEngine(File(root, "seed/data"), pack.dir, options(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), dl, options(leechPort).slowed())
        try {
            seeder.start()
            leecher.start()
            val id = seeder.addTorrentBytes(pack.bytes)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } && seeder.listenPort() > 0 }
            leecher.addTorrentBytes(pack.bytes)
            waitFor(30) { leecher.transfers.value.any { it.id == id } }
            leecher.connectPeer(id, "127.0.0.1", seeder.listenPort())
            waitFor(120, { leecher.transfers.value.toString() }) { leecher.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            waitFor(20) { leecher.finishedFiles().any { it.name == "b.bin" } }
            assertTrue("la pièce commune est réécrite", mine.lastModified() > old + 1_000)
            assertFalse(leecher.finishedFiles().any { it.name == "a.bin" })
            leecher.remove(id, deleteFiles = false)
            val left = leecher.history[id]!!.left.map { File(it.path).name }
            assertTrue(left.toString(), "b.bin" in left && "a.bin" !in left)
            // added again over its own unfinished file: that one is still a download
            val b = File(dl, "pack/b.bin")
            java.io.RandomAccessFile(b, "rw").use { f ->
                f.seek(b.length() / 2)
                f.write(ByteArray(100_000))
            }
            // its last blocks reached the disk just after it was removed
            b.setLastModified(leecher.history[id]!!.removedAt + 100)
            delay(2_500)
            leecher.addTorrentBytes(pack.bytes)
            waitFor(30) { leecher.transfers.value.any { it.id == id } }
            leecher.connectPeer(id, "127.0.0.1", seeder.listenPort())
            waitFor(120, { leecher.transfers.value.toString() }) { leecher.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            waitFor(20) { leecher.finishedFiles().any { it.name == "b.bin" } }
            assertFalse(leecher.finishedFiles().any { it.name == "a.bin" })
            assertArrayEquals(pack.b, b.readBytes())
        } finally {
            seeder.close()
            leecher.close()
            root.deleteTree()
        }
    }

    /** « Restes inutilisés »: a file the user already had is never noted as left by the torrent that completed the pack. */
    @Test fun aFileThatWasAlreadyThereIsNotLeftByTheTorrent() = runBlocking {
        val root = Files.createTempDirectory("bt3a").toFile()
        val pack = Pack(root)
        val dl = File(root, "leech/dl")
        val mine = File(dl, "pack/a.bin").apply { parentFile.mkdirs() }.apply { writeBytes(pack.a) }
        mine.setLastModified(System.currentTimeMillis() - 86_400_000)
        val seeder = TorrentEngine(File(root, "seed/data"), pack.dir, options(seedPort))
        val leecher = TorrentEngine(File(root, "leech/data"), dl, options(leechPort).slowed())
        try {
            seeder.start()
            leecher.start()
            val id = seeder.addTorrentBytes(pack.bytes)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } && seeder.listenPort() > 0 }
            leecher.addTorrentBytes(pack.bytes)
            waitFor(30) { leecher.transfers.value.any { it.id == id } }
            leecher.connectPeer(id, "127.0.0.1", seeder.listenPort())
            waitFor(120, { leecher.transfers.value.toString() }) { leecher.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            waitFor(10) { leecher.torrents.value.any { it.id == id && it.downloadedTotal > 0 } }
            // « Mes fichiers »: the same rule while the torrent is in the list, whether BitTorrent runs or not
            val wrote = listOf(File(dl, "pack/b.bin").absolutePath)
            val shown = { leecher.finishedFiles().map { it.absolutePath }.filter { it == mine.absolutePath || it in wrote } }
            assertEquals(wrote, shown())
            // the history erased: still known as downloaded here
            leecher.history.clear()
            assertEquals("historique effacé", wrote, shown())
            oneFileToTheTrashThenBack(leecher, id, File(wrote.single()), File(root, "corbeille.bin")) { shown() == wrote }
            leecher.stop()
            waitFor(30) { !leecher.isRunning }
            assertEquals("arrêté", wrote, shown())
            leecher.start()
            waitFor(60) { leecher.detail(id) != null && shown() == wrote }
            leecher.remove(id, deleteFiles = false)
            assertEquals("retiré : l'historique prend la suite", emptyList<String>(), shown())
            val left = leecher.history[id]!!.left.map { it.path }
            assertTrue(left.toString(), File(dl, "pack/b.bin").absolutePath in left)
            assertFalse(left.toString(), mine.absolutePath in left)
            // the seeder's pack is the user's: shared, never listed
            assertEquals(emptyList<File>(), seeder.finishedFiles())
        } finally {
            seeder.close(); leecher.close()
            root.deleteTree()
        }
    }

    /** LD-20, LC-8: what removes a torrent and its files by itself never takes a file the user had before, whatever its date. */
    @Test fun anAutomaticRemovalNeverErasesAFileTheUserHad() = runBlocking {
        val root = Files.createTempDirectory("bt3a").toFile()
        val pack = Pack(root, v1 = true)
        val seeder = TorrentEngine(File(root, "seed/data"), pack.dir, options(seedPort))
        val day = 86_400_000L
        try {
            seeder.start()
            val id = seeder.addTorrentBytes(pack.bytes)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } && seeder.listenPort() > 0 }
            // nothing there; a file of yesterday; one whose date says nothing (it may have been written again)
            for (age in listOf(null, day, -day)) {
                val dl = File(root, "leech$age/dl")
                val a = File(dl, "pack/a.bin")
                if (age != null) {
                    a.apply { parentFile.mkdirs() }.writeBytes(pack.a)
                    a.setLastModified(System.currentTimeMillis() - age)
                }
                val leecher = TorrentEngine(File(root, "leech$age/data"), dl, options(leechPort).slowed())
                try {
                    leecher.start()
                    leecher.addTorrentBytes(pack.bytes)
                    waitFor(30) { leecher.transfers.value.any { it.id == id } }
                    leecher.connectPeer(id, "127.0.0.1", seeder.listenPort())
                    waitFor(120, { leecher.transfers.value.toString() }) { leecher.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
                    val room = AutoRemove(minFreeMiB = 1L shl 40, withFiles = true)
                    if (age == null) waitFor(20) { leecher.autoRemovePreview(room).size == 1 }
                    else {
                        delay(2_500)
                        assertEquals("âge $age", emptyList<Any>(), leecher.autoRemovePreview(room))
                    }
                    assertEquals("âge $age", age == null, leecher.receivedHere(listOf(a.path)))
                    assertEquals(null, leecher.receivedHere(listOf(File(dl, "autre").path)))
                    // one of them in no torrent: the user's
                    assertEquals(false, leecher.receivedHere(listOf(a.path, File(dl, "autre").path)))
                    assertEquals("âge $age", age == null, leecher.meta[id].startedEmpty)
                    leecher.endAction(id, EndAction.REMOVE_FILES, "essai")
                    waitFor(20) { leecher.transfers.value.none { it.id == id } }
                    if (age == null) waitFor(20) { !a.exists() && !File(dl, "pack/b.bin").exists() }
                    else {
                        delay(1_500)
                        assertTrue("âge $age", a.readBytes().contentEquals(pack.a))
                    }
                } finally {
                    leecher.close()
                }
            }
        } finally {
            seeder.close()
            root.deleteTree()
        }
    }

    /** « Restes inutilisés » asks which files are used: renamed ones too, from the first moment, and never while stopped. */
    @Test fun pathsInUseFollowRenamesAndAreUnknownWhileStopped() = runBlocking {
        val root = Files.createTempDirectory("bt3a").toFile()
        val pack = Pack(root)
        fun engine() = TorrentEngine(File(root, "seed/data"), pack.dir, options(seedPort))
        val before = File(pack.dir, "pack/a.bin").absolutePath
        val after = File(pack.dir, "pack/renomme.bin").absolutePath
        var engine = engine()
        try {
            assertEquals(null, engine.pathsInUse())
            engine.start()
            assertEquals(emptySet<String>(), engine.pathsInUse())
            val id = engine.addTorrentBytes(pack.bytes)
            waitFor(60) { engine.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
            assertTrue(before in engine.pathsInUse().orEmpty())
            val index = engine.detail(id)!!.files.first { it.path.endsWith("a.bin") }.index
            engine.renameFile(id, index, "pack/renomme.bin")
            waitFor(30, { engine.pathsInUse().toString() }) { engine.pathsInUse().orEmpty().let { after in it && before !in it } }
            assertEquals("connu par la session tant qu'elle tourne", null, engine.filesSaved())
            engine.close()
            assertEquals(null, engine.pathsInUse())
            // stopped: what is saved for the next start says the same
            assertEquals("connu et public", false, engine.filesSaved()?.get(after))
            // right after a start the torrent is still being restored: its files are already known
            engine = engine()
            engine.start()
            assertTrue(engine.pathsInUse().toString(), after in engine.pathsInUse().orEmpty())
        } finally {
            engine.close()
            root.deleteTree()
        }
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean) = waitFor(seconds, { "" }, condition)

    /** Waits for [condition]; on timeout the message carries [state], to see where it stopped. */
    private fun waitFor(seconds: Int, state: () -> String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(250)
        }
        throw AssertionError("Délai dépassé " + runCatching(state).getOrDefault(""))
    }
}
