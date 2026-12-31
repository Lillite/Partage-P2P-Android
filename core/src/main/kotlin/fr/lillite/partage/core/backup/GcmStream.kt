package fr.lillite.partage.core.backup

import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.io.CipherIOException
import org.bouncycastle.crypto.io.CipherInputStream
import org.bouncycastle.crypto.io.CipherOutputStream
import org.bouncycastle.crypto.io.InvalidCipherTextIOException
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM by small pieces (PN-15). Android's own GCM keeps the whole text in memory until its
 * end: a backup of a hundred MiB does not fit in the memory of an app. Bouncy Castle's gives each
 * piece at once; the bytes are the same as those of « AES/GCM/NoPadding ».
 */
internal class GcmStream(private val key: SecretKeySpec, private val iv: ByteArray, private val aad: ByteArray) {
    /** Encrypts what [write] produces into [out], followed by the tag. [out] stays open. */
    fun encrypt(out: OutputStream, write: (OutputStream) -> Unit) {
        val kept = object : FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

            override fun close() = flush()
        }
        val sink = CipherOutputStream(kept, cipher(true))
        write(sink)
        // the tag is written here: never after a failure of [write]
        try {
            sink.close()
        } catch (e: CipherIOException) {
            // the real reason (no room…) is what the user is told
            throw e.cause as? IOException ?: e
        }
    }

    /** Reads [input], the encrypted bytes then their tag, to its end: true when the tag is theirs. Nothing is given before. */
    fun verify(input: InputStream): Boolean {
        val plain = decrypt(input)
        val buf = ByteArray(CHUNK)
        return try {
            while (plain.read(buf) >= 0) Unit
            true
        } catch (_: InvalidCipherTextIOException) {
            false
        }
    }

    /** The bytes of [input] (as in [verify]), decrypted as they are read. Only after [verify]; whoever opened [input] closes it. */
    fun decrypt(input: InputStream): InputStream = CipherInputStream(input, cipher(false), CHUNK)

    private fun cipher(encrypts: Boolean) = GCMBlockCipher.newInstance(AESEngine.newInstance()).apply {
        init(encrypts, AEADParameters(KeyParameter(key.encoded), TAG_BYTES * Byte.SIZE_BITS, iv, aad))
    }

    companion object {
        const val TAG_BYTES = 16
        const val IV_BYTES = 12
        private const val CHUNK = 1 shl 16
    }
}
