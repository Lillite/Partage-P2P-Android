package fr.lillite.partage.bittorrent.web

import java.net.InetAddress
import java.net.URLDecoder

/** One part of a multipart/form-data body: a field, or a file with its name. */
class FormPart(val name: String, val fileName: String?, val contentType: String?, val bytes: ByteArray) {
    val text: String get() = bytes.decodeToString()
}

/**
 * An HTTP request as read by [HttpParser] (LE-1). Header names are lower-case; [query] and the
 * form fields keep every value of a repeated name, in order.
 */
class HttpRequest(
    val method: String,
    val target: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    val remote: InetAddress,
    val secure: Boolean,
) {
    val path: String = decode(target.substringBefore('?'))
    val query: Map<String, List<String>> = parseUrlEncoded(target.substringAfter('?', ""))

    private val contentType: String get() = headers["content-type"].orEmpty()

    /** Multipart parts (files and fields), empty for another body. */
    val parts: List<FormPart> by lazy {
        if (contentType.startsWith("multipart/form-data", ignoreCase = true)) Multipart.parse(contentType, body) else emptyList()
    }

    /** Form fields: url-encoded body, or the multipart parts that are not files. */
    val form: Map<String, List<String>> by lazy {
        when {
            contentType.startsWith("application/x-www-form-urlencoded", ignoreCase = true) -> parseUrlEncoded(body.decodeToString())

            parts.isNotEmpty() -> parts.filter { it.fileName == null }.groupBy({ it.name }, { it.text })

            // the old page sent forms without a content type: read it as a form all the same
            contentType.isEmpty() && body.isNotEmpty() -> parseUrlEncoded(body.decodeToString())

            else -> emptyMap()
        }
    }

    /** Files of a multipart body. */
    val files: List<FormPart> get() = parts.filter { it.fileName != null }

    /** A value from the form first, then from the query; null when absent. */
    fun param(name: String): String? = form[name]?.firstOrNull() ?: query[name]?.firstOrNull()

    fun params(name: String): List<String> = form[name].orEmpty() + query[name].orEmpty()

    fun cookie(name: String): String? = headers["cookie"]?.split(';')?.map { it.trim() }
        ?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    /** The client asked to keep the connection (HTTP/1.1 default), unless it said close. */
    var keepAlive: Boolean = true
        internal set

    companion object {
        fun parseUrlEncoded(s: String): Map<String, List<String>> {
            if (s.isEmpty()) return emptyMap()
            val out = LinkedHashMap<String, MutableList<String>>()
            for (pair in s.split('&')) {
                if (pair.isEmpty()) continue
                val k = decode(pair.substringBefore('='))
                val v = if ('=' in pair) decode(pair.substringAfter('=')) else ""
                out.getOrPut(k) { ArrayList() }.add(v)
            }
            return out
        }

        /** Percent-decoding that never throws: a broken escape stays as written. */
        fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    }
}
