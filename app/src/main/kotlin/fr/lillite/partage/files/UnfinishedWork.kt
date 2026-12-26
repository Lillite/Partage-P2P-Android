package fr.lillite.partage.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.delay
import java.io.File

/**
 * The steps under way on finished downloads (name, folder, archive, copy), one per line in [file]:
 * if the app is killed in the middle, they are found at the next start. Each is taken up again only
 * once, so a file that would bring the app down cannot do it at every start.
 */
internal class UnfinishedWork(private val file: File) {
    val left: List<String> = runCatching { file.takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() } }.getOrNull().orEmpty()
    private val steps = LinkedHashSet(left)

    /** Nothing for a step of the previous run: it is not written a second time. */
    @Synchronized
    fun begin(step: String) {
        if (step !in left && steps.add(step)) save()
    }

    @Synchronized
    fun end(step: String) {
        if (steps.remove(step)) save()
    }

    /**
     * Takes up again what a kill interrupted: [again] is asked every ten seconds until it says that
     * a step is started. Given up (download removed meanwhile) after ten minutes during which its
     * network was [up]: one started much later is waited for.
     */
    suspend fun resume(up: (String) -> Boolean, again: (String) -> Boolean) {
        val turns = left.associateWith { 0 }.toMutableMap()
        while (turns.isNotEmpty()) {
            delay(10_000)
            turns.keys.toList().forEach { step ->
                if (again(step)) turns -= step else if (up(step)) turns[step] = turns.getValue(step) + 1
            }
            turns.filterValues { it >= 60 }.keys.toList().forEach {
                end(it)
                turns -= it
            }
        }
    }

    private fun save() {
        runCatching { if (steps.isEmpty()) file.delete() else file.writeTextAtomically(steps.joinToString("\n")) }
            .onFailure { Journal.w("Fichiers", "Traitements en cours non enregistrés", it) }
    }
}
