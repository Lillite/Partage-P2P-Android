package fr.lillite.partage.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeKeepingTheRest
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The trash (CF-47): a deleted file or folder is moved, not erased, into a hidden folder of the
 * downloads (hidden: never shared), and comes back where it was with « Restaurer ». Items older
 * than the user's delay are erased for good; with a delay of 0 they still wait for the few
 * seconds of « Annuler ».
 */
class Trash(private val root: File, private val days: () -> Int) {
    @Serializable
    data class Item(val id: String, val name: String, val from: String, val deletedAt: Long, val bytes: Long, val folder: Boolean)

    private val dir = File(root, ".corbeille")
    private val index = File(dir, "index.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    private fun load(): List<Item> {
        val raw = runCatching { index.readText() }.getOrNull()
        val known = raw?.let { json.decodeKeepingTheRest(ListSerializer(Item.serializer()), it) }.orEmpty().filter { File(dir, it.id).exists() }
        // A file whose line was lost (index damaged) still shows, under its number, and can come back.
        val ids = known.map { it.id }.toSet()
        val orphans = dir.listFiles().orEmpty().filter { it.name !in ids && ID.matches(it.name) }.map { f ->
            Item(f.name, f.name, File(root, f.name).absolutePath, putAt(f.name), size(f), f.isDirectory)
        }
        if (orphans.isNotEmpty()) Journal.w(TAG, "${orphans.size} élément(s) retrouvé(s) sans leur nom d'origine")
        return known + orphans
    }

    /** When it was put there: its number starts with it. */
    private fun putAt(id: String): Long = id.substringBefore('-').toLongOrNull(36) ?: System.currentTimeMillis()

    private fun save(list: List<Item>) {
        _items.value = list
        runCatching { index.writeTextAtomically(json.encodeToString(list)) }.onFailure { Journal.w(TAG, "Index de la corbeille", it) }
    }

    /** Moves [f] to the trash; erased for good when it cannot be moved (another storage). Returns the item, or null when it failed. */
    @Synchronized fun put(f: File): Item? {
        if (!f.exists()) return null
        dir.mkdirs()
        val id = System.currentTimeMillis().toString(36) + "-" + (1000..9999).random()
        val bytes = size(f)
        val target = File(dir, id)
        // Its line first: killed right after the move, the app still knows where the file comes from
        // (a line without its file is left out at the next start).
        val before = _items.value
        val item = Item(id, f.name, f.absolutePath, System.currentTimeMillis(), bytes, f.isDirectory)
        save(before + item)
        if (!f.renameTo(target)) {
            save(before)
            Journal.w(TAG, "Déplacement dans la corbeille impossible : ${f.name}")
            return null
        }
        Journal.i(TAG, "Mis à la corbeille : ${f.name}")
        return item
    }

    /** Puts the item back where it was (beside it, under another name, if that place is taken). */
    @Synchronized fun restore(item: Item): File? {
        val src = File(dir, item.id)
        if (!src.exists()) { save(_items.value - item); return null }
        val wanted = File(item.from)
        wanted.parentFile?.mkdirs()
        var to = wanted
        var i = 2
        while (to.exists()) { to = File(wanted.parentFile, wanted.nameWithoutExtension + " ($i)" + wanted.extension.let { if (it.isEmpty()) "" else ".$it" }); i++ }
        if (!src.renameTo(to)) return null
        save(_items.value.filter { it.id != item.id })
        Journal.i(TAG, "Restauré : ${to.name}")
        return to
    }

    @Synchronized fun erase(item: Item) {
        File(dir, item.id).deleteRecursively()
        save(_items.value.filter { it.id != item.id })
    }

    @Synchronized fun empty() {
        _items.value.forEach { File(dir, it.id).deleteRecursively() }
        save(emptyList())
    }

    /** Erases what is older than the delay; [graceMs]: never before « Annuler » has had its time. */
    @Synchronized fun purge(now: Long = System.currentTimeMillis(), graceMs: Long = 15_000) {
        val keep = maxOf(graceMs, days().coerceAtLeast(0) * 86_400_000L)
        val old = _items.value.filter { now - it.deletedAt > keep }
        if (old.isEmpty()) return
        old.forEach { File(dir, it.id).deleteRecursively() }
        save(_items.value - old.toSet())
        Journal.i(TAG, "Corbeille : ${old.size} élément(s) effacé(s) pour de bon")
    }

    val bytes: Long get() = _items.value.sumOf { it.bytes }

    companion object {
        private const val TAG = "Corbeille"
        private val ID = Regex("[0-9a-z]+-\\d{4}")
        fun size(f: File): Long = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()
    }
}
