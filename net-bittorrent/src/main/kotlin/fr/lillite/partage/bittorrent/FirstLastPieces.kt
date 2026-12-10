package fr.lillite.partage.bittorrent

/** One file of a torrent, in bytes from the start of the torrent's data. */
data class FileSpan(val offset: Long, val size: Long, val pad: Boolean = false)

/**
 * Pieces to fetch first so each wanted file can be previewed early: those holding the first
 * and the last 1 % of the file (at least one piece at each end). Pad files, empty files and
 * files the user does not want are left alone.
 */
fun firstLastPieces(files: List<FileSpan>, wanted: List<Boolean>, pieceLength: Int, numPieces: Int): Set<Int> {
    if (pieceLength <= 0 || numPieces <= 0) return emptySet()
    val out = HashSet<Int>()
    for ((i, f) in files.withIndex()) {
        if (f.pad || f.size <= 0 || wanted.getOrElse(i) { true }.not()) continue
        val first = (f.offset / pieceLength).toInt()
        val last = ((f.offset + f.size - 1) / pieceLength).toInt().coerceAtMost(numPieces - 1)
        val span = last - first + 1
        val count = maxOf(1, (span + 99) / 100).coerceAtMost(span)
        for (k in 0 until count) { out += first + k; out += last - k }
    }
    return out
}
