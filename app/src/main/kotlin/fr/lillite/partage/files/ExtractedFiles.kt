package fr.lillite.partage.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File

/**
 * The files the app unpacked from archives, each with its size and date: « Mes fichiers » lists them, and
 * never what the user put later in the same folder, nor another file under the same name.
 */
internal class ExtractedFiles(private val list: File, private val max: Int = 20_000) {
    private fun line(f: File) = "${f.length()}\t${f.lastModified()}\t${f.absolutePath}"

    private fun lines(): List<String> = runCatching { if (list.isFile) list.readLines() else emptyList() }.getOrDefault(emptyList())

    @Synchronized fun add(files: List<File>) {
        val new = files.filter { '\n' !in it.path && '\r' !in it.path }.map(::line)
        runCatching { list.writeTextAtomically((lines() + new).distinct().takeLast(max).joinToString("") { it + "\n" }) }
            .onFailure { Journal.w("Fichiers", "Liste des fichiers extraits", it) }
    }

    /** After the traces were erased: nothing stays noted of what is gone. */
    @Synchronized fun forgetGone() {
        if (!list.isFile) return
        val kept = present().map(::line)
        runCatching { if (kept.isEmpty()) list.delete() else list.writeTextAtomically(kept.joinToString("") { it + "\n" }) }
            .onFailure { Journal.w("Fichiers", "Liste des fichiers extraits", it) }
    }

    /** Those still there, as they were unpacked. */
    @Synchronized fun present(): List<File> = lines().mapNotNull { l ->
        val path = l.split('\t', limit = 3).getOrNull(2) ?: return@mapNotNull null
        File(path).takeIf { it.isFile && line(it) == l }
    }
}
