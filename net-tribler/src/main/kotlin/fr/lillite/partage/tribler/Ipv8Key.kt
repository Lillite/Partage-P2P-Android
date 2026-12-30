package fr.lillite.partage.tribler

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * LH-1: an IPv8 identity as Tribler makes it (« curve25519 » keys of py-ipv8 3.2): an X25519 key
 * for the tunnels' key exchange and an Ed25519 key that signs. On the wire the public key is
 * « LibNaCLPK: » + X25519 (32) + Ed25519 (32) = 74 octets; its SHA-1 is the peer's « mid ».
 */
class Ipv8PublicKey private constructor(val bin: ByteArray) {
    val cryptKey: ByteArray get() = bin.copyOfRange(PREFIX_LEN, PREFIX_LEN + KEY_LEN)
    private val verifyKey = Ed25519PublicKeyParameters(bin, PREFIX_LEN + KEY_LEN)

    /** The peer's identifier in IPv8: SHA-1 of the public key as sent. */
    val mid: ByteArray by lazy { MessageDigest.getInstance("SHA-1").digest(bin) }

    fun verify(message: ByteArray, signature: ByteArray, offset: Int = 0, length: Int = message.size): Boolean {
        if (signature.size != SIGNATURE_LEN) return false
        val v = Ed25519Signer()
        v.init(false, verifyKey)
        v.update(message, offset, length)
        return v.verifySignature(signature)
    }

    override fun equals(other: Any?) = other is Ipv8PublicKey && other.bin.contentEquals(bin)

    override fun hashCode() = bin.contentHashCode()

    companion object {
        val PUBLIC_PREFIX = "LibNaCLPK:".toByteArray(Charsets.US_ASCII)
        const val PREFIX_LEN = 10
        const val KEY_LEN = 32
        const val BIN_LEN = PREFIX_LEN + 2 * KEY_LEN
        const val SIGNATURE_LEN = 64

        /** Only the LibNaCL form of Tribler's users; the old M2Crypto keys, still those of py-ipv8's bootstrap servers, are [Ipv8EcPublicKey]. */
        fun fromBin(bin: ByteArray): Ipv8PublicKey? {
            if (bin.size != BIN_LEN) return null
            for (i in 0 until PREFIX_LEN) if (bin[i] != PUBLIC_PREFIX[i]) return null
            return runCatching { Ipv8PublicKey(bin.copyOf()) }.getOrNull()
        }

        /** The 64 octets Tribler's metadata carries (« LibNaCLPK: » dropped). */
        fun fromRaw64(raw: ByteArray): Ipv8PublicKey? = if (raw.size != 2 * KEY_LEN) null else fromBin(PUBLIC_PREFIX + raw)
    }
}

/** LH-1: our own identity; [bin] (« LibNaCLSK: » + X25519 secret + Ed25519 seed) is what is kept, sealed by the app. */
class Ipv8PrivateKey private constructor(val bin: ByteArray) {
    private val signKey = Ed25519PrivateKeyParameters(bin, PREFIX_LEN + Ipv8PublicKey.KEY_LEN)
    private val cryptSecret = X25519PrivateKeyParameters(bin, PREFIX_LEN)

    val public: Ipv8PublicKey = Ipv8PublicKey.fromBin(
        Ipv8PublicKey.PUBLIC_PREFIX + cryptSecret.generatePublicKey().encoded + signKey.generatePublicKey().encoded,
    )!!

    /** The X25519 secret, for the tunnels' handshake (lot 7b). */
    fun cryptSecret(): X25519PrivateKeyParameters = cryptSecret

    fun sign(message: ByteArray, offset: Int = 0, length: Int = message.size): ByteArray {
        val s = Ed25519Signer()
        s.init(true, signKey)
        s.update(message, offset, length)
        return s.generateSignature()
    }

    companion object {
        private val SECRET_PREFIX = "LibNaCLSK:".toByteArray(Charsets.US_ASCII)
        private const val PREFIX_LEN = 10

        fun generate(random: SecureRandom = SecureRandom()): Ipv8PrivateKey {
            val crypt = X25519PrivateKeyParameters(random).encoded
            val seed = Ed25519PrivateKeyParameters(random).encoded
            return Ipv8PrivateKey(SECRET_PREFIX + crypt + seed)
        }

        fun fromBin(bin: ByteArray): Ipv8PrivateKey? {
            if (bin.size != PREFIX_LEN + 2 * Ipv8PublicKey.KEY_LEN) return null
            for (i in 0 until PREFIX_LEN) if (bin[i] != SECRET_PREFIX[i]) return null
            return runCatching { Ipv8PrivateKey(bin.copyOf()) }.getOrNull()
        }
    }
}
