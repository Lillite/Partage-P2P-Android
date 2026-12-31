package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files

/**
 * #194: a held message is in the Spam folder, and on disk, as soon as it is counted.
 * The statistics file is a named pipe nobody reads, so writing it blocks: before the fix the
 * count went up first and the folder stayed empty while the statistics were being written.
 */
class SpamCompteTest {
    private lateinit var root: File
    private lateinit var pipe: File
    private val engines = mutableListOf<Ed2kEngine>()

    private fun bindable(a: String) = runCatching { ServerSocket().use { it.bind(InetSocketAddress(a, 0)) } }.isSuccess
    private fun freeTcp(a: String): Int = ServerSocket().use {
        it.bind(InetSocketAddress(a, 0))
        it.localPort
    }
    private fun freeUdp(a: String): Int = DatagramSocket(InetSocketAddress(a, 0)).use { it.localPort }

    @Before fun setUp() {
        assumeTrue("adresses 10.77.0.2-3 absentes : test ignoré", listOf(A, B).all { bindable(it) })
        root = Files.createTempDirectory("spam-compte").toFile()
    }

    @After fun tearDown() {
        // Unblock the statistics writer (it waits for a reader), then stop the engines.
        val reader = if (::pipe.isInitialized && pipe.exists()) {
            Thread { runCatching { pipe.inputStream().use { it.readBytes() } } }.apply {
                isDaemon = true
                start()
            }
        } else {
            null
        }
        engines.forEach { runCatching { it.close() } }
        reader?.join(5_000)
        if (::root.isInitialized) root.deleteTree()
    }

    private fun engine(name: String, address: String, security: SecurityConfig = SecurityConfig()): Pair<Ed2kEngine, Int> {
        val dir = File(root, name).apply { mkdirs() }
        val port = freeTcp(address)
        val e = Ed2kEngine(
            dataDir = File(dir, "data"),
            downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = freeUdp(address), kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(address) },
            security = { security },
        )
        engines += e
        return e to port
    }

    @Test fun aCountedMessageIsAlreadyInTheFolderAndOnDisk() {
        val data = File(root, "a/data").apply { mkdirs() }
        pipe = File(data, "spam-stats.tsv")
        val made = runCatching { ProcessBuilder("mkfifo", pipe.path).start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue("mkfifo absent : test ignoré", made)
        // messages turned off in the settings: every incoming message goes to the Spam folder
        val (a, portA) = engine("a", A, SecurityConfig(community = CommunityConfig(messages = false)))
        val (b, _) = engine("b", B)
        a.start()
        b.start()

        b.community.sendMessage(A, portA, "A", "Bonjour")
        val until = System.currentTimeMillis() + 30_000
        while (a.community.spamBlocked == 0 && System.currentTimeMillis() < until) Thread.sleep(5)
        assertEquals("message compté", 1, a.community.spamBlocked)
        assertEquals("déjà dans le dossier Spam", listOf("Bonjour"), a.community.spam.value.map { it.text })
        val onDisk = File(data, "spam.tsv").readLines().map { it.split('\t')[4] }
        assertEquals("déjà sur le disque", listOf("Bonjour"), onDisk)
    }

    private companion object {
        const val A = "10.77.0.2"
        const val B = "10.77.0.3"
    }
}
