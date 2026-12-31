package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/**
 * #109 (relapse): the session listens as soon as it starts. A message that came in before the
 * user's settings were applied went through the defaults (captcha on): held, while the sender
 * got its receipt and stopped retrying. The settings must hold from the first connection.
 */
class ReglagesAvantEcouteTest {
    private val root: File = Files.createTempDirectory("reglages-ecoute").toFile()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() { runCatching { engine?.close() }
        root.deleteTree() }

    private fun listening(port: Int) = runCatching {
        Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 200) }
    }.isSuccess

    private fun listensWithin(port: Int, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (listening(port)) return true
            Thread.sleep(20)
        }
        return false
    }

    @Test fun communitySettingsHoldOnceTheSessionListens() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val open = SecurityConfig(community = CommunityConfig(captcha = false))
        // each time the engine reads the settings once it listens: what does the community use?
        val seen = mutableListOf<Boolean>()
        lateinit var e: Ed2kEngine
        e = Ed2kEngine(
            dataDir = File(root, "data"), downloadDir = File(root, "dl"),
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
            bindAddress = { InetAddress.getLoopbackAddress() },
            security = {
                // the session binds on its own thread: give it a moment, the read before it starts waits for nothing
                if (listensWithin(port, 2_000)) seen.add(e.community.config.captcha)
                open
            },
        )
        engine = e
        e.start()
        assertTrue("le moteur écoute", listening(port))
        assertTrue("réglages lus une fois l'écoute ouverte", seen.isNotEmpty())
        assertTrue("captcha par défaut encore actif alors que la session écoute : $seen", seen.none { it })
        assertTrue(!e.community.config.captcha)
    }

    /** True when the engine drops at once a connection from this machine: the peer filter refused it. */
    private fun refused(port: Int): Boolean = Socket().use { so ->
        so.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 500)
        so.soTimeout = 5_000 // margin for a slow CI machine; a kept connection lasts 10 s
        try {
            so.getInputStream().read() == -1
        } catch (_: java.net.SocketTimeoutException) {
            false // still open: the session kept the connection, waiting for a hello
        } catch (_: java.io.IOException) {
            true // reset: dropped at once
        }
    }

    /** A blocked address never gets in, not even in the moment the engine starts (#109 follow-up). */
    @Test fun blockedPeerRefusedFromTheFirstConnection() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val blocked = SecurityConfig(staticBlock = listOf("127.0.0.1"))
        val seen = mutableListOf<Boolean>()
        val e = Ed2kEngine(
            dataDir = File(root, "data"), downloadDir = File(root, "dl"),
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
            bindAddress = { InetAddress.getLoopbackAddress() },
            security = {
                if (listensWithin(port, 2_000)) seen.add(refused(port))
                blocked
            },
        )
        engine = e
        e.start()
        assertTrue("réglages lus une fois l'écoute ouverte", seen.isNotEmpty())
        assertTrue("adresse bloquée acceptée pendant le démarrage : $seen", seen.all { it })
        assertTrue("adresse bloquée refusée ensuite", refused(port))
    }
}
