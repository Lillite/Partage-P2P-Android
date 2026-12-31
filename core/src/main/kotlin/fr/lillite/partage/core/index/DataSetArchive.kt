package fr.lillite.partage.core.index

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream

/**
 * RS-95: a list of torrents may come compressed or packed, several times over (a .tar.gz of CSV
 * files, a zip of .torrent files, a .csv.bz2). Each layer is told by its magic bytes and opened as
 * a stream: nothing is unpacked on the disk, and each file inside is handed over in turn.
 * Zstandard and 7z are recognised and refused with a clear reason (a zstd decoder is still
 * to be chosen; 7z needs random access to the whole file).
 */
object DataSetArchive {
    enum class Layer { GZIP, BZIP2, XZ, ZSTD, SEVEN_Z, ZIP, TAR }

    /** A file met inside the layers: its path in the archive (empty for a plain stream) and its bytes, already unpacked. */
    class Entry(val path: String, val input: BufferedInputStream) {
        /** The first bytes, left unread. */
        fun head(size: Int = HEAD_BYTES): ByteArray = peek(input, size)
    }

    /** Refused because nothing here can read it as a stream. */
    class Unsupported(val layer: Layer, message: String) : IllegalArgumentException(message)

    /** The layer [head] starts with; null for a plain file. */
    fun layerOf(head: ByteArray): Layer? = when {
        starts(head, 0x1f, 0x8b) -> Layer.GZIP
        starts(head, 'B'.code, 'Z'.code, 'h'.code) -> Layer.BZIP2
        starts(head, 0xfd, '7'.code, 'z'.code, 'X'.code, 'Z'.code, 0) -> Layer.XZ
        starts(head, 0x28, 0xb5, 0x2f, 0xfd) -> Layer.ZSTD
        starts(head, '7'.code, 'z'.code, 0xbc, 0xaf, 0x27, 0x1c) -> Layer.SEVEN_Z
        starts(head, 'P'.code, 'K'.code, 3, 4) -> Layer.ZIP
        head.size >= TAR_MAGIC_AT + 5 && String(head, TAR_MAGIC_AT, 5, Charsets.US_ASCII) == "ustar" -> Layer.TAR
        else -> null
    }

    /**
     * Every plain file of [input], through up to [MAX_DEPTH] layers, each read once and in order. An
     * entry must be read before the next one is asked for; the stream of an entry inside an
     * archive is never closed by its reader (closing it leaves the archive open).
     */
    fun entries(input: InputStream, path: String = ""): Sequence<Entry> = sequence { walk(buffered(input), path, 0) }

    private suspend fun SequenceScope<Entry>.walk(input: BufferedInputStream, path: String, depth: Int) {
        val layer = layerOf(peek(input, HEAD_BYTES))
        when {
            layer == null -> yield(Entry(path, input))

            depth >= MAX_DEPTH -> throw IllegalArgumentException("Plus de $MAX_DEPTH couches de compression : fichier refusé")

            layer == Layer.ZIP -> ZipArchiveInputStream(input).let { zip ->
                for (e in generateSequence { zip.nextEntry }) {
                    if (!e.isDirectory && zip.canReadEntryData(e)) walk(buffered(Shield(zip)), join(path, e.name), depth + 1)
                }
            }

            layer == Layer.TAR -> TarArchiveInputStream(input).let { tar ->
                for (e in generateSequence { tar.nextEntry }) {
                    if (e.isFile) walk(buffered(Shield(tar)), join(path, e.name), depth + 1)
                }
            }

            else -> walk(buffered(unpack(layer, input)), path, depth + 1)
        }
    }

    /** The stream inside a compression layer; zstd and 7z are refused with their reason. */
    private fun unpack(layer: Layer, input: InputStream): InputStream = when (layer) {
        Layer.GZIP -> GzipCompressorInputStream(input, true)
        Layer.BZIP2 -> BZip2CompressorInputStream(input, true)
        Layer.XZ -> XZCompressorInputStream(input, true)
        else -> throw Unsupported(layer, reason(layer))
    }

    private fun reason(layer: Layer) = when (layer) {
        Layer.ZSTD -> "Fichier compressé en zstd : son décodeur n'est pas encore dans l'appli. Décompressez-le d'abord."
        Layer.SEVEN_Z -> "Archive 7z : elle ne se lit pas au fil de l'eau. Extrayez-la d'abord."
        else -> "Format d'archive non lu : $layer"
    }

    /** The first [size] bytes of [input], left unread. */
    fun peek(input: BufferedInputStream, size: Int): ByteArray {
        input.mark(size)
        val head = ByteArray(size)
        var n = 0
        // readNBytes needs Android 13: read by hand.
        while (n < size) {
            val r = input.read(head, n, size - n)
            if (r < 0) break
            n += r
        }
        input.reset()
        return head.copyOf(n)
    }

    private fun buffered(input: InputStream) = input as? BufferedInputStream ?: BufferedInputStream(input, BUFFER)

    private fun join(a: String, b: String) = if (a.isEmpty()) b else "$a/$b"

    private fun starts(head: ByteArray, vararg bytes: Int) = head.size >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }

    /** An entry's stream whose close leaves the archive open (the next entries are still to come). */
    private class Shield(input: InputStream) : FilterInputStream(input) {
        override fun close() = Unit
    }

    const val HEAD_BYTES = 4096
    private const val TAR_MAGIC_AT = 257
    private const val MAX_DEPTH = 6
    private const val BUFFER = 1 shl 16
}
