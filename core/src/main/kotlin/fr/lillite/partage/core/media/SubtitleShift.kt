package fr.lillite.partage.core.media

/**
 * LG-4: a subtitle file moved in time by [offsetMs] (positive = later), for subtitles that come
 * too early or too late. SRT (« 00:01:02,345 »), WebVTT (« 01:02.345 », « 00:01:02.345 ») and
 * ASS/SSA (« 0:01:02.34 ») are rewritten; a time pushed before 0 stays at 0.
 */
object SubtitleShift {
    private val SRT_VTT = Regex("""(?<![\d:.,])(?:(\d{1,2}):)?(\d{2}):(\d{2})([,.])(\d{3})(?!\d)""")
    private val ASS = Regex("""(?<![\d:.])(\d):(\d{2}):(\d{2})\.(\d{2})(?!\d)""")

    /**
     * LG-4: the text of a subtitle file: UTF-8 or UTF-16 by their mark, UTF-8 when it reads as
     * such, else Windows-1252 (most old French and English SRT files), never replacement marks.
     */
    fun decode(bytes: ByteArray): String {
        fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
        return when {
            starts(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)

            starts(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)

            starts(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)

            else -> runCatching {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            }.getOrElse { String(bytes, charset("windows-1252")) }
        }
    }

    fun shift(text: String, ext: String, offsetMs: Long): String {
        if (offsetMs == 0L) return text
        return when (ext.lowercase()) {
            "ass", "ssa" -> text.lineSequence().joinToString("\n") { line ->
                if (!line.startsWith("Dialogue:", ignoreCase = true)) line else dialogue(line, offsetMs)
            }

            else -> text.lineSequence().joinToString("\n") { line ->
                if ("-->" !in line) line else SRT_VTT.replace(line) { m ->
                    val (h, mi, s, sep, ms) = m.destructured
                    srt(clock(h.ifEmpty { "0" }.toLong(), mi.toLong(), s.toLong(), ms.toLong()) + offsetMs, sep, h.isNotEmpty())
                }
            }
        }
    }

    /** Only the Start and End fields (2nd and 3rd) of a Dialogue line move, never its text. */
    private fun dialogue(line: String, offsetMs: Long): String {
        val f = line.split(',', limit = 4)
        if (f.size < 4) return line
        fun moved(v: String) = ASS.matchEntire(v.trim())?.destructured?.let { (h, mi, s, cs) ->
            ass(clock(h.toLong(), mi.toLong(), s.toLong(), cs.toLong() * 10) + offsetMs)
        } ?: v
        return listOf(f[0], moved(f[1]), moved(f[2]), f[3]).joinToString(",")
    }

    private fun clock(h: Long, m: Long, s: Long, ms: Long) = ((h * 60 + m) * 60 + s) * 1000 + ms

    private fun srt(t: Long, sep: String, hours: Boolean): String {
        val v = t.coerceAtLeast(0)
        val core = "%02d:%02d%s%03d".format(v / 60_000 % 60, v / 1000 % 60, sep, v % 1000)
        return if (hours || v >= 3_600_000) "%02d:".format(v / 3_600_000) + core else core
    }

    private fun ass(t: Long): String {
        val v = t.coerceAtLeast(0)
        return "%d:%02d:%02d.%02d".format(v / 3_600_000, v / 60_000 % 60, v / 1000 % 60, v % 1000 / 10)
    }
}
