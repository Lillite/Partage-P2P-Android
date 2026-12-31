package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.AddTransferParams
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
 * The eMule data folder written by the real code of earlier releases (test resources
 * « anciennes-versions »: build 175, the first with the fixed signature, and build 2180) opens in
 * today's app: every download, its progress, its choices, the history and the identity are there.
 */
class MiseAJourEmuleTest {
    private val root: File = Files.createTempDirectory("maj-emule").toFile()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        engine?.close()
        root.deleteTree()
    }

    @Test fun nothingIsLostFromBuild175() = opensData("175")

    @Test fun nothingIsLostFromBuild2180() = opensData("2180")

    private fun opensData(build: String) {
        val data = File(root, "ed2k")
        val dl = File(root, "eMule").apply { mkdirs() }
        File(javaClass.getResource("/anciennes-versions/build-$build")!!.toURI()).copyRecursively(data)
        val old = "/tmp/fixture$build/eMule"
        // the folder of the machine that wrote the data becomes this one
        File(data, "resume").listFiles()!!.forEach { f ->
            val p = AddTransferParams().apply { get(ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)) }
            p.filepath.assignString(p.filepath.asString().replace(old, dl.path))
            f.writeBytes(ByteBuffer.allocate(p.bytesCount()).order(ByteOrder.LITTLE_ENDIAN).also { p.put(it) }.array())
        }
        (File(data, "downloads").listFiles()!!.toList() + File(data, "history.tsv")).forEach { f -> f.writeText(f.readText().replace(old, dl.path)) }
        File(dl, "en cours.bin").writeBytes(ByteArray(10_228_000))
        File(dl, "Films").mkdirs()
        File(dl, "Films/fini.mkv").writeText("fini")

        val e = Ed2kEngine(
            data, dl, serverList = ServerList(File(data, "server.met"), { emptyList() }), bundledNodes = { null },
            options = Ed2kOptions(tcpPort = freeTcp(), kadPort = freeUdp(), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName("127.0.0.1") },
        ).also { engine = it }
        e.start()
        val end = System.currentTimeMillis() + 20_000
        while (e.downloads.value.size < 3 && System.currentTimeMillis() < end) Thread.sleep(50)

        val byName = e.downloads.value.associateBy { it.name }
        assertEquals(setOf("en cours.bin", "en pause.mkv", "fini.mkv"), byName.keys)
        byName.getValue("en cours.bin").let {
            assertEquals(DownloadStatus.ACTIVE, it.status)
            assertEquals("la partie déjà reçue", listOf<Byte>(2, 0), it.parts)
            assertTrue(it.sequential)
        }
        byName.getValue("en pause.mkv").let {
            assertEquals(DownloadStatus.PAUSED, it.status)
            assertEquals(Ed2kPriority.HIGH, it.priority)
            assertEquals("catégorie", "Films", e.categories.value.first { c -> c.id == it.category }.name)
        }
        assertEquals(File(dl, "Films/fini.mkv").path, byName.getValue("fini.mkv").path)
        assertEquals(listOf("fini.mkv"), e.history.value.map { it.name })
        assertEquals("notre identité eMule, donc nos crédits", File(data, "userhash").readText().trim().lowercase(), e.userHashHex.lowercase())
    }

    private fun freeTcp() = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    private fun freeUdp() = DatagramSocket(InetSocketAddress("127.0.0.1", 0)).use { it.localPort }
}
