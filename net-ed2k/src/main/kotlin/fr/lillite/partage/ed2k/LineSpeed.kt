package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Measured line capacity, bytes/s (0 = not measured). */
data class LineCapacity(val down: Long, val up: Long)

/**
 * « Capacité de la ligne » (cahier, débits) : a short speed test against Cloudflare's public
 * test endpoints (the ones speed.cloudflare.com uses: GET __down?bytes=N, POST __up), a few
 * parallel streams for a few seconds each way, like eMule's own capacity guess. The first
 * second (TCP slow start) is left out of the rate. Blocking: call it off the main thread,
 * and only on Wi-Fi (it moves a few tens of megabytes).
 */
object LineSpeed {
    const val DEFAULT_URL = "https://speed.cloudflare.com/"
    private const val STREAMS = 4
    private const val SECONDS = 6L
    private const val WARMUP_MS = 1_000L
    private const val CHUNK_DOWN = 25_000_000
    private const val CHUNK_UP = 2_000_000

    fun measure(base: String = DEFAULT_URL, seconds: Long = SECONDS, streams: Int = STREAMS): LineCapacity {
        val root = if (base.endsWith("/")) base else "$base/"
        val down = run(seconds, streams) { counter, until -> download(root + "__down?bytes=$CHUNK_DOWN", counter, until) }
        val up = run(seconds, streams) { counter, until -> upload(root + "__up", counter, until) }
        if (down == 0L && up == 0L) error(Texts.get("ed2k.lineSpeed.serviceMesureRepond"))
        return LineCapacity(down, up)
    }

    /** Runs [streams] workers for [seconds]; the rate counts bytes moved after the warm-up. */
    private fun run(seconds: Long, streams: Int, work: (AtomicLong, Long) -> Unit): Long {
        val start = System.currentTimeMillis()
        val until = start + seconds * 1000
        val counter = AtomicLong()
        val workers = (1..streams).map {
            thread(name = "mesure-ligne", isDaemon = true) { runCatching { while (System.currentTimeMillis() < until) work(counter, until) } }
        }
        Thread.sleep(WARMUP_MS)
        val b0 = counter.get(); val t0 = System.currentTimeMillis()
        workers.forEach { it.join(seconds * 1000 + 15_000) }
        val t1 = minOf(System.currentTimeMillis(), until).coerceAtLeast(t0 + 1)
        return (counter.get() - b0).coerceAtLeast(0) * 1000 / (t1 - t0)
    }

    private fun open(url: String): HttpURLConnection {
        val u = URI(url)
        require(u.scheme == "https" || u.scheme == "http") { Texts.get("ed2k.lineSpeed.adresseNonPrise") }
        fr.lillite.partage.core.LocalHosts.requireSecure(u)
        return fr.lillite.partage.core.net.NetGuard.open(u.toURL()).apply {
            connectTimeout = 10_000; readTimeout = 10_000
            useCaches = false
            setRequestProperty("User-Agent", "PartageP2P")
        }
    }

    private fun download(url: String, counter: AtomicLong, until: Long) {
        val c = open(url)
        try {
            if (c.responseCode != 200) error(Texts.get("ed2k.lineSpeed.reponse", c.responseCode))
            c.inputStream.use { s ->
                val buf = ByteArray(64 * 1024)
                while (System.currentTimeMillis() < until) {
                    val n = s.read(buf)
                    if (n < 0) break
                    counter.addAndGet(n.toLong())
                }
            }
        } finally { c.disconnect() }
    }

    private val filler = ByteArray(64 * 1024).also { java.util.Random(7).nextBytes(it) }

    private fun upload(url: String, counter: AtomicLong, until: Long) {
        val c = open(url)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(CHUNK_UP)
            c.setRequestProperty("Content-Type", "application/octet-stream")
            var sent = 0
            c.outputStream.use { o ->
                while (sent < CHUNK_UP) {
                    val n = minOf(filler.size, CHUNK_UP - sent)
                    o.write(filler, 0, n)
                    sent += n
                    counter.addAndGet(n.toLong())
                    if (System.currentTimeMillis() >= until) break
                }
            }
            if (sent >= CHUNK_UP) c.responseCode
        } finally { c.disconnect() }
    }
}
