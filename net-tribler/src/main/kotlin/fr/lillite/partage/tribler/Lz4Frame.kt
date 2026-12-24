package fr.lillite.partage.tribler

import java.io.ByteArrayOutputStream

/**
 * LH-3, LH-4: the LZ4 frame format (lz4 frame v1.6.x) Tribler's search answers are packed in. Read
 * whole: linked or independent blocks, compressed or stored, with or without checksums; the output
 * is capped (a packet of 1.5 kB cannot honestly unpack to more than [MAX_OUTPUT]). Written as stored
 * blocks: valid LZ4 that any reader takes, and an answer of 1.3 kB has nothing to gain from more.
 */
object Lz4Frame {
    private const val MAGIC = 0x184D2204
    const val MAX_OUTPUT = 4 * 1024 * 1024
    private const val STORED = 0x80000000.toInt()

    /** The frame Tribler sends for « no result » (LZ4_EMPTY_ARCHIVE). */
    val EMPTY: ByteArray = byteArrayOf(0x04, 0x22, 0x4d, 0x18, 0x40, 0x40, 0xc0.toByte(), 0, 0, 0, 0)

    class Decoded(val data: ByteArray, val consumed: Int)

    fun decode(input: ByteArray, offset: Int = 0): Decoded {
        var p = offset
        fun le32(): Int {
            if (p + 4 > input.size) throw WireException("trame LZ4 coupée")
            val v = (input[p].toInt() and 0xFF) or ((input[p + 1].toInt() and 0xFF) shl 8) or
                ((input[p + 2].toInt() and 0xFF) shl 16) or ((input[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        if (le32() != MAGIC) throw WireException("pas une trame LZ4")
        if (p + 3 > input.size) throw WireException("en-tête LZ4 coupé")
        val descStart = p
        val flg = input[p++].toInt() and 0xFF
        p++ // BD: block size, not needed to read
        if (flg shr 6 != 1) throw WireException("version LZ4 inconnue")
        val blockSum = flg and 0x10 != 0
        if (flg and 0x08 != 0) p += 8
        val contentSum = flg and 0x04 != 0
        if (flg and 0x01 != 0) p += 4
        if (p >= input.size) throw WireException("en-tête LZ4 coupé")
        val hc = input[p].toInt() and 0xFF
        if (hc != (xxh32(input, descStart, p - descStart) ushr 8) and 0xFF) throw WireException("somme de l'en-tête LZ4 fausse")
        p++
        val out = Output()
        while (true) {
            val size = le32()
            if (size == 0) break
            val n = size and 0x7FFFFFFF
            if (n < 0 || p + n > input.size) throw WireException("bloc LZ4 coupé")
            if (size and STORED != 0) out.write(input, p, n) else decodeBlock(input, p, n, out)
            p += n
            if (blockSum) p += 4
        }
        if (contentSum) p += 4
        if (p > input.size) throw WireException("trame LZ4 coupée")
        return Decoded(out.toByteArray(), p - offset)
    }

    /** One LZ4 block; matches may reach back into earlier blocks (linked blocks). */
    private fun decodeBlock(src: ByteArray, start: Int, length: Int, out: Output) {
        var p = start
        val end = start + length
        while (p < end) {
            val token = src[p++].toInt() and 0xFF
            var lit = token ushr 4
            if (lit == 15) {
                var b: Int
                do {
                    if (p >= end) throw WireException("bloc LZ4 faux")
                    b = src[p++].toInt() and 0xFF
                    lit += b
                } while (b == 255)
            }
            if (p + lit > end) throw WireException("bloc LZ4 faux")
            out.write(src, p, lit)
            p += lit
            if (p >= end) break // the last sequence has literals only
            if (p + 2 > end) throw WireException("bloc LZ4 faux")
            val off = (src[p].toInt() and 0xFF) or ((src[p + 1].toInt() and 0xFF) shl 8)
            p += 2
            var len = token and 0x0F
            if (len == 15) {
                var b: Int
                do {
                    if (p >= end) throw WireException("bloc LZ4 faux")
                    b = src[p++].toInt() and 0xFF
                    len += b
                } while (b == 255)
            }
            out.copyMatch(off, len + 4)
        }
    }

    /** A frame of stored (uncompressed) independent blocks, with a correct header sum. */
    fun encode(data: ByteArray): ByteArray {
        val w = ByteArrayOutputStream()
        fun le32(v: Int) {
            w.write(v and 0xFF)
            w.write((v ushr 8) and 0xFF)
            w.write((v ushr 16) and 0xFF)
            w.write((v ushr 24) and 0xFF)
        }
        le32(MAGIC)
        val desc = byteArrayOf(0x60, 0x40) // version 1, independent blocks; 64 KiB blocks
        w.write(desc)
        w.write((xxh32(desc, 0, 2) ushr 8) and 0xFF)
        var p = 0
        while (p < data.size) {
            val n = minOf(BLOCK, data.size - p)
            le32(n or STORED)
            w.write(data, p, n)
            p += n
        }
        le32(0)
        return w.toByteArray()
    }

    private const val BLOCK = 64 * 1024

    private class Output {
        var buf = ByteArray(4096)
        var size = 0

        private fun room(n: Int) {
            if (size + n > MAX_OUTPUT) throw WireException("trame LZ4 trop grande")
            if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
        }

        fun write(src: ByteArray, off: Int, n: Int) {
            room(n)
            System.arraycopy(src, off, buf, size, n)
            size += n
        }

        fun copyMatch(offset: Int, n: Int) {
            if (offset == 0 || offset > size) throw WireException("bloc LZ4 faux")
            room(n)
            var from = size - offset
            repeat(n) { buf[size++] = buf[from++] }
        }

        fun toByteArray() = buf.copyOf(size)
    }

    // xxHash32, seed 0: only for the frame header's one-octet sum
    private const val P1 = -0x61c8864f
    private const val P2 = -0x7a143589
    private const val P3 = -0x3d4d51c3
    private const val P4 = 0x27d4eb2f
    private const val P5 = 0x165667b1

    fun xxh32(data: ByteArray, off: Int, len: Int): Int {
        var p = off
        val end = off + len
        fun i32(at: Int) = (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8) or
            ((data[at + 2].toInt() and 0xFF) shl 16) or ((data[at + 3].toInt() and 0xFF) shl 24)
        var h: Int
        if (len >= 16) {
            var v1 = P1 + P2
            var v2 = P2
            var v3 = 0
            var v4 = -P1
            while (p + 16 <= end) {
                v1 = Integer.rotateLeft(v1 + i32(p) * P2, 13) * P1
                v2 = Integer.rotateLeft(v2 + i32(p + 4) * P2, 13) * P1
                v3 = Integer.rotateLeft(v3 + i32(p + 8) * P2, 13) * P1
                v4 = Integer.rotateLeft(v4 + i32(p + 12) * P2, 13) * P1
                p += 16
            }
            h = Integer.rotateLeft(v1, 1) + Integer.rotateLeft(v2, 7) + Integer.rotateLeft(v3, 12) + Integer.rotateLeft(v4, 18)
        } else {
            h = P5
        }
        h += len
        while (p + 4 <= end) {
            h = Integer.rotateLeft(h + i32(p) * P3, 17) * P4
            p += 4
        }
        while (p < end) {
            h = Integer.rotateLeft(h + (data[p].toInt() and 0xFF) * P5, 11) * P1
            p++
        }
        h = (h xor (h ushr 15)) * P2
        h = (h xor (h ushr 13)) * P3
        return h xor (h ushr 16)
    }
}
