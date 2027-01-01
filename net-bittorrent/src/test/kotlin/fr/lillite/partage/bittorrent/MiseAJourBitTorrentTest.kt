package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * The torrents of builds 175 and 2308, each written by that build itself (its code, its libtorrent),
 * opened by this one: a complete one, a third of another, one paused with one file chosen, and a magnet.
 */
@RunWith(Parameterized::class)
class MiseAJourBitTorrentTest(private val build: String) {
    private lateinit var root: File
    private lateinit var data: File
    private lateinit var dl: File
    private var engine: TorrentEngine? = null

    @Before fun setUp() {
        root = Files.createTempDirectory("btmaj").toFile()
        data = File(root, "data")
        dl = File(root, "dl")
        File(checkNotNull(javaClass.getResource("/anciennes-versions/build-$build")).toURI()).copyRecursively(data)
        // the download folder of that phone, at its place of today
        File(data, "resume").listFiles().orEmpty().forEach { f ->
            val text = f.readText(Charsets.ISO_8859_1)
            val path = dl.absolutePath
            val at = SAVE_PATH.find(text) ?: error("save_path absent de ${f.name}")
            f.writeText(text.replaceRange(at.range, "9:save_path${path.length}:$path"), Charsets.ISO_8859_1)
        }
        files("complet", 10, listOf("a.bin", "b.bin", "c.bin"))
        files("moitie", 20, listOf("a.bin"))
    }

    /** The files of the generator: 65 536 bytes each, from their seed. */
    private fun files(name: String, seed: Int, names: List<String>) = names.forEach { n ->
        val i = n[0] - 'a'
        File(dl, "$name/$n").apply { parentFile.mkdirs() }.writeBytes(Random(seed + i).nextBytes(65_536))
    }

    @After fun tearDown() {
        engine?.close()
        root.deleteTree()
    }

    private fun row(id: String) = engine!!.torrents.value.firstOrNull { it.id == id }

    private fun waitFor(ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(100)
        }
        return ok()
    }

    private fun start() {
        engine = TorrentEngine(data, dl, BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false))
        engine!!.start()
    }

    private fun check() {
        assertTrue("torrents: ${engine!!.torrents.value}", waitFor { engine!!.torrents.value.size == 4 })
        assertTrue("complete: ${row(COMPLETE)}", waitFor { row(COMPLETE)?.state == TransferState.SEEDING })
        assertEquals("Films", row(COMPLETE)?.category)
        assertEquals(setOf("hd", "vf"), row(COMPLETE)?.tags)
        assertTrue("progress lost: ${row(THIRD)}", waitFor { row(THIRD)?.wantedDone == 65_536L })
        assertEquals("pause lost", TransferState.PAUSED, row(CHOSEN)?.state)
        assertEquals("Jeux", row(CHOSEN)?.category)
        assertEquals(listOf(FilePriority.SKIP, FilePriority.HIGH, FilePriority.SKIP), engine!!.filePriorities(CHOSEN))
        assertEquals("aimant", row(MAGNET)?.name)
    }

    @Test fun theTorrentsOfThatBuildOpenWithoutLoss() {
        start()
        check()
        assertTrue("an old file was judged damaged", File(data, "resume").list().orEmpty().none { it.endsWith(".bad") })
        // and again, from what this version wrote
        engine!!.close()
        start()
        check()
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "build {0}")
        fun builds() = listOf("175", "2308")

        private val SAVE_PATH = Regex("9:save_path\\d+:/tmp/partage-\\d+/dl")
        private const val COMPLETE = "4a939d44f6944726ad7fea5b1192191d741893dd"
        private const val THIRD = "71b7b1f40ceb5b60350f0af436c2b78ba5b9b554"
        private const val CHOSEN = "c20da11a31f7c17ad8a33d593eb1a92c98891bf1"
        private const val MAGNET = "0123456789abcdef0123456789abcdef01234567"
    }
}
