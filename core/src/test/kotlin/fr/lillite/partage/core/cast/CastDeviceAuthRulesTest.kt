package fr.lillite.partage.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * #287, the rules of [CastDeviceAuth.verify] one by one, on a device PKI of the tests: the nonce, the
 * hash, the TLS certificate's dates and lifetime, the signature algorithm, and a forged pile of
 * look-alike intermediates that must not hold the thread.
 */
class CastDeviceAuthRulesTest {
    private val pki by lazy { CastTestTls.devicePki() }
    private val tls: X509Certificate by lazy { CastTestTls.keyStore().let { it.getCertificate(it.aliases().nextElement()) as X509Certificate } }
    private val nonce = ByteArray(16) { (it * 7).toByte() }

    private fun sign(data: ByteArray, alg: String = "SHA256withRSA") = Signature.getInstance(alg).run {
        initSign(pki.key)
        update(data)
        sign()
    }

    private fun reply(
        signature: ByteArray = sign(nonce + tls.encoded),
        echoed: ByteArray? = nonce,
        hash: Int = CastDeviceAuth.SHA256,
        algorithm: Int = 1,
        intermediates: List<ByteArray> = pki.chain.drop(1).map { it.encoded },
    ) = CastDeviceAuth.Reply(signature, pki.chain[0].encoded, intermediates, echoed, hash, null, algorithm)

    private fun refused(block: () -> Unit): String {
        try {
            block()
        } catch (e: CastDeviceAuth.Refused) {
            return e.message.orEmpty()
        }
        fail("accepté à tort")
        error("")
    }

    private fun verify(r: CastDeviceAuth.Reply, peer: X509Certificate = tls, now: Date = Date()) = CastDeviceAuth.verify(r, nonce, peer, now, listOf(pki.root))

    @Test fun aGoodProofGivesTheDevice() {
        assertEquals("Essai FA8FCA000001", verify(reply()).name)
    }

    @Test fun anOlderDeviceWithoutEchoedNonceAndWithSha1IsTaken() {
        // Chromium: the nonce checked only when echoed; the hash SHA-1 by default
        assertEquals("Essai FA8FCA000001", verify(reply(sign(tls.encoded, "SHA1withRSA"), echoed = null, hash = CastDeviceAuth.SHA1)).name)
    }

    @Test fun anotherNonceOrASignatureOverAnotherCertificateIsRefused() {
        refused { verify(reply(echoed = ByteArray(16))) }
        val other = CastTestTls.keyStore().let { it.getCertificate(it.aliases().nextElement()) as X509Certificate }
        refused { verify(reply(sign(nonce + other.encoded))) }
    }

    @Test fun theTlsCertificateMustBeInItsDatesAndShortLived() {
        refused { verify(reply(), now = Date(tls.notAfter.time + TimeUnit.HOURS.toMillis(1))) }
        refused { verify(reply(), now = Date(tls.notBefore.time - TimeUnit.HOURS.toMillis(1))) }
        // a few minutes of clock skew are allowed
        assertEquals("Essai FA8FCA000001", verify(reply(), now = Date(tls.notAfter.time + TimeUnit.MINUTES.toMillis(2))).name)
        // a TLS certificate made for ten years is not a Cast receiver's
        val long = CastTestTls.devicePki("Longue").chain[0]
        refused { verify(reply(sign(nonce + long.encoded)), peer = long) }
    }

    @Test fun anotherSignatureAlgorithmIsSaidUnsupported() {
        assertTrue(refused { verify(reply(algorithm = 2)) }.contains("non pris en charge"))
    }

    @Test fun aPileOfLookAlikeIntermediatesIsRefusedQuickly() {
        val ica = pki.chain[1].encoded
        val start = System.nanoTime()
        refused { verify(reply(intermediates = List(60) { ica })) }
        // the same intermediate many times over: duplicates dropped, still a good chain
        assertEquals("Essai FA8FCA000001", verify(reply(intermediates = List(8) { ica })).name)
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5))
    }

    @Test fun aDeviceCertificateNotForClientAuthIsRefused() {
        val server = CastTestTls.devicePki("Serveur", eku = "serverAuth")
        val r = CastDeviceAuth.Reply(
            Signature.getInstance("SHA256withRSA").run {
                initSign(server.key)
                update(nonce + tls.encoded)
                sign()
            },
            server.chain[0].encoded, server.chain.drop(1).map { it.encoded }, nonce, CastDeviceAuth.SHA256, null,
        )
        refused { CastDeviceAuth.verify(r, nonce, tls, Date(), listOf(server.root)) }
    }

    @Test fun anUnreadableReplyIsRefused() {
        // DeviceAuthMessage { 2: AuthResponse { 1: length past the end } }
        refused { CastDeviceAuth.reply(byteArrayOf(0x12, 0x02, 0x0A, 0x7F)) }
        val ok = ByteArrayOutputStream().also { CastDeviceAuth.Proto.bytes(it, 2, byteArrayOf(0x20, 0x02)) }.toByteArray()
        assertEquals(2, CastDeviceAuth.reply(ok).algorithm)
    }
}
