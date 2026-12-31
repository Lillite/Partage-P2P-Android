package fr.lillite.partage.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * PN-13: the finished files whose copy to the user's folder failed (folder gone, card removed, no
 * room). Kept on disk, said on the file's line with « Réessayer »; the original stays in the
 * downloads whatever happens. A file deleted since is forgotten.
 */
class FailedCopies(private val file: File) {
    /** [folder]: its category's folder inside the user's one, null for none. */
    @Serializable data class One(val path: String, val folder: String? = null, val reason: String = "")

    @Serializable private data class Saved(val list: List<One> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    private val _list = MutableStateFlow(load())

    /** By path. */
    val list: StateFlow<Map<String, One>> = _list

    private val _running = MutableStateFlow<Set<String>>(emptySet())

    /** The files being copied now, by path: one copy of a file at a time, wherever it was asked. */
    val running: StateFlow<Set<String>> = _running

    /** False when [path] is already being copied. */
    @Synchronized fun begin(path: String): Boolean {
        if (path in _running.value) return false
        _running.value += path
        return true
    }

    @Synchronized fun end(path: String) {
        _running.value -= path
    }

    @Synchronized fun failed(one: One) = change(_list.value + (one.path to one))

    @Synchronized fun done(path: String) = change(_list.value - path)

    private fun change(next: Map<String, One>) {
        if (next == _list.value) return
        _list.value = next
        runCatching { file.writeTextAtomically(json.encodeToString(Saved.serializer(), Saved(next.values.toList()))) }
            .onFailure { Journal.w("Terminés", "Copies à refaire non enregistrées : ${it.message}") }
    }

    /** Gone while its storage is there: deleted, or put elsewhere. With its card out, it is only out of reach. */
    fun deleted(f: File): Boolean = !f.isFile && storageOf(f)?.isDirectory == true

    /** « /storage/<card> »; elsewhere, its folder. */
    private fun storageOf(f: File): File? =
        f.path.split('/').takeIf { it.size > 3 && it[1] == "storage" }?.let { File("/storage/${it[2]}") } ?: f.parentFile

    private fun load(): Map<String, One> = runCatching { file.takeIf { it.isFile }?.let { json.decodeStored(Saved.serializer(), it.readText(), it) } }
        .getOrNull()?.list.orEmpty().filterNot { deleted(File(it.path)) }.associateBy { it.path }
}
