package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.index.Ed2kCatalogEntry
import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * RS-105: the files of an eMule collection (.emulecollection, binary version 1 or 2) or of a list
 * of ed2k links (one per line, or links inside any text: a page, a forum post, a .txt), for the
 * eMule catalogue. A list is read line by line, so a very long one never sits whole in memory.
 */
object Ed2kCatalogImport {
    /** A binary collection is read whole: eMule's own ones hold at most a few thousand files. */
    private const val MAX_BINARY = 32 * 1024 * 1024

    /**
     * One link: its name never runs into the next link (a link cut short stops there), then the
     * part after « |/ » that eMule and this app write (« |s6=… », « |sources,… ») up to its « |/ ».
     */
    private val LINK = Regex("""ed2k://\|file\|(?:(?!ed2k://)[^"<>])+?\|/(?:\|(?:s6=|sources,)[^\s"<>|]+)*(?:\|/)?""", RegexOption.IGNORE_CASE)

    private const val GZIP_0 = 0x1f.toByte()
    private const val GZIP_1 = 0x8b.toByte()
    private const val GZIP_BUFFER = 1 shl 16

    /** A text read in pieces of at most this many characters (a page on one line is never held whole). */
    private const val MAX_PIECE = 1 shl 20

    /** What a reading found and left out. */
    class Tally {
        @Volatile var unreadable = 0
    }

    /** Most bytes read once a gzip is opened: a « gzip bomb » never keeps the import busy for hours. */
    const val MAX_UNPACKED = 4L shl 30

    fun rows(input: InputStream, tally: Tally = Tally()): Sequence<Ed2kCatalogEntry> = rowsOf(input, tally, packed = false)

    /** [packed]: already inside a gzip, never opened a second time (a gzip in a gzip, a quine). */
    private fun rowsOf(input: InputStream, tally: Tally, packed: Boolean): Sequence<Ed2kCatalogEntry> = sequence {
        val stream = BufferedInputStream(input)
        stream.use { s ->
            s.mark(4)
            val head = ByteArray(4)
            val n = s.readNBytesCompat(head)
            s.reset()
            val version = if (n == 4) ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).int else -1
            if (n >= 2 && head[0] == GZIP_0 && head[1] == GZIP_1) {
                // RS-143: an index exported by the app (.txt.gz), or any list compressed with gzip; one level only
                if (packed) tally.unreadable++ else yieldAll(rowsOf(Capped(java.util.zip.GZIPInputStream(s, GZIP_BUFFER), MAX_UNPACKED), tally, packed = true))
            } else if (version == 1 || version == 2) {
                val bytes = readUpTo(s, MAX_BINARY)
                val files = bytes?.let { b -> runCatching { Ed2kCollection.parse(b).files }.getOrNull() }
                if (files == null) tally.unreadable++
                files.orEmpty().forEach { f -> yield(Ed2kCatalogEntry(f.md4, f.name, f.size, f.aich)) }
            } else {
                for (line in pieces(s.bufferedReader(Charsets.UTF_8))) linksOf(line, tally).forEach { yield(it) }
            }
        }
    }

    /** The ed2k links of one piece of text; a piece that names one without a readable link counts as unreadable. */
    private fun linksOf(line: String, tally: Tally): List<Ed2kCatalogEntry> {
        if (!line.contains("ed2k://", ignoreCase = true)) return emptyList()
        val found = LINK.findAll(line).toList()
        if (found.isEmpty()) tally.unreadable++
        return found.mapNotNull { m ->
            val f = Links.parse(m.value) as? ParsedLink.Ed2kFile
            if (f == null) tally.unreadable++
            f?.let { Ed2kCatalogEntry(it.hash.hex, it.name, it.size, it.aichRoot, it.sources.map { (h, p) -> "$h:$p" }) }
        }
    }

    /**
     * The text line by line; a line longer than [MAX_PIECE] is cut before its last link, which goes
     * on in the next piece (so no link is cut in two, nor read twice).
     */
    private fun pieces(reader: java.io.Reader): Sequence<String> = sequence {
        val b = StringBuilder()
        val buf = CharArray(1 shl 14)
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            for (k in 0 until n) {
                val c = buf[k]
                if (c == '\n') {
                    yield(b.toString())
                    b.setLength(0)
                } else {
                    b.append(c)
                }
                if (b.length >= MAX_PIECE) {
                    val cut = b.lastIndexOf("ed2k://").takeIf { it > 0 } ?: b.length
                    yield(b.substring(0, cut))
                    b.delete(0, cut)
                }
            }
        }
        if (b.isNotEmpty()) yield(b.toString())
    }

    private fun InputStream.readNBytesCompat(into: ByteArray): Int {
        var got = 0
        while (got < into.size) {
            val r = read(into, got, into.size - got)
            if (r < 0) break
            got += r
        }
        return got
    }

    /** The whole stream, or null when it is larger than [max] (InputStream.readNBytes is Android 13+). */
    private fun readUpTo(input: InputStream, max: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        while (true) {
            val r = input.read(buf)
            if (r < 0) return out.toByteArray()
            if (out.size() + r > max) return null
            out.write(buf, 0, r)
        }
    }
}

/** [input] stopped with an error past [max] bytes (said as « too big », never cut silently). */
internal class Capped(input: InputStream, private val max: Long) : java.io.FilterInputStream(input) {
    private var read = 0L

    override fun read(): Int = super.read().also { if (it >= 0) count(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }

    private fun count(n: Long) {
        read += n
        if (read > max) throw java.io.IOException("list too big once uncompressed (more than ${max shr 30} GB)")
    }
}

