package fr.lillite.partage.core.files

import java.io.File

/**
 * BU-78: a folder on a memory card or a USB key. Android shows a card under « /storage/1A2B-3C4D »; a key that
 * only some apps may read stays under « /mnt/media_rw/1A2B-3C4D ». [inside] is the rest of the path.
 */
data class RemovablePath(val root: String, val volume: String, val inside: String) {
    companion object {
        private val shape = Regex("^((?:/storage|/mnt/media_rw)/([^/]+))(?:/(.*))?$")

        /** The group of the apps that may read « /mnt/media_rw »: given when the app starts, by the permission to all files. */
        private const val EXTERNAL_STORAGE_GROUP = "1077"

        /** Whether this process may read the keys, from the lines of « /proc/self/status ». */
        fun readable(status: List<String>): Boolean =
            status.firstOrNull { it.startsWith("Groups:") }.orEmpty().removePrefix("Groups:").trim().split(' ').contains(EXTERNAL_STORAGE_GROUP)

        /** Null for the storage of the phone. */
        fun of(path: String): RemovablePath? {
            val (root, volume, inside) = shape.find(path)?.destructured ?: return null
            return if (volume == "emulated" || volume == "self") null else RemovablePath(root, volume, inside.trim('/'))
        }
    }
}

/**
 * The largest file a storage holds. Many cards and keys are sold in FAT32, which stops just under 4 GiB: a
 * longer file fails in the middle, hours later. Android tells the kind only in its list of mounts.
 */
object FileLimit {
    const val FAT32 = 4_294_967_295L

    /** The largest file in [folder], null when there is no limit to fear, or when it is not known. */
    fun of(folder: File): Long? = of(folder.absolutePath, runCatching { File("/proc/self/mounts").readLines() }.getOrDefault(emptyList()))

    internal fun of(path: String, mounts: List<String>): Long? {
        val volume = RemovablePath.of(path)?.volume ?: return null
        // the real kind is the one of its own mount, not the « fuse » that Android puts over it
        return FAT32.takeIf { mounts.any { line -> line.split(' ').let { it.size > 2 && it[1].endsWith("/$volume") && it[2] == "vfat" } } }
    }
}
