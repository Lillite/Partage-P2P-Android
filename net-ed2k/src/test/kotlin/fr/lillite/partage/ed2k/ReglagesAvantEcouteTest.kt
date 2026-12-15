package fr.lillite.partage.ed2k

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

    @After fun tearDown() { runCatching { engine?.close() }; root.deleteRecursively() }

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
}
