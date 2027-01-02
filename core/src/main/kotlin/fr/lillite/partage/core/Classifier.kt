package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.text.Normalizer

/** What a release is, read from its name (and its files when known). */
enum class ContentKind(private val labelKey: String) {
    MOVIE("kind.movie"), TV_SHOW("kind.tv_show"), MUSIC("kind.music"), AUDIOBOOK("kind.audiobook"), EBOOK("kind.ebook"), COMIC("kind.comic"),
    SOFTWARE("kind.software"), GAME("kind.game"), XXX("kind.xxx"), UNKNOWN("kind.unknown");

    /** In the user's language (CF-62). */
    val label: String get() = Texts.get(labelKey)

    /** The search category it belongs to. */
    val category: Category get() = when (this) {
        MOVIE, TV_SHOW, XXX -> Category.VIDEO
        MUSIC, AUDIOBOOK -> Category.AUDIO
        EBOOK, COMIC -> Category.DOCUMENT
        SOFTWARE, GAME -> Category.PROGRAM
        UNKNOWN -> Category.ALL
    }
}

/** Season → episodes; an empty set means the whole season. */
typealias Episodes = Map<Int, Set<Int>>

data class ReleaseInfo(
    val kind: ContentKind = ContentKind.UNKNOWN,
    /** Name without the year, episode and technical words, for grouping the same work. */
    val baseTitle: String? = null,
    val year: Int? = null,
    val episodes: Episodes = emptyMap(),
    /** Height in lines: 480, 720, 1080, 2160… */
    val resolution: Int? = null,
    /** CAM, TS, DVD, TV, WEB-DL, WEBRip, BluRay. */
    val source: String? = null,
    /** H264, x264, x265 (HEVC), AV1, XviD… */
    val codec: String? = null,
    val hdr: Boolean = false,
    /** REMUX, SCREENER, 3D… */
    val modifiers: Set<String> = emptySet(),
    /** ISO 639-1 codes ("fr", "en"…); [multi] when several audio tracks are announced. */
    val languages: Set<String> = emptySet(),
    val multi: Boolean = false,
    /** French version wording (VFF, VFQ, VOSTFR, TRUEFRENCH…), kept as written. */
    val frenchTag: String? = null,
    val subtitled: Boolean = false,
    val releaseGroup: String? = null,
    /** Matches a banned word (child abuse): never shown, never indexed. */
    val banned: Boolean = false,
) {
    /** "S01E02", "S01-S03", "S02E01-05"… */
    val episodesLabel: String? get() = if (episodes.isEmpty()) null else episodes.entries.sortedBy { it.key }.let { list ->
        val whole = list.filter { it.value.isEmpty() }.map { it.key }
        val parts = ArrayList<String>()
        ranges(whole).forEach { (a, b) -> parts += if (a == b) "S%02d".format(a) else "S%02d-S%02d".format(a, b) }
        list.filter { it.value.isNotEmpty() }.forEach { (s, eps) ->
            parts += "S%02d".format(s) + ranges(eps.sorted()).joinToString(",") { (a, b) -> if (a == b) "E%02d".format(a) else "E%02d-%02d".format(a, b) }
        }
        parts.joinToString(", ")
    }

    /** Short labels for a result line: type, episodes, quality, languages. */
    val badges: List<String> get() = buildList {
        if (kind != ContentKind.UNKNOWN) add(kind.label)
        episodesLabel?.let { add(it) }
        if (kind == ContentKind.MOVIE) year?.let { add(it.toString()) }
        resolution?.let { add(if (it >= 2160) "4K" else "${it}p") }
        source?.let { add(it) }
        codec?.let { add(it) }
        if (hdr) add("HDR")
        modifiers.forEach { add(it) }
        frenchTag?.let { add(it) } ?: run { if (multi) add("MULTI") }
        languages.filter { frenchTag == null || it != "fr" }.take(3).forEach { add(it.uppercase()) }
    }

    private companion object {
        fun ranges(sorted: List<Int>): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            for (v in sorted) {
                if (out.isNotEmpty() && out.last().second + 1 == v) out[out.size - 1] = out.last().first to v
                else out += v to v
            }
            return out
        }
    }
}

/**
 * Reads a release name the way bitmagnet's classifier does (bitmagnet, MIT licence,
 * github.com/bitmagnet-io/bitmagnet: content types from file extensions and keywords, title and
 * year, seasons and episodes, resolution, source, codec, languages), rewritten in Kotlin and
 * extended with French release wording (VFF, VFQ, VOSTFR, TRUEFRENCH, SUBFRENCH…).
 */
object Classifier {
    private val cache = object : LinkedHashMap<String, ReleaseInfo>(1024, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReleaseInfo>?) = size > 20_000
    }

    /** A file of the release: path and size. */
    data class File(val path: String, val size: Long)

    /**
     * RS-181: only whether [name] is a name of child abuse material, read as [classify] reads it,
     * without the rest of the analysis and without its cache (the Flux checks every item it takes in).
     */
    fun isBanned(name: String): Boolean =
        BANNED.containsMatchIn(Normalizer.normalize(name, Normalizer.Form.NFC).trim().replace(Regex("[._]+"), " ").replace(Regex("\\s+"), " "))

    fun classify(name: String, files: List<File>? = null): ReleaseInfo {
        if (files == null) synchronized(cache) { cache[name] }?.let { return it }
        val r = compute(name, files)
        if (files == null) synchronized(cache) { cache[name] = r }
        return r
    }

    /**
     * Whether [name] falls under the protection filter, without the rest of [classify] and without
     * its cache: cheap enough for every name of a list or a whole Flux.
     */
    fun isBanned(name: String): Boolean =
        BANNED.containsMatchIn(Normalizer.normalize(name, Normalizer.Form.NFC).trim().replace(SEPARATORS, " ").replace(SPACES, " "))

    private val SEPARATORS = Regex("[._]+")
    private val SPACES = Regex("\\s+")

    // ---- word lists (bitmagnet's, plus French and current formats) ----

    private val AUDIO = setOf("mp3", "wav", "flac", "aac", "ogg", "opus", "m4a", "m4b", "mid", "dsf", "ape", "wma", "alac")
    private val AUDIOBOOK = setOf("m4b")
    private val COMIC = setOf("cb7", "cba", "cbr", "cbt", "cbz")
    private val EBOOK = setOf("azw", "azw3", "azw4", "azw8", "chm", "doc", "docx", "djvu", "epub", "lit", "mobi", "odt", "pdf", "rtf", "fb2")
    private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "bmp", "svg", "dds", "psd", "tif", "tiff", "ico", "webp")
    private val LOSSLESS = setOf("ape", "dsf", "flac", "alac")
    private val SOFTWARE = setOf("apk", "app", "bat", "bin", "deb", "dll", "dmg", "exe", "jar", "msi", "pkg", "rpm", "sh", "appimage", "xapk")
    private val GAME_FILES = setOf("nsp", "xci", "nsz", "pkg", "vpk", "cia", "3ds", "wbfs", "rvz", "gcm", "chd")
    private val VIDEO = setOf("mp4", "mkv", "avi", "mov", "wmv", "flv", "m4v", "mpg", "mpeg", "ts", "m2ts", "vob", "webm", "divx", "ogm")

    private fun words(vararg w: String) = Regex("(?i)(?<![\\p{L}\\p{N}])(" + w.joinToString("|") + ")(?![\\p{L}\\p{N}])")

    private val BANNED = words(
        "pa?edo(fil\\w*|phil\\w*)?", "preteen", "pthc", "ptsc", "lsbar", "lsm", "underage", "hebefilia", "opva",
        "child ?porn\\w*", "child ?lover\\w*", "porno ?child\\w*", "kidd(y\\w*|ie\\w*) ?porn", "young ?video ?models",
        "childfugga", "kinderkutje", "yvm", "(#|10|11|12|13|14|15|16|17) ?y ?o", "p[ée]dopornographie",
    )
    private val XXX = words(
        "anal", "blowjobs?", "boob\\w*", "cocks?", "cum\\w*", "dicks?", "erotic\\w*", "\\w*fuck\\w*", "\\w*gloryhole\\w*", "hardcore",
        "kink\\w*", "milf\\w*", "nubile\\w*", "onlyfans", "orgasm\\w*", "orgy", "\\w*porn\\w*", "pussy", "seduc\\w*", "sex\\w*",
        "slut\\w*", "tits?", "threesome", "\\w*wank\\w*", "\\w*xxx\\w*", "jav", "brazzers", "x-art",
    )
    private val AUDIOBOOK_WORDS = words("audiobooks?", "audio ?books?", "(un)?abridged", "narrated", "livre audio", "livres audio", "h[öo]rbuch", "audiolibro")
    private val MUSIC_WORDS = words(
        "discography", "discographie", "album", "various artists", "compilation", "ep", "lp", "single", "vinyl", "flac", "mp3",
        "320 ?kbps", "\\d{3} ?kbps", "24 ?bit", "16 ?bit", "web ?flac", "cd ?rip", "ost", "soundtrack", "bande originale", "lossless", "hi-?res",
    )
    private val EBOOK_WORDS = words("e-?books?", "epub", "mobi", "azw3", "pdf", "livres?", "romans?", "magazines?", "comics?", "manga", "bd", "fb2", "djvu")
    private val GAME_WORDS = words(
        "repack", "fitgirl", "dodi", "elamigos", "codex", "plaza", "skidrow", "reloaded", "cpy", "empress", "tenoke", "rune", "flt", "razor1911",
        "gog", "steam ?rip", "ps[2345]", "psp", "ps vita", "switch", "nsw", "nsp", "xci", "xbox( ?360| one| series)?", "wii ?u?", "3ds", "nds",
        "gamecube", "dreamcast", "rom", "roms", "game", "games", "jeu", "jeux", "dlc", "update v?\\d",
    )
    private val SOFTWARE_WORDS = words(
        "x64", "x86", "win(dows)? ?(7|8|10|11|xp|server)?", "macos", "mac ?os ?x?", "linux", "portable", "setup", "installer", "pre-?activated",
        "keygen", "patch", "crack(ed)?", "multilingual", "apk", "android", "ios", "ipa", "adobe", "office", "plugin", "vst3?", "iso", "x86_64", "amd64", "arm64",
    )

    private val YEAR = Regex("(?<![\\p{L}\\p{N}])((?:18|19|20)\\d{2})(?![\\p{L}\\p{N}])")
    private val RESOLUTION = Regex("(?i)(?<![\\p{L}\\p{N}])(360p|480p|540p|576p|720p|1080[pi]|1440p|2160p|4320p|1920x1080|3840x2160|1280x720|2k|4k|8k|uhd|fhd|sd|hd)(?![\\p{L}\\p{N}])")
    private val SOURCES = linkedMapOf(
        "CAM" to words("cam(rip)?", "hdcam"),
        "TS" to words("telesync", "hdts", "ts(rip)?", "pdvd"),
        "TC" to words("telecine", "tc"),
        "WORKPRINT" to words("workprint"),
        "BluRay" to words("blu-?ray", "bdrip", "brrip", "bdremux", "bd25", "bd50", "bluray"),
        "WEB-DL" to words("web-?dl", "webdl", "amzn", "nf", "dsnp", "atvp", "hmax", "max", "pcok", "hulu"),
        "WEBRip" to words("web-?rip", "webrip", "web"),
        "TV" to words("hdtv", "pdtv", "dsr", "tvrip", "iptvrip", "satrip", "hdtvrip", "dvb"),
        "DVD" to words("dvd(rip|scr|5|9|r)?", "r5"),
    )
    private val CODECS = linkedMapOf(
        "AV1" to words("av1"),
        "x265" to words("x265", "h\\.?265", "hevc"),
        "x264" to words("x264"),
        "H264" to words("h\\.?264", "avc"),
        "XviD" to words("xvid"),
        "DivX" to words("divx"),
        "VP9" to words("vp9"),
        "MPEG2" to words("mpeg-?2"),
    )
    private val HDR = words("hdr(10)?(\\+|plus)?", "dv", "dovi", "dolby ?vision")
    private val MODIFIERS = linkedMapOf(
        "REMUX" to words("remux"), "SCREENER" to words("screener", "scr", "dvdscr"), "3D" to words("3d", "hsbs", "h-sbs", "half-sbs", "sbs", "h-ou", "ou"),
        "IMAX" to words("imax"), "EXTENDED" to words("extended", "version longue"), "DIRECTOR'S CUT" to words("director'?s ?cut"),
    )
    private val FRENCH = Regex("(?i)(?<![\\p{L}\\p{N}])(truefrench|vff|vfq|vfi|vf2|vf|vof|vostfr|vost|subfrench|french|fran[cç]ais)(?![\\p{L}\\p{N}])")
    private val MULTI = words("multi(-?\\d+)?", "dual(-?audio)?", "mult", "dl")
    private val SUBS = words("vostfr", "vost", "subfrench", "subbed", "subs?", "esub", "stfr", "sous-?titr[ée]s?")
    private val LANGUAGES = linkedMapOf(
        "en" to words("english", "eng", "en"),
        "de" to words("german", "ger", "deutsch", "deu"),
        "es" to words("spanish", "esp", "spa", "castellano", "espa[ñn]ol", "latino"),
        "it" to words("italian", "ita", "italiano"),
        "pt" to words("portuguese", "por", "portugu[eê]s", "pt-?br", "dublado"),
        "ru" to words("russian", "rus", "русский"),
        "ja" to words("japanese", "jap", "jpn", "jp"),
        "ko" to words("korean", "kor"),
        "zh" to words("chinese", "chi", "chs", "cht", "mandarin", "cantonese", "中文"),
        "nl" to words("dutch", "nld", "nl"),
        "pl" to words("polish", "pol", "pl", "lektor"),
        "tr" to words("turkish", "tur", "t[üu]rk[çc]e"),
        "ar" to words("arabic", "ara", "arab"),
        "hi" to words("hindi", "hin"),
        "sv" to words("swedish", "swe"),
        "uk" to words("ukrainian", "ukr"),
        "hu" to words("hungarian", "hun"),
        "cs" to words("czech", "cze", "cz"),
    )
    // Episodes: S01E02, S01E02E03, S01E02-E05, S01E02-05, 1x02, S01, S01-S03, Season 2, Saison 2, Complete, E05, " - 05 "
    private val SXXEYY = Regex("(?i)(?<![\\p{L}\\p{N}])s(\\d{1,2})[ ._-]?e(\\d{1,4})((?:[ ._-]?-?[ ._-]?e?\\d{1,4})*)(?![\\p{L}\\p{N}])")
    private val NXNN = Regex("(?i)(?<![\\p{L}\\p{N}])(\\d{1,2})x(\\d{2,3})(?![\\p{L}\\p{N}])")
    private val SEASONS = Regex("(?i)(?<![\\p{L}\\p{N}])s(\\d{1,2})(?:[ ._-]*(?:-|to|à|a)[ ._-]*s?(\\d{1,2}))?(?![\\p{L}\\p{N}])")
    private val SEASON_WORD = Regex("(?i)(?<![\\p{L}\\p{N}])(?:season|saison|temporada|staffel|stagione)[ ._-]*(\\d{1,2})(?:[ ._-]*(?:-|to|à|a)[ ._-]*(\\d{1,2}))?(?![\\p{L}\\p{N}])")
    private val ANIME_EP = Regex("(?<![\\p{L}\\p{N}])(?:-|ep\\.?|episode|épisode|e)[ ._]?(\\d{1,4})(?:v\\d)?(?=[ ._]*(?:\\[|\\(|$|[ ._](?:\\[|\\()))", RegexOption.IGNORE_CASE)
    private val COMPLETE = words("complete ?series", "int[ée]grale", "the complete", "s[ée]rie compl[eè]te")
    private val GROUP = Regex("-([A-Za-z0-9][A-Za-z0-9_.]{1,20})(?:\\.[a-z0-9]{2,4})?$")
    private val BRACKET_GROUP = Regex("^\\s*[\\[【]([^\\]】]{2,30})[\\]】]")

    private fun ext(path: String): String = path.substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it.length in 1..8 } ?: ""

    private fun compute(rawName: String, files: List<File>?): ReleaseInfo {
        val name = Normalizer.normalize(rawName, Normalizer.Form.NFC).trim()
        // Separators as spaces, so that "Show.Name.S01E02.720p" reads like words.
        val text = name.replace(Regex("[._]+"), " ").replace(Regex("\\s+"), " ")
        val all = if (files.isNullOrEmpty()) text else text + " " + files.take(200).joinToString(" ") { it.path.replace(Regex("[._/]+"), " ") }
        if (BANNED.containsMatchIn(all)) return ReleaseInfo(banned = true)

        // ---- what the files say (bitmagnet: sizes by extension) ----
        var kind = ContentKind.UNKNOWN
        val nameExt = ext(name)
        val byExt: Map<String, Long> = if (!files.isNullOrEmpty()) files.groupBy { ext(it.path) }.mapValues { e -> e.value.sumOf { it.size } }
        else if (nameExt.isNotEmpty()) mapOf(nameExt to 1L) else emptyMap()
        fun share(set: Set<String>): Long = byExt.entries.sumOf { (e, s) -> if (e in set) s else -s }
        val mb = 1024L * 1024
        when {
            byExt.isEmpty() -> Unit
            (share(AUDIO) > 50 * mb || nameExt in AUDIO) && (AUDIOBOOK_WORDS.containsMatchIn(all) || byExt.keys.any { it in AUDIOBOOK }) -> kind = ContentKind.AUDIOBOOK
            share(COMIC) > 0 -> kind = ContentKind.COMIC
            share(EBOOK) > 0 -> kind = ContentKind.EBOOK
            share(LOSSLESS) > 0 || (share(AUDIO) > 0 && (MUSIC_WORDS.containsMatchIn(all) || !files.isNullOrEmpty() || nameExt in AUDIO)) -> kind = ContentKind.MUSIC
            share(GAME_FILES) > 0 && byExt.keys.any { it in GAME_FILES - "pkg" } -> kind = ContentKind.GAME
            share(SOFTWARE) > 0 -> kind = if (GAME_WORDS.containsMatchIn(all)) ContentKind.GAME else ContentKind.SOFTWARE
            share(VIDEO + IMAGE) > 0 && XXX.containsMatchIn(all) -> kind = ContentKind.XXX
        }

        // ---- the name ----
        val episodes = LinkedHashMap<Int, MutableSet<Int>>()
        SXXEYY.findAll(text).forEach { m ->
            val s = m.groupValues[1].toInt()
            val first = m.groupValues[2].toInt()
            val set = episodes.getOrPut(s) { sortedSetOf() }
            val more = Regex("\\d{1,4}").findAll(m.groupValues[3]).map { it.value.toInt() }.toList()
            if (more.isNotEmpty() && m.groupValues[3].contains('-') && more.size == 1 && more[0] > first && more[0] - first < 200) (first..more[0]).forEach { set += it }
            else { set += first; more.forEach { set += it } }
        }
        if (episodes.isEmpty()) NXNN.findAll(text).forEach { m ->
            val s = m.groupValues[1].toInt(); val e = m.groupValues[2].toInt()
            if (s in 1..40 && e in 1..999 && !(m.groupValues[1].length == 1 && m.groupValues[2] == "264")) episodes.getOrPut(s) { sortedSetOf() } += e
        }
        if (episodes.isEmpty()) (SEASONS.findAll(text) + SEASON_WORD.findAll(text)).forEach { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toIntOrNull()?.takeIf { it in a..a + 40 } ?: a
            if (a in 0..99) (a..b).forEach { episodes.getOrPut(it) { sortedSetOf() } }
        }
        val anime = BRACKET_GROUP.containsMatchIn(name)
        if (episodes.isEmpty() && anime) ANIME_EP.find(text)?.let { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it in 1..2000 && YEAR.find(it.toString()) == null }?.let { episodes.getOrPut(1) { sortedSetOf() } += it }
        }

        val years = YEAR.findAll(text).map { it.groupValues[1].toInt() }.filter { it in 1890..2100 }.toList()
        // The year is usually the last one before the technical part ("2001 A Space Odyssey 1968 1080p").
        val resM = RESOLUTION.find(text)
        val techStart = listOfNotNull(resM?.range?.first, SXXEYY.find(text)?.range?.first).minOrNull() ?: text.length
        val year = YEAR.findAll(text).filter { it.range.first in 1 until techStart + 1 }.map { it.groupValues[1].toInt() }.lastOrNull { it in 1890..2100 }
            ?: years.lastOrNull()?.takeIf { YEAR.findAll(text).count() == 1 && !text.startsWith(it.toString()) }

        val resolution = resM?.groupValues?.get(1)?.lowercase()?.let { r ->
            when (r) {
                "1920x1080", "1080i", "fhd", "2k" -> 1080
                "3840x2160", "4k", "uhd" -> 2160
                "1280x720", "hd" -> 720
                "8k" -> 4320
                "sd" -> 480
                else -> r.trimEnd('p').toIntOrNull()
            }
        }
        val source = SOURCES.entries.firstOrNull { it.value.containsMatchIn(text) }?.key
            ?.takeIf { it != "TS" || resolution == null || text.contains(Regex("(?i)telesync|hdts")) } // ".ts" files are not telesyncs
        val codec = CODECS.entries.firstOrNull { it.value.containsMatchIn(text) }?.key
        val modifiers = MODIFIERS.entries.filter { it.value.containsMatchIn(text) }.map { it.key }.toSet()
        val hdr = HDR.containsMatchIn(text) && (resolution ?: 0) >= 1080
        val french = FRENCH.find(text)?.groupValues?.get(1)?.uppercase()?.let { if (it.startsWith("FRAN")) "FRENCH" else it }
        val langs = LinkedHashSet<String>()
        if (french != null) langs += "fr"
        // Two-letter codes only near the technical part, so "En" or "It" in a title do not count.
        val tech = text.substring(minOf(techStart, text.length))
        LANGUAGES.forEach { (code, re) ->
            val hit = re.findAll(text).any { m -> m.value.length > 3 || m.range.first >= techStart || tech.isEmpty() && m.value.length > 2 }
            if (hit) langs += code
        }
        val multi = MULTI.findAll(text).any { it.range.first >= techStart || it.value.length > 4 }
        val subtitled = SUBS.containsMatchIn(text)

        val videoLike = resolution != null || source != null || codec != null
        if (kind == ContentKind.UNKNOWN || kind == ContentKind.XXX) {
            val newKind = when {
                kind == ContentKind.XXX -> kind
                XXX.containsMatchIn(all) && (videoLike || share(VIDEO + IMAGE) > 0) -> ContentKind.XXX
                episodes.isNotEmpty() || COMPLETE.containsMatchIn(text) -> ContentKind.TV_SHOW
                GAME_WORDS.containsMatchIn(all) && !videoLike -> ContentKind.GAME
                AUDIOBOOK_WORDS.containsMatchIn(all) -> ContentKind.AUDIOBOOK
                MUSIC_WORDS.containsMatchIn(all) && !videoLike -> ContentKind.MUSIC
                EBOOK_WORDS.containsMatchIn(all) && !videoLike -> ContentKind.EBOOK
                SOFTWARE_WORDS.containsMatchIn(all) && !videoLike -> ContentKind.SOFTWARE
                videoLike && year != null -> ContentKind.MOVIE
                share(VIDEO) > 100 * mb && year != null -> ContentKind.MOVIE
                else -> ContentKind.UNKNOWN
            }
            kind = newKind
        }

        // Base title: what comes before the year, the episodes or the technical words.
        val cut = listOfNotNull(
            SXXEYY.find(text)?.range?.first, NXNN.find(text)?.range?.first, SEASON_WORD.find(text)?.range?.first,
            year?.let { y -> YEAR.findAll(text).firstOrNull { it.groupValues[1].toInt() == y && it.range.first > 0 }?.range?.first },
            resM?.range?.first, SOURCES.values.mapNotNull { it.find(text)?.range?.first }.minOrNull(),
        ).filter { it > 0 }.minOrNull() ?: text.length
        val base = text.substring(0, cut).replace(BRACKET_GROUP, "").replace(Regex("[\\[\\]()【】{}]"), " ")
            .replace(Regex("[\\s\\-–:]+$"), "").replace(Regex("\\s+"), " ").trim().takeIf { it.length >= 2 }

        val group = BRACKET_GROUP.find(name)?.groupValues?.get(1)?.trim()
            ?: GROUP.find(name.substringBeforeLast(" "))?.groupValues?.get(1)?.takeIf { videoLike && !it.all(Char::isDigit) }

        return ReleaseInfo(
            kind = kind, baseTitle = base, year = year,
            episodes = if (kind == ContentKind.TV_SHOW || kind == ContentKind.UNKNOWN && episodes.isNotEmpty()) episodes else emptyMap(),
            resolution = resolution, source = source, codec = codec, hdr = hdr, modifiers = modifiers,
            languages = langs, multi = multi, frenchTag = french, subtitled = subtitled, releaseGroup = group,
        )
    }
}
