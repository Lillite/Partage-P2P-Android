package fr.lillite.partage.core.backup

import kotlinx.serialization.Serializable

/** PN-27: what a backup holds, as read in it, for the user to see. */
@Serializable
data class BackupListing(
    /** When it was made; 0 = not said. */
    val at: Long,
    val bytes: Long,
    /** How many things are in it. */
    val parts: Int,
    val torrents: Int,
    val downloads: Int,
) {
    companion object {
        fun of(names: Collection<String>, at: Long, bytes: Long) = BackupListing(
            at, bytes, names.size,
            torrents = names.count { it.startsWith("fichiers/bittorrent/resume/") && it.endsWith(".resume") },
            downloads = names.count { it.startsWith("fichiers/ed2k/downloads/") && it.endsWith(".properties") },
        )
    }
}
