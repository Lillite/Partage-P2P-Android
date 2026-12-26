package fr.lillite.partage

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The transfers paused by the app and not one by one by the user (a hold: Wi-Fi only, charger,
 * battery; a rule; the widget's button), kept in [file]: the engines remember the pause itself, so
 * if Android kills the app meanwhile, only this list tells which ones must go on afterwards.
 */
class HeldTransfers(private val file: File) {
    private val ids: MutableSet<Pair<NetworkId, String>> = ConcurrentHashMap.newKeySet<Pair<NetworkId, String>>().apply { addAll(load()) }

    operator fun contains(t: Pair<NetworkId, String>): Boolean = t in ids
    fun all(): List<Pair<NetworkId, String>> = ids.toList()
    fun isEmpty(): Boolean = ids.isEmpty()
    fun hold(list: Collection<Pair<NetworkId, String>>) { ids += list }
    fun drop(t: Pair<NetworkId, String>) { ids -= t }

    /**
     * The hold is over: those of [present] that go on, taken off the list. After a restart the
     * engines give their transfers back little by little: the others are waited for, then dropped
     * (removed by the user meanwhile) once the service has run for [ABSENT_MS].
     */
    fun <T> release(present: Map<Pair<NetworkId, String>, T>, runningMs: Long): List<T> {
        val back = ids.filter { it in present }
        ids -= back.toSet()
        if (runningMs > ABSENT_MS && ids.isNotEmpty()) {
            ids.clear()
            save()
        }
        return back.map { present.getValue(it) }
    }

    @Synchronized
    fun save() {
        runCatching {
            if (ids.isEmpty()) file.delete() else file.writeTextAtomically(ids.joinToString("\n") { (n, id) -> "${n.name}\t$id" })
        }.onFailure { Journal.w("Service", "Liste des transferts en attente non enregistrée", it) }
    }

    private fun load(): List<Pair<NetworkId, String>> = runCatching {
        if (!file.isFile) return emptyList()
        file.readLines().mapNotNull { l ->
            val (n, id) = l.split('\t', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            NetworkId.entries.firstOrNull { it.name == n }?.to(id)
        }
    }.getOrDefault(emptyList())

    companion object {
        const val ABSENT_MS = 10 * 60_000L
    }
}
