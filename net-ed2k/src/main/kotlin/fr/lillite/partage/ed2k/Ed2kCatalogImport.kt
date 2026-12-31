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

    private val LINK = Regex("""ed2k://\|file\|[^"<>]+?\|/(?:\|sources,[^\s"<>|]+\|/)?""", RegexOption.IGNORE_CASE)

    /** What a reading found and left out. */
    class Tally {
        @Volatile var unreadable = 0
    }

    fun rows(input: InputStream, tally: Tally = Tally()): Sequence<Ed2kCatalogEntry> = sequence {
        val stream = BufferedInputStream(input)
        stream.use { s ->
            s.mark(4)
            val head = ByteArray(4)
            val n = s.readNBytesCompat(head)
            s.reset()
            val version = if (n == 4) ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).int else -1
            if (version == 1 || version == 2) {
                val bytes = readUpTo(s, MAX_BINARY)
                val files = bytes?.let { b -> runCatching { Ed2kCollection.parse(b).files }.getOrNull() }
                if (files == null) tally.unreadable++
                files.orEmpty().forEach { f -> yield(Ed2kCatalogEntry(f.md4, f.name, f.size, f.aich)) }
            } else {
                for (line in s.bufferedReader(Charsets.UTF_8).lineSequence()) {
                    if (!line.contains("ed2k://", ignoreCase = true)) continue
                    val found = LINK.findAll(line).toList()
                    if (found.isEmpty()) tally.unreadable++
                    for (m in found) {
                        val f = Links.parse(m.value) as? ParsedLink.Ed2kFile
                        if (f == null) tally.unreadable++ else yield(Ed2kCatalogEntry(f.hash.hex, f.name, f.size, f.aichRoot, f.sources.map { (h, p) -> "$h:$p" }))
                    }
                }
            }
        }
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
