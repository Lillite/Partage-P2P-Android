package fr.lillite.partage.bittorrent

import java.io.File

/** The files of a torrent removed while BitTorrent is stopped: libtorrent is not there to delete them. */
internal object StoppedRemoval {
    /** Deletes [files], then the folders left empty under [save], never [save] itself nor anything outside it. */
    fun delete(save: File, files: Collection<File>) {
        val root = save.absoluteFile.normalize()
        val folders = LinkedHashSet<File>()
        for (f in files) {
            val file = f.absoluteFile.normalize()
            if (file.isFile) file.delete()
            generateSequence(file.parentFile) { it.parentFile }
                .takeWhile { it != root && it.startsWith(root) }
                .forEach { folders += it }
        }
        // the deepest first: File.delete() refuses a folder that still holds something
        folders.sortedByDescending { it.path.length }.forEach { it.delete() }
    }
}
