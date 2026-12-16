package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts

/**
 * Signs that a result is not what its name says (ED-22), from the results alone: an
 * executable dressed as a film, a size that cannot hold what the extension promises, one
 * file reported under names of different kinds, two AICH roots for the same file, or a
 * rating of « fake » from the people who have it.
 */
object FakeCheck {
    private val EXECUTABLE = setOf("exe", "scr", "com", "bat", "cmd", "pif", "vbs", "vbe", "js", "jse", "wsf", "lnk", "msi", "hta", "jar", "apk")
    private val MEDIA_WORDS = Regex("\\b(dvdrip|bdrip|brrip|webrip|web dl|hdtv|bluray|1080p|720p|2160p|4k|x264|x265|h264|hevc|xvid|divx|mp3|flac|320kbps|vostfr|truefrench|multi)\\b")

    /** Smallest believable size per kind of file. */
    private val MIN_SIZE = mapOf(
        Category.VIDEO to 5L * 1024 * 1024,
        Category.AUDIO to 200L * 1024,
        Category.ARCHIVE to 1024L,
    )

    fun inspect(links: List<SearchHit>): HitCheck {
        val reasons = ArrayList<String>()
        val names = links.map { it.title }.distinct()
        for (name in names) {
            val lower = name.lowercase()
            val ext = lower.substringAfterLast('.', "")
            val inner = lower.substringBeforeLast('.', "").substringAfterLast('.', "")
            if (ext in EXECUTABLE && UnifiedSearch.categoryOf("x.$inner").let { it == Category.VIDEO || it == Category.AUDIO || it == Category.DOCUMENT || it == Category.IMAGE }) {
                reasons += Texts.get("fake.doubleExt", inner, ext)
                break
            }
            if (ext in EXECUTABLE && MEDIA_WORDS.containsMatchIn(normalize(name))) {
                reasons += Texts.get("fake.programAsMedia", ext)
                break
            }
        }
        val size = links.maxOf { it.size }
        val kinds = names.mapNotNull { UnifiedSearch.categoryOf(it) }.toSet()
        for (k in kinds) {
            val min = MIN_SIZE[k] ?: continue
            if (size in 1 until min) { reasons += Texts.get("fake.tooSmall", label(k), Format.size(size)); break }
        }
        // the same eD2k file under names of different kinds: someone renamed it to lure
        if (links.any { it.id is ContentId.Ed2kHash } && kinds.size > 1 && (Category.PROGRAM in kinds || kinds.size > 2)) {
            reasons += Texts.get("fake.mixedKinds", kinds.joinToString { label(it) })
        }
        val aich = links.mapNotNull { it.meta?.aich?.uppercase() }.toSet()
        if (aich.size > 1) reasons += Texts.get("fake.twoAich")
        val rating = links.mapNotNull { it.meta?.rating?.takeIf { r -> r > 0 } }.maxOrNull()
        if (rating == 1) reasons += Texts.get("fake.ratedFake")
        return if (reasons.isEmpty()) HitCheck() else HitCheck(setOf(HitMark.SUSPECT), reasons)
    }

    private fun label(c: Category) = when (c) {
        Category.VIDEO -> Texts.get("fake.kind.video")
        Category.AUDIO -> Texts.get("fake.kind.audio")
        Category.DOCUMENT -> Texts.get("fake.kind.document")
        Category.ARCHIVE -> Texts.get("fake.kind.archive")
        Category.PROGRAM -> Texts.get("fake.kind.program")
        Category.IMAGE -> Texts.get("fake.kind.image")
        Category.ALL -> "?"
    }
}
