package fr.lillite.partage.core.index

import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.index.DataSetFormats.Refused
import fr.lillite.partage.core.index.DataSetFormats.Tally
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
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
 * before its end marker gives every whole frame before the cut (as rats-search does) and the
 * whole lines of the cut frame read before the cut (rats-search drops that frame), counted once
 * as unreadable so the user sees it was cut. A damaged frame is passed and the next one read.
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
        input.use { d ->
            open(d)
            var frame = nextFrame(d, tally)
            while (frame != null) {
                val plain = frame.plainSize()
                var broken = plain == null
                if (plain != null) {
                    // closed at once: each frame's native Inflater is freed, not left to the GC
                    InflaterInputStream(frame).use { z ->
                        for (line in lines(z, plain, tally) { broken = true }) row(line, now, tally)?.let { yield(it) }
                    }
                }
                // a frame whose zlib stream ended early: its remaining bytes are passed, the next frame is read
                frame.drain()
                // a broken or cut frame counts once; when the file ends inside it, nothing follows
                if (broken || frame.cut) tally.unreadable++
                frame = if (frame.cut) null else nextFrame(d, tally)
            }
        }
    }

    /** The magic, the version (a newer one is refused) and the header, passed. */
    private fun open(d: InputStream) {
        val magic = ByteArray(MAGIC.size)
        val version = if (fill(d, magic) < magic.size || !isRatsDb(magic)) null else length(d, limit = false)
        if (version != null && version > VERSION) throw Refused("Sauvegarde rats-search au format $version, plus récent que celui que l'appli sait lire ($VERSION).")
        skip(d, version?.let { length(d) } ?: throw Refused(CUT_HEADER))
    }

    /** The next frame; null at the end marker, or at the end of a file with none (the writer died or the copy was cut: counted). */
    private fun nextFrame(d: InputStream, tally: Tally): Bounded? {
        val n = length(d)
        if (n == null) tally.unreadable++
        return if (n == null || n == 0L) null else Bounded(d, n)
    }

    /** The next uint32, null at the end of the file; as a length, refused past [MAX_FRAME] like rats-search. */
    private fun length(d: InputStream, limit: Boolean = true): Long? {
        val b = ByteArray(4)
        if (fill(d, b) < b.size) return null
        val n = ((b[0].toLong() and 0xff) shl 24) or ((b[1].toLong() and 0xff) shl 16) or ((b[2].toLong() and 0xff) shl 8) or (b[3].toLong() and 0xff)
        if (limit && n > MAX_FRAME) throw Refused("Sauvegarde rats-search abîmée : bloc de $n octets, au-delà de la limite de rats-search.")
        return n
    }

    /** Reads [b] whole unless the stream ends first (readNBytes is Android 13+); the count read. */
    private fun fill(d: InputStream, b: ByteArray): Int {
        var got = 0
        while (got < b.size) {
            val r = d.read(b, got, b.size - got)
            if (r < 0) break
            got += r
        }
        return got
    }

    private fun skip(d: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = d.skip(left)
            if (s <= 0) {
                if (d.read() < 0) throw Refused(CUT_HEADER)
                left--
            } else left -= s
        }
    }

    /**
     * The JSON lines of one frame, each at most [MAX_LINE] bytes (a longer one is counted). A broken
     * zlib stream, or one giving more than the [plain] size qCompress wrote (Qt's own bound), ends
     * the frame and calls [broken].
     */
    private fun lines(input: InputStream, plain: Long, tally: Tally, broken: () -> Unit): Sequence<String> = sequence {
        val line = Line(tally)
        val buffer = ByteArray(BUFFER)
        var total = 0L
        var n = readOrBroken(input, buffer)
        while (n > 0 && total + n <= plain) {
            total += n
            var start = 0
            for (i in 0 until n) {
                if (buffer[i] == NL) {
                    line.add(buffer, start, i - start)
                    line.end()?.let { yield(it) }
                    start = i + 1
                }
            }
            line.add(buffer, start, n - start)
            n = readOrBroken(input, buffer)
        }
        // the half line before a break is part of the one count of the broken frame
        if (n != -1) broken() else line.end()?.let { yield(it) }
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

        fun add(b: ByteArray, from: Int, count: Int) {
            if (tooLong || count == 0) return
            if (bytes.size() + count > MAX_LINE) {
                tooLong = true
                bytes.reset()
            } else bytes.write(b, from, count)
        }

        /** The whole line gathered (null when empty or too long, the latter counted), and a fresh start. */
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
        fun number(k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { !it.isString }?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
        // rats-search's own legacy alias for the hash
        val hash = (text("hash")?.takeIf { it.isNotEmpty() } ?: text("info_hash"))?.let(IndexImport::hashOf)?.takeIf { it.length == SHA1_HEX }
        val name = text("name")?.trim().orEmpty()
        if (o == null || hash == null || name.isEmpty()) {
            tally.unreadable++
            return null
        }
        // rats-search's older key too (domain/torrent_codec.cpp)
        val list = (o["files_list"] as? JsonArray ?: o["filesList"] as? JsonArray).orEmpty()
        val paths = list.asSequence()
            .mapNotNull { f -> ((f as? JsonObject)?.get("path") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } }
            .take(MAX_PATHS).toList()
        val seeds = number("seeders")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt()
        val added = number("added")?.takeIf { it > 0 }?.coerceAtMost(now)
        val checked = number("trackersChecked")?.takeIf { it > 0 }?.coerceAtMost(now)
        return IndexedTorrent(
            hash = hash, name = name, size = number("size")?.coerceAtLeast(0) ?: 0,
            files = number("files")?.takeIf { it > 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: list.size, paths = paths,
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

        /** qCompress's big-endian plain size; null when the frame is too short to hold it. */
        fun plainSize(): Long? = length(this, limit = false)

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
    private const val CUT_HEADER = "Sauvegarde rats-search coupée dans son en-tête."
    private const val BUFFER = 64 * 1024
    private const val SHA1_HEX = 40
    private const val MAX_PATHS = 20
    private val JSON = Json { isLenient = true }
}
