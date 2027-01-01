package fr.lillite.partage.ui

import androidx.lifecycle.ViewModel

/**
 * The files unchecked for a new torrent, kept while Android makes the page again. Android keeps a
 * short list; a longer one (tens of thousands of paths would crash the app when it leaves the
 * screen) stays here. If the app itself was ended meanwhile, that list is [LOST]: everything is
 * unchecked then, and nothing the user had left out is shared by mistake.
 */
class LeftOutModel : ViewModel() {
    private var long: Set<String> = emptySet()

    fun saved(files: Set<String>): List<String> {
        if (files.sumOf { it.length } <= MOST_CHARACTERS) return files.toList()
        long = files
        return listOf(LOST)
    }

    fun restored(saved: List<String>): Set<String> = if (saved == listOf(LOST) && long.isNotEmpty()) long else saved.toSet()

    companion object {
        /** No path of Android holds this character. */
        const val LOST = "\u0000"

        /** Android gives all the pages of the app about 1 MB together. */
        private const val MOST_CHARACTERS = 50_000
    }
}
