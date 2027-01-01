package fr.lillite.partage.core

import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.GZIPOutputStream

/**
 * The diagnostic file written as one stream or, with a [limit], as pieces that each stay under it
 * (JD-42 to JD-45). Pieces are written directly, never cut out of one big file (the storage may be
 * almost full). Each one is a valid file of its own: its header, its own compression, the title of
 * the part it goes on with.
 *
 * The size is the real one on disk (JD-43): what waits in the compressor is pushed out every
 * [SYNC] bytes at most and counted; between two counts, the text waiting is reckoned at its biggest.
 */
internal class DiagnosticPieces(
    private val limit: Long,
    private val gzip: Boolean,
    private val header: (Int) -> String,
    private val filter: (String) -> String,
    private val closes: Boolean = true,
    private val open: (Int) -> OutputStream,
) : AutoCloseable {
    /** Pieces begun. */
    var pieces = 0
        private set

    /** Pieces over the limit: one event bigger than it, alone in its piece (JD-44). */
    val oversized get() = if (limit > 0) sizes.count { it > limit } else 0

    /** Where the text of the part under way starts, its title left out. */
    var start = 0L
        private set

    /** What each finished piece takes on disk. */
    val sizes = ArrayList<Long>()

    private class Piece(out: OutputStream, gzip: Boolean, sync: Boolean) {
        val disk = Counting(out)
        val text = Counting(if (gzip) GZIPOutputStream(disk, BUFFER, sync) else disk)
        val writer = BufferedWriter(OutputStreamWriter(text, Charsets.UTF_8), BUFFER)

        /** The most the text written since the last count can take on disk. */
        var waiting = 0L

        /** Something other than the header and a title was written. */
        var used = false

        /** Nothing more goes in: the next lines start another piece. */
        var full = false

        /** Pushes what waits to the disk's count. */
        fun count() {
            writer.flush()
            waiting = 0
        }
    }

    private var piece: Piece? = null
    private var before = 0L
    private var title = ""

    /** The title of the part under way is written: from now on a new piece goes on with it. */
    private var titled = true

    /** Bytes of text written so far, all pieces together. */
    fun text(): Long {
        val p = piece ?: return before
        p.writer.flush()
        return before + p.text.count
    }

    /** Starts the part [name]: its title goes with its first lines, never alone at the end of a piece. */
    fun section(name: String) {
        title = name
        titled = false
    }

    /** Writes [lines], which belong together, in one piece (JD-44). */
    fun block(lines: List<String>) {
        val size = lines.sumOf { worst(it.length) }
        room(piece ?: begin(), size + if (titled) 0 else titleSize(title))
        val p = piece!!
        if (!titled) {
            writeTitle(p, title, goesOn = false)
            titled = true
            start = text()
        }
        val tight = limit > 0 && !fits(p, size)
        lines.forEach {
            p.writer.write(it)
            p.writer.write("\n")
        }
        p.waiting += size
        p.used = true
        if (tight) measure(p) else if (limit > 0 && p.waiting >= SYNC) p.count()
    }

    /** An event that may be over the limit was just written: when it is, its piece says so, and takes nothing more. */
    private fun measure(p: Piece) {
        p.count()
        p.full = p.disk.count + RESERVE > limit
        if (p.disk.count + NOTE > limit) p.writer.write("\nUn seul événement remplit ce morceau : il n'est jamais coupé.\n")
    }

    /** Closes the last piece. */
    fun finish() {
        val p = piece ?: begin()
        if (pieces > 1) p.writer.write("\nPartie $pieces, dernière\n")
        if (closes) p.writer.close() else p.writer.flush()
        before += p.text.count
        sizes += p.disk.count
        piece = null
        finished = true
    }

    private var finished = false

    override fun close() {
        if (finished) return
        try {
            piece?.writer?.close()
        } catch (_: java.io.IOException) {
            // the write that failed already told why
        }
    }

    private fun begin(): Piece {
        val p = Piece(open(pieces + 1), gzip, sync = limit > 0)
        pieces++
        header(pieces).lineSequence().forEach {
            val line = filter(it)
            p.writer.write(line)
            p.writer.write("\n")
            p.waiting += worst(line.length)
        }
        piece = p
        return p
    }

    /** Makes sure [size] more bytes fit in the piece; begins the next one when they do not. */
    private fun room(p: Piece, size: Long) {
        if (limit <= 0 || (!p.full && fits(p, size))) return
        p.count()
        if (!p.full && (fits(p, size) || !p.used)) return
        end(p)
        val next = begin()
        if (titled) writeTitle(next, title, goesOn = true)
    }

    private fun fits(p: Piece, size: Long) = p.disk.count + p.waiting + size + RESERVE <= limit

    private fun end(p: Piece) {
        p.writer.write("\nPartie $pieces, suite dans la partie ${pieces + 1}\n")
        p.writer.close()
        before += p.text.count
        sizes += p.disk.count
        piece = null
    }

    private fun writeTitle(p: Piece, name: String, goesOn: Boolean) {
        repeat(2) { p.writer.write("\n") }
        p.writer.write("==================== $name${if (goesOn) " (suite)" else ""} ====================")
        p.writer.write("\n")
        p.waiting += titleSize(name)
    }

    private companion object {
        const val BUFFER = 64 * 1024
        const val SYNC = 256L * 1024

        /** Kept free for the last lines of a piece, the notes and the end of the compression. */
        const val RESERVE = 1_024L

        /** The most the last lines of a piece take out of [RESERVE]. */
        const val NOTE = 512L
    }
}

private const val TITLE_CHARS = 64
private const val UTF8_MAX = 3

/** Characters for which the compressor may add a byte of its own (5 per block of 16 Kio at least). */
private const val STORED = 1_024

private fun titleSize(name: String) = worst(name.length + TITLE_CHARS)

/** The most [chars] characters and their line end can take: three bytes each in UTF-8, and the compressor's own blocks. */
private fun worst(chars: Int): Long = (chars + 1L) * UTF8_MAX + chars / STORED + 1

private class Counting(private val out: OutputStream) : OutputStream() {
    var count = 0L

    override fun write(b: Int) {
        out.write(b)
        count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        count += len
    }

    override fun flush() = out.flush()

    override fun close() = out.close()
}
