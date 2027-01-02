package fr.lillite.partage.core.files

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * DG-71: size and SHA-256 of what was written, to compare with what is read back. Before an original is
 * deleted, or a copy called done, the copy must be the same: a full storage may keep the right size with
 * wrong content.
 */
data class Seal(val size: Long, val sha256: String) {
    companion object {
        fun of(file: File): Seal = file.inputStream().use { of(it) }

        fun of(input: InputStream): Seal = copy(input, Nowhere)

        /** Copies [input] to [to], and tells what went through. */
        fun copy(input: InputStream, to: OutputStream): Seal = Sealing(to).let { s ->
            input.copyTo(s, BUFFER)
            s.seal()
        }

        private const val BUFFER = 1 shl 20
    }
}

/** [OutputStream.nullOutputStream] is not in Android 9. */
private object Nowhere : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

/** Passes everything to [out] and keeps the [Seal] of it. */
class Sealing(private val out: OutputStream) : OutputStream() {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var size = 0L

    override fun write(b: Int) = write(byteArrayOf(b.toByte()))

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        digest.update(b, off, len)
        size += len
    }

    override fun flush() = out.flush()

    override fun close() = out.close()

    /** Once, when everything is written. */
    fun seal() = Seal(size, Fingerprint.hex(digest.digest()))
}
