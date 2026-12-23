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
    /** A request head must arrive whole within this time once its first byte came (slow clients). */
    val headMs: Long = 10_000,
    /** A body must arrive whole within this time. */
    val bodyMs: Long = 300_000,
)

/**
 * Reads HTTP/1.1 requests from one connection (LE-1): keep-alive, bodies by Content-Length or
 * chunked, bounded head and body.
 */
class HttpParser(
    private val input: InputStream,
    private val remote: InetAddress,
    private val secure: Boolean,
    private val limits: HttpLimits = HttpLimits(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var started = -1L
    private var allowedMs = limits.headMs

    /** The next request, or null when the client closed the connection between two requests. */
    fun next(): HttpRequest? = head()?.let { withBody(it) }

    /**
     * The next request without its body (empty), so that the server checks who asks before reading
     * a body of up to 16 MiB; [withBody] then reads it. Null when the client closed between two requests.
     */
    fun head(): HttpRequest? {
        started = -1L
        allowedMs = limits.headMs
        val line = requestLine() ?: return null
        val parts = line.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) bad(400, "ligne de requête invalide")
        // a control character in the target (a lone CR…) would end up in a Location header
        if (line.any { it < ' ' || it == '\u007f' }) bad(400, "caractère de contrôle dans la requête")
        val headers = readHeaders(line.length + 2)
        val http10 = parts[2] == "HTTP/1.0"
        val connection = headers["connection"].orEmpty().lowercase()
        return HttpRequest(parts[0], parts[1], headers, ByteArray(0), remote, secure).apply {
            keepAlive = if (http10) "keep-alive" in connection else "close" !in connection
        }
    }

    /** [head] with its body read, at most [max] bytes (413 beyond). */
    fun withBody(head: HttpRequest, max: Int = limits.bodyBytes): HttpRequest {
        if (!head.hasBody()) return head
        started = clock()
        allowedMs = limits.bodyMs
        val body = readBody(head.headers, minOf(max, limits.bodyBytes))
        return HttpRequest(head.method, head.target, head.headers, body, remote, secure).also { it.keepAlive = head.keepAlive }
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
            if (v.any { (it < ' ' && it != '\t') || it == '\u007f' }) bad(400, "caractère de contrôle dans un en-tête")
            // a repeated header is joined like the RFC says (cookies keep their own separator)
            headers[k] = headers[k]?.let { if (k == "cookie") "$it; $v" else "$it, $v" } ?: v
        }
    }

    private fun readBody(headers: Map<String, String>, max: Int): ByteArray {
        val chunked = headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true
        if (chunked) return readChunked(max)
        val raw = headers["content-length"] ?: return ByteArray(0)
        val len = raw.toLongOrNull()?.takeIf { it >= 0 } ?: bad(400, "Content-Length invalide")
        if (len > max) bad(413, "corps trop gros")
        return readExactly(len.toInt())
    }

    private fun readChunked(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(MAX_CHUNK_LINE) ?: bad(400, "bloc coupé")
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: bad(400, "taille de bloc invalide")
            if (size == 0L) {
                // trailers, ignored, up to the empty line
                skipTrailers()
                return out.toByteArray()
            }
            if (out.size() + size > max) bad(413, "corps trop gros")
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
            if (clock() - started > allowedMs) bad(408, "corps trop lent")
        }
        return b
    }

    /** One line without its CRLF (a bare LF is accepted); null at end of stream before any byte. */
    private fun readLine(max: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else bad(400, "ligne coupée")
            // LE-1: a head that trickles in byte by byte is cut after headMs, a body after bodyMs
            val now = clock()
            if (started < 0) started = now else if (now - started > allowedMs) bad(408, "requête trop lente")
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

/** True when a body follows this request head on the connection. */
fun HttpRequest.hasBody(): Boolean =
    headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true || (headers["content-length"]?.toLongOrNull() ?: 0L) > 0L
