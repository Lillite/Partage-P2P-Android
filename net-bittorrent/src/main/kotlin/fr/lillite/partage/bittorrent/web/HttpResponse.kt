package fr.lillite.partage.bittorrent.web

import java.io.OutputStream

/** An answer; [Writer] adds the length, the connection and the security headers (LE-9). */
class HttpResponse(
    val code: Int,
    val type: String? = null,
    val body: ByteArray = ByteArray(0),
    val headers: List<Pair<String, String>> = emptyList(),
    /** A file sent from the disk in pieces instead of [body] (torrents/downloadFile, big files). */
    val file: java.io.File? = null,
    /** LE-35: the part of [file] sent (a « Range » asked), the whole file when null. */
    val part: LongRange? = null,
    /** LE-35: told how many bytes of [file] really left (a cut connection sends fewer; HEAD none). */
    val onSent: ((Long) -> Unit)? = null,
    /**
     * LE-35: at most this many bytes of [file] are sent, then the connection is cut (the length
     * announced stays the whole part: the client sees a cut download and resumes it with a « Range »).
     */
    val limit: Long? = null,
) {
    fun with(name: String, value: String) = HttpResponse(code, type, body, headers + (name to value), file, part, onSent, limit)

    fun onSent(count: (Long) -> Unit) = HttpResponse(code, type, body, headers, file, part, count, limit)

    fun limited(bytes: Long) = HttpResponse(code, type, body, headers, file, part, onSent, bytes)

    /** The bytes of [file] this answer would send without [limit]. */
    fun fileLength(): Long = part?.let { it.last - it.first + 1 } ?: file?.length() ?: 0

    companion object {
        fun text(code: Int, s: String) = HttpResponse(code, "text/plain; charset=utf-8", s.toByteArray())
        fun json(s: String, code: Int = 200) = HttpResponse(code, "application/json", s.toByteArray())
        fun html(s: String) = HttpResponse(200, "text/html; charset=utf-8", s.toByteArray())
        fun bytes(type: String, b: ByteArray) = HttpResponse(200, type, b)
        fun empty(code: Int) = HttpResponse(code)
        fun file(type: String, f: java.io.File) = HttpResponse(200, type, headers = listOf("Content-Disposition" to "attachment"), file = f)
        fun redirect(to: String, code: Int = 303) = HttpResponse(code, headers = listOf("Location" to to))

        /**
         * LE-35: a file that a download manager can resume: one « bytes=a-b », « bytes=a- » or « bytes=-n »
         * range gives 206 with that part, a range outside the file 416, anything else (several ranges, a
         * malformed one, none) the whole file. [name] is the name the browser saves it under.
         */
        fun ranged(type: String, f: java.io.File, range: String?, name: String): HttpResponse {
            val size = f.length()
            val disposition = "attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            val base = listOf("Accept-Ranges" to "bytes", "Content-Disposition" to disposition)
            val part = partOf(range, size)
            return when {
                part == null -> HttpResponse(200, type, headers = base, file = f)
                part.isEmpty() -> HttpResponse(416, headers = base + ("Content-Range" to "bytes */$size"))
                else -> HttpResponse(206, type, headers = base + ("Content-Range" to "bytes ${part.first}-${part.last}/$size"), file = f, part = part)
            }
        }

        /** The part of a file of [size] bytes a « Range » asks: null for the whole file, empty when outside it. */
        private fun partOf(range: String?, size: Long): LongRange? {
            val asked = range?.trim()?.takeIf { it.startsWith("bytes=") && ',' !in it }?.removePrefix("bytes=")
            // an empty file has no byte to range over: the whole of it
            if (asked == null || size == 0L) return null
            val a = asked.substringBefore('-').trim()
            val end = asked.substringAfter('-', "").trim().toLongOrNull()
            val part = when {
                a.isEmpty() -> end?.takeIf { it > 0 }?.let { n -> maxOf(0, size - n) until size }

                // RFC 9110 14.1.2: a range whose end comes before its start is invalid, and ignored
                else -> a.toLongOrNull()?.takeIf { end == null || end >= it }?.let { start -> start..minOf(size - 1, end ?: (size - 1)) }
            } ?: return null
            return if (part.first >= size) LongRange.EMPTY else part
        }

        fun reason(code: Int): String = REASONS[code] ?: "Status"

        private val REASONS = mapOf(
            200 to "OK", 204 to "No Content", 206 to "Partial Content", 301 to "Moved Permanently", 303 to "See Other",
            304 to "Not Modified", 307 to "Temporary Redirect", 308 to "Permanent Redirect",
            400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed",
            409 to "Conflict", 410 to "Gone", 413 to "Content Too Large", 415 to "Unsupported Media Type", 416 to "Range Not Satisfiable",
            421 to "Misdirected Request", 429 to "Too Many Requests", 431 to "Request Header Fields Too Large",
            500 to "Internal Server Error", 501 to "Not Implemented", 503 to "Service Unavailable",
        )
    }

    /** Writes responses on one connection, with the headers every answer carries. */
    class Writer(private val out: OutputStream, private val secure: Boolean) {
        fun write(r: HttpResponse, keepAlive: Boolean, head: Boolean = false) {
            // the length is read once: the file is sent from that many bytes, never more
            val length = if (r.file != null) r.fileLength() else r.body.size.toLong()
            if (head || r.file == null) {
                out.write(head(r, length, keepAlive).toByteArray(Charsets.UTF_8))
                if (!head) out.write(r.body)
                out.flush()
                return
            }
            var sent = 0L
            val allowed = minOf(length, r.limit ?: length)
            try {
                // the head is inside: told even when the client left before any byte
                out.write(head(r, length, keepAlive && allowed == length).toByteArray(Charsets.UTF_8))
                copy(r.file, r.part?.first ?: 0, allowed) { sent += it }
                out.flush()
            } finally {
                r.onSent?.let { runCatching { it(sent) } }
            }
            // fewer bytes than announced: the connection cannot carry anything more
            if (allowed < length) throw java.io.EOFException("envoi limité à $allowed octets")
        }

        private fun head(r: HttpResponse, length: Long, keepAlive: Boolean): String {
            val sb = StringBuilder("HTTP/1.1 ${r.code} ${reason(r.code)}\r\n")
            r.type?.let { sb.append("Content-Type: ").append(it).append("\r\n") }
            sb.append("Content-Length: ").append(length).append("\r\n")
            val own = r.headers.map { it.first.lowercase() }.toSet()
            for ((k, v) in SECURITY) if (k.lowercase() !in own) sb.append(k).append(": ").append(v).append("\r\n")
            if ("cache-control" !in own) sb.append("Cache-Control: no-store\r\n")
            if (secure) sb.append("Strict-Transport-Security: max-age=86400\r\n")
            for ((k, v) in r.headers) {
                require('\r' !in v && '\n' !in v) { "en-tête invalide" }
                sb.append(k).append(": ").append(v).append("\r\n")
            }
            sb.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
            return sb.toString()
        }

        private fun copy(f: java.io.File, start: Long, length: Long, wrote: (Int) -> Unit) = java.io.RandomAccessFile(f, "r").use { input ->
            input.seek(start)
            val buf = ByteArray(64 * 1024)
            var left = length
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                wrote(n)
                left -= n
            }
        }

        private companion object {
            /** LE-9: no outside source, never framed, no type guessing, no referrer leak. */
            val SECURITY = listOf(
                "Content-Security-Policy" to "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
                "X-Frame-Options" to "DENY",
                "X-Content-Type-Options" to "nosniff",
                // « same-origin », not « no-referrer »: a browser sends « Origin: null » with a form posted under
                // « no-referrer », and the sign-in form would be refused as coming from elsewhere; nothing leaves for another site
                "Referrer-Policy" to "same-origin",
            )
        }
    }
}
