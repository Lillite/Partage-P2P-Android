package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.Danger
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.CRC32

/*
 * Lot 3a of the BitTorrent tab: organising downloads (LC-1 to LC-21). Pure decisions, so that the
 * engine and the app only wire them; every piece is tested on its own.
 */

/** LC-4: files left out at the add by name patterns (« *.exe », « sample* », a path such as « Extras/ »). */
object ExcludePatterns {
    /** Patterns proposed in the settings; the list itself is empty by default. */
    val SUGGESTED = listOf("*.exe", "*.lnk", "*.url", "*.scr", "*.bat", "*sample*", "*.txt", "*.nfo", "*.jpg")

    fun regexOf(glob: String): Regex? {
        val g = glob.trim()
        if (g.isEmpty()) return null
        val sb = StringBuilder("^")
        for (c in g) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> sb.append(Regex.escape(c.toString()))
            }
        }
        return Regex(sb.append('$').toString(), RegexOption.IGNORE_CASE)
    }

    /**
     * « Extras/ » (ending with a slash) is a folder at any depth; another pattern with a slash
     * looks at the whole path, and one without at the file name only.
     */
    fun matches(path: String, patterns: List<String>): Boolean = patterns.any { p ->
        val t = p.trim()
        if (t.endsWith('/') && t.count { it == '/' } == 1) {
            val r = regexOf(t.dropLast(1)) ?: return@any false
            return@any path.split('/').dropLast(1).any { r.matches(it) }
        }
        val r = regexOf(t) ?: return@any false
        if ('/' in t) r.matches(path) else r.matches(path.substringAfterLast('/'))
    }

    /** Priorities after the patterns: matched files are not downloaded, the others keep theirs. */
    fun apply(paths: List<String>, current: List<FilePriority>, patterns: List<String>): List<FilePriority> =
        if (patterns.none { it.isNotBlank() }) current
        else current.mapIndexed { i, p -> if (paths.getOrNull(i)?.let { matches(it, patterns) } == true) FilePriority.SKIP else p }
}

/** LC-12: what makes a torrent look like a fake or a trap, read from its file list only. */
object FakeCheck {
    data class Warning(val danger: Boolean, val text: String)

    private val VIDEO_WORDS = Regex("""(?i)\b(1080p|2160p|720p|4k|uhd|bluray|blu-ray|bdrip|brrip|web-?dl|webrip|hdtv|x264|x265|hevc|remux|dvdrip)\b""")
    private val VIDEO_EXT = setOf("mkv", "mp4", "avi", "m4v", "mov", "wmv", "ts", "m2ts", "webm")

    @Suppress("CyclomaticComplexMethod", "ComplexCondition") // one test per kind of fake, each independent
    fun check(name: String, files: List<Pair<String, Long>>): List<Warning> {
        val out = ArrayList<Warning>()
        val total = files.sumOf { it.second }
        val looksVideo = VIDEO_WORDS.containsMatchIn(name) || files.any { it.first.substringAfterLast('.', "").lowercase() in VIDEO_EXT }
        for ((path, _) in files) {
            val v = Danger.check(path.substringAfterLast('/'))
            if (v.level == Danger.Level.DANGER) out += Warning(true, "${path.substringAfterLast('/')} : ${v.reason}")
            else if (v.level == Danger.Level.CAUTION && looksVideo) out += Warning(true, Texts.get("bt.btOrganize.programmeTorrentVideo", path.substringAfterLast('/')))
        }
        val names = files.map { it.first.substringAfterLast('/').lowercase() }
        if (looksVideo && names.any { it.contains("password") || it.contains("mot de passe") || it.contains("passwd") }) {
            out += Warning(true, Texts.get("bt.btOrganize.fichierParleMot"))
        }
        if (looksVideo && files.none { it.first.substringAfterLast('.', "").lowercase() in VIDEO_EXT } &&
            files.any { it.first.substringAfterLast('.', "").lowercase() in setOf("zip", "rar", "7z") }
        ) {
            out += Warning(false, Texts.get("bt.btOrganize.nomAnnonceVideo"))
        }
        // a film in HD under 100 MB, or « 4K » under 500 MB, cannot be what it says
        val tiny = when {
            Regex("(?i)\\b(2160p|4k|uhd)\\b").containsMatchIn(name) -> total in 1 until 500L * 1024 * 1024
            Regex("(?i)\\b(1080p|720p|bluray|remux)\\b").containsMatchIn(name) -> total in 1 until 100L * 1024 * 1024
            else -> false
        }
        if (tiny) out += Warning(false, Texts.get("bt.btOrganize.tailleTropPetite", total / 1024 / 1024))
        return out.distinct()
    }
}

/** LC-16: « .sfv » (name and CRC32) and « .md5 » (hash and name) checks of finished files. */
object ChecksumFiles {
    data class Expected(val name: String, val kind: Kind, val value: String)
    enum class Kind { CRC32, MD5 }
    data class Outcome(val name: String, val ok: Boolean?, val detail: String)

    fun parseSfv(text: String): List<Expected> = text.lines().mapNotNull { l ->
        val line = l.trim()
        if (line.isEmpty() || line.startsWith(";")) return@mapNotNull null
        val m = Regex("""^(.+?)\s+([0-9A-Fa-f]{8})$""").find(line) ?: return@mapNotNull null
        Expected(m.groupValues[1].trim(), Kind.CRC32, m.groupValues[2].lowercase())
    }

    fun parseMd5(text: String): List<Expected> = text.lines().mapNotNull { l ->
        val m = Regex("""^([0-9A-Fa-f]{32})\s+\*?(.+)$""").find(l.trim()) ?: return@mapNotNull null
        Expected(m.groupValues[2].trim(), Kind.MD5, m.groupValues[1].lowercase())
    }

    /** Checks [expected] against files of [dir]; a missing file says so rather than failing. */
    fun verify(dir: File, expected: List<Expected>, cancelled: () -> Boolean = { false }): List<Outcome> = expected.map { e ->
        val f = File(dir, e.name.replace('\\', '/'))
        if (!f.isFile) return@map Outcome(e.name, null, "absent")
        val got = when (e.kind) {
            Kind.CRC32 -> crc32(f, cancelled)
            Kind.MD5 -> md5(f, cancelled)
        }
        Outcome(e.name, got == e.value, if (got == e.value) "conforme" else Texts.get("bt.btOrganize.differentLieu", got, e.value))
    }

    fun crc32(f: File, cancelled: () -> Boolean = { false }): String {
        val c = CRC32()
        read(f, cancelled) { b, n -> c.update(b, 0, n) }
        return "%08x".format(c.value)
    }

    fun md5(f: File, cancelled: () -> Boolean = { false }): String {
        val d = MessageDigest.getInstance("MD5")
        read(f, cancelled) { b, n -> d.update(b, 0, n) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private inline fun read(f: File, cancelled: () -> Boolean, use: (ByteArray, Int) -> Unit) {
        f.inputStream().buffered(1 shl 16).use { s ->
            val b = ByteArray(1 shl 16)
            while (!cancelled()) {
                val n = s.read(b)
                if (n < 0) break
                use(b, n)
            }
        }
    }

    /** A .nfo is written in the DOS code page 437 (its drawings); UTF-8 when it is valid UTF-8. */
    fun nfoText(bytes: ByteArray): String {
        val utf = runCatching {
            java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrNull()
        return utf ?: runCatching { String(bytes, charset("IBM437")) }.getOrDefault(String(bytes, Charsets.ISO_8859_1))
    }
}

/** LC-17: the table of contents of a zip still downloading, from its last bytes only. */
object PartialZip {
    data class Entry(val name: String, val size: Long, val packed: Long)

    /**
     * Reads the end of central directory and the central directory from [tail] (the last
     * bytes of a zip of [fileSize] bytes). Null when the directory is not entirely in [tail].
     */
    @Suppress("ReturnCount") // each malformed part of the zip ends the reading
    fun list(tail: ByteArray, fileSize: Long): List<Entry>? {
        val eocd = (tail.size - 22 downTo maxOf(0, tail.size - 22 - 65_535)).firstOrNull { i ->
            i >= 0 && le32(tail, i) == 0x06054b50L
        } ?: return null
        val count = le16(tail, eocd + 10)
        val dirSize = le32(tail, eocd + 12)
        val dirOffset = le32(tail, eocd + 16)
        val tailStart = fileSize - tail.size
        var p = (dirOffset - tailStart).toInt()
        if (p < 0 || dirOffset + dirSize > fileSize) return null
        val out = ArrayList<Entry>(count)
        repeat(count) {
            if (p + 46 > tail.size || le32(tail, p) != 0x02014b50L) return null
            val packed = le32(tail, p + 20)
            val size = le32(tail, p + 24)
            val nameLen = le16(tail, p + 28)
            val extraLen = le16(tail, p + 30)
            val commentLen = le16(tail, p + 32)
            if (p + 46 + nameLen > tail.size) return null
            val name = String(tail, p + 46, nameLen, Charsets.UTF_8)
            out += Entry(name, size, packed)
            p += 46 + nameLen + extraLen + commentLen
        }
        return out
    }

    /** Reads the last [bytes] of [f] (a file being downloaded: only its end must be there). */
    fun tailOf(f: File, bytes: Int = 256 * 1024): ByteArray = RandomAccessFile(f, "r").use { r ->
        val n = minOf(bytes.toLong(), r.length()).toInt()
        val b = ByteArray(n)
        r.seek(r.length() - n)
        r.readFully(b)
        b
    }

    private fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, i: Int): Long =
        (le16(b, i).toLong()) or (le16(b, i + 2).toLong() shl 16)
}

/** LC-14: the « xs= » (exact source, a .torrent address) and « as= » (web seed) of a magnet. */
object MagnetSources {
    data class Sources(val exact: List<String>, val acceptable: List<String>)

    fun of(magnet: String): Sources {
        val params = magnet.substringAfter('?', "").split('&').mapNotNull { p ->
            val k = p.substringBefore('=').lowercase()
            val v = runCatching { java.net.URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: return@mapNotNull null
            k.substringBefore('.') to v
        }
        fun web(v: String) = v.startsWith("https://", true) || v.startsWith("http://", true)
        return Sources(
            exact = params.filter { it.first == "xs" && it.second.startsWith("https://", true) }.map { it.second }.distinct(),
            acceptable = params.filter { it.first == "as" && web(it.second) }.map { it.second }.distinct(),
        )
    }

    /** A private torrent fetches its .torrent only from its own tracker's host (LC-22). */
    fun allowed(url: String, isPrivate: Boolean, trackerHosts: Collection<String>): Boolean =
        url.startsWith("https://", true) && (!isPrivate || NetBadge.host(url) in trackerHosts.map { NetBadge.host(it) })
}

/** LC-19: files one after the other: priorities from the highest down, in the order chosen. */
object FileOrder {
    /** [order] lists file indices first to last; files left out keep their priority. */
    fun priorities(current: List<FilePriority>, order: List<Int>): List<FilePriority> {
        val steps = listOf(FilePriority.MAX, FilePriority.HIGH, FilePriority.NORMAL, FilePriority.LOW)
        val out = current.toMutableList()
        var k = 0
        for (i in order) {
            if (i !in out.indices || out[i] == FilePriority.SKIP) continue
            out[i] = steps[minOf(k, steps.size - 1)]
            k++
        }
        return out
    }

    /** LC-19: libtorrent levels 7 down to 1, one per file in [order]; files left out or skipped (0) keep theirs. */
    fun levels(current: List<Int>, order: List<Int>): List<Int> {
        val out = current.toMutableList()
        var level = 7
        for (i in order) {
            if (i !in out.indices || out[i] == 0) continue
            out[i] = level
            if (level > 1) level--
        }
        return out
    }
}

/** LC-11: when a newly added torrent stops by itself. */
enum class StopCondition(private val labelKey: String) {
    NONE("bt.btOrganize.aucune"),
    METADATA("bt.btOrganize.metadonneesRecues"),
    CHECKED("bt.btOrganize.fichiersVerifies"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** LC-8, LC-20: what happens at the end of a download, or at a sharing limit. */
enum class EndAction(private val labelKey: String) {
    NOTHING("bt.endAction.nothing.label"),
    PAUSE("bt.endAction.pause.label"),
    REMOVE("bt.btOrganize.retirerFichiersGardes"),
    REMOVE_FILES("bt.btOrganize.retirerFichiers"),
    SUPER_SEED("bt.endAction.superSeed.label"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** LC-20: a sharing limit reached: ratio, sharing time or time without uploading. */
object ShareLimits {
    data class Limits(val ratio: Float? = null, val seedMinutes: Int? = null, val inactiveMinutes: Int? = null)

    fun reached(l: Limits, ratio: Float, seedingSeconds: Long, secondsSinceUpload: Long): String? = when {
        l.ratio != null && l.ratio > 0f && ratio >= l.ratio -> "ratio de ${l.ratio} atteint"
        l.seedMinutes != null && l.seedMinutes > 0 && seedingSeconds >= l.seedMinutes * 60L -> Texts.get("bt.btOrganize.dureePartageAtteinte")
        l.inactiveMinutes != null && l.inactiveMinutes > 0 && secondsSinceUpload >= l.inactiveMinutes * 60L -> Texts.get("bt.btOrganize.aucunEnvoiDepuis", l.inactiveMinutes)
        else -> null
    }
}

/** LC-10: whether « everything is done » for the app. */
object AllDone {
    enum class Mode(private val labelKey: String) {
        NOTHING("bt.mode.nothing.label"),
        PAUSE_ALL("bt.btOrganize.toutMettrePause"),
        QUIT("bt.mode.quit.label"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    /** Done when nothing downloads (and, if [includeSeeding], nothing shares); never on an empty list. */
    fun done(states: List<fr.lillite.partage.core.TransferState>, includeSeeding: Boolean): Boolean {
        if (states.isEmpty()) return false
        val busy = setOf(
            fr.lillite.partage.core.TransferState.DOWNLOADING, fr.lillite.partage.core.TransferState.METADATA,
            fr.lillite.partage.core.TransferState.CHECKING, fr.lillite.partage.core.TransferState.QUEUED,
            fr.lillite.partage.core.TransferState.STALLED,
        )
        return states.none { it in busy || (includeSeeding && it == fr.lillite.partage.core.TransferState.SEEDING) }
    }
}

/** LC-9: rules applied at the add, by tracker, tag, category or name. */
@kotlinx.serialization.Serializable
data class BtRule(
    /** Name shown in the list of rules. */
    val name: String,
    /** Condition: a tracker of the torrent has this text in its host name (empty = any). */
    val trackerContains: String = "",
    /** Condition: the torrent's name has this text (empty = any). */
    val nameContains: String = "",
    /** Condition: the torrent has this tag (empty = any). */
    val tag: String = "",
    /** Condition: the torrent is in this category (empty = any). */
    val category: String = "",
    /** Action: puts the torrent in this category. */
    val setCategory: String = "",
    /** Action: adds these tags. */
    val addTags: Set<String> = emptySet(),
    /** Action: downloads into this folder. */
    val folder: String = "",
    /** Action: download limit of the torrent in Kio/s (0 = none of its own). */
    val downloadLimitKib: Int = 0,
    /** Action: upload limit of the torrent in Kio/s (0 = none of its own). */
    val uploadLimitKib: Int = 0,
    /** Action: what happens once complete (null = the general setting). */
    val endAction: EndAction? = null,
    /** The rule is applied. */
    val enabled: Boolean = true,
) {
    fun matches(trackers: List<String>, torrentName: String, tags: Set<String>, cat: String): Boolean {
        if (!enabled) return false
        val conds = listOf(
            trackerContains.isBlank() || trackers.any { NetBadge.host(it).contains(trackerContains.trim(), true) },
            nameContains.isBlank() || torrentName.contains(nameContains.trim(), true),
            tag.isBlank() || tags.any { it.equals(tag.trim(), true) },
            category.isBlank() || cat.equals(category.trim(), true),
        )
        val any = listOf(trackerContains, nameContains, tag, category).any { it.isNotBlank() }
        return any && conds.all { it }
    }

    companion object {
        /** Every matching rule, in order; a later one wins for a value both set. Never adds a source. */
        fun apply(rules: List<BtRule>, opts: AddOptions, trackers: List<String>, torrentName: String): Pair<AddOptions, EndAction?> {
            var o = opts
            var end: EndAction? = null
            for (r in rules) {
                if (!r.matches(trackers, torrentName, o.tags, o.category)) continue
                if (r.setCategory.isNotBlank()) o = o.copy(category = r.setCategory.trim())
                if (r.addTags.isNotEmpty()) o = o.copy(tags = o.tags + r.addTags)
                // a folder chosen on the add window wins over the rules
                if (r.folder.isNotBlank() && opts.savePath == null) o = o.copy(savePath = r.folder)
                if (r.downloadLimitKib > 0) o = o.copy(downloadLimit = r.downloadLimitKib.coerceAtMost(Int.MAX_VALUE / 1024) * 1024)
                if (r.uploadLimitKib > 0) o = o.copy(uploadLimit = r.uploadLimitKib.coerceAtMost(Int.MAX_VALUE / 1024) * 1024)
                r.endAction?.let { end = it; o = o.copy(endAction = it) }
            }
            return o to end
        }
    }
}

/** LC-1: a file of a watched folder is taken once its size stopped moving between two looks. */
object WatchFolder {
    fun isCandidate(name: String): Boolean = name.endsWith(".torrent", true) || name.endsWith(".magnet", true)

    /** Files that kept the same size and date since [before]: ready to be added. */
    fun stable(before: Map<String, Pair<Long, Long>>, now: Map<String, Pair<Long, Long>>): List<String> =
        now.filter { (k, v) -> isCandidate(k) && v.first > 0 && before[k] == v }.keys.sorted()

    /** The links of a « .magnet » file: one per line, comments with #. */
    fun magnets(text: String): List<String> =
        text.lines().map { it.trim() }.filter { it.startsWith("magnet:?", true) }
}

/** LC-3: a category's folder; « Films/4K » is a sub-folder of « Films » when it has none of its own. */
object CategoryFolders {
    fun folderFor(category: String, folders: Map<String, String>): String? {
        val c = category.trim().trim('/')
        if (c.isEmpty()) return null
        folders[c]?.takeIf { it.isNotBlank() }?.let { return it }
        val parent = c.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) folderFor(parent, folders)?.let { return it.trimEnd('/') + "/" + c.substringAfterLast('/') }
        return null
    }
}

/** LC-5: the suffix of files still downloading. */
object PartSuffix {
    const val SUFFIX = ".!pp"

    fun add(path: String): String = if (path.endsWith(SUFFIX)) path else path + SUFFIX

    fun remove(path: String): String = path.removeSuffix(SUFFIX)
}
