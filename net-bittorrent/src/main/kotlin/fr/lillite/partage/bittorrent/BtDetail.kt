package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts

/** One connected peer, as shown in the Peers tab. */
data class PeerRow(
    val address: String,
    val client: String,
    /** Short qBittorrent-style flags, for example "D U E P" (see [PeerFlags.legend]). */
    val flags: String,
    val source: String,
    /** Transport: TCP, µTP, I2P, WebTorrent (WebRTC) or web seed, plus « percé » after a holepunch. */
    val connection: String,
    /** « chiffré (RC4) », « en-tête chiffré », « TLS » or « en clair ». */
    val encryption: String = "",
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
    /** A public tracker the app added (the torrent did not bring it). */
    val addedByApp: Boolean = false,
    /** LD-2: complete sources, peers downloading, and times downloaded the tracker knows (-1 = unknown). */
    val complete: Int = -1,
    val incomplete: Int = -1,
    val downloaded: Int = -1,
    /** LD-2: last answer of this tracker (ms), 0 = none this session. */
    val lastReplyAt: Long = 0,
)

data class FileRow(
    val index: Int,
    val path: String,
    val size: Long,
    val done: Long,
    val priority: FilePriority,
    /** Copies of the file in the swarm, the lowest over its pieces (LB-28); -1 = unknown. */
    val availability: Float = -1f,
) {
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
    /** Complete magnet link: every tracker of the torrent. */
    val magnet: String?,
    /** Short magnet link: the torrent's own trackers and the 20 best public ones. */
    val magnetShort: String? = null,
    /** Public trackers resting for this torrent (they know nobody for it; back in 24 h or when it lacks peers). */
    val restingTrackers: Int = 0,
    /** OPT-18: what holds the download back now; null when there is no speed to explain. */
    val brake: SpeedBrake? = null,
) {
    companion object { const val MAP_CELLS = 600 }
}

object PeerFlags {
    /** Read each time: it follows the engine language (CF-62). */
    val legend: List<Pair<String, String>> get() = listOf(
        "D" to Texts.get("bt.btDetail.receptionCoursPair"),
        "d" to Texts.get("bt.btDetail.veutRecevoirPair"),
        "U" to Texts.get("bt.btDetail.envoiCoursEnvoie"),
        "u" to Texts.get("bt.btDetail.pairVeutRecevoir"),
        "O" to Texts.get("bt.btDetail.envoiOptimisteDecouvrir"),
        "S" to "pair au ralenti (snubbed)",
        "I" to Texts.get("bt.btDetail.connexionEntrante"),
        "E" to Texts.get("bt.btDetail.chiffreeToutFlux"),
        "P" to "µTP",
        "2" to Texts.get("bt.btDetail.reseauAnonyme"),
        "W" to Texts.get("bt.btDetail.webtorrentPairNavigateur"),
        "h" to Texts.get("bt.btDetail.connexionObtenuePercage"),
        "X" to Texts.get("bt.btDetail.pairTrouvePex"),
        "H" to Texts.get("bt.btDetail.pairTrouveDht"),
        "L" to Texts.get("bt.btDetail.pairReseauLocal"),
        "T" to Texts.get("bt.btDetail.pairDonneTracker"),
        "K" to Texts.get("bt.btDetail.pairVeutRien"),
    )

    // peer_info flag bits (libtorrent 2.1 peer_info.hpp; RTC is our patch 0002, SECOND_PATH our patch 0025).
    const val OUTGOING = 1 shl 5
    const val HANDSHAKE = 1 shl 6
    const val CONNECTING = 1 shl 7
    const val HOLEPUNCHED = 1 shl 15
    const val I2P = 1 shl 16
    const val UTP = 1 shl 17
    const val SSL = 1 shl 18
    const val RC4 = 1 shl 19
    const val HEADER_ONLY = 1 shl 20
    const val RTC = 1 shl 21

    /** VT-T15: reached through the mobile network beside the Wi-Fi (our patch 0025). */
    const val SECOND_PATH = 1 shl 22

    /** Transport shown for a WebRTC peer, and for a web seed (not a peer). */
    const val WEBTORRENT = "WebTorrent"
    const val WEB_SEED = "web seed"

    /** Transport of a standard BitTorrent connection. */
    fun transport(flags: Int): String = when {
        flags and I2P != 0 -> "I2P"
        flags and RTC != 0 -> WEBTORRENT
        flags and UTP != 0 -> "µTP"
        flags and SECOND_PATH != 0 -> Texts.get("bt.btDetail.tcpMobile")
        else -> "TCP"
    } + if (flags and HOLEPUNCHED != 0) Texts.get("bt.btDetail.perce") else ""

    fun encryption(flags: Int): String = when {
        flags and SSL != 0 -> "TLS"
        flags and RC4 != 0 -> Texts.get("bt.btDetail.chiffre")
        flags and HEADER_ONLY != 0 -> Texts.get("bt.btDetail.teteChiffre")
        flags and I2P != 0 -> Texts.get("bt.btDetail.chiffre2")
        flags and RTC != 0 -> Texts.get("bt.btDetail.chiffreDtls")
        else -> "en clair"
    }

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
        if (f(RC4) || f(HEADER_ONLY)) out.append("E ")
        if (f(UTP)) out.append("P ")
        if (f(I2P)) out.append("2 ")
        if (f(RTC)) out.append("W ")
        if (f(HOLEPUNCHED)) out.append("h ")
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
