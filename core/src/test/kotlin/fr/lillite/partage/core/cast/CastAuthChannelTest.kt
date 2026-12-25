package fr.lillite.partage.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #287 end to end: the challenge sent on the TLS channel before anything else, the device's answer
 * checked against the roots, and what [CastTrust] decides from it, the kept fingerprint still in place.
 */
class CastAuthChannelTest {
    private val pki by lazy { CastTestTls.devicePki() }

    private fun connect(tv: FakeCastReceiver, trust: CastTrust): Throwable? =
        runCatching { CastClient("127.0.0.1", tv.port, trust).use { it.connect() } }.exceptionOrNull()

    @Test fun aProvenDeviceIsKeptByNameAndItsRenewedCertificateTakenWithoutAQuestion() {
        val ks = CastTestTls.keyStore()
        FakeCastReceiver(ks, FakeCastAuth.VALID, pki).use { tv ->
            val trust = CastTrust(null, roots = listOf(pki.root))
            assertNull(connect(tv, trust))
            assertEquals(1, tv.challenges)
            assertEquals(CastDeviceAuth.Device("Essai FA8FCA000001", false), trust.authenticated)
            assertEquals(CastTestTls.fingerprint(ks), trust.seen)
        }
        // the next day: a new TLS certificate, the same device: no Changed
        val renewed = CastTestTls.keyStore()
        FakeCastReceiver(renewed, FakeCastAuth.VALID, pki).use { tv ->
            val trust = CastTrust(CastTestTls.fingerprint(ks), "Essai FA8FCA000001", listOf(pki.root))
            assertNull(connect(tv, trust))
            assertEquals(CastTestTls.fingerprint(renewed), trust.seen)
        }
    }

    @Test fun aFirstProofUnderAnotherCertificateThanTheKeptOneIsStillSaidOnce() {
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.VALID, pki).use { tv ->
            val trust = CastTrust(CastTestTls.fingerprint(CastTestTls.keyStore()), roots = listOf(pki.root))
            assertTrue(connect(tv, trust) is CastTrust.Changed)
            assertEquals("Essai FA8FCA000001", trust.authenticated?.name)
        }
    }

    @Test fun aFalseSignatureOrAChainOutsideTheRootsIsRefused() {
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.FALSE_SIGNATURE, pki).use { tv ->
            val e = connect(tv, CastTrust(null, roots = listOf(pki.root)))
            assertTrue(e.toString(), e is CastTrust.NotAuthentic)
        }
        // the test PKI is not Google's: against the real roots it proves nothing
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.VALID, pki).use { tv ->
            assertTrue(connect(tv, CastTrust(null)) is CastTrust.NotAuthentic)
        }
    }

    @Test fun anotherDeviceUnderTheKeptAddressIsRefused() {
        val other = CastTestTls.devicePki("Autre FA8FCA000002")
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.VALID, other).use { tv ->
            val e = connect(tv, CastTrust(null, "Essai FA8FCA000001", listOf(pki.root, other.root)))
            assertEquals("Autre FA8FCA000002", (e as CastTrust.OtherDevice).name)
        }
    }

    @Test fun aProvenDeviceThatNoLongerProvesItselfIsRefused() {
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.ERROR, pki).use { tv ->
            assertTrue(connect(tv, CastTrust(null, "Essai FA8FCA000001", listOf(pki.root))) is CastTrust.NotAuthentic)
        }
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.SILENT, pki).use { tv ->
            assertTrue(connect(tv, CastTrust(null, "Essai FA8FCA000001", listOf(pki.root))) is CastTrust.NotAuthentic)
        }
    }

    @Test fun aReceiverThatDoesNotTakePartKeepsTheFingerprintRule() {
        val ks = CastTestTls.keyStore()
        FakeCastReceiver(ks, FakeCastAuth.SILENT).use { tv ->
            val trust = CastTrust(CastTestTls.fingerprint(ks))
            assertNull(connect(tv, trust))
            assertNull(trust.authenticated)
        }
    }

    @Test fun anUnreadableAnswerIsAFalseProof() {
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.GARBLED, pki).use { tv ->
            assertTrue(connect(tv, CastTrust(null, roots = listOf(pki.root))) is CastTrust.NotAuthentic)
        }
    }

    @Test fun aReceiverThatDripsItsAnswerIsCutOff() {
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.DRIP, pki).use { tv ->
            val start = System.nanoTime()
            val e = connect(tv, CastTrust(null, roots = listOf(pki.root)))
            val s = (System.nanoTime() - start) / 1_000_000_000
            assertTrue("$e", e is java.io.IOException)
            assertTrue("$s s", s < 15)
        }
    }

    @Test fun anAudioOnlyDeviceIsSaidSo() {
        val audio = CastTestTls.devicePki("Enceinte FA8FCA000003", audioOnly = true)
        FakeCastReceiver(CastTestTls.keyStore(), FakeCastAuth.VALID, audio).use { tv ->
            val trust = CastTrust(null, roots = listOf(audio.root))
            assertNull(connect(tv, trust))
            assertEquals(CastDeviceAuth.Device("Enceinte FA8FCA000003", true), trust.authenticated)
        }
    }
}
