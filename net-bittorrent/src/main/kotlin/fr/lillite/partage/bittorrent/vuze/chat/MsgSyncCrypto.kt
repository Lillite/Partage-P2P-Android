package fr.lillite.partage.bittorrent.vuze.chat

import org.bouncycastle.asn1.x9.X962NamedCurves
import org.bouncycastle.crypto.digests.SHA1Digest
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.bouncycastle.crypto.signers.StandardDSAEncoding
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * LF-18: the keys of a chat room and the cryptography of azmsgsync (MsgSyncHandler), exactly:
 * the room's listen key and general secret come from its name; every message of a room is
 * encrypted with AES-128-CBC under the general secret (IV first); each node signs its messages
 * with ECDSA on the curve prime192v2 over SHA-1 (CryptoECCUtils: public key = uncompressed point,
 * private key = D as BigInteger bytes, signature in DER).
 */
object MsgSyncCrypto {
    private val GENERAL_SECRET_RAND = byteArrayOf(
        0x77, 0x9a.toByte(), 0xb8.toByte(), 0xfd.toByte(), 0xe4.toByte(), 0x40, 0x93.toByte(), 0x8d.toByte(),
        0x58, 0xad.toByte(), 0xf5.toByte(), 0xd4.toByte(), 0xa1.toByte(), 0x1b, 0xe1.toByte(), 0xa8.toByte(),
    )
    private const val HANDLER_BASE_KEY = "com.vuze.plugins.azmsgsync.MsgSyncHandler"
    private const val AES_KEY = 16
    private const val IV = 16

    private val curve = X962NamedCurves.getByName("prime192v2")
    private val domain = ECDomainParameters(curve.curve, curve.g, curve.n, curve.h)

    fun sha1(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").run {
        parts.forEach(::update)
        digest()
    }

    /** The DHT key of a room and the transfer key its nodes answer on: SHA-1(name) XOR SHA-1(handler name). */
    fun listenKey(userKey: ByteArray): ByteArray {
        val base = sha1(HANDLER_BASE_KEY.toByteArray(Charsets.UTF_8))
        return sha1(userKey).also { k -> for (i in k.indices) k[i] = (k[i].toInt() xor base[i].toInt()).toByte() }
    }

    /** The key of a room's « peek » (its number of nodes and messages): the listen key with byte 1 flipped. */
    fun peekKey(userKey: ByteArray): ByteArray = listenKey(userKey).also { it[1] = (it[1].toInt() xor 1).toByte() }

    /** The 16-byte AES key every node of the room knows: SHA-1 of a fixed salt folded with the name. */
    fun generalSecret(userKey: ByteArray): ByteArray {
        val gs = GENERAL_SECRET_RAND.copyOf()
        for (i in userKey.indices) gs[i % gs.size] = (gs[i % gs.size].toInt() xor userKey[i].toInt()).toByte()
        return sha1(gs).copyOf(AES_KEY)
    }

    fun encrypt(secret: ByteArray, data: ByteArray, random: SecureRandom = SecureRandom()): ByteArray {
        val iv = ByteArray(IV).also(random::nextBytes)
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(iv)) }
        return iv + c.doFinal(data)
    }

    /** The plain bytes, or null when [data] is not a message of this room (wrong length, wrong key, bad padding). */
    fun decrypt(secret: ByteArray, data: ByteArray): ByteArray? {
        if (data.size < 2 * IV || data.size % IV != 0) return null
        return runCatching {
            Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(data, 0, IV))
                doFinal(data, IV, data.size - IV)
            }
        }.getOrNull()
    }

    /** A node's key pair: [publicKey] = uncompressed point (49 bytes), [privateKey] = D (BigInteger.toByteArray). */
    class Keys(val publicKey: ByteArray, val privateKey: ByteArray)

    fun newKeys(random: SecureRandom = SecureRandom()): Keys {
        val g = ECKeyPairGenerator().apply { init(ECKeyGenerationParameters(domain, random)) }
        val pair = g.generateKeyPair()
        val pub = (pair.public as ECPublicKeyParameters).q.getEncoded(false)
        val pri = (pair.private as ECPrivateKeyParameters).d.toByteArray()
        return Keys(pub, pri)
    }

    /** SHA1withECDSA over the concatenation of [parts]; DER encoded. Deterministic (RFC 6979): no weak random number can leak the key. */
    fun sign(keys: Keys, vararg parts: ByteArray): ByteArray {
        val d = BigInteger(keys.privateKey)
        val s = ECDSASigner(HMacDSAKCalculator(SHA1Digest())).apply { init(true, ECPrivateKeyParameters(d, domain)) }
        val rs = s.generateSignature(sha1(*parts))
        return StandardDSAEncoding.INSTANCE.encode(domain.n, rs[0], rs[1])
    }

    /** Whether [signature] (DER, strictly) signs [parts] for [publicKey]; false for any malformed key or signature. */
    fun verify(publicKey: ByteArray, signature: ByteArray, vararg parts: ByteArray): Boolean = runCatching {
        val q = curve.curve.decodePoint(publicKey)
        if (!q.isValid || q.isInfinity) return false
        val rs = StandardDSAEncoding.INSTANCE.decode(domain.n, signature)
        ECDSASigner().apply { init(false, ECPublicKeyParameters(q, domain)) }.verifySignature(sha1(*parts), rs[0], rs[1])
    }.getOrDefault(false)

    /** Whether [publicKey] is a point of the curve (a node's key received from the network). */
    fun validKey(publicKey: ByteArray): Boolean = runCatching { curve.curve.decodePoint(publicKey).let { it.isValid && !it.isInfinity } }.getOrDefault(false)
}
