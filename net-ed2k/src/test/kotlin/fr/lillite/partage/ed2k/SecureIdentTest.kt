package fr.lillite.partage.ed2k

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SecureIdentTest {
    private val amuleDat = javaClass.getResourceAsStream("/amule-cryptkey.dat")!!.readBytes()

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** cryptkey.dat written by aMule 2.3.3 (Crypto++): read, same public key as OpenSSL, same bytes back. */
    @Test fun readsAmuleKey() {
        val k = RsaKey.fromCryptKeyDat(amuleDat)
        assertEquals(384, k.n.bitLength())
        assertEquals(17, k.e.toInt())
        assertArrayEquals(
            hex("304a300d06092a864886f70d01010105000339003036023100d95c15be3797893eae59376a03b75bd4470924ffba137b87533fbe7af3c122b78aa90b2835f73880d1a02655b5586c73020111"),
            k.publicKey,
        )
        assertArrayEquals(Base64.getMimeDecoder().decode(amuleDat.toString(Charsets.US_ASCII).trim()), k.privateKeyInfo())
    }

    /** PKCS#1 v1.5 is deterministic: the signature must equal OpenSSL's, byte for byte. */
    @Test fun signatureMatchesOpenSsl() {
        val k = RsaKey.fromCryptKeyDat(amuleDat)
        val sig = k.sign("Partage P2P".toByteArray())
        assertArrayEquals(hex("7f020e1a46a12e4a3d0d729f67532c3ecaa77faa977e38c3dc6bd584f3565023312bc6f376f9af6a1786f5d51d786616"), sig)
        assertTrue(RsaKey.verify(k.publicKey, "Partage P2P".toByteArray(), sig))
        assertFalse(RsaKey.verify(k.publicKey, "Partage P2Q".toByteArray(), sig))
        sig[5] = (sig[5] + 1).toByte()
        assertFalse(RsaKey.verify(k.publicKey, "Partage P2P".toByteArray(), sig))
    }

    @Test fun generatedKeyRoundTrips() {
        val k = RsaKey.generate()
        assertEquals(76, k.publicKey.size)
        val again = RsaKey.fromCryptKeyDat(RsaKey.toCryptKeyDat(k))
        assertArrayEquals(k.publicKey, again.publicKey)
        val msg = ByteArray(80) { it.toByte() }
        assertTrue(RsaKey.verify(k.publicKey, msg, again.sign(msg)))
        assertFalse("clé d'un autre", RsaKey.verify(RsaKey.generate().publicKey, msg, k.sign(msg)))
    }
}
