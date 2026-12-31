package fr.lillite.partage.wishes

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.search.ReleaseCriteria
import fr.lillite.partage.core.search.Series
import fr.lillite.partage.core.search.Wishlist
import kotlinx.serialization.Serializable

/** What a wish or a followed series accepts (CF-43): kinds, quality, language, size, sources, networks. */
@Serializable
data class WishCriteria(
    val kinds: Set<String> = emptySet(),
    val minRes: Int = 0,
    val lang: String = "",
    val minSizeMb: Int = 0,
    val maxSizeMb: Int = 0,
    val minSources: Int = 1,
    val emule: Boolean = true,
    val bittorrent: Boolean = true,
    /** OE-61: the wish taken as an exact search ([fr.lillite.partage.core.ExactSearch.code]), "" when not exact. */
    val exact: String = "",
) {
    fun release() = ReleaseCriteria(kinds.mapNotNull { k -> ContentKind.entries.firstOrNull { it.name == k } }.toSet(), minRes, lang)

    fun core(season: Int? = null, episode: Int? = null) = Wishlist.Criteria(
        release = release(),
        minSize = minSizeMb.takeIf { it > 0 }?.let { it * 1_048_576L },
        maxSize = maxSizeMb.takeIf { it > 0 }?.let { it * 1_048_576L },
        minSources = minSources.coerceAtLeast(1),
        season = season, episode = episode,
        exact = fr.lillite.partage.core.ExactSearch.of(exact),
    )

    /** One line for the list: « 1080p+, Français, 2 sources min ». */
    fun summary(): String = (parts() + listOfNotNull("recherche exacte".takeIf { exact.isNotEmpty() })).joinToString(", ")
        .ifEmpty { "Tous les résultats qui contiennent ces mots" }

    private fun parts(): List<String> = buildList {
        release().kinds.forEach { add(it.label) }
        if (minRes > 0) add(if (minRes >= 2160) "4K" else "${minRes}p+")
        when (lang) { "" -> Unit; "fr" -> add("Français"); "multi" -> add("MULTI"); "vostfr" -> add("VOSTFR"); else -> add(lang) }
        if (minSizeMb > 0) add("≥ $minSizeMb Mo")
        if (maxSizeMb > 0) add("≤ $maxSizeMb Mo")
        if (minSources > 1) add("$minSources sources min")
        if (!emule) add("sans eMule")
        if (!bittorrent) add("sans BitTorrent")
    }
}

/** A title not found yet (CF-43). Done once downloaded: kept in the list with what was taken. */
@Serializable
data class Wish(
    val id: Long,
    val text: String,
    val category: String = Category.ALL.name,
    val criteria: WishCriteria = WishCriteria(),
    val enabled: Boolean = true,
    val lastCheck: Long = 0,
    val gotTitle: String? = null,
    val gotAt: Long = 0,
) {
    val done get() = gotTitle != null
}

/** A followed series (CF-44): TVmaze's calendar, and the episodes already taken. */
@Serializable
data class FollowedShow(
    val tvmaze: Int,
    val name: String,
    /** Episodes aired before this time are not fetched (unless [pastToo]). */
    val since: Long,
    val pastToo: Boolean = false,
    val criteria: WishCriteria = WishCriteria(kinds = setOf(ContentKind.TV_SHOW.name)),
    val enabled: Boolean = true,
    val got: Set<String> = emptySet(),
    /** When each episode was last searched (« S01E05 » → time), to take turns among those not found yet. */
    val tried: Map<String, Long> = emptyMap(),
    val lastCalendar: Long = 0,
    val episodes: List<Ep> = emptyList(),
    val lastCheck: Long = 0,
) {
    @Serializable
    data class Ep(val season: Int, val number: Int, val name: String = "", val airedAt: Long? = null) {
        fun core() = Series.Episode(season, number, name, airedAt)
    }

    fun due(now: Long, delayMs: Long) = Series.due(episodes.map { it.core() }, since, now, got, pastToo, delayMs)
    fun next(now: Long) = Series.next(episodes.map { it.core() }, now)
}
