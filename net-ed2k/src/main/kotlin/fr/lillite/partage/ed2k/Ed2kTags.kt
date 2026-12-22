package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * eD2k tags, the "name = value" records of server.met, known.met, part.met and many packets.
 * A tag is named either by one byte (eMule's usual ids) or by a string ("users", "files").
 * Both the classic layout and eMule's compact one (type | 0x80, then the id) are read;
 * the classic layout is written, which every client and server understands.
 */
sealed interface TagValue {
    data class Str(val v: String) : TagValue
    data class U32(val v: Long) : TagValue
    data class U16(val v: Int) : TagValue
    data class U8(val v: Int) : TagValue
    data class U64(val v: Long) : TagValue
    data class F32(val v: Float) : TagValue
    data class Hash16(val v: ByteArray) : TagValue {
        override fun equals(other: Any?) = other is Hash16 && other.v.contentEquals(v)
        override fun hashCode() = v.contentHashCode()
    }
    data class Blob(val v: ByteArray) : TagValue {
        override fun equals(other: Any?) = other is Blob && other.v.contentEquals(v)
        override fun hashCode() = v.contentHashCode()
    }
}

data class Ed2kTag(val id: Int?, val name: String?, val value: TagValue) {
    init { require((id == null) != (name == null)) { Texts.get("ed2k.ed2kTags.tagSoitNumero") } }

    val long: Long? get() = when (value) {
        is TagValue.U32 -> value.v
        is TagValue.U16 -> value.v.toLong()
        is TagValue.U8 -> value.v.toLong()
        is TagValue.U64 -> value.v
        else -> null
    }
    val string: String? get() = (value as? TagValue.Str)?.v

    companion object {
        fun of(id: Int, v: String) = Ed2kTag(id, null, TagValue.Str(v))
        fun of(id: Int, v: Long) = Ed2kTag(id, null, if (v in 0..0xFFFFFFFFL) TagValue.U32(v) else TagValue.U64(v))
        fun named(name: String, v: Long) = Ed2kTag(null, name, TagValue.U32(v))
    }
}

class TagFormatException(message: String) : Exception(message)

object Ed2kTags {
    private const val HASH = 0x01
    private const val STRING = 0x02
    private const val UINT32 = 0x03
    private const val FLOAT32 = 0x04
    private const val BOOL = 0x05
    private const val BOOLARRAY = 0x06
    private const val BLOB = 0x07
    private const val UINT16 = 0x08
    private const val UINT8 = 0x09
    private const val BSOB = 0x0A
    private const val UINT64 = 0x0B
    private const val STR1 = 0x11
    private const val STR16 = 0x20

    /** Reads one tag; [b] must be little-endian. Throws [TagFormatException] on malformed input. */
    fun read(b: ByteBuffer): Ed2kTag = try {
        check(b.order() == ByteOrder.LITTLE_ENDIAN)
        val rawType = b.get().toInt() and 0xFF
        val compact = rawType and 0x80 != 0
        val type = rawType and 0x7F
        var id: Int? = null
        var name: String? = null
        if (compact) {
            id = b.get().toInt() and 0xFF
        } else {
            val len = b.short.toInt() and 0xFFFF
            if (len > b.remaining()) throw TagFormatException(Texts.get("ed2k.ed2kTags.nomTagTrop"))
            val bytes = ByteArray(len).also { b.get(it) }
            if (len == 1) id = bytes[0].toInt() and 0xFF else name = String(bytes, Charsets.UTF_8)
        }
        val value: TagValue = when (type) {
            HASH -> TagValue.Hash16(ByteArray(16).also { b.get(it) })
            STRING -> TagValue.Str(str(b, b.short.toInt() and 0xFFFF))
            UINT32 -> TagValue.U32(b.int.toLong() and 0xFFFFFFFFL)
            FLOAT32 -> TagValue.F32(b.float)
            BOOL -> TagValue.U8(b.get().toInt() and 0xFF)
            BOOLARRAY -> { val bits = b.short.toInt() and 0xFFFF; TagValue.Blob(ByteArray((bits + 7) / 8).also { b.get(it) }) }
            BLOB -> { val n = b.int; if (n < 0 || n > b.remaining()) throw TagFormatException(Texts.get("ed2k.ed2kTags.blobTropLong")); TagValue.Blob(ByteArray(n).also { b.get(it) }) }
            UINT16 -> TagValue.U16(b.short.toInt() and 0xFFFF)
            UINT8 -> TagValue.U8(b.get().toInt() and 0xFF)
            BSOB -> { val n = b.get().toInt() and 0xFF; TagValue.Blob(ByteArray(n).also { b.get(it) }) }
            UINT64 -> TagValue.U64(b.long)
            in STR1..STR16 -> TagValue.Str(str(b, type - STR1 + 1))
            else -> throw TagFormatException(Texts.get("ed2k.ed2kTags.typeTagInconnu", type))
        }
        Ed2kTag(id, name, value)
    } catch (e: BufferUnderflowException) {
        throw TagFormatException(Texts.get("ed2k.ed2kTags.tagTronque"))
    }

    private fun str(b: ByteBuffer, len: Int): String {
        if (len > b.remaining()) throw TagFormatException(Texts.get("ed2k.ed2kTags.texteTropLong"))
        val bytes = ByteArray(len).also { b.get(it) }
        // eMule writes UTF-8 (with or without BOM); very old files used Latin-1.
        val start = if (len >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        val utf8 = Charsets.UTF_8.newDecoder()
        return runCatching { utf8.decode(ByteBuffer.wrap(bytes, start, len - start)).toString() }
            .getOrElse { String(bytes, start, len - start, Charsets.ISO_8859_1) }
    }

    fun size(t: Ed2kTag): Int {
        val head = 1 + 2 + (t.name?.toByteArray(Charsets.UTF_8)?.size ?: 1)
        return head + when (val v = t.value) {
            is TagValue.Str -> 2 + v.v.toByteArray(Charsets.UTF_8).size
            is TagValue.U32, is TagValue.F32 -> 4
            is TagValue.U16 -> 2
            is TagValue.U8 -> 1
            is TagValue.U64 -> 8
            is TagValue.Hash16 -> 16
            is TagValue.Blob -> 4 + v.v.size
        }
    }

    fun write(b: ByteBuffer, t: Ed2kTag) {
        val v = t.value
        b.put(
            when (v) {
                is TagValue.Str -> STRING
                is TagValue.U32 -> UINT32
                is TagValue.F32 -> FLOAT32
                is TagValue.U16 -> UINT16
                is TagValue.U8 -> UINT8
                is TagValue.U64 -> UINT64
                is TagValue.Hash16 -> HASH
                is TagValue.Blob -> BLOB
            }.toByte(),
        )
        if (t.id != null) {
            b.putShort(1).put(t.id.toByte())
        } else {
            val n = t.name!!.toByteArray(Charsets.UTF_8)
            b.putShort(n.size.toShort()).put(n)
        }
        when (v) {
            is TagValue.Str -> v.v.toByteArray(Charsets.UTF_8).let { b.putShort(it.size.toShort()).put(it) }
            is TagValue.U32 -> b.putInt(v.v.toInt())
            is TagValue.F32 -> b.putFloat(v.v)
            is TagValue.U16 -> b.putShort(v.v.toShort())
            is TagValue.U8 -> b.put(v.v.toByte())
            is TagValue.U64 -> b.putLong(v.v)
            is TagValue.Hash16 -> b.put(v.v)
            is TagValue.Blob -> b.putInt(v.v.size).put(v.v)
        }
    }
}
