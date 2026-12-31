package fr.lillite.partage.core.index

import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.index.DataSetFormats.Tally
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.InflaterInputStream

/**
 * RS-107: rats-search's database dump (`.ratsdb`, MIT), read as its source describes it
 * (src/services/database_dump.h, format version 1): the magic `RATSDB\0`, a big-endian uint32
 * version, a uint32-prefixed JSON header, then frames (uint32 length + Qt `qCompress` bytes,
 * that is a big-endian uint32 of the plain size and a zlib stream) of JSON lines, one torrent
 * each (domain/torrent_codec.cpp: hash, name, size, files, added, seeders, leechers,
 * trackersChecked, files_list), ended by a zero length and a JSON footer.
 *
 * Everything is streamed: one frame is never held whole, only one line at a time. A file cut
 * before its end marker gives every whole frame before the cut (as rats-search does), counted
 * once as unreadable so the user sees it was cut.
 */
internal object RatsDbRows {
    /** The magic, with its trailing NUL. */
    val MAGIC = byteArrayOf('R'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'S'.code.toByte(), 'D'.code.toByte(), 'B'.code.toByte(), 0)

    /** The highest format version read (rats-search's kFormatVersion). */
    const val VERSION = 1

    /** rats-search's own bound on a header, frame or footer (kMaxFrameBytes). */
    const val MAX_FRAME = 64L * 1024 * 1024

    /** A longer line (a torrent with an enormous file list) is skipped and counted, never held. */
    const val MAX_LINE = 8 * 1024 * 1024

    fun isRatsDb(head: ByteArray): Boolean = head.size >= MAGIC.size && MAGIC.indices.all { head[it] == MAGIC[it] }

    fun read(input: InputStream, now: Long, tally: Tally): Sequence<IndexedTorrent> = sequence {
        DataInputStream(input).use { d ->
            open(d)
            var frame = nextFrame(d, tally)
            while (frame != null) {
                var broken = !frame.skipPlainSize()
                if (!broken) for (line in lines(InflaterInputStream(frame), tally) { broken = true }) row(line, now, tally)?.let { yield(it) }
                // a frame whose zlib stream ended early: its remaining bytes are passed, the next frame is read
                frame.drain()
                // a broken or cut frame counts once; when the file ends inside it, nothing follows
                if (broken || frame.cut) tally.unreadable++
                frame = if (frame.cut) null else nextFrame(d, tally)
            }
        }
    }

    /** The magic, the version (a newer one is refused) and the header, passed. */
    private fun open(d: DataInputStream) {
        val magic = ByteArray(MAGIC.size)
        d.readFully(magic)
        require(isRatsDb(magic)) { "Ce fichier n'est pas une sauvegarde rats-search (.ratsdb)." }
        val version = d.readInt().toLong() and 0xffffffffL
        require(version <= VERSION) { "Sauvegarde rats-search au format $version, plus récent que celui que l'appli sait lire ($VERSION)." }
        skip(d, length(d) ?: throw EOFException("Sauvegarde rats-search coupée dans son en-tête."))
    }

    /** The next frame; null at the end marker, or at the end of a file with none (the writer died or the copy was cut: counted). */
    private fun nextFrame(d: DataInputStream, tally: Tally): Bounded? {
        val n = length(d)
        if (n == null) tally.unreadable++
        return if (n == null || n == 0L) null else Bounded(d, n)
    }

    /** The next uint32 length, null at the end of the file; refused past [MAX_FRAME] like rats-search. */
    private fun length(d: DataInputStream): Long? {
        val b = ByteArray(4)
        var got = 0
        while (got < 4) {
            val r = d.read(b, got, 4 - got)
            if (r < 0) return null
            got += r
        }
        val n = ((b[0].toLong() and 0xff) shl 24) or ((b[1].toLong() and 0xff) shl 16) or ((b[2].toLong() and 0xff) shl 8) or (b[3].toLong() and 0xff)
        require(n <= MAX_FRAME) { "Sauvegarde rats-search abîmée : bloc de $n octets, au-delà de la limite de rats-search." }
        return n
    }

    private fun skip(d: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = d.skip(left)
            if (s <= 0) {
                if (d.read() < 0) throw EOFException("Sauvegarde rats-search coupée.")
                left--
            } else left -= s
        }
    }

    /** The JSON lines of one frame, each at most [MAX_LINE] bytes (a longer one is counted); a broken zlib stream ends the frame and calls [broken]. */
    private fun lines(input: InputStream, tally: Tally, broken: () -> Unit): Sequence<String> = sequence {
        val line = Line(tally)
        val buffer = ByteArray(BUFFER)
        var n = readOrBroken(input, buffer)
        while (n > 0) {
            for (i in 0 until n) line.add(buffer[i])?.let { yield(it) }
            n = readOrBroken(input, buffer)
        }
        // the half line before a break is part of the one count of the broken frame
        if (n == BROKEN) broken() else line.end()?.let { yield(it) }
    }

    private fun readOrBroken(input: InputStream, buffer: ByteArray): Int = try {
        input.read(buffer)
    } catch (_: java.util.zip.ZipException) {
        BROKEN
    } catch (_: EOFException) {
        BROKEN
    }

    /** One line being gathered, never past [MAX_LINE] bytes. */
    private class Line(private val tally: Tally) {
        private val bytes = ByteArrayOutputStream()
        private var tooLong = false

        /** The whole line when [b] ends one. */
        fun add(b: Byte): String? {
            if (b == NL) return end()
            if (tooLong) return null
            if (bytes.size() >= MAX_LINE) {
                tooLong = true
                bytes.reset()
            } else bytes.write(b.toInt())
            return null
        }

        fun end(): String? {
            val whole = if (tooLong) null else bytes.takeIf { it.size() > 0 }?.toString(Charsets.UTF_8)
            if (tooLong) tally.unreadable++
            bytes.reset()
            tooLong = false
            return whole
        }
    }

    private fun row(line: String, now: Long, tally: Tally): IndexedTorrent? {
        val o = runCatching { JSON.parseToJsonElement(line) as? JsonObject }.getOrNull()
        fun text(k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun number(k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        // rats-search's own legacy alias for the hash
        val hash = (text("hash") ?: text("info_hash"))?.let(IndexImport::hashOf)?.takeIf { it.length == SHA1_HEX }
        val name = text("name")?.trim().orEmpty()
        if (o == null || hash == null || name.isEmpty()) {
            tally.unreadable++
            return null
        }
        val paths = (o["files_list"] as? JsonArray).orEmpty().asSequence()
            .mapNotNull { f -> ((f as? JsonObject)?.get("path") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } }
            .take(MAX_PATHS).toList()
        val seeds = number("seeders")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt()
        val added = number("added")?.takeIf { it > 0 }?.coerceAtMost(now)
        val checked = number("trackersChecked")?.takeIf { it > 0 }?.coerceAtMost(now)
        return IndexedTorrent(
            hash = hash, name = name, size = number("size")?.coerceAtLeast(0) ?: 0,
            files = number("files")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: paths.size, paths = paths,
            seen = added ?: now, published = added, kind = Classifier.classify(name).kind.name,
            // rats-search writes 0 for a torrent never checked: only a checked one has a count
            seeds = seeds.takeIf { checked != null },
            peers = number("leechers")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt()?.takeIf { checked != null },
            scraped = checked,
        )
    }

    /** At most [size] bytes of [input]: one frame. [cut] when the file ended first. */
    private class Bounded(input: InputStream, size: Long) : FilterInputStream(input) {
        var left = size
        var cut = false

        /** qCompress's big-endian plain size, not needed to inflate; false when the frame is too short. */
        fun skipPlainSize(): Boolean {
            repeat(QT_SIZE_PREFIX) { if (read() < 0) return false }
            return true
        }

        fun drain() {
            val b = ByteArray(BUFFER)
            while (read(b, 0, b.size) >= 0) Unit
        }

        override fun read(): Int {
            if (left <= 0) return -1
            val b = super.read()
            if (b < 0) cut = true else left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val r = super.read(b, off, minOf(len.toLong(), left).toInt())
            if (r < 0) cut = true else left -= r
            return r
        }

        override fun close() = Unit
    }

    private const val NL = '\n'.code.toByte()
    private const val BROKEN = -2
    private const val BUFFER = 64 * 1024
    private const val QT_SIZE_PREFIX = 4
    private const val SHA1_HEX = 40
    private const val MAX_PATHS = 20
    private val JSON = Json { isLenient = true }
}
