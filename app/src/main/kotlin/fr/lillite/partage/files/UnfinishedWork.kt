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
     * Takes up again what a kill interrupted: [again] is asked every ten seconds, for ten minutes
     * (the engines give their downloads back little by little), until it says that a step is started.
     */
    suspend fun resume(again: (String) -> Boolean) {
        val waiting = left.toMutableList()
        repeat(60) {
            if (waiting.isEmpty()) return
            delay(10_000)
            waiting.removeAll { step -> again(step) }
        }
        waiting.forEach(::end) // removed from the list meanwhile
    }

    private fun save() {
        runCatching { if (steps.isEmpty()) file.delete() else file.writeTextAtomically(steps.joinToString("\n")) }
            .onFailure { Journal.w("Fichiers", "Traitements en cours non enregistrés", it) }
    }
}
