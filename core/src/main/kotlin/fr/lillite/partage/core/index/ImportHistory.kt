package fr.lillite.partage.core.index

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * RS-111: the imports of lists, newest first, with what each did or why it failed, shown on the
 * « Listes importées » screen. One JSON line per import in [file], the [MAX] last kept; an
 * unreadable line is skipped. Stays on the phone (never exported, like the names of the lists).
 */
class ImportHistory(private val file: File) {
    @Serializable
    data class Entry(
        val at: Long,
        val origin: String,
        val added: Int = 0,
        val privates: Int = 0,
        val v2Only: Int = 0,
        val unreadable: Int = 0,
        val unknownFiles: Int = 0,
        val stoppedForSpace: Boolean = false,
        val resumedAt: Long = 0,
        /** RS-103: an update that found the list unchanged (nothing read). */
        val unchanged: Boolean = false,
        /** Why it failed (null when it ended). */
        val error: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized fun add(e: Entry) {
        runCatching {
            val kept = read().take(MAX - 1).reversed() + e
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(kept.joinToString("") { json.encodeToString(Entry.serializer(), it.copy(error = it.error?.take(ERROR_MAX))) + "\n" }.toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** Newest first. */
    @Synchronized fun read(): List<Entry> = runCatching {
        if (!file.isFile) return emptyList()
        file.readLines().mapNotNull { l -> runCatching { json.decodeFromString(Entry.serializer(), l) }.getOrNull() }.reversed()
    }.getOrDefault(emptyList())

    companion object {
        const val MAX = 200
        const val ERROR_MAX = 500
    }
}
