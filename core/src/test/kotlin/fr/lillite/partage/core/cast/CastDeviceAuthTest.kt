package fr.lillite.partage.core.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/**
 * #287: the checks of [CastDeviceAuth] on real certificate chains of Cast devices and on real
 * signatures made by a device key, taken from Chromium's tests (components/test/data/cast_certificate,
 * BSD licence, LICENSE-chromium beside them), with the dates and results Chromium expects
 * (cast_cert_validator_unittest.cc).
 */
class CastDeviceAuthTest {
    private fun chain(name: String): List<X509Certificate> =
        requireNotNull(javaClass.getResourceAsStream("chromium/$name.pem")).use { s ->
            CertificateFactory.getInstance("X.509").generateCertificates(s).map { it as X509Certificate }
        }

    private fun date(y: Int, m: Int, d: Int): Date = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(y, m - 1, d)
    }.time

    private val april2016 = date(2016, 4, 1)

    private fun refused(block: () -> Unit): String {
        try {
            block()
        } catch (e: CastDeviceAuth.Refused) {
            return e.message.orEmpty()
        }
        fail("accepté à tort")
        error("")
    }

    @Test fun theTwoRootsAreGooglesCastRootsAsChromiumShipsThem() {
        val sha = CastDeviceAuth.ROOTS.map { MessageDigest.getInstance("SHA-256").digest(it.encoded).joinToString("") { b -> "%02X".format(b) } }
        assertEquals(
            listOf(
                "809AF14700B3FE2611AD597EB1584D6354313B64CCDB3390F097FA3E5826D6CA", // Cast Root CA
                "CAF6D1E37B532203E01A76BF07187BB731CCD38801565AB2211A2C0AB7F3BC46", // Eureka Root CA
            ),
            sha,
        )
        CastDeviceAuth.ROOTS.forEach { it.verify(it.publicKey) }
    }

    @Test fun chromecastsOfEveryGenerationChainToGoogle() {
        assertEquals(CastDeviceAuth.Device("2ZZBG9 FA8FCA3EF91A", false), CastDeviceAuth.chainOf(chain("chromecast_gen1"), april2016))
        assertEquals(CastDeviceAuth.Device("2ZZBG9 FA8FCA3EF91A", false), CastDeviceAuth.chainOf(chain("chromecast_gen1_reissue"), april2016))
        assertEquals(CastDeviceAuth.Device("3ZZAK6 FA8FCA3F0D35", false), CastDeviceAuth.chainOf(chain("chromecast_gen2"), april2016))
        assertEquals(CastDeviceAuth.Device("-6394818897508095075", false), CastDeviceAuth.chainOf(chain("fugu"), april2016))
        assertEquals(CastDeviceAuth.Device("9V0000VB FA8FCA784D01", false), CastDeviceAuth.chainOf(chain("vizio"), april2016))
    }

    @Test fun audioOnlyDevicesAreSaidSo() {
        assertEquals(CastDeviceAuth.Device("4ZZDZJ FA8FCA7EFE3C", true), CastDeviceAuth.chainOf(chain("chromecast_audio"), april2016))
        assertEquals(CastDeviceAuth.Device("MediaTek Audio Dev Test", true), CastDeviceAuth.chainOf(chain("mtk_audio_dev"), date(2015, 1, 1)))
        assertEquals(CastDeviceAuth.Device("Audio Reference Dev Test", true), CastDeviceAuth.chainOf(chain("audio_ref_dev_test_chain_3"), april2016))
        // a serial number of 21 octets (against RFC 5280) is taken, as Chromium does for these devices
        assertEquals(
            CastDeviceAuth.Device("8C579B806FFC8A9DFFFF F8:8F:CA:6B:E6:DA", true),
            CastDeviceAuth.chainOf(chain("intermediate_serialnumber_toolong"), april2016),
        )
    }

    @Test fun aChainWithoutGoogleOrTheRootAloneIsRefused() {
        refused { CastDeviceAuth.chainOf(chain("unchained"), april2016) }
        // the root itself as a device certificate: it does not sign data
        refused { CastDeviceAuth.chainOf(chain("cast_root_ca"), april2016) }
        // a device certificate without the intermediate that links it to the root
        refused { CastDeviceAuth.chainOf(chain("chromecast_gen2").take(1), april2016) }
    }

    @Test fun datesAreHeldToWithOpenScreensGraceForLongLivedDevices() {
        val gen2 = chain("chromecast_gen2")
        // before the device was made: refused
        refused { CastDeviceAuth.chainOf(gen2, date(2015, 1, 1)) }
        // its intermediate ended in March 2025, the device certificate runs until March 2035: still taken today
        assertEquals("3ZZAK6 FA8FCA3F0D35", CastDeviceAuth.chainOf(gen2, date(2026, 12, 25)).name)
        // Open Screen (cast_cert_validator.cc, GetLongTermGracePeriodDate) gives a chain made for more than five
        // years 15 years past the device certificate's end; Chromium 70 still refused 2037, Open Screen no longer does
        assertEquals("3ZZAK6 FA8FCA3F0D35", CastDeviceAuth.chainOf(gen2, date(2037, 3, 1)).name)
        refused { CastDeviceAuth.chainOf(gen2, date(2050, 4, 1)) }
        // a chain made for less than five years has no grace: Vizio's device certificate ended in 2016
        refused { CastDeviceAuth.chainOf(chain("vizio"), date(2026, 12, 25)) }
    }

    @Test fun signaturesOfARealDeviceKeyAreChecked() {
        val gen1 = chain("chromecast_gen1").first()
        val (message, sha1, sha256) = signed("2ZZBG9_FA8FCA3EF91A")
        assertTrue(CastDeviceAuth.signed(gen1, CastDeviceAuth.SHA1, message, sha1))
        assertTrue(CastDeviceAuth.signed(gen1, CastDeviceAuth.SHA256, message, sha256))
        // the other hash, other data or another key: false
        assertFalse(CastDeviceAuth.signed(gen1, CastDeviceAuth.SHA256, message, sha1))
        assertFalse(CastDeviceAuth.signed(gen1, CastDeviceAuth.SHA1, message + 0, sha1))
        assertFalse(CastDeviceAuth.signed(chain("chromecast_gen2").first(), CastDeviceAuth.SHA1, message, sha1))
        val audio = chain("audio_ref_dev_test_chain_3").first()
        val (m2, s1, s256) = signed("AudioReferenceDevTest")
        assertTrue(CastDeviceAuth.signed(audio, CastDeviceAuth.SHA1, m2, s1))
        assertTrue(CastDeviceAuth.signed(audio, CastDeviceAuth.SHA256, m2, s256))
    }

    /** MESSAGE, SIGNATURE SHA1 and SIGNATURE SHA256 of one of Chromium's signeddata files. */
    private fun signed(name: String): Triple<ByteArray, ByteArray, ByteArray> {
        val text = requireNotNull(javaClass.getResourceAsStream("chromium/$name.pem")).use { it.readBytes().decodeToString() }
        fun block(label: String) = java.util.Base64.getMimeDecoder().decode(
            Regex("-----BEGIN $label-----(.*?)-----END $label-----", RegexOption.DOT_MATCHES_ALL).find(text)!!.groupValues[1].trim(),
        )
        return Triple(block("MESSAGE"), block("SIGNATURE SHA1"), block("SIGNATURE SHA256"))
    }

    @Test fun theChallengeAndTheReplyAreTheProtobufOfChromium() {
        val nonce = ByteArray(16) { it.toByte() }
        // DeviceAuthMessage { 1: AuthChallenge { 1: RSASSA_PKCS1v15, 2: nonce, 3: SHA256 } }
        val expected = byteArrayOf(0x0A, 0x16, 0x08, 0x01, 0x12, 0x10) + nonce + byteArrayOf(0x18, 0x01)
        assertEquals(expected.toList(), CastDeviceAuth.challenge(nonce).toList())
        val e = CastDeviceAuth.reply(byteArrayOf(0x1A, 0x02, 0x08, 0x01))
        assertEquals(1, e.error)
        assertNull(e.signature)
        // AuthResponse { 1: signature, 2: cert, 3: ica, 3: ica, 5: nonce, 6: SHA256 }
        val r = byteArrayOf(0x0A, 0x01, 0x01) + byteArrayOf(0x12, 0x01, 0x03) + byteArrayOf(0x1A, 0x01, 0x04) + byteArrayOf(0x1A, 0x01, 0x05) +
            byteArrayOf(0x2A, 0x01, 0x06) + byteArrayOf(0x30, 0x01)
        val p = CastDeviceAuth.reply(byteArrayOf(0x12, r.size.toByte()) + r)
        assertEquals(listOf<Byte>(1), p.signature!!.toList())
        assertEquals(listOf<Byte>(3), p.deviceCert!!.toList())
        assertEquals(listOf(listOf<Byte>(4), listOf<Byte>(5)), p.intermediates.map { it.toList() })
        assertEquals(listOf<Byte>(6), p.nonce!!.toList())
        assertEquals(CastDeviceAuth.SHA256, p.hash)
        assertNull(p.error)
        refused { CastDeviceAuth.reply(byteArrayOf(0x12, 0x7F)) }
        refused { CastDeviceAuth.reply(ByteArray(0)) }
    }
}
