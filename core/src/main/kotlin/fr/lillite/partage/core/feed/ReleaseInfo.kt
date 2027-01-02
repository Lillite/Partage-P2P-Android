package fr.lillite.partage.core.feed

/**
 * What a release name says (FX-9, FX-18): resolution, source, codec, HDR, languages, group,
 * year, season and episode, PROPER / REPACK. Read from the title the way the scene writes it
 * (« Show.S02E05.1080p.WEB-DL.DDP5.1.x265-GROUP »).
 */
data class ReleaseInfo(
    val resolution: String? = null,
    val source: String? = null,
    val codec: String? = null,
    val hdr: String? = null,
    val languages: List<String> = emptyList(),
    val group: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val proper: Boolean = false,
    val repack: Boolean = false,
) {
    /** « S02E05 », or null for a film or a whole season. */
    val episodeTag: String? get() = if (season != null && episode != null) "S%02dE%02d".format(season, episode) else null

    /** The chips shown under a title, in reading order. */
    fun tags(): List<String> = listOfNotNull(episodeTag, resolution, source, codec, hdr) + languages +
        listOfNotNull(if (proper) "PROPER" else null, if (repack) "REPACK" else null)

    companion object {
        private val RESOLUTION = listOf(
            "2160p" to Regex("(?i)\\b(2160p|4k|uhd)\\b"),
            "1080p" to Regex("(?i)\\b1080[pi]\\b"),
            "720p" to Regex("(?i)\\b720p\\b"),
            "576p" to Regex("(?i)\\b576p\\b"),
            "480p" to Regex("(?i)\\b480p\\b"),
        )
        private val SOURCE = listOf(
            "Remux" to Regex("(?i)\\bremux\\b"),
            "BluRay" to Regex("(?i)\\b(blu-?ray|bdrip|brrip|bd(?:25|50)?)\\b"),
            "WEB-DL" to Regex("(?i)\\bweb-?dl\\b"),
            "WEBRip" to Regex("(?i)\\bweb-?rip\\b"),
            "WEB" to Regex("(?i)\\bweb\\b"),
            "HDTV" to Regex("(?i)\\bhdtv\\b"),
            "DVDRip" to Regex("(?i)\\bdvd-?rip\\b"),
            "DVD" to Regex("(?i)\\bdvd(?:r|5|9)?\\b"),
            "CAM" to Regex("(?i)\\b(cam|hdcam|ts|telesync)\\b"),
        )
        private val CODEC = listOf(
            "AV1" to Regex("(?i)\\bav1\\b"),
            "x265" to Regex("(?i)\\b(x265|h[ .]?265|hevc)\\b"),
            "x264" to Regex("(?i)\\b(x264|h[ .]?264|avc)\\b"),
            "XviD" to Regex("(?i)\\b(xvid|divx)\\b"),
        )
        private val HDR = listOf(
            "Dolby Vision" to Regex("(?i)\\b(dv|dovi|dolby[ .]?vision)\\b"),
            "HDR10+" to Regex("(?i)\\bhdr10(\\+|plus)"),
            "HDR10" to Regex("(?i)\\bhdr10\\b"),
            "HDR" to Regex("(?i)\\bhdr\\b"),
        )
        private val LANGUAGES = listOf(
            "MULTi" to Regex("(?i)\\bmulti\\b"),
            "TRUEFRENCH" to Regex("(?i)\\btruefrench\\b"),
            "VFF" to Regex("(?i)\\bvff\\b"),
            "VFQ" to Regex("(?i)\\bvfq\\b"),
            "VFI" to Regex("(?i)\\bvfi\\b"),
            "FRENCH" to Regex("(?i)\\bfrench\\b"),
            "VOSTFR" to Regex("(?i)\\bvostfr\\b"),
            "ENGLISH" to Regex("(?i)\\benglish\\b"),
            "GERMAN" to Regex("(?i)\\bgerman\\b"),
            "SPANISH" to Regex("(?i)\\bspanish\\b"),
            "ITALIAN" to Regex("(?i)\\bitalian\\b"),
            "JAPANESE" to Regex("(?i)\\bjapanese\\b"),
        )
        private val EPISODE = Regex("(?i)\\bS(\\d{1,2})[ ._-]?E(\\d{1,3})\\b|\\b(\\d{1,2})x(\\d{2,3})\\b")
        private val SEASON = Regex("(?i)\\bS(\\d{1,2})\\b(?![ ._-]?E\\d)")
        private val YEAR = Regex("\\b(19[2-9]\\d|20\\d{2})\\b")
        private const val GROUP_NAME = """-([A-Za-z0-9][A-Za-z0-9_.]{1,30})(?:\.(?:mkv|mp4|avi|torrent|nzb))?\s*+"""
        private val GROUP = Regex("$GROUP_NAME$")
        private val GROUP_THEN_TAG = Regex(GROUP_NAME + """\[[^\]]*\]$""")

        /** The group ends the title, or stands right before a last « [tag] ». */
        private fun groupOf(title: String): String? {
            val t = title.trim()
            val found = if (t.endsWith(']')) GROUP_THEN_TAG.find(t, t.lastIndexOf(']', t.length - 2) + 1) else GROUP.find(t)
            return found?.groupValues?.get(1)?.removeSuffix(".")?.takeIf { g -> !g.all { it.isDigit() } }
        }

        fun parse(title: String): ReleaseInfo {
            // the scene uses dots and underscores as spaces
            val t = title.replace('_', ' ').replace(Regex("\\.(?!\\d)|(?<!\\d)\\."), " ")
            val ep = EPISODE.find(t)
            val season = ep?.let { (it.groupValues[1].ifEmpty { it.groupValues[3] }).toIntOrNull() }
                ?: SEASON.find(t)?.groupValues?.get(1)?.toIntOrNull()
            val episode = ep?.let { (it.groupValues[2].ifEmpty { it.groupValues[4] }).toIntOrNull() }
            // every HDR format named (« HDR10 DV » is both); « DV » alone is too common a word:
            // only with another HDR or 2160p clue; plain « HDR » only when nothing finer is named
            val hdrs = HDR.filter { it.second.containsMatchIn(t) }.map { it.first }
                .filter { it != "Dolby Vision" || Regex("(?i)\\b(2160p|hdr|dovi|dolby)").containsMatchIn(t) }
                .let { l -> if (l.size > 1) l - "HDR" else l }
                .let { l -> if ("HDR10+" in l) l - "HDR10" else l }
            val hdr = hdrs.joinToString(" + ").ifEmpty { null }
            return ReleaseInfo(
                resolution = RESOLUTION.firstOrNull { it.second.containsMatchIn(t) }?.first,
                source = SOURCE.firstOrNull { it.second.containsMatchIn(t) }?.first,
                codec = CODEC.firstOrNull { it.second.containsMatchIn(t) }?.first,
                hdr = hdr,
                languages = LANGUAGES.filter { it.second.containsMatchIn(t) }.map { it.first },
                group = groupOf(title),
                year = YEAR.findAll(t).map { it.value.toInt() }.lastOrNull(),
                season = season,
                episode = episode,
                proper = Regex("(?i)\\bproper\\b").containsMatchIn(t),
                repack = Regex("(?i)\\b(repack|rerip)\\b").containsMatchIn(t),
            )
        }
    }
}
