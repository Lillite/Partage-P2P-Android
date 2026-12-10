package fr.lillite.partage.wishes

import kotlinx.serialization.Serializable

/**
 * Search filters kept under a name (CF-40), « Films 1080p français »: the same fields as the
 * filter panel, as typed (sizes in Mo, duration in minutes), and the classifier's choices.
 */
@Serializable
data class SavedFilter(
    val name: String,
    val minMb: String = "", val maxMb: String = "", val ext: String = "",
    val minSources: String = "", val minComplete: String = "",
    val codec: String = "", val minBitrate: String = "", val minMinutes: String = "",
    val kinds: Set<String> = emptySet(), val minRes: Int = 0, val lang: String = "",
)
