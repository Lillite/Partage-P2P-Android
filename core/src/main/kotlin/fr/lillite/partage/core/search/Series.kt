package fr.lillite.partage.core.search

/**
 * Series follow-up (CF-44): from the broadcast calendar (TVmaze), the episodes that have aired
 * and are not here yet. Each becomes a wish of the wishlist (CF-43), searched as « Name S01E05 »
 * and matched on the name and on that very episode.
 */
object Series {
    data class Episode(val season: Int, val number: Int, val name: String = "", val airedAt: Long? = null)

    fun code(season: Int, number: Int) = "S%02dE%02d".format(season, number)

    fun query(show: String, e: Episode) = "$show ${code(e.season, e.number)}"

    /**
     * Aired episodes to look for: aired by [now] (with [delayMs] for the files to appear), not
     * already [got], and aired after [since] unless [pastToo]. Specials (season 0) are left out:
     * their numbering differs between TVmaze and the release names.
     */
    fun due(episodes: List<Episode>, since: Long, now: Long, got: Set<String>, pastToo: Boolean = false, delayMs: Long = 0): List<Episode> =
        episodes.filter { e ->
            val aired = e.airedAt ?: return@filter false
            e.season > 0 && e.number > 0 && aired + delayMs <= now && (pastToo || aired >= since) && code(e.season, e.number) !in got
        }.sortedWith(compareBy({ it.season }, { it.number }))

    /** The next episode to air, for « prochain épisode le … ». */
    fun next(episodes: List<Episode>, now: Long): Episode? =
        episodes.filter { (it.airedAt ?: 0) > now && it.season > 0 }.minByOrNull { it.airedAt!! }
}
