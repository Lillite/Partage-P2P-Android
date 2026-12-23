package fr.lillite.partage.core.security

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * A self-signed X.509 v3 server certificate for the web interface (LE-3), written in DER by hand
 * so that the key never has to leave the Android Keystore: the app gives [sign], which signs with
 * the Keystore key, and gets back a certificate that names every address the phone answers on
 * (subjectAltName: partage.local, its IP addresses), which the Keystore's own certificate cannot.
 *
 * Pure JVM: the same code is tested with a key made by the JDK.
 */
object SelfSignedCert {
    /** The signature algorithms the server keys use. */
    enum class Alg(internal val oid: String, internal val withNull: Boolean, val jca: String) {
        ECDSA_SHA256("1.2.840.10045.4.3.2", false, "SHA256withECDSA"),
        RSA_SHA256("1.2.840.113549.1.1.11", true, "SHA256withRSA"),
    }

    fun build(
        publicKey: PublicKey,
        alg: Alg,
        commonName: String,
        dnsNames: List<String>,
        addresses: List<InetAddress>,
        notBeforeMillis: Long,
        notAfterMillis: Long,
        serial: BigInteger,
        sign: (ByteArray) -> ByteArray,
    ): X509Certificate {
        val algId = seq(oid(alg.oid), *(if (alg.withNull) arrayOf(byteArrayOf(0x05, 0x00)) else emptyArray()))
        val name = seq(set(seq(oid(CN), tlv(UTF8, commonName.toByteArray()))))
        val san = seq(*(dnsNames.map { tlv(0x82, it.toByteArray(Charsets.US_ASCII)) } + addresses.map { tlv(0x87, it.address) }).toTypedArray())
        val usage = if (alg == Alg.RSA_SHA256) byteArrayOf(0x05, 0xA0.toByte()) else byteArrayOf(0x07, 0x80.toByte())
        val extensions = seq(
            extension(BASIC_CONSTRAINTS, true, seq()),
            extension(KEY_USAGE, true, tlv(BIT_STRING, usage)),
            extension(EXT_KEY_USAGE, false, seq(oid(SERVER_AUTH))),
            extension(SUBJECT_ALT_NAME, false, san),
        )
        val tbs = seq(
            tlv(0xA0, int(BigInteger.valueOf(2))),
            int(serial),
            algId,
            name,
            seq(time(notBeforeMillis), time(notAfterMillis)),
            name,
            publicKey.encoded,
            tlv(0xA3, extensions),
        )
        val cert = seq(tbs, algId, tlv(BIT_STRING, byteArrayOf(0) + sign(tbs)))
        return CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()) as X509Certificate
    }

    /** SHA-256 of the certificate, « AB:CD:… », as browsers show it (LE-3). */
    fun fingerprint(c: java.security.cert.Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }

    /** A serial number of 127 random bits (positive, as RFC 5280 asks). */
    fun randomSerial(random: java.security.SecureRandom = java.security.SecureRandom()): BigInteger = BigInteger(SERIAL_BITS, random).setBit(0)

    private fun extension(id: String, critical: Boolean, value: ByteArray) =
        seq(oid(id), *(if (critical) arrayOf(byteArrayOf(0x01, 0x01, 0xFF.toByte())) else emptyArray()), tlv(OCTET_STRING, value))

    // RFC 5280 4.1.2.5: UTCTime through 2049, GeneralizedTime after
    private fun time(millis: Long): ByteArray {
        val t = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), ZoneOffset.UTC)
        return if (t.year < UTC_TIME_LAST_YEAR + 1) {
            tlv(0x17, t.format(DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'")).toByteArray())
        } else {
            tlv(0x18, t.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'")).toByteArray())
        }
    }

    private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())

    private fun oid(dotted: String): ByteArray {
        val parts = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((parts[0] * OID_FIRST + parts[1]).toInt())
        parts.drop(2).forEach { v ->
            val bytes = ArrayList<Int>()
            var x = v
            do {
                bytes.add(0, (x and SEVEN_BITS).toInt())
                x = x shr 7
            } while (x > 0)
            bytes.forEachIndexed { i, b -> out.write(if (i < bytes.size - 1) b or HIGH_BIT else b) }
        }
        return tlv(0x06, out.toByteArray())
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })

    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })

    private fun tlv(tag: Int, value: ByteArray): ByteArray {
        val len = value.size
        val head = when {
            len < HIGH_BIT -> byteArrayOf(len.toByte())
            len < BYTE -> byteArrayOf(0x81.toByte(), len.toByte())
            len < BYTE * BYTE -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), len.toByte())
            else -> byteArrayOf(0x83.toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte())
        }
        return byteArrayOf(tag.toByte()) + head + value
    }

    private const val CN = "2.5.4.3"
    private const val BASIC_CONSTRAINTS = "2.5.29.19"
    private const val KEY_USAGE = "2.5.29.15"
    private const val EXT_KEY_USAGE = "2.5.29.37"
    private const val SUBJECT_ALT_NAME = "2.5.29.17"
    private const val SERVER_AUTH = "1.3.6.1.5.5.7.3.1"
    private const val UTF8 = 0x0C
    private const val BIT_STRING = 0x03
    private const val OCTET_STRING = 0x04
    private const val HIGH_BIT = 0x80
    private const val BYTE = 0x100
    private const val SEVEN_BITS = 0x7FL
    private const val OID_FIRST = 40
    private const val SERIAL_BITS = 127
    private const val UTC_TIME_LAST_YEAR = 2049
}
