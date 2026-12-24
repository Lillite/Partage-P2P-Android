package fr.lillite.partage.bittorrent

/**
 * LF-15: one file of a torrent of the list, as swarm merging sees it. [root] is its BitTorrent v2
 * file root (hex), null for a v1 file; [done] its bytes on disk, [path] where they are.
 */
data class MergeFile(
    val torrent: String,
    val index: Int,
    val offset: Long,
    val size: Long,
    val name: String,
    val root: String?,
    val done: Long,
    val path: String,
    /** Whether the user wants this file (its priority is not « skip »). */
    val wanted: Boolean = true,
    /**
     * Whether pieces may be written into it: not while its torrent is paused, sending only (disk
     * full, added in place) or checked; libtorrent writes a piece given before checking it.
     */
    val canTake: Boolean = true,
)

/** A file of [target] that can be filled from the same file, complete, in [source]. */
data class MergePair(val target: MergeFile, val source: MergeFile)

/**
 * LF-15, after BiglyBT's « swarm merging »: two torrents of the list holding the same file share
 * the pieces already checked. The data is only a proposal: libtorrent checks every piece it is
 * given against the target's own hashes, so a false match costs a read, never a byte of the target.
 */
object SwarmMerge {
    /** Files smaller than this are never matched by size: too many equal sizes by chance. */
    const val MIN_SIZE = 1L shl 20

    /**
     * The pairs to fill: a [target] file not complete (wanted, unless [allCopies]) and a
     * [source] file complete in another torrent, of the same size (within [tolerance] bytes) and,
     * with [sameName], of the same name. Two v2 files match only by their file root, exactly.
     */
    @Suppress("LongParameterList") // the four settings of the page and the pairs already refused
    fun pairs(files: List<MergeFile>, sameName: Boolean, tolerance: Long, allCopies: Boolean, refused: Set<String> = emptySet()): List<MergePair> {
        val complete = files.filter { it.done >= it.size && it.size >= MIN_SIZE }
        // a file another torrent uses too (a cross-seed of it) is never written into: a false match would spoil both
        val shared = files.groupBy { it.path }.filterValues { l -> l.map { it.torrent }.distinct().size > 1 }.keys
        return files.filter { needs(it, allCopies) && it.path !in shared }.mapNotNull { t ->
            complete.firstOrNull { s ->
                val p = MergePair(t, s)
                s.torrent != t.torrent && matches(t, s, sameName, tolerance) && key(p) !in refused && contentKey(p) !in refused
            }
                ?.let { MergePair(t, it) }
        }
    }

    /** The name of a pair, to remember it was refused. */
    fun key(p: MergePair): String = "${p.target.torrent}:${p.target.index}<${p.source.torrent}:${p.source.index}"

    /**
     * The name of what the pair's source holds, when it is a v2 file: the same bytes under its file
     * root, wherever they are. A target that refused them refuses every other copy of them too
     * (another torrent that got them from the first, a cross-seed); null for a v1 source.
     */
    fun contentKey(p: MergePair): String? = p.source.root?.let { "${p.target.torrent}:${p.target.index}<root:${it.lowercase()}" }

    private fun needs(t: MergeFile, allCopies: Boolean): Boolean = t.canTake && t.done < t.size && t.size >= MIN_SIZE && (t.wanted || allCopies)

    private fun matches(t: MergeFile, s: MergeFile, sameName: Boolean, tolerance: Long): Boolean {
        if (t.root != null && s.root != null) return t.root.equals(s.root, ignoreCase = true)
        val size = if (tolerance <= 0) t.size == s.size else kotlin.math.abs(t.size - s.size) <= tolerance
        return size && (!sameName || t.name.equals(s.name, ignoreCase = true))
    }

    /**
     * The target pieces lying wholly in [f] (pieces of [pieceLength] bytes, the torrent [total]
     * bytes long): only those can be made from the file alone. Its start in the file is
     * `piece * pieceLength - f.offset`.
     */
    fun piecesIn(f: MergeFile, pieceLength: Int, total: Long): IntRange {
        val first = ((f.offset + pieceLength - 1) / pieceLength).toInt()
        val end = f.offset + f.size
        // the last piece of the torrent may be shorter and still end inside the file
        val last = if (end == total) ((total - 1) / pieceLength).toInt() else (end / pieceLength).toInt() - 1
        return first..last
    }

    /** The length of piece [p] (the last one of the torrent may be shorter). */
    fun pieceLength(p: Int, pieceLength: Int, total: Long): Int = minOf(pieceLength.toLong(), total - p.toLong() * pieceLength).toInt()
}
