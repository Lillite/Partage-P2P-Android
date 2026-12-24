package fr.lillite.partage.core.media

/**
 * LG-5: what plays next: the media files of the same torrent or folder after the current one,
 * in natural order (« Épisode 2 » before « Épisode 10 »), of the same kind (video after video).
 */
object PlayQueue {
    fun after(current: String, files: List<String>): List<String> {
        val video = SubtitleNeighbours.isVideo(current)
        val same = files.filter { if (video) SubtitleNeighbours.isVideo(it) else SubtitleNeighbours.isAudio(it) }
            .sortedWith { a, b -> natural(a, b) }
        val i = same.indexOf(current)
        return if (i < 0) emptyList() else same.drop(i + 1)
    }

    private val CHUNK = Regex("\\d+|\\D+")

    /**
     * Compares names piece by piece, numbers by value; the names without their extension first, as
     * file managers do (« essai.mkv » before « essai2.mkv »), then the extensions.
     */
    fun natural(a: String, b: String): Int {
        val stems = pieces(stem(a), stem(b))
        return if (stems != 0) stems else pieces(a.substring(stem(a).length), b.substring(stem(b).length))
    }

    private fun stem(s: String): String = s.lastIndexOf('.').let { if (it > 0) s.substring(0, it) else s }

    private fun pieces(a: String, b: String): Int {
        val x = CHUNK.findAll(a.lowercase()).map { it.value }.toList()
        val y = CHUNK.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]
            val q = y[i]
            val c = if (p[0].isDigit() && q[0].isDigit()) {
                p.trimStart('0').length.compareTo(q.trimStart('0').length).takeIf { it != 0 } ?: p.trimStart('0').compareTo(q.trimStart('0'))
            } else {
                p.compareTo(q)
            }
            if (c != 0) return c
        }
        return x.size.compareTo(y.size)
    }
}
