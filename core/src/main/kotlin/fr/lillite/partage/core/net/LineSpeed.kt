package fr.lillite.partage.core.net

import fr.lillite.partage.core.SpeedCurve
import fr.lillite.partage.core.i18n.Texts
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * OPT-20: what the connection gives over HTTPS, to compare a torrent with: several parts of one large
 * file received at once and thrown away. The server may be the slower side: the real line is at least
 * this fast. Goes through [NetGuard], so never beside the VPN rule.
 */
object LineSpeed {
    private const val CONNECTIONS = 6
    private const val PART = 256L shl 20
    private const val LOOK_MS = 250L
    private const val TIMEOUT_MS = 10_000
    private const val BUFFER = 64 * 1024

    /**
     * Receives from [url] (a file of [size] bytes) for [millis] at most, and [maxBytes] at most; what [progress] throws stops it.
     * Null when [goOn] said no; an [IOException] when nothing at all could be received.
     */
    fun measure(url: String, size: Long, millis: Long, maxBytes: Long, goOn: () -> Boolean = { true }, progress: (SpeedCurve) -> Unit = {}): SpeedCurve? {
        val received = AtomicLong()
        val failure = AtomicReference<IOException>()
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        val left = AtomicBoolean()
        fun over() = left.get() || elapsed() >= millis || received.get() >= maxBytes || !goOn()
        val curve = SpeedCurve().apply { add(0, 0) }
        val parts = (0 until CONNECTIONS).map { i ->
            thread(name = "debit-$i", isDaemon = true) {
                try {
                    receive(url, i * PART % maxOf(1, size - PART), received, ::over)
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // a connection cut from another thread: never the app
                    failure.compareAndSet(null, e as? IOException ?: IOException(e))
                }
            }
        }
        try {
            while (!over() && parts.any { it.isAlive }) {
                Thread.sleep(LOOK_MS)
                curve.add(elapsed(), received.get())
                progress(curve)
            }
        } finally {
            // what [progress] throws ends the reception too
            left.set(true)
        }
        if (!goOn()) return null
        if (received.get() == 0L) throw failure.get() ?: IOException(Texts.get("net.speed.nothing", URL(url).host))
        return curve
    }

    private fun receive(url: String, from: Long, received: AtomicLong, over: () -> Boolean) {
        val c = NetGuard.open(URL(url))
        try {
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.setRequestProperty("User-Agent", "PartageP2P")
            c.setRequestProperty("Range", "bytes=$from-")
            if (c.responseCode != HttpURLConnection.HTTP_PARTIAL && c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${c.responseCode}")
            val buffer = ByteArray(BUFFER)
            // not closed by itself: closing would first read on what was never asked for; the disconnection ends it
            val input = c.inputStream
            while (!over()) {
                val n = input.read(buffer)
                if (n < 0) break
                received.addAndGet(n.toLong())
            }
        } finally {
            c.disconnect()
        }
    }
}
