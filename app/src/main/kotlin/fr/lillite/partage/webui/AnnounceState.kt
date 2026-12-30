package fr.lillite.partage.webui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What Android answered about the announce on the local network. Its answers come late, on another
 * thread: those about an announce since replaced (the port changed) are ignored, otherwise the end of
 * the old one would erase the name of the new one.
 */
internal class AnnounceState {
    private var current: Any? = null
    private val _name = MutableStateFlow<String?>(null)

    /** The name the network knows the phone by, null while not announced. */
    val name: StateFlow<String?> = _name

    /** Why the current announce did not happen, null when it did or is under way. */
    @Volatile var problem: String? = null
        private set

    /** Asked of Android, neither accepted nor refused yet. */
    val waiting: Boolean @Synchronized get() = current != null && _name.value == null && problem == null

    /** A new announce, known by [owner], replaces the one before. */
    @Synchronized fun begin(owner: Any) {
        current = owner
        _name.value = null
        problem = null
    }

    @Synchronized fun accepted(owner: Any, name: String) {
        if (owner !== current) return
        problem = null
        _name.value = name
    }

    /** False when [owner] is no longer the current announce. */
    @Synchronized fun refused(owner: Any, why: String): Boolean {
        if (owner !== current) return false
        _name.value = null
        problem = why
        return true
    }

    @Synchronized fun gone(owner: Any) {
        if (owner === current) _name.value = null
    }

    /** No announce any more; [why] when it could not even be asked. */
    @Synchronized fun end(why: String? = problem) {
        current = null
        _name.value = null
        problem = why
    }
}
