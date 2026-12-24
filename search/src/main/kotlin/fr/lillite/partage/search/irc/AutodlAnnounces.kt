package fr.lillite.partage.search.irc

import java.net.URLEncoder

/**
 * LF-21: reads the announce lines of one tracker as autodl-irssi's AnnounceParser does: the line
 * is cleaned (mIRC colours, invisible characters, HTML entities), matched by the line patterns (or
 * gathered over several lines, 15 s at most), then « linematched » builds the variables, the
 * torrent's address with the account's settings among them. Lines to ignore give nothing.
 * [options] are the user's values of the definition's settings (authkey, passkey…), never logged.
 */
class AutodlAnnounces(
    private val tracker: AutodlTracker,
    private val options: Map<String, String>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** One announce read: the known variables of autodl, the others, and the HTTP headers to send. */
    data class Announce(val vars: Map<String, String>, val headers: Map<String, String>, val forceSsl: Boolean = false) {
        val torrentName: String get() = vars["torrentName"].orEmpty()
        val category: String get() = vars["category"].orEmpty()

        /** The link to fetch: the https one only when the definition's « force-ssl » is set, as autodl does (MatchedRelease). */
        val torrentUrl: String get() {
            val plain = vars["torrentUrl"].orEmpty()
            val ssl = vars["torrentSslUrl"].orEmpty()
            return if ((forceSsl || plain.isEmpty()) && ssl.isNotEmpty()) ssl else plain
        }

        /** The size in bytes, from « 1.2 GB », « 700 MiB », « 1234 » (bytes); null when absent or unreadable. */
        val size: Long? get() = parseSize(vars["torrentSize"].orEmpty())
    }

    private class Pending(val at: Long, val lines: Array<String?>)

    private val pending = ArrayList<Pending>()

    @Volatile private var deadline = 0L

    /** [s] for one expression, which gives up with [TooSlow] once the line's time is spent. */
    private fun timed(s: String): CharSequence = Timed(s, deadline)

    /** A definition's expression took longer than the line's budget: the line is left. */
    class TooSlow : RuntimeException("expression de la définition trop lente sur cette ligne")

    private class Timed(private val s: String, private val until: Long) : CharSequence {
        private var reads = 0

        override val length get() = s.length

        override fun get(index: Int): Char {
            if (++reads and CHECK_EVERY == 0 && (System.nanoTime() > until || Thread.currentThread().isInterrupted)) throw TooSlow()
            return s[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = s.substring(startIndex, endIndex)

        override fun toString() = s

        private companion object {
            const val CHECK_EVERY = 0x3FF
        }
    }
    private val settings = (tracker.settings.associate { it.name to it.defaultValue }) + options

    /** The announce [line] completes, or null (not an announce, ignored, or the first lines of several). */
    @Synchronized fun onLine(line: String): Announce? {
        deadline = System.nanoTime() + REGEX_BUDGET_NS
        val clean = clean(line)
        return if (tracker.linePatterns.isNotEmpty()) single(clean) else multi(clean)
    }

    private fun single(line: String): Announce? {
        // the first pattern that matches reads the line (parseSingleLine)
        for (e in tracker.linePatterns) {
            val m = e.pattern.regex.find(timed(line)) ?: continue
            val v = Vars(line)
            v.extracted(e, m)
            return v.finish()
        }
        return null
    }

    private fun multi(line: String): Announce? {
        val now = clock()
        pending.removeAll { now - it.at > MULTI_LINE_MS }
        val n = tracker.multiLinePatterns.indexOfFirst { it.pattern.regex.containsMatchIn(timed(line)) }
        if (n < 0) return null
        val at = if (n == 0) Pending(now, arrayOfNulls(tracker.multiLinePatterns.size)).also { pending += it } else pendingFor(n) ?: return null
        at.lines[n] = line
        if (n != tracker.multiLinePatterns.lastIndex) return null
        pending.remove(at)
        val v = Vars(at.lines.firstNotNullOfOrNull { it }.orEmpty())
        tracker.multiLinePatterns.forEachIndexed { i, e ->
            val l = at.lines[i] ?: return@forEachIndexed
            if (e.vars.isNotEmpty()) e.pattern.regex.find(timed(l))?.let { v.extracted(e, it) }
        }
        return v.finish()
    }

    /** The announce waiting for line [n]: its next line is [n], or the lines between are optional (getAnnounceIndex). */
    private fun pendingFor(n: Int): Pending? = pending.firstOrNull { p ->
        val next = p.lines.indexOfLast { it != null } + 1
        (next..n).all { j -> j == n || tracker.multiLinePatterns[j].optional }
    }

    /** The variables of one announce: autodl's known ones, the settings, the temporary ones ($…). */
    private inner class Vars(line: String) {
        val known = KNOWN.associateWith { "" }.toMutableMap().apply {
            this["line"] = line
            this["site"] = tracker.siteName
        }
        val temp = HashMap<String, String>()
        val headers = LinkedHashMap<String, String>()

        fun set(name: String, value: String) {
            if (name in known) known[name] = value else temp[name] = value
        }

        fun get(name: String): String = known[name] ?: settings[name] ?: temp[name].orEmpty()

        fun extracted(e: AutodlTracker.Extract, m: MatchResult) {
            if (m.groupValues.size - 1 != e.vars.size) return
            e.vars.forEachIndexed { i, name -> set(name, m.groupValues[i + 1].trim()) }
        }

        fun extractFrom(e: AutodlTracker.Extract): Boolean {
            val m = e.pattern.regex.find(timed(get(e.srcvar.orEmpty()))) ?: return false
            extracted(e, m)
            return true
        }

        fun run(steps: List<AutodlTracker.Step>) {
            steps.forEach(::step)
        }

        private fun step(s: AutodlTracker.Step) {
            when (s) {
                is AutodlTracker.Step.Var -> {
                    val value = s.parts.joinToString("") { p -> part(p) }
                    if (s.http) headers[s.name] = value else set(s.name, value)
                }

                is AutodlTracker.Step.DoExtract -> extractFrom(s.extract)

                is AutodlTracker.Step.ExtractOne -> s.extracts.firstOrNull { extractFrom(it) }

                is AutodlTracker.Step.ExtractTags -> tags(s)

                is AutodlTracker.Step.VarReplace -> set(s.name, s.regex.replace(timed(get(s.srcvar)), Regex.escapeReplacement(s.replace)))

                is AutodlTracker.Step.SetRegex -> if (s.regex.containsMatchIn(timed(get(s.srcvar)))) set(s.varName, s.newValue)

                is AutodlTracker.Step.If -> if (s.regex.containsMatchIn(timed(get(s.srcvar)))) run(s.children)
            }
        }

        /** One piece of a built value; an encoded variable has « / » and « \ » made « _ » first, or the download could fail (onVarOrHttp). */
        private fun part(p: AutodlTracker.Part): String = when (p) {
            is AutodlTracker.Part.Text -> p.value
            is AutodlTracker.Part.Variable -> get(p.name)
            is AutodlTracker.Part.Encoded -> URLEncoder.encode(get(p.name).replace(Regex("[/\\\\]"), "_"), "UTF-8").replace("+", "%20")
            is AutodlTracker.Part.Delta -> ((get(p.idName).toLongOrNull() ?: 0) + (get(p.deltaName).toLongOrNull() ?: 0)).toString()
        }

        private fun tags(s: AutodlTracker.Step.ExtractTags) {
            get(s.srcvar).split(s.split).map { it.trim() }.filter { it.isNotEmpty() }.forEach { tag ->
                s.setVarIfs.firstOrNull { c -> if (c.value != null) c.value.equals(tag, ignoreCase = true) else c.regex?.containsMatchIn(timed(tag)) == true }
                    ?.let { c -> set(c.varName, c.newValue?.takeIf { it.isNotEmpty() } ?: tag) }
            }
        }

        fun finish(): Announce {
            known["torrentName"] = known["torrentName"].orEmpty().trim()
            run(tracker.lineMatched)
            if (known["torrentSslUrl"].isNullOrEmpty()) known["torrentSslUrl"] = known["torrentUrl"].orEmpty().replaceFirst(Regex("^https?"), "https")
            return Announce(known.toMap() + temp, headers.toMap(), forceSsl = settings["force-ssl"] == "true")
        }
    }

    /**
     * A line that is no announce and that the definition expects (its « ignore » list: rules, ads):
     * the journal leaves it out; any other unread line is worth showing (the format may have changed).
     */
    @Synchronized fun isIgnored(line: String): Boolean {
        deadline = System.nanoTime() + REGEX_BUDGET_NS
        val clean = clean(line)
        return tracker.ignore.any { it.regex.containsMatchIn(timed(clean)) == it.expected }
    }

    companion object {
        /** autodl's MultiLineParser forgets a started announce after 15 s. */
        const val MULTI_LINE_MS = 15_000L

        /** The variables autodl always knows (AnnounceParser.onNewLine); any other one is temporary. */
        private val KNOWN = listOf(
            "releaseType", "freeleech", "freeleechPercent", "origin", "releaseGroup", "category", "torrentName", "uploader",
            "torrentSize", "preTime", "torrentUrl", "torrentSslUrl", "year", "name1", "name2", "season", "episode", "resolution",
            "source", "encoder", "container", "format", "bitrate", "media", "tags", "scene", "log", "logScore", "cue",
        )

        private val MIRC = Regex("\u0003(?:\\d{1,2}(?:,\\d{1,2})?)?|[\u0002\u000F\u0016\u001D\u001F\u001E\u0011]")
        private val INVISIBLE = Regex("[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F\u200B-\u200F\u2060\uFEFF]")
        private val ENTITY = Regex("&(#\\d+|#x[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);")

        /** The line as autodl reads it: colours and invisible characters out, HTML entities decoded. */
        fun clean(line: String): String {
            val plain = INVISIBLE.replace(MIRC.replace(line, ""), "")
            return ENTITY.replace(plain) { m ->
                when (val e = m.groupValues[1]) {
                    "amp" -> "&"

                    "lt" -> "<"

                    "gt" -> ">"

                    "quot" -> "\""

                    "apos" -> "'"

                    "nbsp" -> " "

                    else -> (if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())
                        ?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
                }
            }
        }

        /** The time one line may take through all the definition's expressions, then it is dropped (no backtracking without end). */
        private const val REGEX_BUDGET_NS = 200_000_000L

        private val SIZE = Regex("""^\s*([\d.,]+)\s*([KMGTP]?)(i?)B?\s*$""", RegexOption.IGNORE_CASE)

        fun parseSize(s: String): Long? {
            val m = SIZE.find(s) ?: return null
            // « , » separates thousands, as autodl reads it (TextUtils convertStringToInteger)
            val n = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
            val unit = "KMGTP".indexOf(m.groupValues[2].uppercase()) + 1
            var bytes = n
            repeat(unit) { bytes *= KIB }
            return bytes.toLong()
        }

        private const val KIB = 1024.0
    }
}
