package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.ImportResume
import fr.lillite.partage.core.index.ListUpdates
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * RS-30, RS-100, RS-103: a list downloaded by its address and read as it arrives. With
 * [fetch]'s `onlyIfChanged`, the server is asked « only if it changed » (If-None-Match,
 * If-Modified-Since) from what [updates] kept of the edition last imported whole: an unchanged
 * list is not read again, nothing is written. [open] opens the connection (through the app's
 * proxy in the app, straight in the tests).
 */
class ListDownload(private val updates: ListUpdates, private val open: (URL) -> HttpURLConnection) {
    /** What [fetch] got: [value] null when the list had not changed; [edition] to keep once it is imported whole (by the caller). */
    data class Fetched<R>(val value: R?, val edition: ListUpdates.Mark?) {
        val unchanged: Boolean get() = value == null
    }

    fun <R : Any> fetch(url: String, origin: String, onlyIfChanged: Boolean, now: Long = System.currentTimeMillis(), read: (InputStream, String?) -> R): Fetched<R> {
        val known = if (onlyIfChanged) updates.get(url)?.takeIf { it.conditional && it.imported > 0 } else null
        val c = open(URL(url))
        c.connectTimeout = CONNECT_MS
        c.readTimeout = READ_MS
        c.setRequestProperty("Accept-Encoding", "gzip")
        known?.etag?.let { c.setRequestProperty("If-None-Match", it) }
        known?.modified?.takeIf { it > 0 }?.let { c.ifModifiedSince = it }
        try {
            val code = c.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED && known != null) {
                updates.put(url, known.copy(checked = now))
                return Fetched(null, null)
            }
            if (code != HttpURLConnection.HTTP_OK) error("$origin a répondu $code")
            val etag = c.getHeaderField("ETag")
            // a server that ignores the question but serves the same edition: not read again either
            if (known?.etag != null && etag == known.etag) {
                updates.put(url, known.copy(checked = now))
                return Fetched(null, null)
            }
            val body = if (c.contentEncoding.equals("gzip", ignoreCase = true)) java.util.zip.GZIPInputStream(c.inputStream) else c.inputStream
            // RS-99: the same edition downloaded again after a cut resumes at its line
            val key = ImportResume.keyOf(url, c.contentLengthLong, c.lastModified, etag.orEmpty().toByteArray())
            val value = body.use { read(it, key) }
            return Fetched(value, ListUpdates.Mark(etag = etag, modified = c.lastModified, imported = now, checked = now))
        } finally {
            c.disconnect()
        }
    }

    private companion object {
        const val CONNECT_MS = 30_000
        const val READ_MS = 60_000
    }
}
