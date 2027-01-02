package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.dkf.jed2k.Constants
import org.dkf.jed2k.data.PieceBlock
import org.dkf.jed2k.hash.MD4
import org.dkf.jed2k.protocol.BitField
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.TransferResumeData

/**
 * An eMule / aMule download in progress (NNN.part.met next to NNN.part): file hash, part
 * hashes, name, size and the gaps still missing. Versions 0xE0 and 0xE2 (large files).
 */
class PartMet(
    val hash: ByteArray,
    val parts: List<ByteArray>,
    val name: String?,
    val size: Long,
    /** Missing byte ranges, end exclusive. */
    val gaps: List<LongRange>,
    val paused: Boolean,
    val priority: Int?,
    /** When eMule last saw the whole file at its sources (Unix s, 0: never). */
    val lastSeenComplete: Long = 0,
) {
    val hashHex: String get() = hash.joinToString("") { "%02x".format(it) }

    companion object {
        private const val FT_FILENAME = 0x01
        private const val FT_FILESIZE = 0x02
        private const val FT_LASTSEENCOMPLETE = 0x05
        private const val FT_STATUS = 0x14
        private const val FT_DLPRIORITY = 0x18
        private const val FT_GAPSTART = 0x09
        private const val FT_GAPEND = 0x0A

        fun parse(bytes: ByteArray): PartMet {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val version = b.get().toInt() and 0xFF
            require(version == 0xE0 || version == 0xE2) { Texts.get("ed2k.partMet.versionPartMet").format(version) }
            b.getInt() // date
            val hash = ByteArray(16).also { b.get(it) }
            val count = b.getShort().toInt() and 0xFFFF
            val parts = List(count) { ByteArray(16).also { b.get(it) } }
            val tags = b.getInt()
            require(tags in 0..10_000) { Texts.get("ed2k.partMet.fichierPartMet") }
            var name: String? = null
            var size = -1L
            var paused = false
            var complete = 0L
            var priority: Int? = null
            val starts = HashMap<String, Long>()
            val ends = HashMap<String, Long>()
            repeat(tags) {
                var type = b.get().toInt() and 0xFF
                var id = 0
                var tagName: String? = null
                if (type and 0x80 != 0) {
                    type = type and 0x7F
                    id = b.get().toInt() and 0xFF
                } else {
                    val len = b.getShort().toInt() and 0xFFFF
                    if (len == 1) id = b.get().toInt() and 0xFF
                    else tagName = String(ByteArray(len).also { b.get(it) }, Charsets.ISO_8859_1)
                }
                var num: Long? = null
                var str: String? = null
                when (type) {
                    0x01 -> b.position(b.position() + 16)
                    0x02 -> str = readString(b, b.getShort().toInt() and 0xFFFF)
                    0x03 -> num = b.getInt().toLong() and 0xFFFFFFFFL
                    0x04 -> b.getInt()
                    0x05 -> b.get()
                    0x06 -> { val n = b.getShort().toInt() and 0xFFFF; b.position(b.position() + n / 8 + 1) }
                    0x07 -> { val n = b.getInt(); require(n in 0..bytes.size) { Texts.get("ed2k.partMet.fichierPartMet") }; b.position(b.position() + n) }
                    0x08 -> num = b.getShort().toLong() and 0xFFFF
                    0x09 -> num = b.get().toLong() and 0xFF
                    0x0A -> { val n = b.get().toInt() and 0xFF; b.position(b.position() + n) }
                    0x0B -> num = b.getLong()
                    in 0x11..0x20 -> str = readString(b, type - 0x10)
                    else -> error(Texts.get("ed2k.partMet.typeTagInconnu").format(type))
                }
                val gapMark = tagName?.firstOrNull()?.code
                if (tagName != null && tagName.length > 1 && (gapMark == FT_GAPSTART || gapMark == FT_GAPEND) && num != null) {
                    val key = tagName.substring(1)
                    if (gapMark == FT_GAPSTART) starts[key] = num else ends[key] = num
                } else when (id) {
                    FT_FILENAME -> if (str != null && name == null) name = str
                    FT_FILESIZE -> if (num != null) size = num
                    FT_LASTSEENCOMPLETE -> complete = num ?: 0
                    FT_STATUS -> paused = num == 1L
                    FT_DLPRIORITY -> priority = num?.toInt()
                }
            }
            require(size > 0) { Texts.get("ed2k.partMet.tailleAbsentePart") }
            val gaps = starts.keys.mapNotNull { k ->
                val s = starts[k] ?: return@mapNotNull null
                val e = (ends[k] ?: size).coerceAtMost(size)
                if (e > s) s until e else null
            }.sortedBy { it.first }
            return PartMet(hash, parts, name, size, gaps, paused, priority, complete)
        }

        private fun readString(b: ByteBuffer, len: Int): String {
            val raw = ByteArray(len).also { b.get(it) }
            // eMule writes UTF-8 with a BOM, older files Latin-1
            return if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) {
                String(raw, 3, raw.size - 3, Charsets.UTF_8)
            } else {
                val utf = String(raw, Charsets.UTF_8)
                if ('�' in utf) String(raw, Charsets.ISO_8859_1) else utf
            }
        }
    }

    /** Part hashes as jed2k wants them (a single part: the file hash itself). */
    fun hashSet(): List<Hash> {
        val pieces = ((size + Constants.PIECE_SIZE - 1) / Constants.PIECE_SIZE).toInt()
        val list = if (parts.isEmpty()) listOf(hash) else parts
        return list.take(pieces).map { Hash.fromBytes(it) }
    }

    /** The part hashes are those of this file (empty last part of eMule included): else no part could ever be right. */
    private fun hashesAreItsOwn(): Boolean = when (parts.size) {
        0 -> true
        1 -> parts[0].contentEquals(hash)
        else -> Hash.fromHashSet(parts.map { Hash.fromBytes(it) }) == Hash.fromBytes(hash)
    }

    private fun missing(from: Long, to: Long, dataLength: Long): Boolean =
        to > dataLength || gaps.any { it.first < to && it.last + 1 > from }

    /**
     * Resume data for jed2k: complete parts (checked against their hash here, eMule's gap list
     * alone is not trusted) and the blocks already present in the others.
     */
    fun resumeData(data: File, cancelled: () -> Boolean = { false }): Pair<TransferResumeData, Int> {
        val pieces = ((size + Constants.PIECE_SIZE - 1) / Constants.PIECE_SIZE).toInt()
        val hashes = hashSet()
        require(hashes.size == pieces) { Texts.get("ed2k.partMet.empreintesPartiesIncompletes") }
        require(hashesAreItsOwn()) { Texts.get("ed2k.partMet.empreintesPartiesFausses") }
        val trd = TransferResumeData()
        trd.hashes.assignFrom(hashes)
        trd.pieces.resize(pieces)
        var complete = 0
        val length = data.length()
        RandomAccessFile(data, "r").use { raf ->
            val buf = ByteArray(1 shl 20)
            for (p in 0 until pieces) {
                if (cancelled()) error("Import interrompu")
                val start = p * Constants.PIECE_SIZE
                val end = minOf(size, start + Constants.PIECE_SIZE)
                if (!missing(start, end, length)) {
                    val md = MD4()
                    raf.seek(start)
                    var left = end - start
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        md.update(buf, 0, n)
                        left -= n
                    }
                    if (left == 0L && md.digest().contentEquals(hashes[p].getValue())) {
                        trd.pieces.setBit(p)
                        complete++
                        continue
                    }
                }
                // blocks present in an incomplete part: jed2k reads them back and checks the part later
                val blocks = ((end - start + Constants.BLOCK_SIZE - 1) / Constants.BLOCK_SIZE).toInt()
                var have = 0
                val list = ArrayList<PieceBlock>()
                for (k in 0 until blocks) {
                    val bs = start + k * Constants.BLOCK_SIZE
                    val be = minOf(end, bs + Constants.BLOCK_SIZE)
                    if (!missing(bs, be, length)) { list += PieceBlock(p, k); have++ }
                }
                // a part with every block present failed its hash: everything is downloaded again
                if (have < blocks) list.forEach { trd.downloadedBlocks.add(it) }
            }
        }
        return trd to complete
    }
}
