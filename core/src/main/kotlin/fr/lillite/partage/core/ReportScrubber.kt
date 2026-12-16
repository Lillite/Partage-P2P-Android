package fr.lillite.partage.core

import java.util.Locale

/**
 * Cleans a bug report before it leaves the phone. On top of [Journal.redact] (passwords,
 * keys, passkeys), it replaces everything that could identify a person or what they share:
 * the private values the app knows (file and torrent names, nicknames, friends, rooms,
 * hosts of sites with an account and of personal servers), magnet and ed2k links, web
 * addresses (only the host stays), IP addresses, hashes, personal paths, e-mail addresses,
 * eD2k client ids and quoted text (messages).
 *
 * Replacements are stable within one report: the same peer is « IP-3 » on every line, so
 * the report can still be followed without revealing anything. One instance per report.
 */
class ReportScrubber(
    privateValues: Collection<String> = emptyList(),
    /**
     * Words the app itself writes between « » and that say nothing about the user (report kinds,
     * anomaly kinds): kept as they are, so the report stays readable (DG-4).
     */
    publicWords: Collection<String> = emptyList(),
) {
    private val publicWords: Set<String> = publicWords.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()

    private val tokens = HashMap<String, String>()
    private val counts = HashMap<String, Int>()

    private fun token(kind: String, value: String): String =
        tokens.getOrPut(kind + "\u0000" + value.lowercase(Locale.ROOT)) { "$kind-" + counts.merge(kind, 1, Int::plus) }

    // Longest first, so « Film 2 » does not leave « 2 » of « Film 2 suite ».
    private val dictionary: List<Regex> = privateValues.asSequence()
        .map { it.trim() }.filter { it.length >= 3 }.distinct()
        .sortedByDescending { it.length }
        .chunked(300)
        .map { chunk -> Regex(chunk.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE) }
        .toList()

    /** Adds private values met while building the report (fields marked « ! »). */
    private val extra = HashSet<String>()
    private var extraPattern: Regex? = null
    private var extraCount = -1

    /**
     * The private values met so far as one pattern, longest first, rebuilt only when one is added:
     * a journal of several days goes through one scrubber (JD-13), and a replace per value on
     * every line would cost lines × values.
     */
    private fun extraRegex(): Regex? {
        if (extraCount != extra.size) {
            extraCount = extra.size
            val values = extra.filter { it.length >= 3 }.sortedByDescending { it.length }
            extraPattern = if (values.isEmpty()) null else Regex(values.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
        }
        return extraPattern
    }

    fun scrub(text: String): String {
        var s = Journal.redact(text)
        // Packet dumps (StrictMode's cleartext report): raw bytes hold peers' addresses and the
        // hashes of torrents being looked up, out of reach of every rule below (DG-6).
        s = PACKET_DUMP.replace(s) { "[paquet masqué]" }
        for (r in dictionary) s = r.replace(s) { token("privé", it.value) }
        extraRegex()?.let { r -> s = r.replace(s) { token("privé", it.value) } }
        s = MAGNET.replace(s) { "magnet:?…" }
        s = ED2K.replace(s) { "ed2k://…" }
        s = CONTENT.replace(s) { m -> m.groupValues[1] + "://…" }
        s = EMAIL.replace(s) { token("email", it.value) }
        s = URL.replace(s) { m ->
            val host = m.groupValues[2]
            val hostOut = if (IPV4.matches(host) || host.startsWith("[")) host else host.lowercase(Locale.ROOT)
            m.groupValues[1] + "://" + hostOut + m.groupValues[3] + (if (m.groupValues[4].length > 1) "/…" else m.groupValues[4])
        }
        s = PATH.replace(s) { m -> fileToken(m.value) }
        s = IPV4.replace(s) { m -> if (m.value in KEEP_IPS) m.value else token("IP", m.value) }
        s = IPV6.replace(s) { m -> if (isIpv6(m.value) && m.value !in KEEP_IPS) token("IP", m.value.substringBefore('%')) else m.value }
        s = HEX_HASH.replace(s) { token("empreinte", it.value) }
        s = B32_HASH.replace(s) { token("empreinte", it.value) }
        s = CLIENT_ID.replace(s) { m -> m.groupValues[1] + token("ID", m.groupValues[2]) }
        s = GUILLEMETS.replace(s) { m -> if (isPublic(m.groupValues[1])) m.value else "« " + token("texte", m.groupValues[1]) + " »" }
        s = QUOTED.replace(s) { m -> if (looksLikeText(m.groupValues[1])) "\"" + token("texte", m.groupValues[1]) + "\"" else m.value }
        return s
    }

    /** A structured event, private fields first replaced wherever they appear. */
    fun scrub(e: Journal.Event): String {
        e.fields.forEach { (k, v) -> if (k.startsWith("!")) extra += v.trim() }
        val fields = e.fields.entries.joinToString(" ") { (k, v) ->
            if (k.startsWith("!")) "${k.removePrefix("!")}=" + token("privé", v) else "$k=${scrub(v)}"
        }
        val head = Journal.Event(e.session, e.seq, e.wall, e.tzMinutes, e.mono, e.level, e.tag, e.thread, e.message, emptyMap(), null).text()
        return scrub(head) + (if (fields.isNotEmpty()) " {$fields}" else "") + (e.stack?.let { "\n" + scrub(it) } ?: "")
    }

    private fun fileToken(path: String): String {
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        val ext = name.substringAfterLast('.', "").takeIf { it.length in 1..5 && it.all(Char::isLetterOrDigit) }
        return token("fichier", path) + (ext?.let { ".$it" } ?: "")
    }

    /** An app word or a Java class name (`LeakedClosableViolation`, `IllegalStateException`): nothing personal (DG-4). */
    private fun isPublic(v: String): Boolean = v.trim().lowercase(Locale.ROOT) in publicWords || CLASS_NAME.matches(v.trim())

    private fun looksLikeText(v: String): Boolean = v.length >= 2 && ' ' in v.trim() && !v.contains("\":") && !v.startsWith("{")

    private fun isIpv6(v: String): Boolean {
        val a = v.substringBefore('%')
        val colons = a.count { it == ':' }
        if (colons < 2) return false
        // A time (12:34:56) or a MAC address has fewer colons and no « :: ».
        if ("::" in a) return a.split(':').count { it.isNotEmpty() } >= 2
        return colons >= 7
    }

    companion object {
        private val KEEP_IPS = setOf("127.0.0.1", "0.0.0.0", "255.255.255.255", "::1")
        private val MAGNET = Regex("magnet:\\?[^\\s\"'<>]*")
        private val ED2K = Regex("(?i)ed2k://\\|[^\\s\"'<>]*")
        private val CONTENT = Regex("(content|file)://[^\\s\"'<>]+")
        private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        private val URL = Regex("(?i)\\b(https?|udp|wss?|ftp|ftps|http)://(\\[[0-9a-fA-F:.%]+]|[^\\s/:?#\"'<>]+)(:\\d+)?([^\\s\"'<>]*)")
        private val PATH = Regex(
            "(?<![\\w:/.])(?:/(?:storage|sdcard|mnt|data/user|data/data|data/media|home|Users|tmp|media|Download|Movies|Music|Documents)/" +
                "[^\\n\"'<>]*?\\.[A-Za-z0-9]{1,5}(?=$|[\\s\"'<>),;\\]]|\\n)|/(?:storage|sdcard|mnt|data/user|data/data|data/media|home|Users|tmp|media)/[^\\s\"'<>]*)",
        )
        // Four dotted numbers and more, even glued to other digits: a version « 1.2.3.4 » goes too (never an IP left).
        private val IPV4 = Regex("(?<![\\d.])\\d+(?:\\.\\d+){3,}")
        private val IPV6 = Regex("(?<![G-Zg-z_.])(?:[0-9A-Fa-f]*+:){2,}(?:IP-\\d+|[0-9A-Fa-f]*+)(?:%\\w+)?(?![G-Zg-z_])")
        // Hashes are 32, 40 or 64 hex digits; any longer run (glued to other digits) goes as a whole.
        // A library's BuildId (native crash) is kept: it names a build of the app, not a user, and is needed to symbolize.
        private val HEX_HASH = Regex("(?<![0-9A-Fa-f])(?<!BuildId: )[0-9A-Fa-f]{32,}(?![0-9A-Fa-f])")
        private val PACKET_LINE = "0x[0-9A-Fa-f]{8}(?: {1,3}[0-9A-Fa-f]{2}){1,16}[^\\n]*"
        private val PACKET_DUMP = Regex("$PACKET_LINE(?:\\n$PACKET_LINE)*")
        // A Java type, not a name that happens to end like one (« Trial.and.Error », « xX_KillerException »):
        // one CamelCase word, or a lower-case package path then a CamelCase type.
        private val CLASS_NAME = Regex("(?:[a-z][a-z0-9]*\\.)*[A-Z][a-z0-9]+(?:[A-Z][a-z0-9]*)*(?:Violation|Exception|Error)")
        private val B32_HASH = Regex("(?<![A-Z2-7])[A-Z2-7]{32,}(?![A-Z2-7])")
        private val CLIENT_ID = Regex("(?i)\\b((?:client\\s?)?id(?:\\s(?:haute|basse|high|low))?\\s*[=:]?\\s*)(\\d{5,10})\\b")
        private val GUILLEMETS = Regex("«\\s*([^»\\n]{1,500}?)\\s*»")
        private val QUOTED = Regex("\"([^\"\\n]{1,500})\"")
    }
}

/**
 * The signature of a crash: the same bug gives the same signature on every phone and every
 * version (no line numbers, addresses or generated names), so reports are grouped into one
 * ticket that counts the people hit.
 */
object CrashSignature {
    private val JAVA_FRAME = Regex("^\\s*at\\s+([\\w$.<>]+)\\(")
    private val NATIVE_FRAME = Regex("^\\s*#\\d+\\s+pc\\s+[0-9a-fA-F]+\\s+(\\S+)(?:\\s+\\(([^)+]+))?")
    private val EXCEPTION = Regex("^(?:Caused by: |Exception in thread \"[^\"]*\" )?([\\w$.]+(?:Exception|Error|Throwable)[\\w$]*)")

    fun of(t: Throwable): String = of(Journal.stack(t))

    /** From a Java stack trace or a native tombstone in text. */
    fun of(trace: String): String = sha(normalized(trace).joinToString("\n").ifEmpty { fallback(trace) }).take(12)

    /**
     * Nothing recognizable in the trace (DG-3): never the hash of an empty string, which put every
     * such crash in one ticket. The first lines, without numbers and addresses, still group alike crashes.
     */
    private fun fallback(trace: String): String = "?" + trace.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(8)
        .joinToString("\n") { it.replace(Regex("0x[0-9a-fA-F]+|[0-9a-fA-F]{6,}|\\d+"), "#") }

    /** « IllegalStateException · TorrentEngine.start »: a readable title for a ticket. */
    fun title(trace: String): String {
        val lines = trace.lines()
        val ex = lines.firstNotNullOfOrNull { EXCEPTION.find(it.trim())?.groupValues?.get(1) }?.substringAfterLast('.')
        val frames = frames(lines)
        val native = lines.any { NATIVE_FRAME.containsMatchIn(it) }
        val ours = frames.firstOrNull { it.startsWith("fr.lillite") } ?: frames.firstOrNull()
        val where = if (native && ex == null) nativeWhere(lines) ?: ours?.let(::javaWhere) else ours?.let(::javaWhere)
        return listOfNotNull(ex ?: if (native) "Plantage natif" else null, where).joinToString(" · ").ifEmpty { "Plantage" }
    }

    private fun javaWhere(f: String) = f.split('.').takeLast(2).joinToString(".").replace(Regex("\\$[\\w$]*"), "")

    /**
     * The native frame a title names (DG-3): a Java method of the app seen in the tombstone, else
     * the first function of the app's own libraries, JNI names unmangled
     * (`Java_org_libtorrent4j_swig_libtorrent_1jni_bdecode_1node_1dict_1size` → `bdecode_node_dict_size`).
     */
    private fun nativeWhere(lines: List<String>): String? {
        val fns = lines.mapNotNull { l -> NATIVE_FRAME.find(l)?.let { m -> m.groupValues[1] to m.groupValues[2].trim() } }
        fns.firstOrNull { (_, fn) -> fn.startsWith("fr.lillite") }?.let { return javaWhere(it.second) }
        val (_, fn) = fns.firstOrNull { (file, fn) -> fn.isNotEmpty() && (file.contains("libtorrent") || file.contains("libpartage") || file.contains("i2pd") || fn.startsWith("Java_")) }
            ?: return null
        return if (fn.startsWith("Java_")) fn.substringAfterLast("_1jni_").substringAfterLast("Java_").replace("_1", "_") else fn.substringBefore('(').take(80)
    }

    internal fun normalized(trace: String): List<String> {
        val lines = trace.lines()
        val ex = lines.mapNotNull { EXCEPTION.find(it.trim())?.groupValues?.get(1) }.lastOrNull()
        val frames = frames(lines)
        val ours = frames.filter { it.startsWith("fr.lillite") || it.contains(" fr.lillite") || it.contains("libpartage") || it.contains("libtorrent") || it.contains("i2pd") }
        return listOfNotNull(ex) + (ours.ifEmpty { frames }).take(6)
    }

    private fun frames(lines: List<String>): List<String> = lines.mapNotNull { l ->
        JAVA_FRAME.find(l)?.groupValues?.get(1)?.let(::clean)
            ?: NATIVE_FRAME.find(l)?.let { m -> nativeFrame(m.groupValues[1], m.groupValues[2].trim()) }
    }

    /**
     * A native frame as signed (DG-3). The file of a managed frame depends on how the method ran
     * that time (JIT cache, odex, vdex, interpreter), so with a function only the function counts;
     * the app's own libraries keep their bare name (`libtorrent4j.so`, never the install path).
     */
    private fun nativeFrame(file: String, fn: String): String {
        val lib = file.substringAfterLast('/').substringAfterLast('!')
        val ours = lib.contains("libtorrent") || lib.contains("libpartage") || lib.contains("i2pd")
        return when {
            fn.isEmpty() -> lib
            ours -> "$lib $fn"
            else -> clean(fn)
        }
    }

    /** Lambdas and synthetic classes change between builds: `Foo$bar$1$2` → `Foo$bar`. */
    private fun clean(f: String): String = f.replace(Regex("\\$\\d+"), "").replace(Regex("\\\$lambda[\\w$]*"), "\$lambda")
        .replace(Regex("\\\$\\\$ExternalSynthetic\\w*"), "")

    private fun sha(s: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }
}
