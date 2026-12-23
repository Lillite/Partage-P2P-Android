package fr.lillite.partage.bittorrent.web

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Semaphore
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * A web interface password kept only as a salted, slow hash: PBKDF2-HMAC-SHA512, 100 000
 * rounds, 16 random salt bytes, 64 bytes out, written « salt:hash » in base 64. These are exactly
 * qBittorrent's choices (src/base/utils/password.cpp, WebUI\Password_PBKDF2), so a password set
 * in qBittorrent can be brought over as it is. The clear password is never kept.
 */
class PasswordHash private constructor(private val salt: ByteArray, private val hash: ByteArray) {
    /** « salt:hash », both in base 64, as qBittorrent writes it. */
    val encoded: String get() = b64.encodeToString(salt) + ":" + b64.encodeToString(hash)

    /**
     * Compares in constant time. An empty password is never right, and is hashed all the same
     * (Android's provider refuses an empty one), so that it takes as long as any other.
     */
    fun matches(password: String): Boolean = MessageDigest.isEqual(derive(password.ifEmpty { "\u0000" }, salt), hash) && password.isNotEmpty()

    override fun equals(other: Any?): Boolean = other is PasswordHash && encoded == other.encoded

    override fun hashCode(): Int = encoded.hashCode()

    /** Never the hash itself, so that it does not end up in a log. */
    override fun toString(): String = "PasswordHash(***)"

    companion object {
        const val ROUNDS = 100_000
        private const val SALT_BYTES = 16
        private const val HASH_BYTES = 64
        private val b64 = Base64.getEncoder()

        /** At most two hashes at a time: a burst of wrong passwords cannot hold every core of the phone. */
        private val gate = Semaphore(2, true)

        /** A new hash of [password], with a fresh salt. */
        fun of(password: String, random: SecureRandom = SecureRandom()): PasswordHash {
            val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
            return PasswordHash(salt, derive(password, salt))
        }

        /** « salt:hash » (qBittorrent's « @ByteArray(…) » wrapper accepted too); null when it is not one. */
        fun parse(text: String): PasswordHash? {
            val t = text.trim().removePrefix("@ByteArray(").removeSuffix(")")
            val parts = t.split(':')
            if (parts.size != 2) return null
            val salt = runCatching { Base64.getDecoder().decode(parts[0]) }.getOrNull() ?: return null
            val hash = runCatching { Base64.getDecoder().decode(parts[1]) }.getOrNull() ?: return null
            return if (salt.size == SALT_BYTES && hash.size == HASH_BYTES) PasswordHash(salt, hash) else null
        }

        private fun derive(password: String, salt: ByteArray): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), salt, ROUNDS, HASH_BYTES * Byte.SIZE_BITS)
            gate.acquireUninterruptibly()
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
            } finally {
                gate.release()
                spec.clearPassword()
            }
        }
    }
}
