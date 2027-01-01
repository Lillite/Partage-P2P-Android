package fr.lillite.partage.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeKeepingTheRest
import fr.lillite.partage.core.files.deleteTree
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
class Trash(
    private val root: File,
    /** Moves a file or a folder inside one storage; false when it cannot. */
    private val move: (File, File) -> Boolean = File::renameTo,
    private val days: () -> Int,
) {
    @Serializable
    data class Item(
        val id: String, val name: String, val from: String, val deletedAt: Long, val bytes: Long, val folder: Boolean,
        /** Where it waits when it could not be moved to the trash of the app's own folder (another storage). */
        val at: String = "",
        /** The torrents that wait since this file of theirs left: they go on when it comes back. */
        val torrents: Set<String> = emptySet(),
    ) {
        /** Its storage is not there (SD card taken out): it comes back with it. */
        internal val away: Boolean get() = at.isNotEmpty() && File(at).parentFile?.parentFile?.exists() == false
    }

    private val dir = File(root, ".corbeille")
    private val index = File(dir, "index.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    private fun load(): List<Item> {
        val raw = runCatching { index.readText() }.getOrNull()
        val known = raw?.let { json.decodeKeepingTheRest(ListSerializer(Item.serializer()), it) }.orEmpty()
            .filter { place(it).exists() || it.away }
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

    private fun place(item: Item): File = if (item.at.isEmpty()) File(dir, item.id) else File(item.at)

    /** The items kept inside [from] follow it to [to]; with null, they went with it. */
    private fun follow(list: List<Item>, from: File, to: File?): List<Item> = list.mapNotNull { i ->
        if (i.at.isEmpty() || !File(i.at).startsWith(from)) i else to?.let { i.copy(at = File(it, File(i.at).relativeTo(from).path).path) }
    }

    /** Erased for good, with the hidden folder that held it once it is empty. */
    private fun wipe(item: Item) {
        val f = place(item)
        f.deleteTree()
        if (item.at.isNotEmpty()) f.parentFile?.delete()
    }

    /** Whether the list is on the disk too. */
    private fun save(list: List<Item>): Boolean {
        _items.value = list
        return runCatching { index.writeTextAtomically(json.encodeToString(list)) }.onFailure { Journal.w(TAG, "Index de la corbeille", it) }.isSuccess
    }

    /**
     * Moves [f] to the trash: the one of the app's own folder or, since Android refuses to move a file from the
     * shared storage to there (Android 11 and later), a hidden folder beside [f]. Returns the item, or null when it failed.
     */
    @Synchronized fun put(f: File, torrents: Set<String> = emptySet()): Item? {
        if (!f.exists()) return null
        dir.mkdirs()
        val id = System.currentTimeMillis().toString(36) + "-" + (1000..9999).random()
        val bytes = size(f)
        val before = _items.value
        var target = File(dir, id)
        var item = Item(id, f.name, f.absolutePath, System.currentTimeMillis(), bytes, f.isDirectory, torrents = torrents)
        // Its line first: killed right after the move, the app still knows where the file comes from
        // (a line without its file is left out at the next start).
        save(before + item)
        var moved = move(f, target)
        if (!moved) {
            target = File(File(f.absoluteFile.parentFile, BESIDE), id)
            target.parentFile?.mkdirs()
            item = item.copy(at = target.absolutePath)
            // never moved there without its line: only the app's own folder is searched for lost items
            moved = save(before + item) && move(f, target)
        }
        if (!moved) {
            save(before)
            target.parentFile?.delete()
            Journal.w(TAG, "Déplacement dans la corbeille impossible : ${Journal.hidden(f.name)}")
            return null
        }
        if (item.folder) save(follow(before, f.absoluteFile, target) + item)
        Journal.i(TAG, "Mis à la corbeille : ${Journal.hidden(f.name)}")
        return item
    }

    /** Puts the item back where it was (beside it, under another name, if that place is taken). */
    @Synchronized fun restore(item: Item): File? {
        val src = place(item)
        if (item.away) return null
        if (!src.exists()) { save(_items.value - item); return null }
        val wanted = File(item.from)
        wanted.parentFile?.mkdirs()
        var to = wanted
        var i = 2
        while (to.exists()) { to = File(wanted.parentFile, wanted.nameWithoutExtension + " ($i)" + wanted.extension.let { if (it.isEmpty()) "" else ".$it" }); i++ }
        if (!move(src, to)) return null
        if (item.at.isNotEmpty()) src.parentFile?.delete()
        save(follow(_items.value.filter { it.id != item.id }, src, to))
        Journal.i(TAG, "Restauré : ${Journal.hidden(to.name)}")
        return to
    }

    /** Nothing while its storage is away: without its line, the file would stay there for ever. */
    @Synchronized fun erase(item: Item) {
        if (item.away) return
        wipe(item)
        save(follow(_items.value.filter { it.id != item.id }, place(item), null))
    }

    @Synchronized fun empty() {
        val (away, here) = _items.value.partition { it.away }
        here.forEach(::wipe)
        save(away)
    }

    /** Erases what is older than the delay; [graceMs]: never before « Annuler » has had its time. */
    @Synchronized fun purge(now: Long = System.currentTimeMillis(), graceMs: Long = 15_000) {
        val keep = maxOf(graceMs, days().coerceAtLeast(0) * 86_400_000L)
        val old = _items.value.filter { now - it.deletedAt > keep && !it.away }
        if (old.isEmpty()) return
        old.forEach(::wipe)
        save(old.fold(_items.value - old.toSet()) { list, i -> follow(list, place(i), null) })
        Journal.i(TAG, "Corbeille : ${old.size} élément(s) effacé(s) pour de bon")
    }

    val bytes: Long get() = _items.value.sumOf { it.bytes }

    companion object {
        private const val TAG = "Corbeille"

        /** Hidden, so never shared nor shown by the gallery; gone as soon as it is empty. */
        const val BESIDE = ".corbeille-partage-p2p"

        private val ID = Regex("[0-9a-z]+-\\d{4}")
        fun size(f: File): Long = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()
    }
}
