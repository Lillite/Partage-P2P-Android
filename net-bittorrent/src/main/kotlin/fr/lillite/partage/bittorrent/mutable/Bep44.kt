package fr.lillite.partage.bittorrent.mutable

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * BEP 44 (mutable items of the DHT), the parts that need no network: the target of a public key
 * and salt, and the exact bytes an ed25519 signature covers. libtorrent does the requests; these
 * let the app check every item it is given, and build its own.
 */
object Bep44 {
    const val PUBLIC_KEY_SIZE = 32
    const val SIGNATURE_SIZE = 64

    /** BEP 44: a salt is at most 64 bytes, a value at most 1000 bytes once bencoded. */
    const val MAX_SALT = 64
    const val MAX_VALUE = 1000

    /** Target ID of a mutable item: SHA-1(public key + salt). */
    fun target(publicKey: ByteArray, salt: ByteArray = ByteArray(0)): ByteArray {
        require(publicKey.size == PUBLIC_KEY_SIZE) { "clé publique de $PUBLIC_KEY_SIZE octets attendue" }
        require(salt.size <= MAX_SALT) { "sel de $MAX_SALT octets au plus" }
        return MessageDigest.getInstance("SHA-1").digest(publicKey + salt)
    }

    /**
     * The buffer signed: (« 4:salt » len « : » salt) « 3:seqi » seq « e1:v » then the bencoded value
     * as it is (BEP 44, « Signature verification »). The salt part only when it is not empty.
     */
    fun signedBuffer(value: ByteArray, seq: Long, salt: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArrayOutputStream()
        if (salt.isNotEmpty()) {
            out.write("4:salt${salt.size}:".toByteArray(Charsets.US_ASCII))
            out.write(salt)
        }
        out.write("3:seqi${seq}e1:v".toByteArray(Charsets.US_ASCII))
        out.write(value)
        return out.toByteArray()
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** Hex to bytes; null when it is not hex of an even length. */
    fun unhex(s: String): ByteArray? {
        val t = s.trim()
        if (t.length % 2 != 0 || t.any { it !in HEX_DIGITS }) return null
        return ByteArray(t.length / 2) { i -> ((Character.digit(t[2 * i], 16) shl 4) or Character.digit(t[2 * i + 1], 16)).toByte() }
    }
}

/** Only ASCII hexadecimal (Character.digit also takes full-width digits). */
private const val HEX_DIGITS = "0123456789abcdefABCDEF"
