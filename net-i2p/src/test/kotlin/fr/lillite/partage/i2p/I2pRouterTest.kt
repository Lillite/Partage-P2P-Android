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

    private fun listens(port: Int) = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 500) } }.isSuccess

    /** CX-56: i2pd's RouterStatus per family (v[0] IPv4, v[1] IPv6) is kept apart: the box speaks of IPv4 only. */
    @Test fun statusPerFamily() {
        fun status(v4: Long, v6: Long) = I2pStatus.from(longArrayOf(v4, v6, 0, 60, 0, 0, 1, 1, 0, 50, 100, 1, 0, 0))
        status(1, 0).let {
            assertEquals(I2pStatus.FIREWALLED, it.statusV4)
            assertEquals(I2pStatus.OK, it.statusV6)
            assertTrue(it.networkOk)
        }
        status(0, 2).let {
            assertEquals(I2pStatus.OK, it.statusV4)
            assertEquals(I2pStatus.UNKNOWN, it.statusV6)
        }
        assertFalse(status(2, 1).networkOk)
        // proxy (3) and mesh (4) are neither OK nor firewalled
        assertEquals(3, status(3, 4).statusV4)
        // RouterError (v[2]): the phone's clock refused by the network is said, not « joining »
        val skew = I2pStatus.from(longArrayOf(0, 0, 1, 60, 0, 0, 0, 0, 0, 0, 100, 1, 0, 0))
        assertTrue(skew.clockSkew)
        assertEquals(I2pStatus.ERROR_CLOCK_SKEW, skew.error)
        assertFalse(status(0, 0).clockSkew)
    }

    @Test fun optionsKeepEverythingLocal() {
        val a = I2pConfig(samPort = 1234, transit = false).args(Files.createTempDirectory("i2p").toFile())
        assertTrue("--sam.address=127.0.0.1" in a)
        assertTrue("--sam.port=1234" in a)
        assertTrue("--http.enabled=false" in a) // no web console
        // SAM sessions on their own threads: a stop never posts to the freed bridge's io_context
        assertTrue("--sam.singlethread=false" in a)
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
        // CX-49: the port the app fixed (NTCP2 and SSU2), none by default (i2pd's own choice)
        assertTrue("--port=23456" in I2pConfig(port = 23456).args(dir))
        assertTrue(I2pConfig().args(dir).none { it.startsWith("--port") })
        assertTrue(I2pConfig(port = 70_000).args(dir).none { it.startsWith("--port") })
    }

    /** The real router starts and its SAM bridge answers, without needing the I2P network. */
    @Test(timeout = 120_000)
    fun builtInRouterStartsAndSamAnswers() {
        val sam = freePort()
        val dir = Files.createTempDirectory("i2pd").toFile()
        assertTrue(I2pdNative.version().isNotBlank())
        // No reseed: the test must not depend on the I2P network (nor wait for it when stopping).
        val port = freePort()
        // the phone has no network when the router starts: it starts offline (i2pd itself starts online)
        I2pRouter.setOnline(false)
        assertNull(I2pRouter.start(dir, I2pConfig(samPort = sam, httpProxyPort = freePort(), reseed = false, port = port)))
        try {
            var ok = false
            repeat(60) { if (!ok) { ok = I2pRouter.samAnswers(sam); if (!ok) Thread.sleep(500) } }
            assertTrue("Le pont SAM ne répond pas", ok)
            val st = I2pRouter.status()
            assertNotNull(st)
            assertTrue(st!!.samReady)
            assertTrue("hors ligne demandé avant le démarrage", st.offline)
            assertEquals(I2pStatus.ERROR_OFFLINE, st.error)
            // a new network: online again and tested anew (i2pd keeps its error until a peer answers)
            I2pRouter.networkChanged()
            assertFalse(I2pRouter.status()!!.offline)
            I2pRouter.setOnline(false)
            assertTrue(I2pRouter.status()!!.offline)
            assertEquals(I2pStatus.ERROR_OFFLINE, I2pRouter.status()!!.error)
            I2pRouter.setOnline(true)
            assertFalse(I2pRouter.status()!!.offline)
            assertFalse(I2pRouter.samAnswers(freePort()))
            // CX-49: NTCP2 listens in TCP and SSU2 holds the UDP port on the port given, the one the app opens on the box
            var tcp = false
            repeat(60) { if (!tcp) { tcp = listens(port); if (!tcp) Thread.sleep(500) } }
            assertTrue("NTCP2 n'écoute pas sur le port $port", tcp)
            val udpTaken = runCatching { java.net.DatagramSocket(port).close() }.isFailure
            assertTrue("SSU2 ne tient pas le port UDP $port", udpTaken)
            // A second init in the same process is refused, not a crash.
            assertEquals("déjà initialisé dans ce processus", I2pdNative.init(dir.absolutePath, emptyArray()))
        } finally {
            I2pRouter.setOnline(true)
            val t0 = System.currentTimeMillis()
            I2pRouter.stop()
            assertTrue("Arrêt trop long", System.currentTimeMillis() - t0 < 30_000)
        }
    }
}
