package fr.lillite.partage.core.media

import fr.lillite.partage.core.replaceClosed

/**
 * LG-13: subtitles for a TV that reads only WebVTT (the Chromecast's default receiver): SRT and
 * ASS/SSA rewritten as WebVTT. ASS styles and positions are dropped, the text and times kept.
 */
object SubtitleVtt {
    fun convert(text: String, ext: String): String = when (ext.lowercase()) {
        "vtt" -> text
        "ass", "ssa" -> fromAss(text)
        else -> fromSrt(text)
    }

    /** SRT: the same cues, « , » in times becomes « . », the numbers kept as cue names. */
    fun fromSrt(text: String): String {
        val body = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val out = StringBuilder(HEADER)
        for (line in body.lines()) {
            out.append(if (SRT_TIME.containsMatchIn(line)) time(line) else text(line)).append('\n')
        }
        return out.toString()
    }

    /** ASS/SSA: one cue per « Dialogue: » line of [Events], override tags {…} removed, \N as a new line. */
    fun fromAss(text: String): String {
        val out = StringBuilder(HEADER)
        var fields = DEFAULT_FIELDS
        var inEvents = false
        for (raw in text.removePrefix("\uFEFF").lines()) {
            val line = raw.trimEnd()
            if (line.startsWith("[")) inEvents = line.equals("[Events]", ignoreCase = true)
            if (!inEvents) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                fields = line.substringAfter(':').split(',').map { it.trim().lowercase() }
            } else if (line.startsWith("Dialogue:", ignoreCase = true)) {
                cue(line.substringAfter(':'), fields)?.let { out.append(it).append("\n\n") }
            }
        }
        return out.toString()
    }

    private fun cue(values: String, fields: List<String>): String? {
        val parts = values.split(',', limit = fields.size).map { it.trim() }
        val start = parts.getOrNull(fields.indexOf("start"))?.let(::clock)
        val end = parts.getOrNull(fields.indexOf("end"))?.let(::clock)
        if (parts.size < fields.size || start == null || end == null) return null
        val t = parts[fields.indexOf("text").takeIf { it >= 0 } ?: (fields.size - 1)]
            .let { TAGS.replaceClosed(it, "}", "") }.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
            .replace("&", "&amp;").replace("<", "&lt;")
        if (t.isBlank()) return null
        return vtt(start) + " --> " + vtt(end) + "\n" + t
    }

    /** « 0:00:01,000 » and « 00:00:01,000 » both become « 00:00:01.000 », as WebVTT reads them. */
    private fun time(line: String): String = line.replace(SRT_CLOCK) { m ->
        val (h, rest, ms) = m.destructured
        h.padStart(2, '0') + rest + "." + ms.padEnd(3, '0')
    }

    /** A bare « & » or « < » ends a WebVTT cue early: written as entities; tags such as <i> kept. */
    private fun text(line: String): String = SRT_ONLY_TAGS.replaceClosed(line, ">", "").replace(BARE_AMP, "&amp;").replace(BARE_LT, "&lt;")

    private fun clock(v: String): Long? = ASS_TIME.matchEntire(v.trim())?.destructured?.let { (h, m, s, cs) ->
        ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + cs.padEnd(3, '0').take(3).toLong()
    }

    private fun vtt(ms: Long): String = "%02d:%02d:%02d.%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

    private const val HEADER = "WEBVTT\n\n"
    private val DEFAULT_FIELDS = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
    private val SRT_TIME = Regex("""\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->""")
    private val SRT_CLOCK = Regex("""(\d{1,2})(:\d{2}:\d{2})[,.](\d{1,3})""")

    /** SRT's <font …> and <br>: WebVTT has no such tags; dropped, their text kept. */
    private val SRT_ONLY_TAGS = Regex("""</?(?:font|br)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val BARE_AMP = Regex("""&(?![a-zA-Z]+;|#\d+;)""")
    private val BARE_LT = Regex("""<(?!/?(?:i|b|u|c|v|lang|ruby|rt)\b[^<>]*>)""")
    private val ASS_TIME = Regex("""(\d{1,9}):(\d{2}):(\d{2})[.:](\d{1,3})""")
    private val TAGS = Regex("""\{[^}]*\}""")
}
