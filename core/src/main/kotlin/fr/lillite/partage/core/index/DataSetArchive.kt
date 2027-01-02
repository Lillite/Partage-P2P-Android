package fr.lillite.partage.core.index

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream

/**
 * RS-95: a list of torrents may come compressed or packed, several times over (a .tar.gz of CSV
 * files, a zip of .torrent files, a .csv.bz2). Each layer is told by its magic bytes and opened as
 * a stream: nothing is unpacked on the disk, and each file inside is handed over in turn.
 * RS-98: Zstandard is read by zstd-jni (native libzstd), when the app brings it; without it,
 * a zstd file is refused with its reason. 7z is refused too: it needs random access to the whole file.
 */
object DataSetArchive {
    enum class Layer { GZIP, BZIP2, XZ, ZSTD, SEVEN_Z, ZIP, TAR }

    /**
     * A file met inside the layers: its path in the archive (empty for a plain stream) and its bytes,
     * already unpacked. A file inside an archive that cannot be read (zstd, 7z, encrypted, too deep)
     * comes with [refused] set and nothing to read: the next files of the archive still follow.
     */
    class Entry(val path: String, val input: BufferedInputStream, val refused: Unsupported? = null) {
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
        val refused = refusal(layer, depth)
        // A plain file alone is refused at once; inside an archive, the files after it still come.
        // RS-98: a zstd decoder holds native memory (up to its 128 MB window): freed as soon as its files are read.
        when {
            refused != null && depth == 0 -> throw refused
            refused != null -> yield(Entry(path, empty(), refused))
            layer == null -> yield(Entry(path, input))
            layer == Layer.ZIP -> walkZip(ZipArchiveInputStream(input), path, depth)
            layer == Layer.TAR -> walkTar(TarArchiveInputStream(input), path, depth)
            layer == Layer.ZSTD -> ZstdDecoder.open(Shield(input)).use { walk(buffered(it), path, depth + 1) }
            else -> walk(buffered(unpack(layer, input)), path, depth + 1)
        }
    }

    /** Archives count too, so that a zip holding itself ends. */
    private fun refusal(layer: Layer?, depth: Int): Unsupported? = when {
        layer == null -> null
        depth >= MAX_DEPTH -> Unsupported(layer, "Plus de $MAX_DEPTH couches de compression : fichier refusé")
        layer == Layer.ZSTD && !ZstdDecoder.available -> Unsupported(layer, reason(layer))
        layer == Layer.SEVEN_Z -> Unsupported(layer, reason(layer))
        else -> null
    }

    private suspend fun SequenceScope<Entry>.walkZip(zip: ZipArchiveInputStream, path: String, depth: Int) {
        for (e in generateSequence { zip.nextEntry }) {
            when {
                e.isDirectory -> Unit
                zip.canReadEntryData(e) -> walk(buffered(Shield(zip)), join(path, e.name), depth + 1)
                else -> yield(Entry(join(path, e.name), empty(), Unsupported(Layer.ZIP, UNREADABLE_ZIP_ENTRY)))
            }
        }
    }

    private suspend fun SequenceScope<Entry>.walkTar(tar: TarArchiveInputStream, path: String, depth: Int) {
        for (e in generateSequence { tar.nextEntry }) {
            if (e.isFile) walk(buffered(Shield(tar)), join(path, e.name), depth + 1)
        }
    }

    /**
     * The stream inside a compression layer (gzip, bzip2 or xz, several members each, all read even
     * when the stream says nothing is available yet).
     */
    private fun unpack(layer: Layer, input: InputStream): InputStream = when (layer) {
        Layer.GZIP -> GzipMembers(buffered(input))
        Layer.BZIP2 -> BZip2CompressorInputStream(input, true)
        else -> XZCompressorInputStream(input, true)
    }

    private fun reason(layer: Layer) = when (layer) {
        Layer.ZSTD -> "Fichier compressé en zstd : le décodeur n'a pas pu se charger sur cet appareil. Décompressez-le d'abord."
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

    /**
     * The members of a gzip file one after the other: each is read alone by commons-compress (which
     * leaves [input] just after its end), and the next starts only on gzip's magic bytes. Anything
     * else after a member (zeros, padding) ends the stream, as java.util.zip did before RS-95, and
     * nothing depends on what the stream says is available.
     */
    private class GzipMembers(private val input: BufferedInputStream) : InputStream() {
        private var member: InputStream? = GzipCompressorInputStream(input, false)

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var n = -1
            while (n < 0) {
                val m = member ?: return -1
                n = m.read(b, off, len)
                if (n < 0) member = if (starts(peek(input, 2), 0x1f, 0x8b)) GzipCompressorInputStream(input, false) else null
            }
            return n
        }

        override fun close() = input.close()
    }

    /** An entry's stream whose close leaves the archive open (the next entries are still to come). */
    private class Shield(input: InputStream) : FilterInputStream(input) {
        override fun close() = Unit
    }

    const val HEAD_BYTES = 4096
    private const val UNREADABLE_ZIP_ENTRY = "Fichier du zip illisible au fil de l'eau (chiffré, ou rangé sans sa taille) : extrayez-le d'abord."
    private const val TAR_MAGIC_AT = 257
    private const val MAX_DEPTH = 6
}

private const val BUFFER = 1 shl 16

private fun buffered(input: InputStream) = input as? BufferedInputStream ?: BufferedInputStream(input, BUFFER)

private fun join(a: String, b: String) = if (a.isEmpty()) b else "$a/$b"

private fun starts(head: ByteArray, vararg bytes: Int) = head.size >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }

private fun empty() = buffered(ByteArrayInputStream(ByteArray(0)))
