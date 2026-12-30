package fr.lillite.partage

import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.lillite.partage.core.net.NetGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL

/** VP-6: on Android, a request under way ends as soon as everything is held. */
@RunWith(AndroidJUnit4::class)
class CoupureAndroidTest {
    @Test fun vp6CutEndsTheRequestUnderWay() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            // the start of an answer, then nothing more
            Thread {
                runCatching {
                    // use: held until the end, or the garbage collector may close it and end the reading too early
                    server.accept().use { s ->
                        s.getInputStream().read()
                        s.getOutputStream().apply { write(listOf("HTTP/1.1 200 OK", "Content-Length: 100", "", "a").joinToString(System.lineSeparator()).toByteArray()) }.flush()
                        Thread.sleep(60_000)
                    }
                }
            }.apply { isDaemon = true }.start()
            val c = NetGuard.open(URL("http://127.0.0.1:${server.localPort}/"))
            c.readTimeout = 60_000
            val input = c.inputStream
            assertEquals('a'.code, input.read())
            val reader = Thread { runCatching { input.read() } }.apply { isDaemon = true }.also { it.start() }
            Thread.sleep(300)
            assertTrue(reader.isAlive)
            NetGuard.cut()
            reader.join(5_000)
            assertFalse("lecture encore en cours", reader.isAlive)
        }
    }
}
