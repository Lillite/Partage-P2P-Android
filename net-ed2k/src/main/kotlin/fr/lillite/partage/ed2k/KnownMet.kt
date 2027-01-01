package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Upload priority of a shared file, with eMule's known.met values and score factors. */
enum class SharePriority(val met: Int, private val labelKey: String, val factor: Int) {
    VERY_LOW(4, "ed2k.knownMet.tresBasse", 2),
    LOW(0, "ed2k.sharePriority.low.label", 6),
    NORMAL(1, "ed2k.sharePriority.normal.label", 7),
    HIGH(2, "ed2k.sharePriority.high.label", 9),
    RELEASE(3, "ed2k.sharePriority.release.label", 18),
    AUTO(5, "ed2k.sharePriority.auto.label", 7);
    val label: String get() = Texts.get(labelKey)


    companion object {
        fun ofMet(v: Long?) = entries.firstOrNull { it.met.toLong() == v } ?: AUTO
    }
}

/** What we remember of a hashed file: identity, where it is, and its upload figures. */
data class KnownFile(
    /** Where the data is: a file path or a content:// address. */
    val path: String,
    val name: String,
    val size: Long,
    /** Last modification time (ms) when hashed: a different one means hash again. */
    val modified: Long,
    val md4: ByteArray,
    val parts: List<ByteArray>,
    val aich: ByteArray?,
    val priority: SharePriority = SharePriority.AUTO,
    val requests: Long = 0,
    val accepts: Long = 0,
    val transferred: Long = 0,
    /** Unix time (s) of the last request; 0 = never. */
    val lastRequest: Long = 0,
    /** Our rating, 0 (none) to 5 (excellent), published on Kad with the comment. */
    val rating: Int = 0,
    val comment: String = "",
    /** ED-98: when its content was last found the same as when hashed (Unix s); 0: unknown; below 0: never, and counted from that date ([ShareRecheck.firstDate]). */
    val checked: Long = 0,
    /** ED-98: parts that no longer are what they were: above 0, the file is not shared. */
    val badParts: Int = 0,
) {
    val md4Hex: String get() = md4.joinToString("") { "%02x".format(it) }
    val aichBase32: String? get() = aich?.let { Base32.encode(it) }

    /** ed2k link with the AICH root when known (eMule's "h=" part). */
    fun link(): String = fr.lillite.partage.core.Links.ed2kLink(name, size, md4Hex).let { l ->
        aichBase32?.let { l.removeSuffix("/") + "h=$it|/" } ?: l
    }

    override fun equals(other: Any?) = other is KnownFile && other.path == path && other.md4.contentEquals(md4) && other.size == size &&
        other.modified == modified && other.priority == priority && other.requests == requests && other.accepts == accepts &&
        other.transferred == transferred && other.lastRequest == lastRequest && other.name == name &&
        other.rating == rating && other.comment == comment && other.checked == checked && other.badParts == badParts
    override fun hashCode() = path.hashCode() * 31 + md4.contentHashCode()
}

/**
 * known.met, eMule's cache of hashed files: read and written in eMule's layout, so the
 * user can bring the file over from a computer (or take ours there). Our own extras
 * (path, last request) are named tags that eMule keeps without using.
 */
object KnownMet {
    private const val HEADER = 0x0E.toByte()
    private const val HEADER_I64 = 0x0F.toByte()
    const val FT_FILENAME = 0x01
    const val FT_FILESIZE = 0x02
    const val FT_FILESIZE_HI = 0x3A
    const val FT_ULPRIORITY = 0x19
    const val FT_AICH_HASH = 0x27
    const val FT_ATTRANSFERRED = 0x50
    const val FT_ATREQUESTED = 0x51
    const val FT_ATACCEPTED = 0x52
    const val FT_ATTRANSFERREDHI = 0x54
    private const val NAME_PATH = "pp2p_path"
    private const val NAME_MTIME = "pp2p_mtime"
    private const val NAME_LASTREQ = "pp2p_lastreq"
    private const val NAME_RATING = "pp2p_rating"
    private const val NAME_COMMENT = "pp2p_comment"
    private const val NAME_CHECKED = "pp2p_checked"
    private const val NAME_BAD = "pp2p_bad"

    fun read(bytes: ByteArray): List<KnownFile> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 5) throw TagFormatException(Texts.get("ed2k.knownMet.knownMetTrop"))
        val h = b.get()
        if (h != HEADER && h != HEADER_I64) throw TagFormatException(Texts.get("ed2k.knownMet.fichierKnownMet"))
        val count = b.int.toLong() and 0xFFFFFFFFL
        val out = ArrayList<KnownFile>()
        try {
            for (i in 0 until minOf(count, 1_000_000L)) {
                val date = b.int.toLong() and 0xFFFFFFFFL
                val md4 = ByteArray(16).also { b.get(it) }
                val nParts = b.short.toInt() and 0xFFFF
                val parts = (0 until nParts).map { ByteArray(16).also { x -> b.get(x) } }
                val nTags = b.int.toLong() and 0xFFFFFFFFL
                if (nTags > 10_000) throw TagFormatException(Texts.get("ed2k.knownMet.tropTags"))
                val tags = (0 until nTags).map { Ed2kTags.read(b) }
                fun num(id: Int) = tags.firstOrNull { it.id == id }?.long
                fun str(id: Int) = tags.firstOrNull { it.id == id }?.string
                fun named(n: String) = tags.firstOrNull { it.name == n }
                val size = (num(FT_FILESIZE) ?: continue) or ((num(FT_FILESIZE_HI) ?: 0) shl 32)
                val name = str(FT_FILENAME) ?: continue
                out += KnownFile(
                    path = named(NAME_PATH)?.string ?: "",
                    name = name,
                    size = size,
                    modified = named(NAME_MTIME)?.long ?: (date * 1000),
                    md4 = md4,
                    parts = parts,
                    aich = str(FT_AICH_HASH)?.let { Base32.decode(it) }?.takeIf { it.size == 20 },
                    priority = SharePriority.ofMet(num(FT_ULPRIORITY)),
                    requests = num(FT_ATREQUESTED) ?: 0,
                    accepts = num(FT_ATACCEPTED) ?: 0,
                    transferred = (num(FT_ATTRANSFERRED) ?: 0) or ((num(FT_ATTRANSFERREDHI) ?: 0) shl 32),
                    lastRequest = named(NAME_LASTREQ)?.long ?: 0,
                    rating = (named(NAME_RATING)?.long ?: 0).toInt().coerceIn(0, 5),
                    comment = named(NAME_COMMENT)?.string ?: "",
                    checked = named(NAME_CHECKED)?.long ?: 0,
                    badParts = (named(NAME_BAD)?.long ?: 0).toInt(),
                )
            }
        } catch (_: BufferUnderflowException) {
        } catch (_: TagFormatException) {
        }
        return out
    }

    fun write(list: List<KnownFile>): ByteArray {
        val entries = list.map { f ->
            f to buildList {
                add(Ed2kTag.of(FT_FILENAME, f.name))
                add(Ed2kTag(FT_FILESIZE, null, TagValue.U32(f.size and 0xFFFFFFFFL)))
                if (f.size > 0xFFFFFFFFL) add(Ed2kTag(FT_FILESIZE_HI, null, TagValue.U32(f.size ushr 32)))
                add(Ed2kTag(FT_ULPRIORITY, null, TagValue.U8(f.priority.met)))
                f.aichBase32?.let { add(Ed2kTag.of(FT_AICH_HASH, it)) }
                add(Ed2kTag(FT_ATREQUESTED, null, TagValue.U32(f.requests and 0xFFFFFFFFL)))
                add(Ed2kTag(FT_ATACCEPTED, null, TagValue.U32(f.accepts and 0xFFFFFFFFL)))
                add(Ed2kTag(FT_ATTRANSFERRED, null, TagValue.U32(f.transferred and 0xFFFFFFFFL)))
                add(Ed2kTag(FT_ATTRANSFERREDHI, null, TagValue.U32(f.transferred ushr 32)))
                if (f.path.isNotEmpty()) add(Ed2kTag(null, NAME_PATH, TagValue.Str(f.path)))
                add(Ed2kTag(null, NAME_MTIME, TagValue.U64(f.modified)))
                if (f.lastRequest > 0) add(Ed2kTag(null, NAME_LASTREQ, TagValue.U32(f.lastRequest)))
                if (f.rating > 0) add(Ed2kTag(null, NAME_RATING, TagValue.U8(f.rating)))
                if (f.comment.isNotEmpty()) add(Ed2kTag(null, NAME_COMMENT, TagValue.Str(f.comment)))
                if (f.checked != 0L) add(Ed2kTag(null, NAME_CHECKED, TagValue.U64(f.checked)))
                if (f.badParts > 0) add(Ed2kTag(null, NAME_BAD, TagValue.U32(f.badParts.toLong())))
            }
        }
        val size = 5 + entries.sumOf { (f, tags) -> 4 + 16 + 2 + 16 * f.parts.size + 4 + tags.sumOf { Ed2kTags.size(it) } }
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(if (list.any { it.size > 0xFFFFFFFFL }) HEADER_I64 else HEADER).putInt(entries.size)
        for ((f, tags) in entries) {
            b.putInt((f.modified / 1000).toInt()).put(f.md4).putShort(f.parts.size.toShort())
            f.parts.forEach { b.put(it) }
            b.putInt(tags.size)
            tags.forEach { Ed2kTags.write(b, it) }
        }
        return b.array()
    }
}
