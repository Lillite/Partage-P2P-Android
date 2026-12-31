package fr.lillite.partage.core.backup

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * How the last scheduled backup and the last restore went (PN-3, PN-4), kept on disk: a backup that
 * fails for months is still known after the app started again.
 */
@Serializable
data class BackupState(
    /** Why the last scheduled backup failed; null: it went through. */
    val error: String? = null,
    /** Since when they fail (0: they do not). */
    val failingSince: Long = 0,
    /** The user was told of it. */
    val told: Boolean = false,
    /** What the last restore could not put back, until the user has seen it. */
    val missing: List<String> = emptyList(),
    /** [ScheduledBackup.Direct]. */
    val writing: String? = null,
    /** The last restore goes on at the next start. */
    val waiting: Boolean = false,
    /** [ScheduledBackup.Direct.complete]. */
    val complete: String? = null,
)

class BackupStateFile(private val file: File) : ScheduledBackup.Direct {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(
        runCatching { if (file.isFile) json.decodeFromString<BackupState>(file.readText()) else BackupState() }.getOrDefault(BackupState()),
    )
    val state: StateFlow<BackupState> = _state

    @Synchronized
    private fun change(to: (BackupState) -> BackupState) {
        val next = to(_state.value)
        if (next == _state.value) return
        _state.value = next
        runCatching { file.writeTextAtomically(json.encodeToString(next)) }.onFailure { Journal.w("Sauvegarde", "État des sauvegardes non enregistré", it) }
    }

    /**
     * True when the user must be told now: once, and only when the next try failed too (an online
     * folder out of reach for a moment is no news). Never for one [asked] by hand: its page says it.
     */
    @Synchronized
    fun failed(reason: String, now: Long, asked: Boolean = false): Boolean {
        val since = _state.value.failingSince.takeIf { it > 0 } ?: now
        val tell = !asked && !_state.value.told && (now - since >= PATIENCE_MS || now < since)
        change { it.copy(error = reason, failingSince = since, told = it.told || tell) }
        return tell
    }

    fun succeeded() = change { it.copy(error = null, failingSince = 0, told = false) }

    fun restored(missing: List<String>) = change { it.copy(missing = missing, waiting = false) }

    fun restoreWaits() = change { it.copy(waiting = true) }

    override fun get(): String? = _state.value.writing

    override fun set(name: String?) = change { it.copy(writing = name) }

    override var complete: String?
        get() = _state.value.complete
        set(name) = change { it.copy(complete = name) }

    companion object {
        /** Less than the time between two tries. */
        const val PATIENCE_MS = 20 * 60_000L
    }
}
