package fr.lillite.partage.core.backup

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM by small pieces (PN-15). Android's own GCM keeps the whole text in memory until its
 * end: a backup of a hundred MiB does not fit in the memory of an app. The bytes are the same as
 * those of « AES/GCM/NoPadding » with a 12-byte nonce: AES in counter mode, and the GHASH tag of
 * NIST SP 800-38D.
 */
internal class GcmStream(private val key: SecretKeySpec, private val iv: ByteArray, aad: ByteArray) {
    private val hash = Ghash(block(ByteArray(BLOCK)))
    private val aadBytes = aad.size.toLong()

    init {
        require(iv.size == IV_BYTES)
        hash.update(aad, 0, aad.size)
        hash.pad()
    }

    /** Encrypts what [write] produces into [out], followed by the tag. */
    fun encrypt(out: OutputStream, write: (OutputStream) -> Unit) {
        val cipher = counter(Cipher.ENCRYPT_MODE)
        var total = 0L
        val sink = object : OutputStream() {
            private val one = ByteArray(1)

            override fun write(b: Int) {
                one[0] = b.toByte()
                write(one, 0, 1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                var at = off
                while (at < off + len) {
                    val n = minOf(CHUNK, off + len - at)
                    val done = cipher.update(b, at, n)
                    if (done != null) send(done)
                    at += n
                }
            }

            fun send(done: ByteArray) {
                hash.update(done, 0, done.size)
                total += done.size
                out.write(done)
            }
        }
        write(sink)
        cipher.doFinal()?.let(sink::send)
        out.write(tag(total))
    }

    /** Reads the [size] encrypted bytes of [input]: true when [tag] is theirs. Nothing is decrypted before. */
    fun verify(input: InputStream, size: Long, tag: ByteArray): Boolean {
        val buf = ByteArray(CHUNK)
        var left = size
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) return false
            hash.update(buf, 0, n)
            left -= n
        }
        return MessageDigest.isEqual(tag(size), tag)
    }

    /** The [size] encrypted bytes of [input], decrypted as they are read. Only after [verify]. */
    fun decrypt(input: InputStream, size: Long): InputStream =
        javax.crypto.CipherInputStream(Limited(input, size), counter(Cipher.DECRYPT_MODE))

    /** Only the first [left] bytes of [input]. */
    private class Limited(private val input: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else input.read().also { if (it >= 0) left-- }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) return -1
            return input.read(b, off, minOf(left, len.toLong()).toInt()).also { if (it > 0) left -= it }
        }

        override fun close() = input.close()
    }

    private fun counter(mode: Int): Cipher = ctr(mode, iv + byteArrayOf(0, 0, 0, 2))

    private fun ctr(mode: Int, start: ByteArray) = Cipher.getInstance("AES/CTR/NoPadding").apply { init(mode, key, IvParameterSpec(start)) }

    /** AES of one block: the counter mode of zeros started there. */
    private fun block(b: ByteArray): ByteArray = ctr(Cipher.ENCRYPT_MODE, b).doFinal(ByteArray(BLOCK))

    private fun tag(textBytes: Long): ByteArray {
        hash.pad()
        val sum = hash.digest(aadBytes * Byte.SIZE_BITS, textBytes * Byte.SIZE_BITS)
        val mask = block(iv + byteArrayOf(0, 0, 0, 1))
        return ByteArray(BLOCK) { (sum[it].toInt() xor mask[it].toInt()).toByte() }
    }

    companion object {
        const val BLOCK = 16
        const val IV_BYTES = 12
        private const val CHUNK = 1 shl 16
    }
}

/** GHASH (NIST SP 800-38D, 6.4), one byte at a time with tables made for the key [h]. */
private class Ghash(h: ByteArray) {
    private val tableHi = LongArray(BYTES)
    private val tableLo = LongArray(BYTES)
    private val reduce = LongArray(BYTES)
    private var hi = 0L
    private var lo = 0L

    /** The block being filled, and how many bytes it holds. */
    private val pending = ByteArray(GcmStream.BLOCK)
    private var filled = 0

    init {
        var a = java.nio.ByteBuffer.wrap(h).getLong(0)
        var b = java.nio.ByteBuffer.wrap(h).getLong(Long.SIZE_BYTES)
        var bit = BYTES / 2
        while (bit > 0) {
            tableHi[bit] = a
            tableLo[bit] = b
            val carry = b and 1L
            b = (b ushr 1) or (a shl (Long.SIZE_BITS - 1))
            a = (a ushr 1) xor (if (carry != 0L) POLYNOMIAL else 0L)
            bit = bit shr 1
        }
        for (i in 1 until BYTES) {
            val top = Integer.highestOneBit(i)
            if (top == i) continue
            tableHi[i] = tableHi[top] xor tableHi[i xor top]
            tableLo[i] = tableLo[top] xor tableLo[i xor top]
        }
        for (i in 0 until BYTES) {
            var low = i.toLong()
            var high = 0L
            repeat(Byte.SIZE_BITS) {
                val carry = low and 1L
                low = low ushr 1
                high = (high ushr 1) xor (if (carry != 0L) POLYNOMIAL else 0L)
            }
            reduce[i] = high
        }
    }

    fun update(b: ByteArray, off: Int, len: Int) {
        for (i in off until off + len) {
            pending[filled++] = b[i]
            if (filled == pending.size) flush()
        }
    }

    /** Zeros up to the end of the block. */
    fun pad() {
        if (filled == 0) return
        pending.fill(0, filled)
        flush()
    }

    fun digest(aadBits: Long, textBits: Long): ByteArray {
        mix(aadBits, textBits)
        return java.nio.ByteBuffer.allocate(GcmStream.BLOCK).putLong(hi).putLong(lo).array()
    }

    private fun flush() {
        filled = 0
        mix(long(0), long(Long.SIZE_BYTES))
    }

    private fun long(at: Int): Long {
        var v = 0L
        for (i in at until at + Long.SIZE_BYTES) v = (v shl Byte.SIZE_BITS) or (pending[i].toLong() and MASK)
        return v
    }

    /** This = (this xor block) · H, from the last byte to the first. */
    private fun mix(blockHi: Long, blockLo: Long) {
        val x = hi xor blockHi
        val y = lo xor blockLo
        var a = 0L
        var b = 0L
        for (i in 0 until GcmStream.BLOCK) {
            val word = if (i < Long.SIZE_BYTES) y else x
            val byte = ((word ushr (Byte.SIZE_BITS * (i % Long.SIZE_BYTES))) and MASK).toInt()
            val out = (b and MASK).toInt()
            b = ((b ushr Byte.SIZE_BITS) or (a shl (Long.SIZE_BITS - Byte.SIZE_BITS))) xor tableLo[byte]
            a = (a ushr Byte.SIZE_BITS) xor reduce[out] xor tableHi[byte]
        }
        hi = a
        lo = b
    }

    private companion object {
        const val BYTES = 256
        const val MASK = 0xFFL
        const val POLYNOMIAL = 0xE1L shl 56
    }
}
