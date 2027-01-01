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
        /** Let go: nothing of it is left. */
        val gone: Boolean = false,
    ) {
        val file get() = File(path)
    }

    private val parts = LinkedHashMap<String, Part>()

    /** Those written by this run of the app: their end is surely what was received. */
    private val fresh = HashSet<String>()

    init {
        if (list.isFile) {
            runCatching { list.readLines() }.getOrDefault(emptyList()).forEach { line ->
                // the last line may be cut
                runCatching { json.decodeFromString<Part>(line) }.getOrNull()?.let { if (it.gone) parts.remove(it.name) else parts[it.name] = it }
            }
        }
        if (now() - list.lastModified() > KEPT_MS) parts.clear()
        // moved to its place, or its card was taken out
        parts.values.removeAll { !it.file.isFile }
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

    /** The next name free in the waiting folders. */
    @Synchronized fun next(): String = ((parts.values.mapNotNull { it.file.name.toIntOrNull() }.maxOrNull() ?: -1) + 1).toString()

    @Synchronized
    fun put(part: Part) {
        parts[part.name] = part
        fresh += part.name
        list.parentFile?.mkdirs()
        list.appendText(json.encodeToString(part) + "\n")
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
        if (stay.isEmpty()) list.delete() else list.writeTextAtomically(stay.joinToString("") { json.encodeToString(it) + "\n" })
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
