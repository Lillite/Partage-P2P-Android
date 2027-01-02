package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.files.deleteTree
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The downloads manager between two of our engines: queue with one active download, category
 * folder, rename before the end, history, part hashes from the link (p=).
 */
class DownloadManagerTest {
    private lateinit var root: File
    private val engines = mutableListOf<Ed2kEngine>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use { it.bind(InetSocketAddress(a, 0)); it.localPort }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses 10.77.0.2-3 absentes : test ignoré", listOf(B, A).all { bindable(it) })
        root = Files.createTempDirectory("dl-manager").toFile()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(name: String, address: String, shareDir: File? = null, downloads: DownloadConfig = DownloadConfig(), downLimit: Long = 0): Ed2kEngine {
        val dir = File(root, name).apply { mkdirs() }
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = shareDir ?: File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(address), kadPort = freeUdp(address), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(address) },
            downloadConfig = { downloads },
            rateConfig = { RateConfig(downLimit = downLimit) },
        )
        engines += e
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long, detail: () -> String = { "" }, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(300)
        }
        throw AssertionError("$what : délai dépassé. ${detail()}")
    }

    @Test fun queueCategoryRenameHistoryAndPartHashes() {
        val shareB = File(root, "b-partage").apply { mkdirs() }
        val first = ByteArray(10_500_000).also { java.util.Random(1).nextBytes(it) } // 2 parts
        val second = ByteArray(700_000).also { java.util.Random(2).nextBytes(it) }
        File(shareB, "film.mkv").writeBytes(first)
        File(shareB, "notes.txt").writeBytes(second)
        val b = engine("b", B, shareB)
        b.start()
        waitFor("B a haché ses fichiers", 60_000) { b.shared.files.value.size == 2 }
        val files = b.shared.files.value.associateBy { it.known.name }
        val film = files.getValue("film.mkv").known
        val notes = files.getValue("notes.txt").known
        val bPort = b.state.value.ports.tcp

        // held to 2 MiB/s: since VT-E27 the first file came whole within a second, before the queue could be seen
        val limit = 2L * 1024 * 1024
        val a = engine("a", A, downloads = DownloadConfig(maxActive = 1), downLimit = limit)
        a.start()
        waitFor("limite appliquée", 10_000) { a.rateStatus.value.downLimit == limit }
        val films = a.saveCategory(Ed2kCategory(0, "Films", folder = "Films", extensions = listOf("mkv")))
        assertEquals(films.id, a.autoCategory("Un film.MKV"))

        // full link with the part hashes: known before any source answers
        val parts = files.getValue("film.mkv").known.parts.map { it.joinToString("") { b -> "%02x".format(b) } }
        val filmLink = Links.ed2kLink("film.mkv", film.size, film.md4Hex, null, parts, listOf("$B:$bPort"))
        val idFilm = runBlocking { a.add(Links.parse(filmLink)!!, AddOptions()) }
        assertEquals(parts, a.fileInfo(idFilm)!!.partHashes)
        val notesLink = "ed2k://|file|notes.txt|${notes.size}|${notes.md4Hex}|/|sources,$B:$bPort|/"
        val idNotes = runBlocking { a.add(Links.parse(notesLink) as ParsedLink, AddOptions()) }

        // one active download at a time: the second one waits in the queue
        waitFor("le second attend dans la file", 5_000, { a.downloads.value.toString() }) {
            a.downloads.value.firstOrNull { it.id == idNotes }?.status == DownloadStatus.QUEUED
        }
        a.rename(idFilm, "Mon film.mkv")

        waitFor("les deux fichiers sont arrivés", 120_000, { a.downloads.value.toString() }) {
            a.downloads.value.count { it.finishedAt > 0 } == 2
        }
        val movedFilm = File(root, "a/recus/Films/Mon film.mkv")
        assertArrayEquals(first, movedFilm.readBytes())
        assertArrayEquals(second, File(root, "a/recus/notes.txt").readBytes())
        val h = a.history.value
        assertEquals(setOf("Mon film.mkv", "notes.txt"), h.map { it.name }.toSet())
        assertEquals(films.id, h.first { it.name == "Mon film.mkv" }.category)
        // the queued one started only after the first one finished
        assertTrue("ordre : $h", h.first { it.md4 == idNotes }.finished >= h.first { it.md4 == idFilm }.finished)

        a.clearFinished()
        waitFor("liste vidée", 5_000) { a.downloads.value.isEmpty() }
        assertTrue(movedFilm.isFile)
    }

    private companion object {
        const val B = "10.77.0.2"
        const val A = "10.77.0.3"
    }
}
