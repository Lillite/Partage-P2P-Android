package fr.lillite.partage.i2p

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.nio.file.Files

class I2pRouterTest {
    private fun freePort() = ServerSocket(0).use { it.localPort }

    @Test fun optionsKeepEverythingLocal() {
        val a = I2pConfig(samPort = 1234, transit = false).args(Files.createTempDirectory("i2p").toFile())
        assertTrue("--sam.address=127.0.0.1" in a)
        assertTrue("--sam.port=1234" in a)
        assertTrue("--http.enabled=false" in a) // no web console
        assertTrue("--notransit" in a)
        assertFalse("--notransit" in I2pConfig().args(Files.createTempDirectory("i2p").toFile()))
        assertTrue(a.none { it.startsWith("--sam.address=0") })
        // without reseed, only a reseed file that does not exist: i2pd never waits on the network
        val dir = Files.createTempDirectory("i2p").toFile()
        val sans = I2pConfig(reseed = false).args(dir)
        val file = sans.single { it.startsWith("--reseed.file=") }.substringAfter('=')
        assertFalse(java.io.File(file).exists())
        assertTrue(java.io.File(file).parentFile == dir)
        assertTrue(I2pConfig().args(dir).none { it.startsWith("--reseed.file") })
        // an option given as « --name= » makes i2pd exit the whole process (Boost refuses it)
        assertTrue((a + sans).none { it.endsWith("=") })
    }

    /** The real router starts and its SAM bridge answers, without needing the I2P network. */
    @Test(timeout = 120_000)
    fun builtInRouterStartsAndSamAnswers() {
        val sam = freePort()
        val dir = Files.createTempDirectory("i2pd").toFile()
        assertTrue(I2pdNative.version().isNotBlank())
        // No reseed: the test must not depend on the I2P network (nor wait for it when stopping).
        assertNull(I2pRouter.start(dir, I2pConfig(samPort = sam, httpProxyPort = freePort(), reseed = false)))
        try {
            var ok = false
            repeat(60) { if (!ok) { ok = I2pRouter.samAnswers(sam); if (!ok) Thread.sleep(500) } }
            assertTrue("Le pont SAM ne répond pas", ok)
            val st = I2pRouter.status()
            assertNotNull(st)
            assertTrue(st!!.samReady)
            assertFalse(I2pRouter.samAnswers(freePort()))
            // A second init in the same process is refused, not a crash.
            assertEquals("déjà initialisé dans ce processus", I2pdNative.init(dir.absolutePath, emptyArray()))
        } finally {
            val t0 = System.currentTimeMillis()
            I2pRouter.stop()
            assertTrue("Arrêt trop long", System.currentTimeMillis() - t0 < 30_000)
        }
    }
}
