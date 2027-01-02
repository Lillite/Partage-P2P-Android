package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** A move to a storage that has not the room for it. */
class DeplacementSansPlaceTest {
    private lateinit var root: File
    private lateinit var data: File
    private lateinit var dl: File
    private var engine: TorrentEngine? = null

    @Before fun setUp() {
        root = Files.createTempDirectory("btplace").toFile()
        data = File(root, "data")
        dl = File(root, "dl").apply { mkdirs() }
    }

    @After fun tearDown() {
        engine?.close()
        root.deleteTree()
    }

    private fun opts() = BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false)

    private fun start() {
        engine = TorrentEngine(data, dl, opts()).also { it.start() }
    }

    /** Three files of 300 000 bytes in [folder], and their .torrent (v1: no padding files between them). */
    private fun torrent(folder: File): ByteArray {
        val dir = File(folder, "pack").apply { mkdirs() }
        listOf("a.bin", "b.bin", "c.bin").forEachIndexed { i, n -> File(dir, n).writeBytes(Random(i).nextBytes(300_000)) }
        return TorrentBuilder().path(dir).flags(TorrentBuilder.V1_ONLY).generate().entry().bencode()
    }

    private fun waitFor(ms: Long = 15_000, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (runCatching(ok).getOrDefault(false)) return true
            Thread.sleep(100)
        }
        return ok()
    }

    private fun row(id: String) = engine!!.torrents.value.firstOrNull { it.id == id }

    private fun add(bytes: ByteArray) = runBlocking { engine!!.addTorrentBytes(bytes, AddOptions()) }.also { id ->
        assertTrue("saved", waitFor { File(data, "resume/$id.resume").isFile && row(id) != null })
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
}
