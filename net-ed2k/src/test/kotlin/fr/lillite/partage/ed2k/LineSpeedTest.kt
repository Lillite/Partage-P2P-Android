package fr.lillite.partage.ed2k

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files

class LineSpeedTest {
    /** A local stand-in for the speed test service: __down sends N bytes, __up swallows the body. */
    private fun server(): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/__down") { x ->
            val n = Regex("bytes=(\\d+)").find(x.requestURI.query ?: "")!!.groupValues[1].toLong()
            x.sendResponseHeaders(200, n)
            val buf = ByteArray(64 * 1024)
            runCatching {
                x.responseBody.use { o ->
                    var left = n
                    while (left > 0) { val k = minOf(left, buf.size.toLong()).toInt(); o.write(buf, 0, k); left -= k; Thread.sleep(1) }
                }
            }
        }
        createContext("/__up") { x ->
            runCatching { x.requestBody.use { it.readAllBytes() } }
            x.sendResponseHeaders(200, -1); x.close()
        }
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        start()
    }

    @Test fun measuresBothWays() {
        val s = server()
        try {
            val c = LineSpeed.measure("http://127.0.0.1:${s.address.port}/", seconds = 3, streams = 2)
            assertTrue("réception ${c.down}", c.down > 1_000_000)
            assertTrue("envoi ${c.up}", c.up > 1_000_000)
        } finally { s.stop(0) }
    }

    @Test fun passiveMeasureOnlyRaisesAndSurvivesRestart() {
        val f = java.io.File(Files.createTempDirectory("st").toFile(), "stats.txt")
        var t = 1_000_000L
        val st = Ed2kStats(f) { t }
        st.setLine(LineCapacity(500_000, 100_000))
        st.measureLine = true
        // 12 s at 50 kB/s up from eMule but 200 kB/s for the whole phone: capacity up rises to 200 k.
        repeat(12) { st.sample(10_000, 50_000, 1, 1, 0, deviceUp = 200_000); t += 1_000 }
        assertEquals(LineCapacity(500_000, 200_000), st.line().first)
        // Slower seconds never lower it.
        repeat(12) { st.sample(1_000, 1_000, 1, 1, 0); t += 1_000 }
        assertEquals(LineCapacity(500_000, 200_000), st.line().first)
        st.save()
        val again = Ed2kStats(f) { t }
        assertEquals(LineCapacity(500_000, 200_000), again.line().first)
        assertTrue(again.line().second > 0)
    }

    @Test fun capacityKeysAreImported() {
        val ini = ConfigImport.parseIni("[eMule]\nDownloadCapacity=2048\nUploadCapacityNew=512\nMaxUpload=65535\n")
        val s = ConfigImport.settings(ini)
        assertEquals(2048, s.lineDown)
        assertEquals(512, s.lineUp)
        assertEquals(0, s.maxUpload)
    }
}
