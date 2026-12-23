package fr.lillite.partage.bittorrent

import java.net.URI

/**
 * RS-29: web seeds of the public archives (BEP 19), for their torrents added as a magnet: the
 * magnet has no « url-list », so libtorrent only knows the peers. The Internet Archive serves every
 * item at `https://archive.org/download/<item>/<file>`, and its torrent's name is the item: one
 * web seed `https://archive.org/download/` (libtorrent adds the name and the path). Academic
 * Torrents keeps the whole .torrent, whose url-list holds the mirrors: [academicTorrentUrl].
 */
object WebMirrors {
    const val ARCHIVE_SEED = "https://archive.org/download/"

    /** Item names of the Internet Archive: letters, digits, « . », « - », « _ ». */
    private val ITEM = Regex("[A-Za-z0-9._-]{1,100}")

    private fun hosts(trackers: List<String>) = trackers.mapNotNull { runCatching { URI(it.trim()).host?.lowercase() }.getOrNull() }

    /** The torrent is the Internet Archive's own: one of its trackers (bt1, bt2… .archive.org). */
    fun isArchive(trackers: List<String>): Boolean = hosts(trackers).any { it == "archive.org" || it.endsWith(".archive.org") }

    fun isAcademic(trackers: List<String>): Boolean = hosts(trackers).any { it == "academictorrents.com" || it.endsWith(".academictorrents.com") }

    /**
     * The web seeds to add once the name is known (metadata received), none when they are there
     * already. Multi-file only: for one file libtorrent adds the file's name alone, and the item's
     * folder would be missing from the address (the Archive's torrents carry their _meta.xml: always several).
     */
    fun seedsFor(trackers: List<String>, name: String, have: List<String>, files: Int): List<String> {
        if (files < 2 || !isArchive(trackers) || !ITEM.matches(name)) return emptyList()
        return if (have.any { it.startsWith("https://archive.org/download") || it.startsWith("http://archive.org/download") }) emptyList() else listOf(ARCHIVE_SEED)
    }

    /** Where Academic Torrents keeps the .torrent of [hex] (its mirrors in url-list). */
    fun academicTorrentUrl(hex: String): String = "https://academictorrents.com/download/${hex.lowercase()}.torrent"

    /** The url-list of a .torrent (BEP 19), http and https only. */
    fun urlListOf(torrent: ByteArray): List<String> = runCatching {
        @Suppress("UNCHECKED_CAST")
        val top = fr.lillite.partage.bittorrent.i2p.Bencode.decode(torrent) as? Map<String, Any> ?: return emptyList()
        val list = when (val v = top["url-list"]) {
            is List<*> -> v.mapNotNull { (it as? ByteArray)?.toString(Charsets.UTF_8) }
            is ByteArray -> listOf(v.toString(Charsets.UTF_8))
            else -> emptyList()
        }
        list.map { it.trim() }.filter { it.startsWith("https://") || it.startsWith("http://") }.distinct().take(16)
    }.getOrDefault(emptyList())
}
