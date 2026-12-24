package fr.lillite.partage.core.media

/**
 * LG-8: the facts of a media file in plain words, from what the Media3 inspector reads. The app
 * maps Media3's Format to [Track]; everything shown is built here and tested on the JVM.
 */
object MediaFacts {
    enum class Type { VIDEO, AUDIO, TEXT, OTHER }

    data class Track(
        val type: Type,
        val mime: String?,
        val codecs: String? = null,
        val width: Int = -1,
        val height: Int = -1,
        val fps: Float = -1f,
        val bitrate: Int = -1,
        val channels: Int = -1,
        val sampleRate: Int = -1,
        val language: String? = null,
        val label: String? = null,
        /** Colour transfer: 6 = PQ (HDR10), 7 = HLG, as Media3's C.COLOR_TRANSFER_*. */
        val colorTransfer: Int = -1,
        val dolbyVision: Boolean = false,
    )

    data class Chapter(val startMs: Long, val title: String)

    /** The name of a codec from its MIME type, as people know it. */
    fun codec(mime: String?): String {
        val m = mime?.lowercase() ?: return "?"
        return CODECS[m] ?: m.substringAfter('/').uppercase()
    }

    private val CODECS = mapOf(
        "video/avc" to "H.264",
        "video/hevc" to "H.265 (HEVC)",
        "video/av01" to "AV1",
        "video/x-vnd.on2.vp9" to "VP9",
        "video/x-vnd.on2.vp8" to "VP8",
        "video/mp4v-es" to "MPEG-4",
        "video/mpeg2" to "MPEG-2",
        "video/dolby-vision" to "Dolby Vision",
        "audio/mp4a-latm" to "AAC",
        "audio/ac3" to "AC-3",
        "audio/eac3" to "E-AC-3",
        "audio/eac3-joc" to "E-AC-3 Atmos",
        "audio/true-hd" to "TrueHD",
        "audio/vnd.dts" to "DTS",
        "audio/vnd.dts.hd" to "DTS-HD",
        "audio/flac" to "FLAC",
        "audio/opus" to "Opus",
        "audio/vorbis" to "Vorbis",
        "audio/mpeg" to "MP3",
        "audio/alac" to "ALAC",
        "audio/raw" to "PCM",
        "application/x-subrip" to "SRT",
        "text/x-ssa" to "ASS/SSA",
        "text/vtt" to "WebVTT",
        "application/pgs" to "PGS",
        "application/vobsub" to "VobSub",
        "application/dvbsubs" to "DVB",
        "application/ttml+xml" to "TTML",
    )

    fun hdr(t: Track): String? = when {
        t.dolbyVision || t.mime == "video/dolby-vision" -> "Dolby Vision"
        t.colorTransfer == PQ -> "HDR10"
        t.colorTransfer == HLG -> "HLG"
        else -> null
    }

    const val PQ = 6
    const val HLG = 7

    /**
     * The words of the sheet in the app's language: the app fills them from its texts (French and
     * English), [FR] is the French one. [channels] is a pattern with %1$d.
     */
    data class Words(
        val video: String,
        val audio: String,
        val text: String,
        val other: String,
        val mono: String,
        val stereo: String,
        val channels: String,
        val fps: String,
        val locale: java.util.Locale,
        val quote: (String) -> String,
    ) {
        companion object {
            val FR = Words("Vidéo", "Audio", "Sous-titres", "Autre", "mono", "stéréo", "%1\$d canaux", "i/s", java.util.Locale.FRANCE, { "« $it »" })
            val EN = Words("Video", "Audio", "Subtitles", "Other", "mono", "stereo", "%1\$d channels", "fps", java.util.Locale.UK, { "“$it”" })
        }
    }

    fun channels(n: Int, w: Words = Words.FR): String? = when (n) {
        -1, 0 -> null
        1 -> w.mono
        2 -> w.stereo
        6 -> "5.1"
        8 -> "7.1"
        else -> w.channels.format(w.locale, n)
    }

    /** One line per track: « Vidéo : H.265 (HEVC), 3840×2160, 23,976 i/s, HDR10, 18,2 Mbit/s ». */
    fun line(t: Track, w: Words = Words.FR): String {
        val kind = when (t.type) {
            Type.VIDEO -> w.video
            Type.AUDIO -> w.audio
            Type.TEXT -> w.text
            Type.OTHER -> w.other
        }
        val sep = if (w.locale.language == "fr") " : " else ": "
        return kind + sep + parts(t, w).joinToString(", ")
    }

    /** The facts of a track without its kind, as a track list shows them. */
    fun facts(t: Track, w: Words = Words.FR): String = parts(t, w).joinToString(", ")

    private fun parts(t: Track, w: Words): List<String> {
        val parts = mutableListOf(codec(t.mime))
        if (t.width > 0 && t.height > 0) parts += "${t.width}×${t.height}"
        if (t.fps > 0) parts += number(t.fps.toDouble(), 3, w) + " " + w.fps
        hdr(t)?.let { parts += it }
        channels(t.channels, w)?.let { parts += it }
        if (t.sampleRate > 0) parts += number(t.sampleRate / 1000.0, 1, w) + " kHz"
        if (t.bitrate > 0) parts += rate(t.bitrate.toLong(), w)
        t.language?.takeIf { it.isNotBlank() && it != "und" }?.let { parts += it }
        t.label?.takeIf { it.isNotBlank() }?.let { parts += w.quote(it) }
        return parts
    }

    /** [v] with at most [decimals] decimals, trailing zeros dropped, in the sheet's language. */
    private fun number(v: Double, decimals: Int, w: Words): String {
        val f = java.text.NumberFormat.getNumberInstance(w.locale)
        f.maximumFractionDigits = decimals
        f.minimumFractionDigits = 0
        f.isGroupingUsed = false
        return f.format(v)
    }

    fun rate(bitsPerSecond: Long, w: Words = Words.FR): String = when {
        bitsPerSecond >= 1_000_000 -> number(Math.round(bitsPerSecond / 1e5) / 10.0, 1, w) + " Mbit/s"
        else -> "${bitsPerSecond / 1000} kbit/s"
    }

    /** The overall bit rate of a file of [bytes] lasting [durationMs], or null when unknown. */
    fun overallRate(bytes: Long, durationMs: Long): Long? = if (bytes > 0 && durationMs > 0) bytes * 8 * 1000 / durationMs else null

    /** The container from the file name. */
    fun container(name: String): String = when (val e = name.substringAfterLast('.', "").lowercase()) {
        "mkv", "mka", "mks" -> "Matroska"
        "webm" -> "WebM"
        "mp4", "m4v", "m4a", "m4b", "mov" -> "MP4"
        "ts", "m2ts", "mts" -> "MPEG-TS"
        "avi" -> "AVI"
        "ogg", "ogv", "opus" -> "Ogg"
        "" -> "?"
        else -> e.uppercase()
    }
}
