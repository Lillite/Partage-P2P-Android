package fr.lillite.partage.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File

/**
 * « Delete after extraction » for an archive a torrent of the list still uses: moving it away would
 * break the sharing of that torrent. It waits here, across restarts, and goes to the trash once no
 * torrent uses it any more.
 */
class HeldArchives(
    /** One path per line. */
    private val file: File,
    /** Paths used by the torrents, null when they cannot be told (BitTorrent stopped). */
    private val inUse: () -> Set<String>?,
    /** The archives eMule downloaded, which wait for no torrent when BitTorrent is stopped. */
    private val emuleDir: () -> File,
    /** False when the file could not be moved to the trash. */
    private val trash: (File) -> Boolean,
) {
    private var held: Set<String> = runCatching { file.readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())

    /** [archive] was unpacked and the user wants it deleted: now, or once its torrent is gone. */
    @Synchronized fun unpacked(archive: File) {
        val used = inUse()
        val wait = if (used != null) used.uses(archive) else !archive.startsWith(emuleDir())
        if (wait) {
            Journal.i(TAG, "Archive gardée tant que son torrent est dans la liste : ${archive.name}")
            keep(held + archive.absolutePath)
        } else {
            trash(archive)
        }
    }

    /** The archives whose torrent left the list go to the trash; none when [wanted] is off now (the user keeps them). */
    @Synchronized fun sweep(wanted: Boolean) {
        if (held.isEmpty()) return
        if (!wanted) return keep(emptySet())
        val used = inUse() ?: return
        // one that is not there any more was moved or deleted with its torrent: nothing left to do
        keep(held.filter { path -> File(path).let { it.isFile && (used.uses(it) || !trash(it)) } }.toSet())
    }

    private fun keep(paths: Set<String>) {
        if (paths == held) return
        held = paths
        runCatching { file.writeTextAtomically(paths.joinToString("\n")) }.onFailure { Journal.w(TAG, "Archives en attente non enregistrées", it) }
    }

    private fun Set<String>.uses(f: File) = f.absolutePath in this || runCatching { f.canonicalPath }.getOrNull() in this

    private companion object { const val TAG = "Fichiers" }
}
