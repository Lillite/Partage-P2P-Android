package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentBuilder
import org.libtorrent4j.swig.create_flags_t
import java.io.File
import java.net.InetAddress
import java.time.DayOfWeek
import java.time.LocalDateTime

/**
 * Alternative rate limits on a timetable, like the "turtle" mode of desktop clients.
 * Minutes count from midnight; a window that ends before it starts runs overnight.
 */
@Serializable
data class RateSchedule(
    val enabled: Boolean = false,
    val fromMinute: Int = 8 * 60,
    val toMinute: Int = 20 * 60,
    /** ISO days, 1 = Monday … 7 = Sunday. */
    val days: Set<Int> = (1..7).toSet(),
) {
    fun isActive(now: LocalDateTime): Boolean {
        if (!enabled || fromMinute == toMinute) return false
        val m = now.hour * 60 + now.minute
        return if (fromMinute < toMinute) {
            now.dayOfWeek.value in days && m in fromMinute until toMinute
        } else {
            // Overnight: the evening part belongs to today, the morning part to the day before.
            (m >= fromMinute && now.dayOfWeek.value in days) ||
                (m < toMinute && now.dayOfWeek.minus(1).value in days)
        }
    }

    companion object {
        fun dayLabel(d: Int) = when (DayOfWeek.of(d)) {
            DayOfWeek.MONDAY -> "lun."; DayOfWeek.TUESDAY -> "mar."; DayOfWeek.WEDNESDAY -> "mer."
            DayOfWeek.THURSDAY -> "jeu."; DayOfWeek.FRIDAY -> "ven."; DayOfWeek.SATURDAY -> "sam."
            DayOfWeek.SUNDAY -> "dim."
        }
    }
}

/** One blocked address range, inclusive. */
data class IpRange(val first: InetAddress, val last: InetAddress)

/**
 * Reads block lists in the formats desktop clients accept: eMule `ipfilter.dat`
 * (`a - b , level , label`, blocked when level < 128), PeerGuardian `.p2p` (`label:a-b`),
 * CIDR (`10.0.0.0/8`, IPv4 and IPv6) and single addresses. Comments start with `#` or `//`.
 */
object IpFilterParser {
    fun parse(text: String): List<IpRange> = text.lineSequence().mapNotNull { parseLine(it) }.toList()

    fun parseLine(raw: String): IpRange? {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return null
        // eMule .dat
        if (line.contains(',')) {
            val parts = line.split(',').map { it.trim() }
            val level = parts.getOrNull(1)?.toIntOrNull()
            if (level != null && level >= 128) return null
            return range(parts[0])
        }
        // PeerGuardian .p2p: the label may itself contain ':', the range follows the last one.
        // IPv6 addresses contain ':' too, so try the whole line first.
        range(line)?.let { return it }
        val cut = line.lastIndexOf(':')
        if (cut > 0) return range(line.substring(cut + 1))
        return null
    }

    private fun range(s: String): IpRange? {
        val t = s.trim()
        if (t.contains('/')) return cidr(t)
        val dash = t.indexOf('-')
        if (dash > 0) {
            val a = addr(t.substring(0, dash)) ?: return null
            val b = addr(t.substring(dash + 1)) ?: return null
            if (a.address.size != b.address.size) return null
            return if (compare(a, b) <= 0) IpRange(a, b) else IpRange(b, a)
        }
        return addr(t)?.let { IpRange(it, it) }
    }

    private fun cidr(s: String): IpRange? {
        val (ip, bitsText) = s.split('/', limit = 2).let { it[0] to it[1] }
        val base = addr(ip) ?: return null
        val bytes = base.address
        val bits = bitsText.trim().toIntOrNull()?.takeIf { it in 0..bytes.size * 8 } ?: return null
        val lo = bytes.copyOf(); val hi = bytes.copyOf()
        for (i in bytes.indices) {
            val keep = (bits - i * 8).coerceIn(0, 8)
            val mask = (0xFF shl (8 - keep)) and 0xFF
            lo[i] = (bytes[i].toInt() and mask).toByte()
            hi[i] = (bytes[i].toInt() and mask or (mask.inv() and 0xFF)).toByte()
        }
        return IpRange(InetAddress.getByAddress(lo), InetAddress.getByAddress(hi))
    }

    /** Literal addresses only: never resolves a host name. Leading zeros (eMule style) are dropped. */
    private fun addr(s: String): InetAddress? {
        val t = s.trim()
        if (t.isEmpty()) return null
        return if (t.contains(':')) {
            if (!t.all { it.isLetterOrDigit() || it == ':' || it == '.' }) null
            else runCatching { InetAddress.getByName(t) }.getOrNull()
        } else {
            val parts = t.split('.')
            if (parts.size != 4) return null
            val b = parts.map { p -> p.toIntOrNull()?.takeIf { it in 0..255 } ?: return null }
            InetAddress.getByAddress(ByteArray(4) { b[it].toByte() })
        }
    }

    fun compare(a: InetAddress, b: InetAddress): Int {
        val x = a.address; val y = b.address
        if (x.size != y.size) return x.size - y.size
        for (i in x.indices) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return 0
    }
}

enum class TorrentVersion(private val labelKey: String) {
    HYBRID("bt.torrentVersion.hybrid.label"),
    V1("bt.btTools.compatibiliteMaximale"),
    V2("bt.torrentVersion.v2.label"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/** What the user fills in on the "Create a torrent" screen. */
data class CreateRequest(
    val source: File,
    val trackers: List<List<String>> = emptyList(),
    val webSeeds: List<String> = emptyList(),
    val comment: String = "",
    val creator: String = "Partage P2P",
    val isPrivate: Boolean = false,
    val version: TorrentVersion = TorrentVersion.HYBRID,
    /** Bytes; 0 picks a size suited to the content. */
    val pieceSize: Int = 0,
    val includeModificationTimes: Boolean = false,
    val skipHidden: Boolean = true,
    /**
     * Adds every working public tracker, one per tier, after the ones above (public torrents only,
     * and only when the "public trackers in created torrents" setting is on).
     */
    val addPublicTrackers: Boolean = true,
    /** The "source" key of the info dictionary (cross-seeding tag asked by private trackers). */
    val sourceTag: String = "",
    /** Writes the creation date (off: the file says nothing about when it was made). */
    val includeCreationDate: Boolean = true,
    /** Symbolic links are kept as links instead of their content (libtorrent "symlinks"). */
    val symlinks: Boolean = false,
    /** v1 only: files aligned on pieces with pad files, as v2 does (libtorrent "canonical_files"). */
    val canonicalFiles: Boolean = false,
    /** Leaves out the executable and hidden attributes of files (libtorrent "no_attributes"). */
    val noAttributes: Boolean = false,
    /** DHT nodes written in the file, "host:port" (public torrents only: never for a private one). */
    val dhtNodes: List<String> = emptyList(),
    /** BEP 38: v1 info hashes (40 hex characters) of torrents sharing files with this one. */
    val similar: List<String> = emptyList(),
    /** BEP 38: collection names this torrent belongs to. */
    val collections: List<String> = emptyList(),
    /** Absolute paths (files or folders) under [source] left out of the torrent. */
    val excluded: Set<String> = emptySet(),
    /**
     * When set, only these files (absolute paths) under [source] go in the torrent: the files shared
     * from another app, or those checked on the screen. Safer than [excluded] for a big folder: a
     * file the screen never listed cannot slip in.
     */
    val included: Set<String>? = null,
    /**
     * LF-7: patterns of files left out (« *.nfo », « Thumbs.db », « Extras/ »), as for the add
     * (ExcludePatterns): a pattern with a slash looks at the path under [source], one without at the name.
     */
    val excludePatterns: List<String> = emptyList(),
    /** When the new torrent is shared at once: super-seeding (initial seeding), category and tags. */
    val seedSuperSeeding: Boolean = false,
    val seedCategory: String = "",
    val seedTags: Set<String> = emptySet(),
)

/** Pure rules of the "Create a torrent" screen, tested without libtorrent. */
object CreateRules {
    private val trackerSchemes = listOf("udp://", "http://", "https://", "wss://")
    private val seedSchemes = listOf("http://", "https://")
    private val hex40 = Regex("[0-9a-fA-F]{40}")

    /**
     * The piece size libtorrent 2.x picks by itself (create_torrent with piece_size 0): about
     * sqrt(total) * 10 bytes, from 16 KiB up to 16 MiB.
     */
    fun autoPieceSize(totalSize: Long): Int {
        val table = longArrayOf(2_684_355, 10_737_418, 42_949_673, 171_798_692, 687_194_767, 2_748_779_069, 10_995_116_278, 43_980_465_111, 175_921_860_444, 703_687_441_777)
        var i = 0
        for (limit in table) { if (limit >= totalSize) break; i++ }
        return (16 * 1024) shl i
    }

    /** Pieces of a torrent of [totalSize] bytes cut in [pieceSize] (0 = automatic). */
    fun pieceCount(totalSize: Long, pieceSize: Int): Long {
        val p = (if (pieceSize > 0) pieceSize else autoPieceSize(totalSize)).toLong()
        return if (totalSize <= 0) 0 else (totalSize + p - 1) / p
    }

    private fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Tracker lines that no client can announce to (not udp, http, https or wss). */
    fun invalidTrackers(text: String): List<String> = lines(text).filter { l -> trackerSchemes.none { l.startsWith(it, ignoreCase = true) } || l.length <= 8 }

    /** Web seed lines that are not http or https addresses. */
    fun invalidWebSeeds(text: String): List<String> = lines(text).filter { l -> seedSchemes.none { l.startsWith(it, ignoreCase = true) } || l.length <= 8 }

    /** "host:port" or "[ipv6]:port" → (host, port), null when it is not one. */
    fun parseNode(line: String): Pair<String, Int>? {
        val l = line.trim()
        val host: String
        val portText: String
        if (l.startsWith("[")) {
            host = l.substringAfter('[').substringBefore(']')
            portText = l.substringAfter("]:", "")
        } else {
            if (l.count { it == ':' } != 1) return null
            host = l.substringBefore(':'); portText = l.substringAfter(':')
        }
        val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        return host to port
    }

    fun invalidNodes(text: String): List<String> = lines(text).filter { parseNode(it) == null }

    fun invalidSimilar(text: String): List<String> = lines(text).filter { !hex40.matches(it) }

    /** Whether libtorrent may put [path] in the torrent: hidden names and excluded paths stay out. */
    fun accepts(path: String, excluded: Set<String>, skipHidden: Boolean): Boolean =
        Filter(null, excluded, null, skipHidden).accepts(path)

    /**
     * The file filter given to libtorrent, built once per creation: it is asked for every file and
     * folder, so each answer walks up the path's folders with set lookups (never a scan of the list).
     * [root] (the chosen file or folder) is always accepted, even when its name is hidden.
     */
    class Filter(
        root: String?,
        excluded: Set<String>,
        included: Set<String>?,
        private val skipHidden: Boolean,
        patterns: List<String> = emptyList(),
    ) {
        private val patterns = patterns.map { it.trim() }.filter { it.isNotEmpty() }
        private val folderPatterns = this.patterns.filter { it.endsWith('/') }
        private val root = root?.let { File(it).absolutePath.trimEnd('/') }
        private val excluded = excluded.mapTo(HashSet()) { File(it).absolutePath.trimEnd('/') }
        private val includedFiles = included?.mapTo(HashSet()) { File(it).absolutePath }
        /** Every folder that holds an included file, so that libtorrent walks down to it. */
        private val includedDirs = includedFiles?.let { files ->
            HashSet<String>().also { dirs -> files.forEach { var p = File(it).parent; while (p != null && dirs.add(p)) p = File(p).parent } }
        }

        fun accepts(path: String): Boolean {
            val f = File(path).absoluteFile
            val abs = f.path.trimEnd('/')
            if (abs == root) return true
            if (skipHidden && f.name.startsWith(".")) return false
            if (patternExcluded(abs)) return false
            if (excluded.isNotEmpty()) {
                var p: String? = abs
                while (p != null && p != root) { if (p in excluded) return false; p = File(p).parent }
            }
            val files = includedFiles ?: return true
            return abs in files || includedDirs!!.contains(abs)
        }

        /** LF-7: a folder pattern (« Extras/ ») also matches the folder itself, so libtorrent skips it whole. */
        private fun patternExcluded(abs: String): Boolean {
            if (patterns.isEmpty() || root == null || !abs.startsWith("$root/")) return false
            val rel = abs.removePrefix("$root/")
            return ExcludePatterns.matches(rel, patterns) || ExcludePatterns.matches("$rel/x", folderPatterns)
        }
    }

    /** LF-7: the files (paths under the chosen folder) that [patterns] leave out, shown before the creation. */
    fun excludedByPatterns(relativePaths: List<String>, patterns: List<String>): List<String> {
        val p = patterns.map { it.trim() }.filter { it.isNotEmpty() }
        if (p.isEmpty()) return emptyList()
        return relativePaths.filter { ExcludePatterns.matches(it, p) }
    }

    /** What is left out when only [keep] of [all] files are wanted. */
    fun excludedFor(all: Collection<String>, keep: Set<String>): Set<String> = all.filterTo(LinkedHashSet()) { it !in keep }

    /**
     * Enforces the private-torrent rule whatever the screen sent: a private torrent never gets
     * public trackers nor DHT nodes (its peers must come from its own tracker only).
     */
    fun sanitize(req: CreateRequest): CreateRequest = if (!req.isPrivate) req else req.copy(addPublicTrackers = false, dhtNodes = emptyList())

    /** Of several shared files, the folder they all sit in, or null when they are in different folders. */
    fun commonFolder(paths: List<String>): String? {
        if (paths.isEmpty()) return null
        val parents = paths.map { File(it).absoluteFile.parent ?: return null }.toSet()
        return parents.singleOrNull()
    }
}

object TorrentCreator {
    /** Piece sizes offered in the UI, 16 KiB to 64 MiB. */
    val pieceSizes: List<Int> = (14..26).map { 1 shl it }

    /**
     * Builds the .torrent. [progress] gets (piece, total) while hashing. [cancelled] is checked
     * while files are listed; hashing itself runs to the end (no exception may cross the native
     * callback). Runs for a while on big folders: call it off the main thread.
     */
    fun create(req: CreateRequest, cancelled: () -> Boolean = { false }, progress: (Int, Int) -> Unit = { _, _ -> }): ByteArray {
        require(req.source.exists()) { "Introuvable : ${req.source}" }
        var flags = create_flags_t()
        when (req.version) {
            TorrentVersion.V1 -> flags = flags.or_(TorrentBuilder.V1_ONLY)
            TorrentVersion.V2 -> flags = flags.or_(TorrentBuilder.V2_ONLY)
            TorrentVersion.HYBRID -> {}
        }
        if (req.includeModificationTimes) flags = flags.or_(TorrentBuilder.MODIFICATION_TIME)
        if (req.symlinks) flags = flags.or_(TorrentBuilder.SYMLINKS)
        if (req.canonicalFiles && req.version == TorrentVersion.V1) flags = flags.or_(TorrentBuilder.CANONICAL_FILES)
        if (req.noAttributes) flags = flags.or_(org.libtorrent4j.swig.create_torrent.no_attributes)
        val r = CreateRules.sanitize(req)
        val b = TorrentBuilder()
            .path(r.source)
            .flags(flags)
            .pieceSize(r.pieceSize)
            .comment(r.comment)
            .creator(r.creator)
            .setPrivate(r.isPrivate)
        // libtorrent writes the date only when it is above zero
        if (!r.includeCreationDate) b.creationDate(0)
        r.trackers.forEachIndexed { tier, urls -> urls.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addTracker(it, tier) } }
        r.webSeeds.map { it.trim() }.filter { it.startsWith("http://") || it.startsWith("https://") }.forEach { b.addUrlSeed(it) }
        r.dhtNodes.mapNotNull(CreateRules::parseNode).forEach { (h, p) -> b.addNode(org.libtorrent4j.Pair(h, p)) }
        r.similar.map { it.trim() }.filter { it.length == 40 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }
            .forEach { b.addSimilarTorrent(Sha1Hash.parseHex(it)) }
        r.collections.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addCollection(it) }
        val filter = CreateRules.Filter(r.source.absolutePath, r.excluded, r.included, r.skipHidden, r.excludePatterns)
        b.listener(object : TorrentBuilder.Listener {
            override fun accept(filename: String): Boolean =
                !cancelled() && filter.accepts(filename)
            override fun progress(piece: Int, total: Int) { runCatching { progress(piece, total) } }
        })
        val out = TorrentFiles.withInfoSource(b.generate().entry().bencode(), r.sourceTag)
        if (cancelled()) throw CancellationException()
        return out
    }

    /** Parses "one tracker per line, blank line = new tier", the format of every desktop client. */
    fun tiers(text: String): List<List<String>> {
        val out = mutableListOf<MutableList<String>>(mutableListOf())
        text.lines().map { it.trim() }.forEach { l ->
            if (l.isEmpty()) { if (out.last().isNotEmpty()) out += mutableListOf<String>() } else out.last() += l
        }
        return out.filter { it.isNotEmpty() }
    }

    class CancellationException : RuntimeException(Texts.get("bt.btTools.creationAnnulee"))
}

/** Totals kept across restarts, for the statistics screen. */
@Serializable
data class BtStats(
    val allTimeDownload: Long = 0,
    val allTimeUpload: Long = 0,
    val sessionDownload: Long = 0,
    val sessionUpload: Long = 0,
    val downloadRate: Long = 0,
    val uploadRate: Long = 0,
    val dhtNodes: Long = 0,
    val peers: Int = 0,
    val blockedPeers: Int = 0,
    val wasted: Long = 0,
    val diskReadQueue: Long = 0,
    val diskWriteQueue: Long = 0,
    val altSpeedActive: Boolean = false,
    /** Bytes exchanged with trackers this session (announces, scrapes): the cost of the public trackers. */
    val trackerSent: Long = 0,
    val trackerReceived: Long = 0,
) {
    val allTimeRatio: Double get() = if (allTimeDownload == 0L) 0.0 else allTimeUpload.toDouble() / allTimeDownload
}
