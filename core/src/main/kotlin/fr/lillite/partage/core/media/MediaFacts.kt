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

    fun channels(n: Int): String? = when (n) {
        -1, 0 -> null
        1 -> "mono"
        2 -> "stéréo"
        6 -> "5.1"
        8 -> "7.1"
        else -> "$n canaux"
    }

    /** One line per track: « Vidéo : H.265 (HEVC), 3840×2160, 23,976 i/s, HDR10, 18,2 Mbit/s ». */
    fun line(t: Track): String {
        val kind = when (t.type) {
            Type.VIDEO -> "Vidéo"
            Type.AUDIO -> "Audio"
            Type.TEXT -> "Sous-titres"
            Type.OTHER -> "Autre"
        }
        return "$kind : " + parts(t).joinToString(", ")
    }

    private fun parts(t: Track): List<String> {
        val parts = mutableListOf(codec(t.mime))
        if (t.width > 0 && t.height > 0) parts += "${t.width}×${t.height}"
        if (t.fps > 0) parts += "%.3f i/s".format(java.util.Locale.FRANCE, t.fps).replace(Regex(",?0+ i/s$"), " i/s")
        hdr(t)?.let { parts += it }
        channels(t.channels)?.let { parts += it }
        if (t.sampleRate > 0) parts += "%.1f kHz".format(java.util.Locale.FRANCE, t.sampleRate / 1000.0).replace(",0 kHz", " kHz")
        if (t.bitrate > 0) parts += rate(t.bitrate.toLong())
        t.language?.takeIf { it.isNotBlank() && it != "und" }?.let { parts += it }
        t.label?.takeIf { it.isNotBlank() }?.let { parts += "« $it »" }
        return parts
    }

    fun rate(bitsPerSecond: Long): String = when {
        bitsPerSecond >= 1_000_000 -> "%.1f Mbit/s".format(java.util.Locale.FRANCE, bitsPerSecond / 1e6)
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
