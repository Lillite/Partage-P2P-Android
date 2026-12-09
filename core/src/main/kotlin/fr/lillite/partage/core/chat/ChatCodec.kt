package fr.lillite.partage.core.chat

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wire format of the chat between two Partage P2P (any transport: an eMule private opcode, a
 * hidden BitTorrent chat line…). Little endian. Every frame starts with its kind (u8).
 *
 * - [KIND_MESSAGE]: id (i64), sent at (i64, ms), text (u16 length + UTF-8), attachments
 *   (u8 count, then for each: hash (u8 length + ASCII), size (i64), name (u16 + UTF-8),
 *   mime (u8 + ASCII)), then an optional room (u8 length + UTF-8, 0 = private message).
 * - [KIND_RECEIVED] / [KIND_READ]: u8 count, then that many ids (i64).
 *
 * Decoding never throws: a malformed frame gives null (the fuzzing of the packets covers it).
 */
object ChatCodec {
    const val KIND_MESSAGE: Byte = 1
    const val KIND_RECEIVED: Byte = 2
    const val KIND_READ: Byte = 3
    const val MAX_TEXT_BYTES = 4_000
    const val MAX_ROOM = 64
    private const val MAX_IDS = 200

    data class Frame(
        val kind: Byte,
        val id: Long = 0,
        val sentAt: Long = 0,
        val text: String = "",
        val attachments: List<Attachment> = emptyList(),
        val room: String = "",
        val ids: List<Long> = emptyList(),
    )

    fun message(id: Long, sentAt: Long, text: String, attachments: List<Attachment> = emptyList(), room: String = ""): ByteArray {
        val t = cut(text.toByteArray(Charsets.UTF_8), MAX_TEXT_BYTES)
        val atts = attachments.take(Attachment.MAX_PER_MESSAGE).map { a ->
            Triple(cut(a.hash.toByteArray(Charsets.US_ASCII), 255), cut(a.name.take(Attachment.MAX_NAME).toByteArray(Charsets.UTF_8), 0xFFFF), cut(a.mime.toByteArray(Charsets.US_ASCII), 255)) to a.size
        }
        val r = cut(room.take(MAX_ROOM).toByteArray(Charsets.UTF_8), 255)
        val size = 1 + 8 + 8 + 2 + t.size + 1 + atts.sumOf { (b, _) -> 1 + b.first.size + 8 + 2 + b.second.size + 1 + b.third.size } + 1 + r.size
        val out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        out.put(KIND_MESSAGE).putLong(id).putLong(sentAt).putShort(t.size.toShort()).put(t).put(atts.size.toByte())
        atts.forEach { (b, s) ->
            out.put(b.first.size.toByte()).put(b.first).putLong(s).putShort(b.second.size.toShort()).put(b.second).put(b.third.size.toByte()).put(b.third)
        }
        out.put(r.size.toByte()).put(r)
        return out.array()
    }

    fun receipt(kind: Byte, ids: List<Long>): ByteArray {
        require(kind == KIND_RECEIVED || kind == KIND_READ)
        val l = ids.take(MAX_IDS)
        val out = ByteBuffer.allocate(2 + 8 * l.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put(kind).put(l.size.toByte())
        l.forEach { out.putLong(it) }
        return out.array()
    }

    fun decode(p: ByteArray): Frame? = runCatching {
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        when (val kind = b.get()) {
            KIND_MESSAGE -> {
                val id = b.long
                val at = b.long
                val text = str(b, b.short.toInt() and 0xFFFF, Charsets.UTF_8)
                val n = b.get().toInt() and 0xFF
                if (n > Attachment.MAX_PER_MESSAGE) return null
                val atts = (0 until n).map {
                    val hash = str(b, b.get().toInt() and 0xFF, Charsets.US_ASCII)
                    val size = b.long
                    val name = str(b, b.short.toInt() and 0xFFFF, Charsets.UTF_8)
                    val mime = str(b, b.get().toInt() and 0xFF, Charsets.US_ASCII)
                    Attachment(safeName(name), size, hash.filter { it.isLetterOrDigit() }, mime.filter { it.isLetterOrDigit() || it in "/.+-" })
                }
                val room = if (b.hasRemaining()) str(b, b.get().toInt() and 0xFF, Charsets.UTF_8).take(MAX_ROOM) else ""
                if (id == 0L) null else Frame(kind, id, at, text, atts, room)
            }
            KIND_RECEIVED, KIND_READ -> {
                val n = b.get().toInt() and 0xFF
                Frame(kind, ids = (0 until minOf(n, MAX_IDS)).map { b.long })
            }
            else -> null
        }
    }.getOrNull()

    /** A file name from another client: no path, no control characters. */
    fun safeName(s: String): String =
        s.substringAfterLast('/').substringAfterLast('\\').filter { !it.isISOControl() }.trim().trimStart('.').ifBlank { "fichier" }.take(Attachment.MAX_NAME)

    private fun str(b: ByteBuffer, len: Int, cs: java.nio.charset.Charset): String {
        require(len <= b.remaining())
        val a = ByteArray(len); b.get(a)
        return String(a, cs)
    }

    private fun cut(a: ByteArray, max: Int) = if (a.size <= max) a else a.copyOf(max)
}
