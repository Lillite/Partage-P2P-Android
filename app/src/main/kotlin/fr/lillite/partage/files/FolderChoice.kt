package fr.lillite.partage.files

import fr.lillite.partage.core.Elapsed
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Where a network's downloads go: the folder chosen, or the app's own one while it cannot be
 * written to (card removed, permission withdrawn). PN-14: that is said ([problems]). [tell] is called
 * once per folder, restarts included, and only for one that worked before (at the very first start,
 * the permission is only being asked) and that is still out of reach [PATIENCE_MS] later (a card is
 * read a moment after the phone starts); [back] when it is there again.
 */
class FolderChoice(private val memory: Memory, private val tell: (Problem) -> Unit, private val back: (network: String) -> Unit, private val elapsed: () -> Long = { Elapsed.source() }) {
    data class Problem(val network: String, val wanted: String, val used: String)

    /** Kept across restarts, by folder. */
    interface Memory {
        /** The folders that worked. */
        var good: Set<String>

        /** Those whose loss was told. */
        var told: Set<String>
    }

    private val _problems = MutableStateFlow<Map<String, Problem>>(emptyMap())
    private val since = HashMap<String, Long>()

    /** By network. */
    val problems: StateFlow<Map<String, Problem>> = _problems

    @Synchronized fun pick(network: String, wanted: File, fallback: File): File {
        if (writable(wanted)) {
            found(network, wanted)
            return wanted
        }
        fallback.mkdirs()
        val problem = Problem(network, wanted.path, fallback.path)
        if (_problems.value[network] != problem) {
            Journal.w("Dossiers", "Écriture impossible dans ${wanted.path} : dossier de l'application utilisé")
            _problems.value += network to problem
            since[network] = elapsed()
        }
        val lasting = elapsed() - (since[network] ?: elapsed()) >= PATIENCE_MS
        val key = "$network ${wanted.path}"
        if (lasting && wanted.path in memory.good && key !in memory.told) {
            memory.told += key
            tell(problem)
        }
        return fallback
    }

    private fun found(network: String, wanted: File) {
        if (network in _problems.value) Journal.i("Dossiers", "${wanted.path} est de nouveau accessible")
        _problems.value -= network
        if (wanted.path !in memory.good) memory.good += wanted.path
        val told = memory.told.filter { it.startsWith("$network ") }
        if (told.isNotEmpty()) {
            memory.told -= told.toSet()
            back(network)
        }
    }

    private fun writable(dir: File): Boolean = runCatching {
        dir.mkdirs()
        val probe = File(dir, ".partage-p2p-${System.nanoTime()}")
        probe.createNewFile().also { probe.delete() }
    }.getOrDefault(false)

    companion object {
        const val PATIENCE_MS = 90_000L
    }
}
