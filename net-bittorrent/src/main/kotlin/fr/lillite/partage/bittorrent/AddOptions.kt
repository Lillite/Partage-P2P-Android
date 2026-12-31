package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts

/** Priority of a file inside a torrent, as libtorrent understands it (0..7). */
enum class FilePriority(val value: Int, private val labelKey: String) {
    SKIP(0, "bt.addOptions.telecharger"),
    LOW(1, "bt.filePriority.low.label"),
    NORMAL(4, "bt.filePriority.normal.label"),
    HIGH(6, "bt.filePriority.high.label"),
    MAX(7, "bt.filePriority.max.label");
    val label: String get() = Texts.get(labelKey)


    companion object {
        fun of(v: Int) = entries.lastOrNull { v >= it.value } ?: SKIP
    }
}

/** Choices made on the add screen. Null fields keep the engine's defaults. */
data class AddOptions(
    val savePath: String? = null,
    /** One entry per file of the torrent, in torrent order. */
    val filePriorities: List<FilePriority>? = null,
    val startPaused: Boolean = false,
    val sequential: Boolean = false,
    /** Trust the files already on disk without checking them (seed mode). */
    val skipHashCheck: Boolean = false,
    val topOfQueue: Boolean = false,
    /** Bytes per second, 0 = no limit of its own. */
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
    val superSeeding: Boolean = false,
    val category: String = "",
    val tags: Set<String> = emptySet(),
    /** Where the torrent was found, kept in the history (search, DHT, site, RSS, link, file…). */
    val origin: TorrentOrigin = TorrentOrigin.UNKNOWN,
    /** Search source, site, feed… */
    val originDetail: String = "",
    /** File index to its new path inside the torrent (LB-2, LB-3, from [BtLayout.renames]). */
    val renames: Map<Int, String> = emptyMap(),
    /** Connections and upload slots of this torrent, null = the general setting (LB-5). */
    val maxConnections: Int? = null,
    val maxUploads: Int? = null,
    /** First and last pieces first, null = the general setting (LB-4). */
    val firstLast: Boolean? = null,
    /** Ratio and sharing time of this torrent, null = the general setting (LB-5). */
    val ratioTarget: Float? = null,
    val seedMinutes: Int? = null,
    /** LC-11: when this torrent stops by itself, null = the general setting. */
    val stopCondition: StopCondition? = null,
    /** LC-8, LC-9: what happens once complete, null = the general setting. */
    val endAction: EndAction? = null,
    /** LH-14: through the Tribler tunnels, with this many relays (1 to 3); 0 = in the clear; null = « Nouveaux torrents anonymes ». */
    val anonymousHops: Int? = null,
    /**
     * LF-16: the files are already in [savePath] (cross-seed): no rule, category or incomplete folder,
     * no « .!pp » suffix, so that libtorrent checks the files where they are.
     */
    val inPlace: Boolean = false,
    /**
     * LF-1 to LF-3: the files are where another client left them: no rule, category or incomplete
     * folder moves them, no « .!pp » suffix and no exclusion pattern changes what it chose.
     */
    val keepPlace: Boolean = false,
    /**
     * OPT-20: a speed trial ([SpeedTrial]): downloaded for a minute, then removed with its files. Not in
     * the history, no copy of its .torrent, no space reserved; one cut short is removed at the next start.
     */
    val trial: Boolean = false,
)

data class TorrentFileEntry(val index: Int, val path: String, val size: Long, val padding: Boolean)

/** What the add screen shows before the torrent is added. */
data class TorrentPreview(
    val id: String,
    val v1Hash: String?,
    val v2Hash: String?,
    val name: String,
    val totalSize: Long,
    val pieceLength: Int,
    val pieces: Int,
    /** Private flag, or a known private tracker even without it (see PrivateTrackers). */
    val isPrivate: Boolean,
    /** Trackers of the .torrent. */
    val trackers: List<String> = emptyList(),
    val files: List<TorrentFileEntry>,
    /** Bencoded .torrent, kept so that adding needs no second download. */
    val torrentBytes: ByteArray,
) {
    val version: String get() = when {
        v1Hash != null && v2Hash != null -> "hybride (v1 + v2)"
        v2Hash != null -> "v2"
        else -> "v1"
    }
}

/** Result of an add: [duplicate] when the torrent was already there and only its trackers were merged. */
data class AddResult(val id: String, val duplicate: Boolean)
