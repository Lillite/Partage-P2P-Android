package fr.lillite.partage.bittorrent

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** RS-101: one answer of the Internet Archive API, read whole (a few hundred Ko a page), or why not. */
internal object ArchiveFetch {
    private const val CONNECT_MS = 20_000
    private const val READ_MS = 60_000

    /** An answer never larger than this (a page of 1 000 items weighs well under 1 Mo). */
    const val MAX_BYTES = 16 * 1024 * 1024

    fun read(url: String, open: (URL) -> HttpURLConnection): String {
        val c = open(URL(url))
        try {
            c.connectTimeout = CONNECT_MS
            c.readTimeout = READ_MS
            c.setRequestProperty("User-Agent", "PartageP2P")
            c.setRequestProperty("Accept", "application/json")
            val code = c.responseCode
            // 429 or 503: the archive asks to slow down; the harvest stops and goes on next time
            if (code != HttpURLConnection.HTTP_OK) throw IOException("Internet Archive a répondu $code")
            return c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("Réponse d'Internet Archive trop grande")
                }
                out.toString("UTF-8")
            }
        } finally {
            c.disconnect()
        }
    }
}
