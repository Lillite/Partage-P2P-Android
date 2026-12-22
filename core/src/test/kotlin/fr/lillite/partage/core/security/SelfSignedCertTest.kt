package fr.lillite.partage.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** LE-3: the web interface's certificate, made around a key that never leaves where it is. */
class SelfSignedCertTest {
    private fun make(alg: SelfSignedCert.Alg, notAfter: Long): Pair<java.security.KeyPair, java.security.cert.X509Certificate> {
        val kp = if (alg == SelfSignedCert.Alg.ECDSA_SHA256) {
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        } else {
            KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
        }
        val c = SelfSignedCert.build(
            kp.public, alg, "partage.local", listOf("partage.local", "localhost"),
            listOf(InetAddress.getByName("192.168.1.20"), InetAddress.getByName("fe80::1")),
            1_766_000_000_000, notAfter, BigInteger.valueOf(12345),
        ) { tbs ->
            val s = Signature.getInstance(alg.jca)
            s.initSign(kp.private)
            s.update(tbs)
            s.sign()
        }
        return kp to c
    }

    @Test fun ecCertificateIsValidSelfSignedAndNamesEveryAddress() {
        val (kp, c) = make(SelfSignedCert.Alg.ECDSA_SHA256, 1_766_000_000_000 + 10 * 365L * 86_400_000)
        c.verify(kp.public)
        assertEquals(3, c.version)
        assertEquals("CN=partage.local", c.subjectX500Principal.name)
        assertEquals(c.subjectX500Principal, c.issuerX500Principal)
        assertEquals(BigInteger.valueOf(12345), c.serialNumber)
        val names = c.subjectAlternativeNames.map { it[0] as Int to it[1].toString() }.toSet()
        assertTrue(names.toString(), (2 to "partage.local") in names && (2 to "localhost") in names && (7 to "192.168.1.20") in names)
        assertTrue(names.toString(), names.any { it.first == 7 && it.second.startsWith("fe80:0:0:0:0:0:0:1") })
        assertEquals(listOf("1.3.6.1.5.5.7.3.1"), c.extendedKeyUsage)
        assertEquals(-1, c.basicConstraints)
        assertTrue(c.keyUsage[0])
        assertEquals("SHA256withECDSA", c.sigAlgName)
    }

    @Test fun rsaAndDatesAfter2049() {
        // 2060: GeneralizedTime (RFC 5280), read back to the second
        val after = 2_840_000_000_000L
        val (kp, c) = make(SelfSignedCert.Alg.RSA_SHA256, after)
        c.verify(kp.public)
        assertEquals(after / 1000, c.notAfter.time / 1000)
        assertTrue(c.keyUsage[0] && c.keyUsage[2])
        assertEquals(95, SelfSignedCert.fingerprint(c).length)
    }

    @Test fun serialsArePositiveAndRandom() {
        val a = SelfSignedCert.randomSerial()
        assertTrue(a.signum() > 0 && a != SelfSignedCert.randomSerial())
    }
}
