package fr.lillite.partage.core.backup

import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * PN-25: what a passage that was cut already received, so that the next one goes on from there. One line
 * of [list] per change, the last one of a name counts: thousands of files cost no more than a few.
 */
class KeptParts(private val list: File, private val now: () -> Long = System::currentTimeMillis) {
    /** One file: [size] and [stamp] as the other phone gave them when what is in [path] was sent. */
    @Serializable
    data class Part(
        val name: String,
        val base: String,
        val path: String,
        val size: Long,
        val stamp: Long,
        /** All of it is here, and on the storage. */
        val whole: Boolean = false,
        /** Where it is being put, once everything came: the app may end before its downloads know it. */
        val placed: String? = null,
    ) {
        val file get() = File(path)
    }

    private val parts = LinkedHashMap<String, Part>()

    /** Those on a card that is not in the phone now: they stay noted. */
    private val away: List<Part>

    /** Those written by this run of the app: their end is surely what was received. */
    private val fresh = HashSet<String>()

    init {
        if (list.isFile) {
            runCatching { list.readLines() }.getOrDefault(emptyList()).forEach { line ->
                // the last line may be cut
                runCatching { json.decodeFromString<Part>(line) }.getOrNull()?.let { parts[it.name] = it }
            }
        }
        if (expired) parts.clear()
        away = parts.values.filter { !File(it.base).isDirectory }
        parts.values.removeAll { it in away || (!it.file.isFile && it.placed?.let(::File)?.isFile != true) }
    }

    /** What was received waited too long. */
    val expired: Boolean get() = list.isFile && now() - list.lastModified() > KEPT_MS

    /** Nothing waits, not even on a card taken out. */
    val empty: Boolean get() = bytes == 0L && away.isEmpty()

    /** The app ended while the files took their place: those [listed], not yet used by a download, wait again. Gives where they were. */
    @Synchronized
    fun takeBack(listed: Set<String>): Set<String> {
        val back = parts.values.mapNotNullTo(HashSet()) { p ->
            p.placed?.takeIf { it in listed && !p.file.exists() && File(it).length() == p.size && File(it).renameTo(p.file) }
        }
        parts.values.removeAll { !it.file.isFile }
        return back
    }

    @get:Synchronized val all: List<Part> get() = parts.values.toList()

    /** The folders these files wait in, never to be taken for leftovers. */
    val folders: Set<File> get() = all.mapNotNullTo(LinkedHashSet()) { it.file.parentFile }

    val bytes: Long get() = all.sumOf { it.file.length() }

    @Synchronized operator fun get(name: String): Part? = parts[name]

    /** Bytes of [item] that are here; the others are still to come. */
    fun here(item: Handover.Item): Long = get(item.name)?.file?.length()?.coerceAtMost(item.size) ?: 0

    /** Nothing of [item] has to come again. */
    fun complete(item: Handover.Item): Boolean = get(item.name)?.let { it.whole && it.size == item.size && it.stamp == item.stamp } ?: false

    @Synchronized
    fun put(part: Part) {
        parts[part.name] = part
        fresh += part.name
        list.parentFile?.mkdirs()
        // on the storage before the file it tells of grows
        java.io.FileOutputStream(list, true).use {
            it.write((json.encodeToString(part) + "\n").toByteArray())
            it.fd.sync()
        }
    }

    /** Whether what is at the end of [name]'s file may not be what was received: written by a run of the app that ended. */
    @Synchronized fun unsure(name: String) = name !in fresh

    /** Only the files [wanted] stay; the others are deleted. */
    @Synchronized
    fun only(wanted: (Part) -> Boolean) {
        val (stay, go) = parts.values.partition(wanted)
        go.forEach {
            it.file.delete()
            parts.remove(it.name)
        }
        val noted = away + stay
        if (noted.isEmpty()) list.delete() else list.writeTextAtomically(noted.joinToString("") { json.encodeToString(it) + "\n" })
    }

    /** Nothing is kept any more; the files themselves are left to [Arrivals]. */
    @Synchronized
    fun forget() {
        parts.clear()
        list.delete()
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Later, what was received is deleted: it may take most of the phone. */
        const val KEPT_MS = 7 * 86_400_000L
    }
}
