package fr.lillite.partage.core.index

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * RS-103: what the app knows of each list read by its address, to ask its server « only if it
 * changed » (ETag, date of the file) at the next update, and when it was last looked at. One JSON
 * file in [file]; an unreadable file reads as empty (the next update then reads the list again).
 */
class ListUpdates(private val file: File) {
    @Serializable
    data class Mark(
        /** The server's ETag of the edition imported whole; null when it gave none. */
        val etag: String? = null,
        /** Last-Modified of that edition (ms), 0 when unknown. */
        val modified: Long = 0,
        /** When it was last imported whole. */
        val imported: Long = 0,
        /** When it was last looked at (imported, or found unchanged). */
        val checked: Long = 0,
    ) {
        /** Whether the server can be asked « only if it changed ». */
        val conditional: Boolean get() = etag != null || modified > 0
    }

    @Serializable
    private data class Marks(val byUrl: Map<String, Mark> = emptyMap())

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized fun get(url: String): Mark? = read()[url]

    @Synchronized fun put(url: String, mark: Mark) {
        runCatching {
            val all = read() + (url to mark)
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(json.encodeToString(Marks.serializer(), Marks(all)).toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** RS-103: whether the list at [url] is to be looked at again, every [everyDays] days (never when 0). */
    @Synchronized fun due(url: String, everyDays: Int, now: Long = System.currentTimeMillis()): Boolean {
        if (everyDays <= 0) return false
        val m = read()[url] ?: return true
        return now - m.checked >= everyDays * DAY_MS
    }

    private fun read(): Map<String, Mark> = runCatching {
        if (!file.isFile) emptyMap() else json.decodeFromString(Marks.serializer(), file.readText()).byUrl
    }.getOrDefault(emptyMap())

    companion object {
        const val DAY_MS = 86_400_000L
    }
}
