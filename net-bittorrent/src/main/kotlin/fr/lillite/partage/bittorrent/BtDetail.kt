package fr.lillite.partage.bittorrent

/** One connected peer, as shown in the Peers tab. */
data class PeerRow(
    val address: String,
    val client: String,
    /** Short qBittorrent-style flags, for example "D U E P" (see [PeerFlags.legend]). */
    val flags: String,
    val source: String,
    val connection: String,
    val progress: Float,
    val downRate: Int,
    val upRate: Int,
    val downloaded: Long,
    val uploaded: Long,
)

data class TrackerRow(
    val url: String,
    val tier: Int,
    val working: Boolean,
    val updating: Boolean,
    val message: String,
    val fails: Int,
    /** Seconds until the next announce, or null when unknown. */
    val nextAnnounceIn: Long?,
)

data class FileRow(val index: Int, val path: String, val size: Long, val done: Long, val priority: FilePriority) {
    val progress: Float get() = if (size <= 0) 1f else (done.toFloat() / size).coerceIn(0f, 1f)
}

/** Everything the detail screen shows; built on demand, about once a second while the screen is open. */
data class BtDetail(
    val id: String,
    val v1Hash: String?,
    val v2Hash: String?,
    val pieceLength: Int,
    val pieces: Int,
    val piecesHave: Int,
    /** Pieces map squeezed into at most [MAP_CELLS] cells: share of each cell already downloaded (0..1). */
    val pieceMap: FloatArray,
    /** Same cells: lowest number of peers that have a piece of the cell. */
    val availabilityMap: IntArray,
    val distributedCopies: Float,
    val connectCandidates: Int,
    val lastSeenComplete: Long,
    val files: List<FileRow>,
    val peers: List<PeerRow>,
    val trackers: List<TrackerRow>,
    val webSeeds: List<String>,
    val magnet: String?,
) {
    companion object { const val MAP_CELLS = 600 }
}

object PeerFlags {
    val legend = listOf(
        "D" to "réception en cours (le pair nous envoie)",
        "d" to "on veut recevoir, le pair refuse pour l'instant",
        "U" to "envoi en cours (on envoie au pair)",
        "u" to "le pair veut recevoir, on refuse pour l'instant",
        "O" to "envoi optimiste (pour découvrir les pairs rapides)",
        "S" to "pair au ralenti (snubbed)",
        "I" to "connexion entrante",
        "E" to "chiffrée",
        "P" to "µTP",
        "X" to "pair trouvé par PEX",
        "H" to "pair trouvé par la DHT",
        "L" to "pair du réseau local (LSD)",
        "T" to "pair donné par un tracker",
        "K" to "le pair ne veut rien de nous",
    )

    fun of(flags: Int, source: Int): String {
        fun f(bit: Int) = flags and bit != 0
        val interesting = f(1); val choked = f(2); val remoteInterested = f(4); val remoteChoked = f(8)
        val out = StringBuilder()
        if (interesting && !remoteChoked) out.append("D ")
        if (interesting && remoteChoked) out.append("d ")
        if (remoteInterested && !choked) out.append("U ")
        if (remoteInterested && choked) out.append("u ")
        if (f(2048)) out.append("O ")
        if (f(4096)) out.append("S ")
        if (!f(32)) out.append("I ")
        if (f(1048576) || f(2097152)) out.append("E ")
        if (f(131072)) out.append("P ")
        if (source and 4 != 0) out.append("X ")
        if (source and 2 != 0) out.append("H ")
        if (source and 8 != 0) out.append("L ")
        if (source and 1 != 0) out.append("T ")
        if (!remoteInterested && !interesting) out.append("K ")
        return out.toString().trim()
    }

    fun source(source: Int): String = buildList {
        if (source and 1 != 0) add("tracker")
        if (source and 2 != 0) add("DHT")
        if (source and 4 != 0) add("PEX")
        if (source and 8 != 0) add("LSD")
        if (source and 16 != 0) add("reprise")
        if (source and 32 != 0) add("entrant")
    }.joinToString(", ").ifEmpty { "?" }
}
