package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * eMule's secure identification key: RSA 384 bits, public exponent 17, PKCS#1 v1.5 with
 * SHA-1 signatures (Crypto++ RSASSA_PKCS1v15_SHA). Done with BigInteger because Java and
 * Android refuse RSA keys under 512 bits. cryptkey.dat holds the private key as base64
 * PKCS#8, exactly like eMule and aMule, so a key can move between them and us.
 */
class RsaKey private constructor(
    val n: BigInteger, val e: BigInteger, val d: BigInteger,
    val p: BigInteger, val q: BigInteger, val dp: BigInteger, val dq: BigInteger, val qinv: BigInteger,
) {
    private val k = (n.bitLength() + 7) / 8

    /** X.509 SubjectPublicKeyInfo, as eMule sends it in OP_PUBLICKEY (76 bytes for 384 bits). */
    val publicKey: ByteArray by lazy { Der.publicKeyInfo(n, e) }

    fun sign(message: ByteArray): ByteArray {
        val m = BigInteger(1, Pkcs1.encode(message, k))
        // CRT: m^d mod n from the two halves
        val m1 = m.modPow(dp, p)
        val m2 = m.modPow(dq, q)
        val h = qinv.multiply(m1.subtract(m2)).mod(p)
        val s = m2.add(h.multiply(q))
        return Pkcs1.fixed(s, k)
    }

    /** PKCS#8 PrivateKeyInfo (Crypto++ InvertibleRSAFunction::DEREncode). */
    fun privateKeyInfo(): ByteArray = Der.privateKeyInfo(n, e, d, p, q, dp, dq, qinv)

    companion object {
        const val BITS = 384
        private val E = BigInteger.valueOf(17)

        fun generate(random: SecureRandom = SecureRandom()): RsaKey {
            while (true) {
                val p = BigInteger.probablePrime(BITS / 2, random)
                val q = BigInteger.probablePrime(BITS / 2, random)
                if (p == q) continue
                val n = p.multiply(q)
                if (n.bitLength() != BITS) continue
                val phi = p.subtract(BigInteger.ONE).multiply(q.subtract(BigInteger.ONE))
                if (phi.gcd(E) != BigInteger.ONE) continue
                return of(n, E, E.modInverse(phi), p, q)
            }
        }

        private fun of(n: BigInteger, e: BigInteger, d: BigInteger, p0: BigInteger, q0: BigInteger): RsaKey {
            // Crypto++ keeps p > q? Either works with CRT as long as qinv matches.
            val p = p0; val q = q0
            return RsaKey(n, e, d, p, q, d.mod(p.subtract(BigInteger.ONE)), d.mod(q.subtract(BigInteger.ONE)), q.modInverse(p))
        }

        /** Reads PKCS#8 (or bare PKCS#1) DER. */
        fun fromDer(der: ByteArray): RsaKey {
            val top = Der.Reader(der).sequence()
            top.integer() // version
            val rsa = if (top.peekTag() == 0x30) {
                // PKCS#8: algorithm identifier (not checked), then the RSAPrivateKey
                top.sequence()
                Der.Reader(top.octetString()).sequence().also { it.integer() }
            } else top // bare PKCS#1 RSAPrivateKey
            val n = rsa.integer(); val e = rsa.integer(); val d = rsa.integer()
            val p = rsa.integer(); val q = rsa.integer()
            require(p.multiply(q) == n) { Texts.get("ed2k.secureIdent.cleIncoherente") }
            return of(n, e, d, p, q)
        }

        /** cryptkey.dat: base64 (line breaks allowed) of the PKCS#8 key. */
        fun fromCryptKeyDat(bytes: ByteArray): RsaKey =
            fromDer(Base64.getMimeDecoder().decode(bytes.toString(Charsets.US_ASCII).trim()))

        fun toCryptKeyDat(key: RsaKey): ByteArray =
            Base64.getMimeEncoder(72, "\n".toByteArray()).encode(key.privateKeyInfo()) + "\n".toByteArray()

        /** Loads [file], or creates a new key there. */
        fun loadOrCreate(file: File): RsaKey {
            runCatching { if (file.isFile && file.length() > 0) return fromCryptKeyDat(file.readBytes()) }
            val k = generate()
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(toCryptKeyDat(k))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            return k
        }

        /** Checks [signature] of [message] against an X.509 public key received from a client. */
        fun verify(publicKeyInfo: ByteArray, message: ByteArray, signature: ByteArray): Boolean = runCatching {
            val (n, e) = Der.readPublicKeyInfo(publicKeyInfo)
            val k = (n.bitLength() + 7) / 8
            if (signature.size != k || n.bitLength() < 256 || n.bitLength() > 4096) return false
            val s = BigInteger(1, signature)
            if (s >= n) return false
            val m = Pkcs1.fixed(s.modPow(e, n), k)
            m.contentEquals(Pkcs1.encode(message, k))
        }.getOrDefault(false)
    }
}

/** EMSA-PKCS1-v1_5 with SHA-1. */
private object Pkcs1 {
    private val SHA1_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    )

    fun encode(message: ByteArray, k: Int): ByteArray {
        val t = SHA1_PREFIX + MessageDigest.getInstance("SHA-1").digest(message)
        require(k >= t.size + 11) { Texts.get("ed2k.secureIdent.cleTropCourte") }
        val em = ByteArray(k)
        em[0] = 0; em[1] = 1
        for (i in 2 until k - t.size - 1) em[i] = 0xFF.toByte()
        em[k - t.size - 1] = 0
        System.arraycopy(t, 0, em, k - t.size, t.size)
        return em
    }

    /** Big-endian, exactly [k] bytes. */
    fun fixed(v: BigInteger, k: Int): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == k -> b
            b.size == k + 1 && b[0].toInt() == 0 -> b.copyOfRange(1, b.size)
            b.size < k -> ByteArray(k - b.size) + b
            else -> error(Texts.get("ed2k.secureIdent.valeurTropGrande"))
        }
    }
}

/** Just enough DER for RSA keys. */
internal object Der {
    private val RSA_OID = byteArrayOf(0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x01)
    private val ALG_ID = tlv(0x30, RSA_OID + byteArrayOf(0x05, 0x00))

    fun tlv(tag: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = body.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
        }
        out.write(body)
        return out.toByteArray()
    }

    private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())

    fun publicKeyInfo(n: BigInteger, e: BigInteger): ByteArray {
        val rsaPub = tlv(0x30, int(n) + int(e))
        return tlv(0x30, ALG_ID + tlv(0x03, byteArrayOf(0) + rsaPub))
    }

    fun privateKeyInfo(vararg v: BigInteger): ByteArray {
        val (n, e, d, p, q, dp) = v.toList()
        val dq = v[6]; val qinv = v[7]
        val rsaPriv = tlv(0x30, int(BigInteger.ZERO) + int(n) + int(e) + int(d) + int(p) + int(q) + int(dp) + int(dq) + int(qinv))
        return tlv(0x30, int(BigInteger.ZERO) + ALG_ID + tlv(0x04, rsaPriv))
    }

    fun readPublicKeyInfo(der: ByteArray): Pair<BigInteger, BigInteger> {
        val r = Reader(der).sequence()
        r.sequence() // algorithm
        val bits = r.read(0x03)
        require(bits.isNotEmpty() && bits[0].toInt() == 0)
        val k = Reader(bits.copyOfRange(1, bits.size)).sequence()
        return k.integer() to k.integer()
    }

    class Reader(private val b: ByteArray, private var pos: Int = 0, private val end: Int = b.size) {
        fun peekTag(): Int = if (pos < end) b[pos].toInt() and 0xFF else -1

        fun read(tag: Int): ByteArray {
            require(pos < end && (b[pos].toInt() and 0xFF) == tag) { "DER : balise inattendue" }
            pos++
            var len = b[pos++].toInt() and 0xFF
            if (len >= 0x80) {
                val n = len and 0x7F
                require(n in 1..3)
                len = 0
                repeat(n) { len = (len shl 8) or (b[pos++].toInt() and 0xFF) }
            }
            require(len >= 0 && pos + len <= end) { "DER : longueur invalide" }
            return b.copyOfRange(pos, pos + len).also { pos += len }
        }

        fun sequence(): Reader { val body = read(0x30); return Reader(body) }
        fun integer(): BigInteger = BigInteger(read(0x02))
        fun octetString(): ByteArray = read(0x04)
    }
}

private operator fun <T> List<T>.component6(): T = this[5]
