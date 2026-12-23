package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What a recovery produced. */
data class RecoveryResult(val recovered: Int, val seen: Int, val output: File?, val names: List<String>)

/**
 * eMule's archive recovery, for ZIP: the entries whose bytes all lie in checked parts are read
 * from the incomplete file (walking the local headers, the central directory at the end is
 * usually missing) and written to a new, valid archive. Each entry is checked with its CRC.
 * RAR and ACE are not handled: their formats are closed or need the whole solid stream.
 */
object ArchiveRecovery {
    private const val LOCAL = 0x04034b50
    private const val MAX_ENTRY = 2L shl 30

    /**
     * An entry is rebuilt in memory: a quarter of the app's heap at most. Without it, a ZIP from
     * the network that declares (or inflates to) gigabytes — a "zip bomb" in a fake file — would
     * use up the memory and bring down the app, downloads included. Larger entries are skipped.
     */
    private val maxInMemory: Long get() = minOf(MAX_ENTRY, Runtime.getRuntime().maxMemory() / 4)

    /** [have] says whether the byte range [from, to) is downloaded and checked. */
    fun recoverZip(src: File, size: Long, have: (Long, Long) -> Boolean, out: File): RecoveryResult {
        var seen = 0
        val names = ArrayList<String>()
        RandomAccessFile(src, "r").use { raf ->
            ZipOutputStream(out.outputStream().buffered()).use { zip ->
                var pos = 0L
                val head = ByteArray(30)
                while (pos + 30 <= size) {
                    if (!have(pos, pos + 30)) {
                        // a hole: look for the next local header in the next checked area
                        pos = nextHeader(raf, size, pos + 1, have) ?: break
                        continue
                    }
                    raf.seek(pos)
                    raf.readFully(head)
                    val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                    if (b.getInt(0) != LOCAL) {
                        pos = nextHeader(raf, size, pos + 1, have) ?: break
                        continue
                    }
                    val flags = b.getShort(6).toInt() and 0xFFFF
                    val method = b.getShort(8).toInt() and 0xFFFF
                    val crc = b.getInt(14).toLong() and 0xFFFFFFFFL
                    val csize = b.getInt(18).toLong() and 0xFFFFFFFFL
                    val usize = b.getInt(22).toLong() and 0xFFFFFFFFL
                    val nameLen = b.getShort(26).toInt() and 0xFFFF
                    val extraLen = b.getShort(28).toInt() and 0xFFFF
                    val dataStart = pos + 30 + nameLen + extraLen
                    seen++
                    // sizes after the data (bit 3): a deflated stream knows where it ends
                    if (flags and 0x08 != 0 && method == 8 && flags and 0x01 == 0) {
                        val nameBytes = ByteArray(nameLen)
                        raf.seek(pos + 30)
                        raf.readFully(nameBytes)
                        val name = String(nameBytes, if (flags and 0x800 != 0) Charsets.UTF_8 else Charsets.ISO_8859_1)
                        val got = runCatching { inflateUnbounded(raf, dataStart, size, have) }.getOrNull()
                        if (got == null) {
                            pos = nextHeader(raf, size, pos + 4, have) ?: break
                            continue
                        }
                        val (content, used) = got
                        var d = dataStart + used
                        val desc = ByteArray(16)
                        if (d + 16 <= size && have(d, d + 16)) {
                            raf.seek(d); raf.readFully(desc)
                            val db = ByteBuffer.wrap(desc).order(ByteOrder.LITTLE_ENDIAN)
                            val off = if (db.getInt(0) == 0x08074b50) 4 else 0
                            val dcrc = db.getInt(off).toLong() and 0xFFFFFFFFL
                            if (CRC32().apply { update(content) }.value == dcrc && name !in names) {
                                zip.putNextEntry(ZipEntry(name))
                                zip.write(content)
                                zip.closeEntry()
                                names += name
                            }
                            d += off + 12
                        }
                        pos = d
                        continue
                    }
                    // ZIP64 or stored with sizes after the data: the entry cannot be bounded, look further
                    if (flags and 0x08 != 0 || csize == 0xFFFFFFFFL || csize > maxInMemory || usize > maxInMemory) {
                        pos = nextHeader(raf, size, pos + 4, have) ?: break
                        continue
                    }
                    val dataEnd = dataStart + csize
                    val nameBytes = ByteArray(nameLen)
                    if (dataEnd <= size && have(pos, dataEnd) && (method == 0 || method == 8) && flags and 0x01 == 0) {
                        raf.seek(pos + 30)
                        raf.readFully(nameBytes)
                        val name = String(nameBytes, if (flags and 0x800 != 0) Charsets.UTF_8 else Charsets.ISO_8859_1)
                        val content = runCatching { read(raf, dataStart, csize, usize, method) }.getOrNull()
                        if (content != null && CRC32().apply { update(content) }.value == crc && name !in names) {
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(content)
                            zip.closeEntry()
                            names += name
                        }
                    }
                    pos = if (dataEnd > pos) dataEnd else pos + 4
                }
                if (names.isEmpty()) {
                    // ZipOutputStream refuses an empty archive
                    zip.putNextEntry(ZipEntry("rien-de-recupere.txt"))
                    zip.write(Texts.get("ed2k.archiveRecovery.aucunFichierComplet").toByteArray())
                    zip.closeEntry()
                }
            }
        }
        if (names.isEmpty()) { out.delete(); return RecoveryResult(0, seen, null, names) }
        return RecoveryResult(names.size, seen, out, names)
    }

    private fun read(raf: RandomAccessFile, start: Long, csize: Long, usize: Long, method: Int): ByteArray {
        val raw = ByteArray(csize.toInt())
        raf.seek(start)
        raf.readFully(raw)
        if (method == 0) return raw
        val inf = Inflater(true)
        try {
            inf.setInput(raw)
            val outBuf = ByteArray(usize.toInt())
            var n = 0
            while (n < outBuf.size && !inf.finished()) {
                val r = inf.inflate(outBuf, n, outBuf.size - n)
                if (r == 0 && (inf.needsInput() || inf.needsDictionary())) break
                n += r
            }
            require(n == outBuf.size) { Texts.get("ed2k.archiveRecovery.entreeTronquee") }
            return outBuf
        } finally {
            inf.end()
        }
    }

    /** Inflates from [start] until the deflate stream ends; returns the data and the bytes used. */
    private fun inflateUnbounded(raf: RandomAccessFile, start: Long, size: Long, have: (Long, Long) -> Boolean): Pair<ByteArray, Long> {
        val inf = Inflater(true)
        try {
            val out = java.io.ByteArrayOutputStream()
            val limit = maxInMemory
            val inBuf = ByteArray(64 * 1024)
            val outBuf = ByteArray(64 * 1024)
            var pos = start
            while (!inf.finished()) {
                if (inf.needsInput()) {
                    var n = minOf(inBuf.size.toLong(), size - pos).toInt()
                    while (n > 0 && !have(pos, pos + n)) n /= 2 // the stream may end just before a hole
                    require(n > 0) { "trou" }
                    raf.seek(pos); raf.readFully(inBuf, 0, n)
                    inf.setInput(inBuf, 0, n)
                    pos += n
                }
                val r = inf.inflate(outBuf)
                if (r == 0 && inf.needsDictionary()) error("dictionnaire")
                out.write(outBuf, 0, r)
                require(out.size() <= limit) { Texts.get("ed2k.archiveRecovery.tropGrand") }
            }
            return out.toByteArray() to inf.bytesRead
        } finally {
            inf.end()
        }
    }

    /**
     * Next "PK\3\4" at or after [from] inside checked bytes. Blocks are 4 KiB aligned, and a
     * part (9 728 000 bytes) is a whole number of blocks, so no block straddles a hole.
     */
    private fun nextHeader(raf: RandomAccessFile, size: Long, from: Long, have: (Long, Long) -> Boolean): Long? {
        val block = 4096L
        val buf = ByteArray(block.toInt() + 3)
        var pos = from
        while (pos + 4 <= size) {
            val blockEnd = (pos / block + 1) * block
            val n = minOf(blockEnd + 3, size) - pos
            if (!have(pos, minOf(blockEnd, size))) {
                pos = blockEnd
                continue
            }
            val readable = if (have(pos, pos + n)) n else blockEnd - pos
            raf.seek(pos)
            raf.readFully(buf, 0, readable.toInt())
            for (i in 0..readable.toInt() - 4) {
                if (buf[i] == 0x50.toByte() && buf[i + 1] == 0x4B.toByte() && buf[i + 2] == 3.toByte() && buf[i + 3] == 4.toByte()) return pos + i
            }
            pos = blockEnd
        }
        return null
    }
}
