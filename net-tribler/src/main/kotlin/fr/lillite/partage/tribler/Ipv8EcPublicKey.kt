package fr.lillite.partage.tribler

import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.sec.SECObjectIdentifiers
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.digests.SHA1Digest
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.util.PublicKeyFactory
import java.math.BigInteger

/**
 * DG-67: an old « M2Crypto » key of py-ipv8 (DER SubjectPublicKeyInfo on a named binary curve), only
 * ever verified. Tribler's users sign with « curve25519 » keys ([Ipv8PublicKey]), but py-ipv8's
 * bootstrap servers still sign with one of these (scripts/tracker_service.py: generate_key("very-low"),
 * that is sect163k1): refused, their answers never introduced anyone and the walk never started.
 *
 * Signature as py-ipv8's OpenSSL keys make it: ECDSA over the SHA-1 of the message, r then s, each
 * on ceil(key size / 8) octets.
 */
class Ipv8EcPublicKey private constructor(private val key: ECPublicKeyParameters) {
    val signatureLen: Int = 2 * ((key.parameters.curve.fieldSize + 7) / 8)

    fun verify(message: ByteArray, signature: ByteArray, offset: Int = 0, length: Int = message.size): Boolean {
        if (signature.size != signatureLen) return false
        val half = signatureLen / 2
        val r = BigInteger(1, signature.copyOfRange(0, half))
        val s = BigInteger(1, signature.copyOfRange(half, signatureLen))
        val digest = SHA1Digest()
        digest.update(message, offset, length)
        val hash = ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }
        val v = ECDSASigner()
        v.init(false, key)
        return runCatching { v.verifySignature(hash, r, s) }.getOrDefault(false)
    }

    companion object {
        /** Longest key accepted: sect571 in DER is under 170 octets. */
        const val MAX_BIN_LEN = 200

        /** py-ipv8's security levels (very-low, low, medium, high), the only curves accepted: no explicit parameters. */
        private val CURVES: Set<ASN1ObjectIdentifier> = setOf(
            SECObjectIdentifiers.sect163k1, SECObjectIdentifiers.sect233k1, SECObjectIdentifiers.sect409k1,
            SECObjectIdentifiers.sect571k1, SECObjectIdentifiers.sect571r1,
        )

        /** The key of [bin], or null when it is not a public key on one of [CURVES]. */
        fun fromDer(bin: ByteArray): Ipv8EcPublicKey? {
            if (bin.isEmpty() || bin.size > MAX_BIN_LEN || bin[0] != DER_SEQUENCE) return null
            return runCatching {
                val info = SubjectPublicKeyInfo.getInstance(bin)
                val curve = info.algorithm.parameters as? ASN1ObjectIdentifier
                if (curve !in CURVES) null else (PublicKeyFactory.createKey(info) as? ECPublicKeyParameters)?.let { Ipv8EcPublicKey(it) }
            }.getOrNull()
        }

        private const val DER_SEQUENCE: Byte = 0x30
    }
}
