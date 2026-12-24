package fr.lillite.partage.core.media

/**
 * LG-4: the subtitle files that go with a film: same name (« Film.srt », « Film.fr.srt »,
 * « Film.forced.en.ass »), in the same folder or in a « Subs » / « Subtitles » folder next to it
 * (also « Subs/Film/2_English.srt », the layout of many releases).
 */
object SubtitleNeighbours {
    /** The kinds Media3 reads from a file (« .sub » MicroDVD/VobSub, « .smi » SAMI and any « .xml » are not). */
    val EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "ttml", "dfxp")
    private val SUB_FOLDERS = setOf("subs", "sub", "subtitles", "subtitle", "sous-titres", "st")

    /** A subtitle file found: its path relative to the film's folder, language tag, flags. */
    data class Found(val path: String, val language: String?, val forced: Boolean, val hearingImpaired: Boolean, val mime: String)

    /**
     * The subtitles for [film] (a name, no folder) among [files], paths relative to the film's
     * folder ("Film.fr.srt", "Subs/Film/3_French.srt"), in a stable order: language found first,
     * then by path.
     */
    fun find(film: String, files: List<String>): List<Found> {
        val base = film.substringBeforeLast('.').lowercase()
        val alone = files.count { isVideo(it.substringAfterLast('/')) } <= 1
        return files.mapNotNull { p -> match(base, p, alone) }
            .sortedWith(compareBy<Found>({ it.language == null }, { it.path.lowercase() }))
    }

    private fun match(base: String, path: String, aloneInFolder: Boolean): Found? {
        val ext = path.substringAfterLast('.', "").lowercase()
        if (ext !in EXTENSIONS) return null
        val parts = path.split('/')
        val name = parts.last()
        val stem = name.substringBeforeLast('.')
        val folders = parts.dropLast(1).map { it.lowercase() }
        val inSubs = folders.isNotEmpty() && folders.first() in SUB_FOLDERS
        if (folders.isNotEmpty() && !inSubs) return null
        val tail = when {
            stem.lowercase() == base -> ""

            stem.lowercase().startsWith("$base.") -> stem.substring(base.length + 1)

            // Subs/Film/2_English.srt or Subs/English.srt: belongs to the film when the folder is
            // named after it, or when the film is the only video of its folder
            inSubs && (folders.getOrNull(1) == base || (folders.size == 1 && aloneInFolder)) -> stem

            else -> return null
        }
        val words = tail.split('.', '_', '-', ' ').map { it.lowercase() }.filter { it.isNotEmpty() }
        val language = words.firstNotNullOfOrNull { languageOf(it) }
        return Found(path, language, "forced" in words || "forcé" in words, words.any { it in HI }, mimeOf(ext))
    }

    private val HI = setOf("sdh", "hi", "cc")

    private val NAMES = mapOf(
        "french" to "fr", "francais" to "fr", "français" to "fr", "vf" to "fr", "vff" to "fr", "vfq" to "fr",
        "english" to "en", "anglais" to "en", "spanish" to "es", "espanol" to "es", "español" to "es",
        "german" to "de", "deutsch" to "de", "italian" to "it", "italiano" to "it", "portuguese" to "pt",
        "brazilian" to "pt-BR", "russian" to "ru", "japanese" to "ja", "chinese" to "zh", "korean" to "ko",
        "arabic" to "ar", "dutch" to "nl", "polish" to "pl", "turkish" to "tr", "swedish" to "sv",
        "danish" to "da", "norwegian" to "no", "finnish" to "fi", "greek" to "el", "hebrew" to "he",
        "czech" to "cs", "hungarian" to "hu", "romanian" to "ro", "ukrainian" to "uk", "vietnamese" to "vi",
        "thai" to "th", "indonesian" to "id", "hindi" to "hi",
    )

    /** ISO 639-2 codes that differ from ISO 639-1 (both the bibliographic and terminology forms). */
    private val THREE = mapOf(
        "fre" to "fr", "fra" to "fr", "eng" to "en", "spa" to "es", "ger" to "de", "deu" to "de", "ita" to "it",
        "por" to "pt", "rus" to "ru", "jpn" to "ja", "chi" to "zh", "zho" to "zh", "kor" to "ko", "ara" to "ar",
        "dut" to "nl", "nld" to "nl", "pol" to "pl", "tur" to "tr", "swe" to "sv", "dan" to "da", "nor" to "no",
        "fin" to "fi", "gre" to "el", "ell" to "el", "heb" to "he", "cze" to "cs", "ces" to "cs", "hun" to "hu",
        "rum" to "ro", "ron" to "ro", "ukr" to "uk", "vie" to "vi", "tha" to "th", "ind" to "id",
    )

    private val TWO = setOf(
        "fr", "en", "es", "de", "it", "pt", "ru", "ja", "zh", "ko", "ar", "nl", "pl", "tr", "sv", "da", "no",
        "fi", "el", "he", "cs", "hu", "ro", "uk", "vi", "th", "id",
    )

    /** The language a word of a subtitle name stands for (« fr », « fre », « French », « 2_English »'s « english »). */
    fun languageOf(word: String): String? {
        val w = word.lowercase()
        return NAMES[w] ?: THREE[w] ?: w.takeIf { it in TWO } ?: Regex("^([a-z]{2})-([a-z]{2})$").find(w)?.let {
            it.groupValues[1].takeIf { l -> l in TWO }?.let { l -> "$l-${it.groupValues[2].uppercase()}" }
        }
    }

    /** The MIME type Media3 reads each kind of subtitle file with. */
    fun mimeOf(ext: String): String = when (ext.lowercase()) {
        "srt" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "vtt" -> "text/vtt"
        "ttml", "dfxp", "xml" -> "application/ttml+xml"
        "smi" -> "application/x-sami"
        else -> "application/x-subrip"
    }

    val VIDEO = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "mts", "wmv", "flv", "mpg", "mpeg", "3gp", "ogv")
    val AUDIO = setOf("mp3", "flac", "m4a", "m4b", "aac", "ogg", "opus", "wav", "wma", "alac", "ape", "mka", "ac3", "dts")

    fun isVideo(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in VIDEO

    fun isAudio(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in AUDIO

    fun isMedia(name: String): Boolean = isVideo(name) || isAudio(name)
}
