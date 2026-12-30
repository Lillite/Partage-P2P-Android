package fr.lillite.partage

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The transfers paused by the app and not one by one by the user (a hold: Wi-Fi only, charger,
 * battery; a rule; the widget's button), kept in [file]: the engines remember the pause itself, so
 * if Android kills the app meanwhile, only this list tells which ones must go on afterwards.
 */
class HeldTransfers(private val file: File) {
    // DG-63: read at the first need, or by [warm] off the main thread, never by the constructor (Application.onCreate)
    private val ids: MutableSet<Pair<NetworkId, String>> by lazy { ConcurrentHashMap.newKeySet<Pair<NetworkId, String>>().apply { addAll(load()) } }

    /** Reads the file now, on the caller's thread. */
    fun warm() { ids.size }

    operator fun contains(t: Pair<NetworkId, String>): Boolean = t in ids
    fun all(): List<Pair<NetworkId, String>> = ids.toList()
    fun isEmpty(): Boolean = ids.isEmpty()
    fun hold(list: Collection<Pair<NetworkId, String>>) {
        seenPaused -= list.toSet()
        ids += list
    }
    fun drop(t: Pair<NetworkId, String>) { ids -= t }

    private val seenPaused: MutableSet<Pair<NetworkId, String>> = ConcurrentHashMap.newKeySet()

    /**
     * Follows the transfers' states: one that was paused and runs again was started by the user.
     * It leaves the list: if the user pauses it later, that pause is theirs and nothing here ends it.
     */
    fun follow(states: Map<Pair<NetworkId, String>, TransferState>, now: Long) {
        forgetRemoved(states.keys, now)
        val started = ids.filter { t ->
            val state = states[t]
            if (state == TransferState.PAUSED) seenPaused += t
            state in RUNNING && t in seenPaused
        }
        if (started.isEmpty()) return
        ids -= started.toSet()
        seenPaused -= started.toSet()
        save()
    }

    /** Since when each network gives transfers ([release]'s clock). */
    private val givingSince = HashMap<NetworkId, Long>()

    /**
     * The hold is over: those of [present] that go on, taken off the list. After a restart the
     * engines give their transfers back little by little, some much later (network not started yet):
     * the others are waited for. [now]: a clock that only goes forward.
     */
    fun <T> release(present: Map<Pair<NetworkId, String>, T>, now: Long): List<T> {
        forgetRemoved(present.keys, now)
        val back = ids.filter { it in present }
        ids -= back.toSet()
        return back.map { present.getValue(it) }
    }

    /** Drops those removed by the user: still absent once their own network has been giving its transfers for [ABSENT_MS]. */
    @Synchronized
    private fun forgetRemoved(present: Set<Pair<NetworkId, String>>, now: Long) {
        val networks = present.map { it.first }.toSet()
        givingSince.keys.retainAll(networks)
        networks.forEach { givingSince.putIfAbsent(it, now) }
        val gone = ids.filter { t -> t !in present && givingSince[t.first]?.let { now - it > ABSENT_MS } == true }
        if (gone.isEmpty()) return
        ids -= gone.toSet()
        save()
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
        private val RUNNING = setOf(TransferState.DOWNLOADING, TransferState.STALLED, TransferState.METADATA, TransferState.SEEDING)
    }
}
