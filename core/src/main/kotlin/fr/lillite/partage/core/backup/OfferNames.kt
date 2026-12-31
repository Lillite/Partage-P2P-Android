package fr.lillite.partage.core.backup

import java.io.File

/** The names, in the offer of a passage, of the files of the transfers in progress: name → file on this phone. */
class OfferNames {
    private val names = LinkedHashMap<String, File>()
    val all: Map<String, File> get() = names

    /**
     * The files of one download (each with its path from the download's own folder) stay together:
     * libtorrent looks for some of them beside the others. A file of [folder] keeps its place in it;
     * one kept elsewhere goes by its own path. When a name is taken by another file, they all go in
     * a folder of their own.
     */
    fun add(kind: String, folder: File, files: List<Pair<File, String>>) {
        val base = folder.canonicalPath + File.separator
        val paths = LinkedHashMap<String, File>()
        for ((f, path) in files) {
            val own = f.canonicalPath.takeIf { it.startsWith(base) }?.removePrefix(base) ?: path
            paths[generateSequence(1) { it + 1 }.map { numbered(it, own) }.first { paths[it] == null || paths[it] == f }] = f
        }
        names += generateSequence(1) { it + 1 }.map { n -> paths.mapKeys { (path, _) -> "transferts/$kind/" + numbered(n, path) } }
            .first { all -> all.all { (name, f) -> names[name] == null || names[name] == f } }
    }

    private fun numbered(n: Int, path: String) = if (n == 1) path else "$n/$path"
}
