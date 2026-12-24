package fr.lillite.partage.core.media

/**
 * LG-16: the « movie hash » of OpenSubtitles: the file size plus the sum, as little-endian
 * 64-bit words, of its first and its last 64 KiB (wrapping), written as 16 hex digits. Only
 * these two ends are read, so a file still downloading is hashed as soon as they are there.
 */
object OpenSubtitlesHash {
    const val CHUNK = 64 * 1024

    /** [head] = the first [CHUNK] bytes, [tail] = the last [CHUNK] bytes (both the whole file if shorter). */
    fun of(size: Long, head: ByteArray, tail: ByteArray): String {
        require(size >= CHUNK) { "fichier trop petit pour l'empreinte OpenSubtitles" }
        require(head.size == CHUNK && tail.size == CHUNK) { "il faut les 64 Kio du début et de la fin" }
        var h = size
        h += sum(head)
        h += sum(tail)
        return java.lang.Long.toHexString(h).padStart(16, '0')
    }

    private fun sum(b: ByteArray): Long {
        val buf = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var s = 0L
        while (buf.remaining() >= 8) s += buf.long
        return s
    }

    /** Reads both ends of [file] and hashes them. */
    fun of(file: java.io.File): String = java.io.RandomAccessFile(file, "r").use { f ->
        val size = f.length()
        require(size >= CHUNK) { "fichier trop petit pour l'empreinte OpenSubtitles" }
        val head = ByteArray(CHUNK).also { f.readFully(it) }
        f.seek(size - CHUNK)
        val tail = ByteArray(CHUNK).also { f.readFully(it) }
        of(size, head, tail)
    }
}
