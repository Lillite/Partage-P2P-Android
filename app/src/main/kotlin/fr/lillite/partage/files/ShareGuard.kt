package fr.lillite.partage.files

import fr.lillite.partage.core.files.PersonalFiles
import fr.lillite.partage.ed2k.ShareSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * CM-3: at each reading of the shared folders, holds back the personal documents of the folders where
 * the user chose so, and counts those that are shared or held. A folder shared before the question
 * existed goes on as it was ([Choice.UNDECIDED]): nothing stops in silence, the app shows it and asks.
 */
class ShareGuard(private val choice: (place: String) -> Choice) {
    enum class Choice { HELD, WHOLE, UNDECIDED }

    data class Place(val choice: Choice, val found: PersonalFiles.Found)

    private val _places = MutableStateFlow<Map<String, Place>>(emptyMap())

    /** The shared folders that hold personal documents, by tree address ([DOWNLOADS]: the eMule folder). */
    val places: StateFlow<Map<String, Place>> = _places.asStateFlow()

    private inner class Reading {
        private val choices = HashMap<String, Choice>()
        private val found = HashMap<String, PersonalFiles.Found>()

        fun accept(place: String, folder: String, name: String): Boolean {
            val kind = PersonalFiles.kindOf(name, folder) ?: return true
            found[place] = (found[place] ?: PersonalFiles.Found()).plus(name, kind)
            return choices.getOrPut(place) { choice(place) } != Choice.HELD
        }

        fun places() = found.mapValues { (place, f) -> Place(choices.getValue(place), f) }
    }

    /** Reads the folders picked by the user: [read] lists them, asking for each file; [downloaded]: put there by a rule of the app. */
    fun folders(downloaded: (name: String) -> Boolean = { false }, read: ((tree: String, folder: String, name: String) -> Boolean) -> List<ShareSource>): List<ShareSource> {
        val r = Reading()
        val files = read { tree, folder, name -> downloaded(name) || r.accept(tree, folder, name) }
        _places.update { old -> old.filterKeys { it == DOWNLOADS } + r.places() }
        return files
    }

    /** The eMule folder: what the app downloaded is shared as always, only what was put there otherwise counts. */
    fun downloads(files: List<ShareSource>, downloaded: (ShareSource) -> Boolean): List<ShareSource> {
        val r = Reading()
        val kept = files.filter { downloaded(it) || r.accept(DOWNLOADS, it.path.substringBeforeLast('/', ""), it.name) }
        _places.update { old -> old - DOWNLOADS + r.places() }
        return kept
    }

    companion object {
        /** The eMule folder among the places (it has no tree address). */
        const val DOWNLOADS = "telechargements"

        fun choiceOf(place: String, held: List<String>, whole: List<String>) = when (place) {
            in held -> Choice.HELD
            in whole -> Choice.WHOLE
            else -> Choice.UNDECIDED
        }

        /** Personal documents other people can download now without the user having said so. */
        fun exposed(places: Map<String, Place>): Map<String, Place> = places.filterValues { it.choice == Choice.UNDECIDED }
    }
}
