package fr.lillite.partage.core.backup

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** PN-25: a file seen as blocks with their hash, to find which ones differ between two phones. */
internal object Blocks {
    const val SIZE = 4 shl 20
    private const val HASH = 32
    private const val BUFFER = 1 shl 16

    /** Asked at once: short enough to be read from the storage before the other phone stops waiting. */
    const val WINDOW = 64L * SIZE

    fun count(length: Long): Long = (length + SIZE - 1) / SIZE

    fun hashedSize(length: Long): Long = count(length) * HASH

    /** The hashes, one after the other, of the blocks of the [length] bytes [input] gives. */
    fun hashes(input: InputStream, length: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var left = length
        while (left > 0) {
            val size = minOf(left, SIZE.toLong())
            out.write(hash(input, size))
            left -= size
        }
        return out.toByteArray()
    }

    private fun hash(input: InputStream, size: Long): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER)
        var left = size
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw EOFException()
            sha.update(buf, 0, n)
            left -= n
        }
        return sha.digest()
    }

    /**
     * The parts (from, length) of the [length] bytes of [file] from [from] whose hash is not the one in
     * [theirs]; a block not whole here counts as different. Neighbours go together.
     */
    fun different(file: File, from: Long, length: Long, theirs: ByteArray): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        file.inputStream().use { input ->
            skip(input, from)
            for (n in 0 until count(length).toInt()) {
                val at = from + n.toLong() * SIZE
                val size = minOf(SIZE.toLong(), from + length - at)
                val same = at + size <= file.length() && hash(input, size).contentEquals(theirs.copyOfRange(n * HASH, (n + 1) * HASH))
                val last = out.lastOrNull()
                if (!same && last != null && last.first + last.second == at) out[out.size - 1] = last.first to last.second + size
                else if (!same) out += at to size
            }
        }
        return out
    }

    fun skip(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val n = input.skip(left)
            if (n > 0) left -= n else if (input.read() >= 0) left-- else throw EOFException()
        }
    }

    /** At most [length] bytes of [input]. */
    fun limited(input: InputStream, length: Long): InputStream = object : InputStream() {
        private var left = length

        override fun read(): Int = if (left > 0) input.read().also { if (it >= 0) left-- } else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (left <= 0) -1 else input.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
    }

    /** [file] as it is from [at] on, written there; a failure of the storage is a [StorageFailure]. */
    class Writer(file: File, at: Long, private val written: (Int) -> Unit = {}) : java.io.OutputStream() {
        private val to = onStorage { RandomAccessFile(file, "rw") }.also { f -> onStorage { f.seek(at) } }
        private var since = 0L

        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(b: ByteArray, off: Int, len: Int) {
            onStorage {
                to.write(b, off, len)
                since += len
                if (since >= SYNC) sync()
            }
            written(len)
        }

        fun sync() = onStorage {
            to.fd.sync()
            since = 0
        }

        /** Nothing more than this file: what was there after is gone. */
        fun emptied() = apply { onStorage { to.setLength(0) } }

        override fun close() {
            // after a cut too: what came is counted on by the next try
            runCatching { to.fd.sync() }
            to.close()
        }
    }

    private fun <T> onStorage(work: () -> T): T = try {
        work()
    } catch (e: java.io.IOException) {
        throw StorageFailure(e)
    }

    /** What is not surely on the storage after a power cut, at the end of a file being received. */
    const val SYNC = 32L shl 20
}

/** This phone cannot write (no room, a card taken out): waiting for the network would change nothing. */
class StorageFailure(override val cause: java.io.IOException) : java.io.IOException(cause.message, cause)
