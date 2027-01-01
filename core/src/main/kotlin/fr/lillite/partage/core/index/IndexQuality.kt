package fr.lillite.partage.core.index

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.HitCheck
import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.i18n.Texts

/**
 * RS-60 to RS-63: what keeps the index clean. Names no torrent would carry are refused (RS-60),
 * signs of a fake are marked and ranked last, never hidden without a reason shown (RS-61), the
 * versions of one content are grouped (RS-62), and torrents without sources sink but stay (RS-63).
 */
object IndexQuality {
    /** RS-63: scrapes in a row without any source before a torrent counts as dead. */
    const val DEAD_AFTER = 3

    /** RS-60: longer names are refused (the index keeps the first 300 characters of the others). */
    const val MAX_NAME = 1_000

    /** RS-61: why a torrent looks fake, from its own files. */
    enum class Suspicion(val bit: Int) {
        /** A program inside a film or an album (the classic trap). */
        EXECUTABLE(1),

        /** An archive next to a « password » file: the content is locked behind a site. */
        PASSWORD(2),

        /** Far too small for its kind (a film under 5 MiB). */
        SIZE(4),

        /** A few bytes in all. */
        TINY(8),

        /** RS-96: a name no real torrent carries (RS-60), kept because the user imported it, cleaned. */
        UNREADABLE_NAME(16),
        ;

        companion object {
            fun of(mask: Int): List<Suspicion> = entries.filter { mask and it.bit != 0 }
            fun mask(list: Collection<Suspicion>): Int = list.fold(0) { m, s -> m or s.bit }
        }
    }

    /**
     * RS-60: a name no real torrent carries: too long, with control characters, or without any
     * letter or digit at all (« ???? », junk bytes a poisoning node sends).
     */
    fun absurdName(name: String): Boolean {
        val n = name.trim()
        return n.isEmpty() || n.length > MAX_NAME || n.any { it.isISOControl() } || n.none { it.isLetterOrDigit() }
    }

    /** RS-110: a name worth showing: at least one letter, and none of the marks of [absurdName]. */
    fun readableName(name: String): Boolean = !absurdName(name) && name.any { it.isLetter() }

    /**
     * RS-96: a name of a list the user imported, made safe to keep: composed (NFC), control and
     * invisible format characters (zero width, direction marks) out, at most 300 characters; null
     * when nothing is left to show. A name readable once cleaned shows no pastille. RS-172: the
     * joiners that Persian and the Indian scripts write between two letters (U+200C, U+200D) stay,
     * since they change how the word is written; elsewhere they go as the other invisible ones.
     */
    fun cleanName(name: String): String? {
        val n = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC)
        return n.filterIndexed { i, c ->
            !(c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt()) || (c in JOINERS && inWord(n, i - 1) && inWord(n, i + 1))
        }.trim().take(KEPT_NAME).takeIf { it.isNotEmpty() }
    }

    /**
     * RS-61: the signs of a fake this torrent shows. RS-96: a torrent known by its name only (from
     * the DHT or a list) shows those its name and size already tell; the others wait for its files.
     */
    fun suspicions(t: IndexedTorrent): List<Suspicion> {
        if (t.nameOnly) return nameSuspicions(t)
        val out = ArrayList<Suspicion>()
        val names = (t.paths.ifEmpty { listOf(t.name) }).map { it.substringAfterLast('/').lowercase() }
        // a program named after the sound it handles (« MP3 Converter ») is no disguised album; a release
        // name of a film (1080p, WEBRip, x264…) is a disguised film whatever the classifier saw in its files
        val cat = categoryOf(t)
        val name = t.name.lowercase()
        val media = cat == Category.VIDEO || cat == Category.AUDIO || VIDEO_WORDS.containsMatchIn(name) ||
            (cat != Category.PROGRAM && AUDIO_WORDS.containsMatchIn(name))
        if (media && names.any { it.substringAfterLast('.', "") in EXECUTABLE }) out += Suspicion.EXECUTABLE
        if (names.any { PASSWORD_FILE.matches(it) } && names.any { it.substringAfterLast('.', "") in ARCHIVES }) out += Suspicion.PASSWORD
        // RS-96: only a list gives one (the DHT refuses such a name)
        if (absurdName(t.name)) out += Suspicion.UNREADABLE_NAME
        when {
            t.size in 1 until TINY_BYTES -> out += Suspicion.TINY

            // The threshold of the search's own check (FakeCheck): a trailer or a short clip stays above it.
            categoryOf(t) == Category.VIDEO && t.size in 1 until MIN_VIDEO -> out += Suspicion.SIZE
        }
        return out
    }

    private fun nameSuspicions(t: IndexedTorrent): List<Suspicion> {
        val name = t.name.lowercase()
        val ext = name.substringAfterLast('.', "")
        val media = VIDEO_WORDS.containsMatchIn(name) || AUDIO_WORDS.containsMatchIn(name)
        return listOfNotNull(
            Suspicion.EXECUTABLE.takeIf { media && ext in EXECUTABLE },
            Suspicion.UNREADABLE_NAME.takeIf { absurdName(t.name) },
            Suspicion.TINY.takeIf { t.size in 1 until TINY_BYTES },
            Suspicion.SIZE.takeIf { t.size >= TINY_BYTES && t.size < MIN_VIDEO && (categoryOf(t) == Category.VIDEO || VIDEO_WORDS.containsMatchIn(name)) },
        )
    }

    /**
     * RS-62: what makes two torrents the same content: the same files with the same total size and
     * number of files (two hashes of one content: a v1 and its v2, or the same files made into a
     * torrent twice). Null for a torrent known by its name only (nothing to compare).
     */
    fun contentKey(t: IndexedTorrent): String? {
        if (t.nameOnly || t.size <= 0) return null
        val files = t.paths.map { it.substringAfter('/').lowercase() }.sorted().joinToString("\u0000")
        return "${t.size}:${t.files}:" + files.ifEmpty { t.name.lowercase() }
    }

    /**
     * RS-62: [ranked] with the versions of one content gathered under the first of them (the best
     * ranked), in the order of the ranking.
     */
    fun group(ranked: List<IndexedTorrent>): List<IndexedTorrent> {
        val heads = LinkedHashMap<String, MutableList<IndexedTorrent>>()
        val out = ArrayList<Any>() // a torrent alone, or the key of a group, in ranking order
        ranked.forEach { t ->
            val key = contentKey(t)
            if (key == null) {
                out += t
            } else {
                heads.getOrPut(key) { mutableListOf<IndexedTorrent>().also { out += key } } += t
            }
        }
        return out.map { item ->
            if (item is IndexedTorrent) item else heads.getValue(item as String).let { g -> g.first().copy(versions = g.drop(1)) }
        }
    }

    /**
     * RS-61, RS-63: where a torrent stands in a list: the healthy ones, then the dead (they sink
     * but stay), then the suspect (last, with their reasons shown).
     */
    fun band(t: IndexedTorrent): Int = when {
        suspicions(t).isNotEmpty() -> 2
        t.dead -> 1
        else -> 0
    }

    /**
     * RS-61 to RS-63, RS-69: what a search result of the index says about itself: the signs of a fake
     * (mark « Suspect » and each reason), « Dead » since when, and as plain notes the versions
     * grouped and the first and last time it was seen.
     */
    fun hitCheck(t: IndexedTorrent): HitCheck {
        val sus = suspicions(t)
        val marks = buildSet {
            if (sus.isNotEmpty()) add(HitMark.SUSPECT)
            if (t.dead) add(HitMark.DEAD)
        }
        val reasons = sus.map { s ->
            when (s) {
                Suspicion.EXECUTABLE -> Texts.get("index.suspect.executable")
                Suspicion.PASSWORD -> Texts.get("index.suspect.password")
                Suspicion.SIZE -> Texts.get("index.suspect.size", Format.size(t.size))
                Suspicion.TINY -> Texts.get("index.suspect.tiny", Format.size(t.size))
                Suspicion.UNREADABLE_NAME -> Texts.get("index.suspect.unreadableName")
            }
        }
        val notes = listOfNotNull(
            t.versions.size.takeIf { it > 0 }?.let { Texts.get("index.versions", it) },
            Texts.get("index.firstSeen", day(t.firstSeen), day(t.seen)),
        )
        return HitCheck(marks, reasons, notes, dead = t.deadSince?.takeIf { t.dead }?.let { Texts.get("index.dead", t.deadScrapes, day(it)) })
    }

    private fun day(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        .format(java.time.format.DateTimeFormatter.ofPattern(Texts.get("format.dayMonthYear"), Texts.numbers()))

    private fun categoryOf(t: IndexedTorrent): Category? = t.kind?.let { k -> ContentKind.entries.firstOrNull { it.name == k }?.category }

    private val EXECUTABLE = setOf("exe", "scr", "com", "bat", "cmd", "pif", "vbs", "vbe", "js", "jse", "wsf", "lnk", "msi", "hta", "jar")
    private val ARCHIVES = setOf("rar", "zip", "7z")
    private val PASSWORD_FILE = Regex("""(.*[^a-z])?(passwords?|passwort|mot.?de.?passe|contrase.a|pass)([^a-z].*)?\.(txt|url|html?|nfo)""")
    private val VIDEO_WORDS = Regex("""\b(dvdrip|bdrip|brrip|webrip|web.?dl|hdtv|bluray|1080p|720p|2160p|x264|x265|h264|hevc|xvid|divx|vostfr|truefrench)\b""")
    private val AUDIO_WORDS = Regex("""\b(flac|mp3)\b""")
    private const val TINY_BYTES = 4_096L
    private const val KEPT_NAME = 300

    /** RS-172: zero width non-joiner and joiner. */
    private const val JOINERS = "\u200C\u200D"
    private const val MIN_VIDEO = 5L * 1024 * 1024
}

/** RS-172: a letter or the sign written on a letter (a vowel sign, a virama) at [i] of [s]. */
private fun inWord(s: String, i: Int): Boolean =
    i in s.indices && (s[i].isLetter() || Character.getType(s[i]).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt() })
