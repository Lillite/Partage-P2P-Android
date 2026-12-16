package fr.lillite.partage.i2p

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread

/**
 * LD-32 (BU-172): a reseed server that accepts the connection and never answers used to hold the
 * router start, and every stop after it, forever (TLS handshake without a time limit). Own test
 * class: i2pd starts only once per process, and the tests run one class per process.
 */
class I2pReseedTimeoutTest {
    private fun freePort() = ServerSocket(0).use { it.localPort }

    @Test(timeout = 180_000)
    fun silentReseedServerNoLongerBlocksStartNorStop() {
        val silent = ServerSocket(0)
        val held = Collections.synchronizedList(mutableListOf<Socket>())
        thread(isDaemon = true) { runCatching { while (true) held += silent.accept() } }
        val dir = Files.createTempDirectory("i2pd-reseed").toFile()
        // Empty router list: i2pd reseeds at start, here from our server, which says nothing.
        val cfg = I2pConfig(
            samPort = freePort(), httpProxyPort = freePort(),
            reseedFile = "https://127.0.0.1:${silent.localPort}/i2pseeds.su3",
        )
        assertTrue(cfg.args(dir).any { it == "--reseed.file=https://127.0.0.1:${silent.localPort}/i2pseeds.su3" })
        val ended = java.util.concurrent.CountDownLatch(1)
        val t0 = System.currentTimeMillis()
        // The caller gets its answer after its wait, whatever the reseed server does.
        assertEquals(I2pRouter.STARTING, I2pRouter.start(dir, cfg, waitMs = 3_000) { ended.countDown() })
        assertTrue(System.currentTimeMillis() - t0 < 10_000)
        assertTrue(I2pRouter.starting)
        // A second start while starting does not start twice.
        assertEquals(I2pRouter.STARTING, I2pRouter.start(dir, cfg, waitMs = 100))
        // The stop no longer waits for the start: it is kept for when the start ends.
        val s0 = System.currentTimeMillis()
        I2pRouter.stop()
        assertTrue("Arrêt bloqué par le démarrage", System.currentTimeMillis() - s0 < 1_000)
        // The 0002 fix gives up on the silent server after 60 s, then the start ends.
        assertTrue("Démarrage sans fin", ended.await(150, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(I2pRouter.starting)
        assertTrue("Le serveur de reseed n'a pas été contacté", held.isNotEmpty())
        assertTrue("Démarrage trop long", System.currentTimeMillis() - t0 < 150_000)
        // The stop asked while starting was done.
        assertFalse(I2pRouter.running)
        silent.close()
        held.forEach { runCatching { it.close() } }
    }
}
