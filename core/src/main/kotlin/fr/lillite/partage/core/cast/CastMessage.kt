package fr.lillite.partage.core.cast

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream

/**
 * LG-13: the frames of the Chromecast protocol (CASTV2): each one a 4-byte big-endian length then
 * a protobuf `CastMessage` (cast_channel.proto of Chromium): 1 protocol_version (0 = CASTV2_1_0),
 * 2 source_id, 3 destination_id, 4 namespace, 5 payload_type (0 = STRING), 6 payload_utf8,
 * 7 payload_binary. The JSON messages travel as strings; the device authentication (#287) is the
 * one binary exchange ([binary], [writeBinary]). Written by hand, no protobuf library for seven fields.
 */
data class CastMessage(
    val source: String,
    val destination: String,
    val namespace: String,
    val payload: String,
) {
    fun encode(): ByteArray {
        val b = ByteArrayOutputStream()
        varintField(b, 1, 0)
        stringField(b, 2, source)
        stringField(b, 3, destination)
        stringField(b, 4, namespace)
        varintField(b, 5, 0)
        stringField(b, 6, payload)
        return b.toByteArray()
    }

    companion object {
        /** The largest message a receiver sends (Chromium caps them at 64 KiB). */
        const val MAX_BYTES = 64 * 1024

        fun decode(bytes: ByteArray): CastMessage {
            var i = 0
            val strings = HashMap<Int, String>()
            fun varint(): Long {
                var shift = 0
                var v = 0L
                while (true) {
                    if (i >= bytes.size) throw EOFException("message CASTV2 tronqué")
                    val c = bytes[i++].toInt() and 0xFF
                    v = v or ((c and 0x7F).toLong() shl shift)
                    if (c and 0x80 == 0) return v
                    shift += 7
                    if (shift > 63) throw IllegalArgumentException("entier CASTV2 trop long")
                }
            }
            while (i < bytes.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> varint()

                    2 -> {
                        val n = varint().toInt()
                        require(n >= 0 && i + n <= bytes.size) { "longueur CASTV2 invalide" }
                        strings[field] = String(bytes, i, n, Charsets.UTF_8)
                        i += n
                    }

                    5 -> i += 4

                    1 -> i += 8

                    else -> throw IllegalArgumentException("type de champ CASTV2 inconnu")
                }
            }
            return CastMessage(strings[2].orEmpty(), strings[3].orEmpty(), strings[4].orEmpty(), strings[6].orEmpty())
        }

        /** Reads one frame, or throws [EOFException] when the receiver closed. */
        fun read(input: DataInputStream): CastMessage = parsed(frame(input), ::decode)

        /** The bytes of one frame (its length checked), or [EOFException] when the receiver closed. */
        fun frame(input: DataInputStream): ByteArray {
            val n = input.readInt()
            if (n !in 0..MAX_BYTES) throw java.io.IOException("message CASTV2 de $n octets refusé")
            return ByteArray(n).also { input.readFully(it) }
        }

        /** A frame's namespace and its binary payload (payload_type BINARY); null payload for a string message. */
        fun binary(bytes: ByteArray): Pair<String, ByteArray?> = parsed(bytes) {
            val f = CastDeviceAuth.Proto.fields(it)
            val ns = (f[4]?.firstOrNull() as? ByteArray)?.toString(Charsets.UTF_8).orEmpty()
            ns to (f[7]?.firstOrNull() as? ByteArray)?.takeIf { (f[5]?.firstOrNull() as? Long) == 1L }
        }

        private fun <T> parsed(bytes: ByteArray, how: (ByteArray) -> T): T = try {
            how(bytes)
        } catch (e: IllegalArgumentException) {
            throw java.io.IOException(e.message, e)
        }

        /** A frame with a binary payload (payload_type 1, field 7). */
        fun writeBinary(out: OutputStream, source: String, destination: String, namespace: String, payload: ByteArray) {
            val b = ByteArrayOutputStream()
            varintField(b, 1, 0)
            stringField(b, 2, source)
            stringField(b, 3, destination)
            stringField(b, 4, namespace)
            varintField(b, 5, 1)
            writeVarint(b, (7 shl 3 or 2).toLong())
            writeVarint(b, payload.size.toLong())
            b.write(payload)
            frameOut(out, b.toByteArray())
        }

        fun write(out: OutputStream, m: CastMessage) = frameOut(out, m.encode())

        private fun frameOut(out: OutputStream, body: ByteArray) {
            val head = byteArrayOf((body.size ushr 24).toByte(), (body.size ushr 16).toByte(), (body.size ushr 8).toByte(), body.size.toByte())
            out.write(head + body)
            out.flush()
        }

        private fun varintField(b: ByteArrayOutputStream, field: Int, v: Long) {
            writeVarint(b, (field shl 3).toLong())
            writeVarint(b, v)
        }

        private fun stringField(b: ByteArrayOutputStream, field: Int, s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeVarint(b, (field shl 3 or 2).toLong())
            writeVarint(b, bytes.size.toLong())
            b.write(bytes)
        }

        private fun writeVarint(b: ByteArrayOutputStream, value: Long) {
            var v = value
            while (v and 0x7FL.inv() != 0L) {
                b.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            b.write(v.toInt())
        }
    }
}
