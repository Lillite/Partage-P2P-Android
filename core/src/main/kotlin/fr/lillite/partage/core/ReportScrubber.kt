package fr.lillite.partage.core

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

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

    // Shared by the threads that clean a journal of several days (JD-32): the same value still gets
    // the same token on every line.
    private val tokens = ConcurrentHashMap<String, String>()
    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    private fun token(kind: String, value: String): String =
        tokens.computeIfAbsent(kind + "\u0000" + value.lowercase(Locale.ROOT)) {
            "$kind-" + counts.computeIfAbsent(kind) { AtomicInteger() }.incrementAndGet()
        }

    /**
     * The private values, with those met while building the report (fields marked « ! »), found in
     * one pass whatever their number (JD-31): a pattern of thousands of alternatives (one per torrent
     * or shared file) tried every value at every character, and a journal of several days took
     * minutes. A value inside or across another goes with it (« Film 2 » never leaves « suite » of
     * « Film 2 suite » visible).
     */
    private val phrases = PhraseSet()

    /**
     * DG-41: private values of one or two Latin characters (a torrent named « Up » or « 12 »). Hidden
     * in every word, they would make the report unreadable: only where they stand alone, as a name
     * does (« Up : terminé », « … · Up »), and in the whole message of an event that marks them.
     */
    private val shortNames = PhraseSet(wholeWords = true)

    init {
        privateValues.forEach(::hide)
    }

    private fun hide(value: String) {
        val v = value.trim()
        if (v.isNotEmpty()) (if (isShort(v)) shortNames else phrases).add(v)
    }

    /** What stands for a value known to be private, whatever its length (DG-41): the same everywhere in the report. */
    fun privateToken(value: String): String = token("privé", value.trim())

    /**
     * The private fields (marked « ! ») of an event, learned before it is cleaned: the thread that
     * reads a journal calls it on every line, in order, before handing lines to the cleaning
     * threads (JD-32), so a value is hidden on its own line and every line after it.
     */
    fun learn(e: Journal.Event) {
        e.fields.forEach { (k, v) -> if (k.startsWith("!")) hide(v) }
    }

    fun scrub(text: String): String {
        var s = Journal.redact(text)
        // Packet dumps (StrictMode's cleartext report): raw bytes hold peers' addresses and the
        // hashes of torrents being looked up, out of reach of every rule below (DG-6).
        // JD-31: each pattern is tried only when the text holds what it needs (same result, a
        // journal line rarely holds more than one or two of them)
        if (s.contains("0x")) s = PACKET_DUMP.replace(s) { "[paquet masqué]" }
        s = settingsLine(s)
        s = OLD_NAMES.replace(s) { m -> m.groupValues[1] + "« " + token("texte", m.groupValues[2]) + " »" }
        s = phrases.replace(s) { token("privé", it) }
        s = shortNames.replace(s, ::standsAlone) { token("privé", it) }
        s = numbers(links(s))
        if (s.indexOf('«') >= 0) s = GUILLEMETS.replace(s) { m -> if (isPublic(m.groupValues[1])) m.value else "« " + token("texte", m.groupValues[1]) + " »" }
        if (s.indexOf('"') >= 0) s = QUOTED.replace(s) { m -> if (looksLikeText(m.groupValues[1])) "\"" + token("texte", m.groupValues[1]) + "\"" else m.value }
        return s
    }

    /** The changed settings written by an earlier version, with what the user typed. */
    private fun settingsLine(s: String): String =
        if (!s.contains("Réglages")) s else SETTING_VALUE.replace(s) { m -> m.groupValues[1] + "[modifié]" }

    /** Links, addresses, e-mail addresses and personal paths. */
    private fun links(text: String): String {
        var s = text
        if (s.contains("magnet:?")) s = MAGNET.replace(s) { "magnet:?…" }
        if (s.contains("2k://") || s.contains("2K://")) s = ED2K.replace(s) { "ed2k://…" }
        if (s.contains("content://") || s.contains("file://")) s = CONTENT.replace(s) { m -> m.groupValues[1] + "://…" }
        if (s.indexOf('@') >= 0) s = EMAIL.replace(s) { token("email", it.value) }
        if (s.contains("://")) s = URL.replace(s) { m ->
            val host = m.groupValues[2]
            val hostOut = if (IPV4.matches(host) || host.startsWith("[")) host else host.lowercase(Locale.ROOT)
            m.groupValues[1] + "://" + hostOut + m.groupValues[3] + hiddenPath(m.groupValues[4])
        }
        if (s.indexOf('/') >= 0) s = PATH.replace(s) { m -> fileToken(m.value) }
        return s
    }

    /** IP addresses, hashes and eD2k client ids. */
    private fun numbers(text: String): String {
        // what IPV4 replaces, found by hand: its look-behind ran at every character of every line
        var s = NumberScan.replaceDottedNumbers(text) { v -> if (v in KEEP_IPS) v else token("IP", v) }
        // only a text that can hold an address [isIpv6] accepts (« :: », or 7 colons): the clock of
        // every journal line (12:34:56) is not one
        if (s.contains("::") || s.count { it == ':' } >= IPV6_COLONS) {
            s = IPV6.replace(s) { m -> if (isIpv6(m.value) && m.value !in KEEP_IPS) token("IP", m.value.substringBefore('%')) else m.value }
        }
        if (TextScan.hasRun(s, HASH_MIN, TextScan::isHex)) s = HEX_HASH.replace(s) { token("empreinte", it.value) }
        if (TextScan.hasRun(s, HASH_MIN, TextScan::isBase32)) s = B32_HASH.replace(s) { token("empreinte", it.value) }
        if (NumberScan.mayHoldClientId(s)) s = CLIENT_ID.replace(s) { m -> m.groupValues[1] + token("ID", m.groupValues[2]) }
        return s
    }

    /** A structured event, private fields first replaced wherever they appear. */
    fun scrub(e: Journal.Event): String {
        learn(e)
        val fields = e.fields.entries.joinToString(" ") { (k, v) ->
            if (k.startsWith("!")) "${k.removePrefix("!")}=" + privateToken(v) else "$k=${scrub(v)}"
        }
        val short = PhraseSet(e.fields.filter { (k, v) -> k.startsWith("!") && isShort(v.trim()) }.values.map { it.trim() }, wholeWords = true)
        // the long values first: « Up » inside « Up and Down » must not leave « and Down » visible
        val message = if (short.size == 0) e.message else short.replace(phrases.replace(e.message) { token("privé", it) }, ::isWholeItem) { token("privé", it) }
        val head = Journal.Event(e.session, e.seq, e.wall, e.tzMinutes, e.mono, e.level, e.tag, e.thread, message, emptyMap(), null).text()
        return scrub(head) + (if (fields.isNotEmpty()) " {$fields}" else "") + (e.stack?.let { "\n" + scrub(it) } ?: "")
    }

    private fun fileToken(path: String): String {
        val ext = EXTENSION.findAll(path.substringAfterLast('/')).lastOrNull()?.groupValues?.get(1)
        return token("fichier", path) + (ext?.let { ".$it" } ?: "")
    }

    /** An app word or a Java class name (`LeakedClosableViolation`, `IllegalStateException`): nothing personal (DG-4). */
    private fun isPublic(v: String): Boolean = v.trim().lowercase(Locale.ROOT) in publicWords || CLASS_NAME.matches(v.trim())

    companion object {
        /** From this length on, a private value is hidden wherever it appears. */
        private const val LONG_ENOUGH = 3

        /** Letters up to here are Latin (Basic Latin to Latin Extended-B). */
        private const val LAST_LATIN = 0x24F

        /** One or two characters, none of them a letter of another script: « 君の » is hidden everywhere, « Up » is not. */
        private fun isShort(v: String): Boolean = v.length < LONG_ENOUGH && v.codePoints().noneMatch { it > LAST_LATIN && Character.isLetter(it) }

        /** Not a piece of something longer that has its own rule, glued by a sign: « 12 » in an address, a clock, « IP-12 ». */
        private fun isWholeItem(text: String, span: IntRange): Boolean {
            fun glued(sign: Int, beyond: Int) = (text.getOrNull(sign) ?: ' ') in ".:-/_@%" && text.getOrNull(beyond)?.isLetterOrDigit() == true
            return !glued(span.first - 1, span.first - 2) && !glued(span.last + 1, span.last + 2)
        }

        /** Whether the span is a whole item of the line: between its ends, « · », « : », « ( », quotes or an « = ». */
        private fun standsAlone(text: String, span: IntRange): Boolean {
            var i = span.first - 1
            while (i >= 0 && text[i] == ' ') i--
            // « : » glued to what follows is a clock or a port, not the start of an item
            val opens = i < 0 || text[i] in "\n·«\"=" || (text[i] == ':' && i < span.first - 1)
            if (!opens) return false
            var j = span.last + 1
            while (j < text.length && text[j] == ' ') j++
            return j >= text.length || text[j] in "\n·»\"(" || (text[j] == ':' && (j + 1 >= text.length || text[j + 1] == ' '))
        }

        /** The rest of an address, hidden; a bracket that closes the text around it is kept (DG-41: « [OkHttp https://site/…] »). */
        private fun hiddenPath(path: String): String {
            val opener = when (path.lastOrNull()) {
                ']' -> '['
                ')' -> '('
                else -> null
            }
            val closing = if (opener != null && opener !in path) path.takeLast(1) else ""
            return (if (path.length - closing.length > 1) "/…" else path.removeSuffix(closing)) + closing
        }

        private fun looksLikeText(v: String): Boolean = v.length >= 2 && ' ' in v.trim() && !v.contains("\":") && !v.startsWith("{")

        private fun isIpv6(v: String): Boolean {
            val a = v.substringBefore('%')
            val colons = a.count { it == ':' }
            if (colons < 2) return false
            // A time (12:34:56) or a MAC address has fewer colons and no « :: ».
            if ("::" in a) return a.split(':').count { it.isNotEmpty() } >= 2
            return colons >= 7
        }

        /** The shortest hash the two hash patterns take (32 characters). */
        private const val HASH_MIN = 32

        /** The colons of a full IPv6 address, the least [isIpv6] accepts without « :: ». */
        private const val IPV6_COLONS = 7
        private val KEEP_IPS = setOf("127.0.0.1", "0.0.0.0", "255.255.255.255", "::1")
        private val SETTING_VALUE = Regex("""(\b\w[\w.]*=)(?:"(?:\\.|[^"\\\n])+(?:"|${'$'})|[\[{][^\n]*|(?<=telegramChat=)-?\d+(?:→-?\d+)?)""")

        /** Lines of earlier versions that end with a name written bare. */
        private val OLD_NAMES = Regex(
            "((?>(?:Fichier ajouté|Archive gardée tant que son torrent est dans la liste|Démarrage programmé|Haché|Mis à la corbeille|Restauré|Nom nettoyé|Extrait|Client banni|Copié dans le dossier choisi|Démarrage du suivant dans la file|" +
                "(?:Rangé|Torrent rangé) dans)(?: :)? ))([^«\\n][^\\n]*)",
        )
        private val MAGNET = Regex("magnet:\\?[^\\s\"'<>]*")
        private val ED2K = Regex("(?i)ed2k://\\|[^\\s\"'<>]*")
        private val CONTENT = Regex("(content|file)://[^\\s\"'<>]+")
        private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        private val URL = Regex("(?i)\\b(https?|udp|wss?|ftp|ftps|http)://(\\[[0-9a-fA-F:.%]+]|[^\\s/:?#\"'<>]+)(:\\d+)?([^\\s\"'<>]*)")

        // A folder or a file may hold spaces, apostrophes and brackets: the whole rest of the item goes with it.
        private val PATH = Regex(
            """(?<![\w:/.])(?:/(?:storage|sdcard|mnt|data/user|data/data|data/media|home|Users|tmp|media)/|""" +
                """/(?:Download|Movies|Music|Documents)/(?=[^\n"<>»]*\.[A-Za-z0-9]{1,5}\b))(?:(?!: | · | → | »)[^\n"<>»])*""",
        )
        private val EXTENSION = Regex("""\.([A-Za-z0-9]{1,5})(?=${'$'}|[\s'),;\]])""")
        // Four dotted numbers and more, even glued to other digits: a version « 1.2.3.4 » goes too (never an IP left).
        private val IPV4 = Regex("(?<![\\d.])\\d+(?:\\.\\d+){3,}")
        private val IPV6 = Regex("(?<![G-Zg-z_.])(?:[0-9A-Fa-f]*+:){2,}(?:IP-\\d+|[0-9A-Fa-f]*+)(?:%\\w+)?(?![G-Zg-z_])")
        // Hashes are 32, 40 or 64 hex digits; any longer run (glued to other digits) goes as a whole.
        // A library's BuildId (native crash) is kept: it names a build of the app, not a user, and is needed to symbolize.
        // So are, in stacks (DG-41), the id of R8's mapping, of a dex file and of a function of Android's libraries.
        private val HEX_HASH = Regex("(?<![0-9A-Fa-f])(?<!BuildId: )(?<!r8-map-id-)(?<!dex-id-)(?<!\\.__uniq\\.)[0-9A-Fa-f]{32,}(?![0-9A-Fa-f])")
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
    private fun clean(f: String): String = f.replace(Regex("\\$\\d+"), "")
        // DG-43: a literal « $lambda », not a group reference: that threw, and the whole report was lost
        .replace(Regex("\\\$lambda[\\w$]*"), Regex.escapeReplacement("\$lambda"))
        .replace(Regex("\\\$\\\$ExternalSynthetic\\w*"), "")

    private fun sha(s: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }
}
