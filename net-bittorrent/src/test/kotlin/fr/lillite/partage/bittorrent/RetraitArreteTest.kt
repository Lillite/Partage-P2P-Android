package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** A torrent removed while BitTorrent is stopped leaves for good, and one in error starts again once its cause is gone. */
class RetraitArreteTest {
    private val root = Files.createTempDirectory("retrait").toFile()
    private val data = File(root, "data")
    private val dl = File(root, "dl").apply { mkdirs() }

    @After fun clean() { root.deleteTree() }

    private fun opts() = BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
        addFallbackTrackers = false, addWebTorrentTrackers = false,
    )

    private fun torrent(dir: File, name: String, seed: Int): ByteArray {
        val folder = File(dir, name).apply { mkdirs() }
        File(folder, "a.bin").writeBytes(Random(seed).nextBytes(60_000))
        File(folder, "sous/b.bin").apply { parentFile!!.mkdirs() }.writeBytes(Random(seed + 100).nextBytes(30_000))
        return TorrentBuilder().path(folder).generate().entry().bencode()
    }

    private fun waitFor(seconds: Int = 30, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(50)
        }
        error("Délai dépassé ($seconds s)")
    }

    private fun TorrentEngine.done(id: String) = transfers.value.any { it.id == id && it.progress >= 1f }

    @Test fun removedWhileStoppedNeverComesBack(): Unit = runBlocking {
        val first = torrent(dl, "un", 1)
        val second = torrent(dl, "deux", 2)
        val engine = TorrentEngine(data, dl, opts())
        try {
            engine.start()
            val a = engine.addTorrentBytes(first)
            val b = engine.addTorrentBytes(second)
            waitFor { engine.done(a) && engine.done(b) }
            engine.stop()
            assertEquals(setOf(a, b), engine.transfers.value.map { it.id }.toSet())

            engine.remove(a, deleteFiles = true)
            assertEquals(listOf(b), engine.transfers.value.map { it.id })
            assertEquals(listOf(b), engine.torrents.value.map { it.id })
            assertFalse("dossier du torrent encore là", File(dl, "un").exists())
            assertTrue(File(dl, "deux/sous/b.bin").isFile)
            assertTrue(engine.history[a]!!.removedAt > 0)

            engine.start()
            assertEquals("retiré, il ne doit pas être repris", listOf(b), engine.lastRestoreOrder)
        } finally { engine.close() }
    }

    @Test fun anAnonymousTorrentWaitingForItsTunnelsGoesWithItsFiles(): Unit = runBlocking {
        val bytes = torrent(dl, "cache", 11)
        val engine = TorrentEngine(data, dl, opts())
        try {
            engine.start()
            val id = engine.addTorrentBytes(bytes, AddOptions(anonymousHops = 1))
            assertEquals(setOf(id), engine.anonymousWaiting())
            waitFor { File(data, "resume/$id.resume").isFile }
            engine.remove(id, deleteFiles = true)
            assertEquals(emptySet<String>(), engine.anonymousWaiting())
            assertFalse(File(dl, "cache").exists())
            assertFalse(File(data, "resume/$id.resume").exists())
        } finally { engine.close() }
    }

    @Test fun filesOfAnotherTorrentStay(): Unit = runBlocking {
        val folder = torrent(dl, "pack", 3)
        val alone = TorrentBuilder().path(File(dl, "pack")).comment("autre").pieceSize(32 * 1024).generate().entry().bencode()
        val engine = TorrentEngine(data, dl, opts())
        try {
            engine.start()
            val a = engine.addTorrentBytes(folder)
            val b = engine.addTorrentBytes(alone)
            assertTrue(a != b)
            waitFor { engine.done(a) && engine.done(b) }
            engine.stop()
            engine.remove(a, deleteFiles = true)
            assertTrue(File(dl, "pack/a.bin").isFile)
            engine.remove(b, deleteFiles = false)
            assertTrue(File(dl, "pack/a.bin").isFile)
            assertEquals(emptyList<String>(), File(data, "resume").list().orEmpty().filter { it.endsWith(".resume") })
        } finally { engine.close() }
    }

    @Test fun renamedFilesGoAndThoseOfATorrentAddedInPlaceStay(): Unit = runBlocking {
        val renamed = torrent(dl, "renomme", 7)
        val theirs = File(root, "ailleurs").apply { mkdirs() }
        val inPlace = torrent(theirs, "a-moi", 8)
        val engine = TorrentEngine(data, dl, opts())
        try {
            engine.start()
            val a = engine.addTorrentBytes(renamed)
            val b = engine.addTorrentBytes(inPlace, AddOptions(savePath = theirs.path, inPlace = true))
            waitFor { engine.done(a) && engine.done(b) }
            engine.renameFile(a, 0, "renomme/nouveau nom.bin")
            waitFor { File(dl, "renomme/nouveau nom.bin").isFile }
            engine.stop()
            engine.remove(a, deleteFiles = true)
            engine.remove(b, deleteFiles = true)
            assertFalse(File(dl, "renomme").exists())
            assertTrue(File(theirs, "a-moi/a.bin").isFile)
            assertEquals(emptyList<String>(), engine.transfers.value.map { it.id })
        } finally { engine.close() }
    }

    @Test fun anUnreadableNeighbourKeepsTheFiles(): Unit = runBlocking {
        val bytes = torrent(dl, "pack", 9)
        val engine = TorrentEngine(data, dl, opts())
        try {
            engine.start()
            val a = engine.addTorrentBytes(bytes)
            waitFor { engine.done(a) }
            engine.stop()
            File(data, "resume/${"0".repeat(40)}.resume").writeText("abîmé")
            engine.remove(a, deleteFiles = true)
            assertTrue(File(dl, "pack/a.bin").isFile)
            assertFalse(File(data, "resume/$a.resume").exists())
        } finally { engine.close() }
    }

    @Test fun anErrorIsForgottenOnceItsCauseIsGone(): Unit = runBlocking { errorThen { e, id -> e.resume(id) } }

    @Test fun aCheckRestartsATorrentInError(): Unit = runBlocking {
        errorThen { e, id -> e.recheck(id) }
    }

    @Test fun aCheckRestartsATorrentInErrorOutOfTheQueue(): Unit = runBlocking {
        errorThen(before = { e, id ->
            val seen = e.errorsSeen.get()
            e.forceStart(id)
            waitFor { e.errorsSeen.get() > seen }
        }) { e, id -> e.recheck(id) }
    }

    private suspend fun errorThen(before: (TorrentEngine, String) -> Unit = { _, _ -> }, restart: (TorrentEngine, String) -> Unit) {
        val seedDl = File(root, "seed").apply { mkdirs() }
        val bytes = torrent(seedDl, "pack", 5)
        val seeder = TorrentEngine(File(root, "seed-data"), seedDl, opts())
        val leecher = TorrentEngine(data, dl, opts().copy(minReconnectSeconds = 1))
        try {
            seeder.start()
            val id = seeder.addTorrentBytes(bytes)
            waitFor { seeder.done(id) }
            // a file where the torrent wants its folder: nothing can be written
            val obstacle = File(dl, "pack").apply { writeText("x") }
            leecher.start()
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:${TestPorts.listening(seeder)}")!!)
            waitFor { leecher.transfers.value.any { it.id == id && it.state == TransferState.ERROR } }
            before(leecher, id)
            waitFor { leecher.transfers.value.any { it.id == id && it.state == TransferState.ERROR } }
            assertTrue(obstacle.delete())
            restart(leecher, id)
            waitFor { leecher.done(id) }
            assertTrue(leecher.transfers.value.first { it.id == id }.state != TransferState.ERROR)
            assertArrayEquals(File(seedDl, "pack/a.bin").readBytes(), File(dl, "pack/a.bin").readBytes())
        } finally {
            seeder.close()
            leecher.close()
        }
    }
}
