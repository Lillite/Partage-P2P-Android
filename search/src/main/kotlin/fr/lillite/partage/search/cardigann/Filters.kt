package fr.lillite.partage.search.cardigann

import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Cardigann's value filters (querystring, regexp, re_replace, split, append…). Date filters keep
 * the value as it is: the search list does not show dates. Arguments may hold templates, rendered
 * by the caller first.
 */
object Filters {
    data class Filter(val name: String, val args: List<String>)

    private val regexCache = object : LinkedHashMap<String, Regex>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Regex>?) = size > 512
    }

    /** .NET patterns are close to Java's; inline flags and named groups are the same. */
    fun regex(pattern: String): Regex = synchronized(regexCache) {
        regexCache.getOrPut(pattern) {
            val p = pattern.replace("\\Z", "$").replace(Regex("\\(\\?'([A-Za-z][A-Za-z0-9]*)'"), "(?<$1>")
            // .NET names Unicode blocks \p{IsName}; Java wants \p{InName} for blocks.
            runCatching { Regex(p) }.getOrElse {
                val q = netClasses(p)
                runCatching { Regex(q) }.getOrElse { Regex(q.replace("\\p{Is", "\\p{In").replace("\\P{Is", "\\P{In")) }
            }
        }
    }

    /** In .NET a "[" inside a character class is a plain character; Java reads it as a nested class. */
    internal fun netClasses(p: String): String {
        val out = StringBuilder()
        var inClass = false
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' && i + 1 < p.length -> { out.append(c).append(p[i + 1]); i += 2; continue }
                !inClass && c == '[' -> {
                    inClass = true; out.append(c)
                    // "[]..." or "[^]...": the first "]" is a plain character
                    if (p.startsWith("^]", i + 1)) { out.append("^\\]"); i += 3; continue }
                    if (p.startsWith("]", i + 1)) { out.append("\\]"); i += 2; continue }
                }
                inClass && c == '[' -> out.append("\\[")
                inClass && c == ']' -> { inClass = false; out.append(c) }
                inClass && c == '&' && p.startsWith("&&", i) -> { out.append("&\\&"); i += 2; continue }
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    /** .NET replacement strings use $1 and ${name} like Java; a lone "$" stays a dollar. */
    fun replacement(r: String): String = r.replace(Regex("\\$(?![0-9{])"), "\\\\\\$")

    fun apply(value: String?, filters: List<Filter>, keywords: String = ""): String? {
        var v = value ?: return null
        for (f in filters) {
            val a = f.args
            v = when (f.name.lowercase()) {
                "querystring" -> query(v, a.getOrElse(0) { "" }) ?: ""
                "prepend" -> a.getOrElse(0) { "" } + v
                "append" -> v + a.getOrElse(0) { "" }
                "tolower" -> v.lowercase()
                "toupper" -> v.uppercase()
                "replace" -> v.replace(a.getOrElse(0) { "" }, a.getOrElse(1) { "" })
                "split" -> {
                    val parts = v.split(a.getOrElse(0) { "" })
                    val i = a.getOrElse(1) { "0" }.toIntOrNull() ?: 0
                    parts.getOrNull(if (i < 0) parts.size + i else i) ?: ""
                }
                "trim" -> if (a.isEmpty() || a[0].isEmpty()) v.trim() else v.trim(*a[0].toCharArray())
                "regexp" -> regex(a.getOrElse(0) { "" }).find(v)?.let { m -> m.groupValues.getOrNull(1) ?: m.value } ?: ""
                "re_replace" -> regex(a.getOrElse(0) { "" }).replace(v, replacement(a.getOrElse(1) { "" }))
                "validate" -> {
                    val allowed = a.getOrElse(0) { "" }.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                    v.split(Regex("[,\\s]+")).filter { it.lowercase() in allowed }.joinToString(", ")
                }
                "htmldecode" -> org.jsoup.parser.Parser.unescapeEntities(v, false)
                "urldecode" -> runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                "urlencode" -> URLEncoder.encode(v, "UTF-8")
                "base64decode" -> runCatching { String(java.util.Base64.getDecoder().decode(v.trim()), Charsets.UTF_8) }.getOrDefault(v)
                "base64encode" -> java.util.Base64.getEncoder().encodeToString(v.toByteArray())
                "validfilename" -> v.replace(Regex("[\\\\/:*?\"<>|]"), "")
                "diacritics" -> Normalizer.normalize(v, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
                // dates are not shown in the list; strdump/hexdump only log
                "dateparse", "timeparse", "timeago", "reltime", "fuzzytime", "strdump", "hexdump" -> v
                else -> v
            }
        }
        return v
    }

    private fun query(url: String, key: String): String? {
        val q = url.substringAfter('?', "").substringBefore('#')
        return q.split('&').firstNotNullOfOrNull { kv ->
            val k = kv.substringBefore('=')
            if (k == key) runCatching { URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8") }.getOrNull() else null
        }
    }

    /** The andmatch row filter: every keyword word in the title (shortened to [max] characters when given). */
    fun andMatch(title: String, keywords: String, max: Int?): Boolean {
        val words = norm(keywords).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val t = norm(if (max != null && max > 0 && title.length > max) title.take(max) else title)
        return words.all { t.contains(it) }
    }

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
