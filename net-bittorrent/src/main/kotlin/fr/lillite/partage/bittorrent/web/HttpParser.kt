package fr.lillite.partage.bittorrent.web

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress

/** A request the server answers with [code] and closes (bad syntax, too big, cut). */
class HttpError(val code: Int, message: String) : Exception(message)

/** Bounds of what one request may hold (LE-1): beyond them the client gets 413 or 431. */
data class HttpLimits(
    val headBytes: Int = 64 * 1024,
    val headers: Int = 100,
    val bodyBytes: Int = 16 * 1024 * 1024,
)

/**
 * Reads HTTP/1.1 requests from one connection (LE-1): keep-alive, bodies by Content-Length or
 * chunked, bounded head and body.
 */
class HttpParser(private val input: InputStream, private val remote: InetAddress, private val secure: Boolean, private val limits: HttpLimits = HttpLimits()) {

    /** The next request, or null when the client closed the connection between two requests. */
    fun next(): HttpRequest? {
        val line = requestLine() ?: return null
        val parts = line.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) bad(400, "ligne de requête invalide")
        val headers = readHeaders(line.length + 2)
        val body = readBody(headers)
        val http10 = parts[2] == "HTTP/1.0"
        val connection = headers["connection"].orEmpty().lowercase()
        return HttpRequest(parts[0], parts[1], headers, body, remote, secure).apply {
            keepAlive = if (http10) "keep-alive" in connection else "close" !in connection
        }
    }

    /** RFC 9112: a server should ignore a few empty lines before the request line. */
    private fun requestLine(): String? {
        repeat(MAX_EMPTY_LINES) {
            val line = readLine(limits.headBytes) ?: return null
            if (line.isNotEmpty()) return line
        }
        return null
    }

    private fun readHeaders(used: Int): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        var bytes = used
        var count = 0
        while (true) {
            val l = readLine(limits.headBytes - bytes) ?: bad(431, "en-têtes trop longs")
            if (l.isEmpty()) return headers
            bytes += l.length + 2
            if (++count > limits.headers) bad(431, "trop d'en-têtes")
            val c = l.indexOf(':')
            if (c <= 0) bad(400, "en-tête invalide")
            val k = l.substring(0, c).trim().lowercase()
            val v = l.substring(c + 1).trim()
            // a repeated header is joined like the RFC says (cookies keep their own separator)
            headers[k] = headers[k]?.let { if (k == "cookie") "$it; $v" else "$it, $v" } ?: v
        }
    }

    private fun readBody(headers: Map<String, String>): ByteArray {
        val chunked = headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true
        if (chunked) return readChunked()
        val raw = headers["content-length"] ?: return ByteArray(0)
        val len = raw.toLongOrNull()?.takeIf { it >= 0 } ?: bad(400, "Content-Length invalide")
        if (len > limits.bodyBytes) bad(413, "corps trop gros")
        return readExactly(len.toInt())
    }

    private fun readChunked(): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(MAX_CHUNK_LINE) ?: bad(400, "bloc coupé")
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: bad(400, "taille de bloc invalide")
            if (size == 0L) {
                // trailers, ignored, up to the empty line
                skipTrailers()
                return out.toByteArray()
            }
            if (out.size() + size > limits.bodyBytes) bad(413, "corps trop gros")
            out.write(readExactly(size.toInt()))
            if (readLine(2) != "") bad(400, "bloc mal terminé")
        }
    }

    private fun skipTrailers() {
        while (readLine(MAX_CHUNK_LINE)?.isNotEmpty() ?: bad(400, "fin coupée")) Unit
    }

    private fun readExactly(n: Int): ByteArray {
        val b = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(b, off, n - off)
            if (r < 0) bad(400, "corps coupé")
            off += r
        }
        return b
    }

    /** One line without its CRLF (a bare LF is accepted); null at end of stream before any byte. */
    private fun readLine(max: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else bad(400, "ligne coupée")
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length >= max) bad(431, "ligne trop longue")
            sb.append(c.toChar())
        }
    }

    private fun bad(code: Int, why: String): Nothing = throw HttpError(code, why)

    private companion object {
        const val MAX_CHUNK_LINE = 1024
        const val MAX_EMPTY_LINES = 5
    }
}
