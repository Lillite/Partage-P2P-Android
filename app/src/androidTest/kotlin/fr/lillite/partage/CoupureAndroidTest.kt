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
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** VP-6: on Android, a request under way ends as soon as everything is held, and not before. */
@RunWith(AndroidJUnit4::class)
class CoupureAndroidTest {
    /**
     * The server's side of each connection, held until the end: a socket nobody refers to any more is
     * closed by the garbage collector, which probably ended the request before the cut (#415).
     */
    private val served = CopyOnWriteArrayList<Socket>()

    @Test fun vp6CutEndsTheRequestUnderWay() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            // the start of an answer, then nothing more
            Thread {
                runCatching {
                    while (true) {
                        val s = server.accept().also { served += it }
                        s.getInputStream().read()
                        s.getOutputStream().apply { write(ANSWER.toByteArray()) }.flush()
                    }
                }
            }.apply { isDaemon = true }.start()
            try {
                repeat(ROUNDS) { round(it, server.localPort) }
            } finally {
                served.forEach { runCatching { it.close() } }
            }
        }
    }

    @Suppress("ExplicitGarbageCollectionCall") // on purpose: what #415 met by chance happens at every round
    private fun round(n: Int, port: Int) {
        val c = NetGuard.open(URL("http://127.0.0.1:$port/"))
        c.readTimeout = 60_000
        val input = c.inputStream
        assertEquals('a'.code, input.read())
        val end = AtomicReference("aucune fin")
        val reader = Thread {
            end.set(runCatching { input.read() }.fold({ "octet lu : $it" }, { "erreur : $it" }))
        }.apply { isDaemon = true }
        reader.start()
        Runtime.getRuntime().gc()
        reader.join(300)
        assertTrue("tour $n : lecture finie avant la coupure, ${end.get()}", reader.isAlive)
        NetGuard.cut()
        reader.join(5_000)
        assertFalse("tour $n : lecture encore en cours", reader.isAlive)
    }

    private companion object {
        const val ROUNDS = 5
        const val CRLF = "\r\n"
        val ANSWER = listOf("HTTP/1.1 200 OK", "Content-Length: 100", "", "a").joinToString(CRLF)
    }
}
