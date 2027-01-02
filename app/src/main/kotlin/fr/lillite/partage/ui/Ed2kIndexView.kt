package fr.lillite.partage.ui

import fr.lillite.partage.ed2k.Ed2kIndexStats
import fr.lillite.partage.ed2k.Ed2kLanguages
import fr.lillite.partage.ed2k.ServerYields

/** RS-145, RS-150: what the page shows, read off the main thread. */
data class Ed2kIndexView(
    val stats: Ed2kIndexStats?,
    val words: List<Pair<String, Double>>,
    val servers: List<ServerYields.Row>,
    /** RS-170: the languages of the index and of the last day (null: index off or not on disk). */
    val languages: Ed2kLanguages? = null,
)

/** RS-170: languages shown in each list, the most first (the rest summed in one line). */
internal const val INDEX_EMULE_LANGUAGES = 8

/** RS-145: hours of arrivals shown one by one (the day's total is above them). */
internal const val INDEX_EMULE_HOURS_SHOWN = 12

/** RS-145: words shown, the most productive first. */
internal const val INDEX_EMULE_WORDS = 10
