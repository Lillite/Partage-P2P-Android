package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Files the user marked as fake (ED-22), by MD4, in `fakes.txt`: one « md4 size name » per line.
 * An import takes any text that holds hashes: ed2k links, a fakes.txt of eMule, a plain list.
 */
class FakeList(private val file: File) {
    data class Entry(val md4: String, val size: Long, val name: String)

    private val entries = ConcurrentHashMap<String, Entry>()

    init { load() }

    /** A backup was put back. */
    @Synchronized fun reload() {
        entries.clear()
        load()
    }

    private fun load() {
        if (!file.isFile) return
        runCatching {
            file.readLines().forEach { line ->
                val parts = line.trim().split(' ', limit = 3)
                val md4 = parts[0].lowercase()
                if (HEX32.matches(md4)) entries[md4] = Entry(md4, parts.getOrNull(1)?.toLongOrNull() ?: 0, parts.getOrNull(2) ?: "")
            }
        }.onFailure { Journal.w("Faux", "fakes.txt illisible : ${it.message}") }
    }

    private fun save() {
        file.writeTextAtomically(entries.values.sortedBy { it.name.lowercase() }.joinToString("") { "${it.md4} ${it.size} ${it.name.replace('\n', ' ')}\n" })
    }

    fun contains(md4: String) = entries.containsKey(md4.lowercase())
    fun list(): List<Entry> = entries.values.sortedBy { it.name.lowercase() }

    @Synchronized fun add(md4: String, size: Long, name: String) {
        val k = md4.lowercase()
        require(HEX32.matches(k)) { "Empreinte eD2k invalide" }
        entries[k] = Entry(k, size, name)
        save()
    }

    @Synchronized fun remove(md4: String) { if (entries.remove(md4.lowercase()) != null) save() }

    /** Adds every hash found in [text]; returns how many were new. */
    @Synchronized fun import(text: String): Int {
        var added = 0
        for (line in text.lineSequence()) {
            val link = LINK.find(line)
            if (link != null) {
                val (name, size, md4) = link.destructured
                if (entries.putIfAbsent(md4.lowercase(), Entry(md4.lowercase(), size.toLongOrNull() ?: 0, java.net.URLDecoder.decode(name, "UTF-8"))) == null) added++
                continue
            }
            // eMule's fakes.txt: « hash,size,name,… »; a plain list: one hash per line
            val m = BARE.find(line) ?: continue
            val md4 = m.value.lowercase()
            val rest = line.substring(m.range.last + 1).trimStart(',', ' ', '\t').split(',', limit = 2)
            val size = rest.getOrNull(0)?.trim()?.toLongOrNull() ?: 0
            val name = if (size > 0) rest.getOrNull(1)?.trim()?.substringBefore(',') ?: "" else rest.joinToString(",").trim()
            if (entries.putIfAbsent(md4, Entry(md4, size, name)) == null) added++
        }
        if (added > 0) save()
        return added
    }

    private companion object {
        val HEX32 = Regex("^[0-9a-f]{32}$")
        val LINK = Regex("ed2k://\\|file\\|([^|]+)\\|(\\d+)\\|([0-9a-fA-F]{32})\\|", RegexOption.IGNORE_CASE)
        val BARE = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])")
    }
}
