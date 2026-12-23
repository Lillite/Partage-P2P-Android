package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.bittorrent.FilePriority

/** LF-1 to LF-3: another client's file choices laid on libtorrent's files (pad files included). */
object ImportLayout {
    /**
     * [given] has one entry per file of libtorrent ([count]) or one per real file (pad files left out,
     * as Transmission and µTorrent count them). Any other size is ignored (null: all normal).
     */
    fun priorities(given: List<FilePriority>?, count: Int, pads: Set<Int>): List<FilePriority>? {
        given ?: return null
        if (given.size == count) return given
        if (given.size == count - pads.size) {
            val it = given.iterator()
            return List(count) { i -> if (i in pads) FilePriority.SKIP else it.next() }
        }
        // libtorrent's own rule: a shorter list leaves the files after it at the normal priority
        return List(count) { i -> given.getOrNull(i) ?: if (i in pads) FilePriority.SKIP else FilePriority.NORMAL }
    }

    /**
     * The content's top folder renamed to [rootName] (µTorrent keeps the renamed folder in « path »):
     * each path gets the new first part; a single file gets the new name. Empty = nothing renamed.
     */
    fun renames(rootName: String, paths: List<String>, pads: Set<Int>): Map<Int, String> {
        val root = rootName.trim().trim('/')
        if (root.isEmpty() || '/' in root || root in setOf(".", "..")) return emptyMap()
        val single = paths.size - pads.size == 1 && paths.withIndex().none { (i, p) -> i !in pads && '/' in p }
        return paths.withIndex().filter { it.index !in pads }.associate { (i, p) ->
            i to if (single) root else root + "/" + p.substringAfter('/')
        }.filterValues { it.isNotEmpty() }.filter { (i, v) -> v != paths[i] }
    }
}
