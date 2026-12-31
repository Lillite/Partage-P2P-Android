package fr.lillite.partage.webui

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import fr.lillite.partage.bittorrent.web.WebTls
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.security.SelfSignedCert
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * The web interface's HTTPS certificate (LE-3). Made on the phone: an EC P-256 key created in the
 * Android Keystore, which never leaves it, and a certificate of 10 years written around it by
 * [SelfSignedCert] (it names partage.local and the phone's addresses of the day; the Keystore's
 * own certificate could not). Or imported: a PKCS#12 file picked by the user, kept sealed.
 *
 * The certificate itself is public and kept as a plain file; only the key is secret.
 */
class WebUiCert(
    private val dir: File,
    private val seal: (ByteArray) -> ByteArray,
    private val open: (ByteArray) -> ByteArray,
) {
    @Serializable
    private data class Imported(val p12: String, val password: String)

    private val certFile = File(dir, "webui-cert.der")
    private val importFile = File(dir, "webui-cert-importe.bin")
    private val json = Json { ignoreUnknownKeys = true }

    /** The certificate served now ([tls]), for its fingerprint and dates on the screen. */
    @Volatile var current: X509Certificate? = null
        private set

    val imported: Boolean get() = importFile.isFile

    /** The context to serve with; makes the key and the certificate the first time. */
    @Synchronized fun tls(redirect: Boolean, addresses: () -> List<InetAddress>): WebTls {
        val (key, chain) = if (imported) importedKey() else madeKey(addresses)
        current = chain.first()
        return WebTls.of(key, chain, redirect, SelfSignedCert.fingerprint(chain.first()), peek = ::peekFirstByte)
    }

    /** A new certificate on a new key (the browser will ask again to trust it). */
    @Synchronized fun renew() {
        runCatching { store().deleteEntry(ALIAS) }
        certFile.delete()
        current = null
    }

    /** Checks [p12] with its [password] before keeping it; throws with a clear message when it is not usable. */
    @Synchronized fun import(p12: ByteArray, password: String) {
        val (_, chain) = Pkcs12.read(p12, password)
        val now = System.currentTimeMillis()
        require(chain.first().notAfter.time > now) { "Ce certificat a expiré le " + chain.first().notAfter }
        val blob = json.encodeToString(Imported.serializer(), Imported(java.util.Base64.getEncoder().encodeToString(p12), password))
        val sealed = seal(blob.encodeToByteArray())
        importFile.writeAtomically(verify = { new -> check(open(new.readBytes()).decodeToString() == blob) { importFile.name } }) { it.write(sealed) }
        current = null
    }

    /** Back to the certificate made on the phone. */
    @Synchronized fun forgetImport() {
        importFile.delete()
        current = null
    }

    private fun importedKey(): Pair<PrivateKey, List<X509Certificate>> {
        val i = json.decodeFromString(Imported.serializer(), open(importFile.readBytes()).decodeToString())
        return Pkcs12.read(java.util.Base64.getDecoder().decode(i.p12), i.password)
    }

    private fun store() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun madeKey(addresses: () -> List<InetAddress>): Pair<PrivateKey, List<X509Certificate>> {
        val ks = store()
        val now = System.currentTimeMillis()
        var key = ks.getKey(ALIAS, null) as? PrivateKey
        if (key == null) {
            certFile.delete()
            key = newKey(now)
        }
        val kept = runCatching { CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream()) as X509Certificate }.getOrNull()
            ?.takeIf { it.publicKey == ks.getCertificate(ALIAS)?.publicKey && it.notAfter.time - now > RENEW_BEFORE_MS }
        val cert = kept ?: build(ks, key, now, addresses()).also { certFile.writeBytesAtomically(it.encoded) }
        return key to listOf(cert)
    }

    private fun newKey(now: Long): PrivateKey {
        val g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
        g.initialize(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // TLS 1.2 and 1.3 sign with these; NONE lets Conscrypt hash itself
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(X500Principal("CN=$NAME"))
                .setCertificateSerialNumber(SelfSignedCert.randomSerial())
                .setCertificateNotBefore(Date(now - DAY_MS))
                .setCertificateNotAfter(Date(now + VALID_MS))
                .build(),
        )
        return g.generateKeyPair().private
    }

    private fun build(ks: KeyStore, key: PrivateKey, now: Long, addresses: List<InetAddress>): X509Certificate {
        val pub = ks.getCertificate(ALIAS).publicKey
        return SelfSignedCert.build(
            pub, SelfSignedCert.Alg.ECDSA_SHA256, NAME, listOf(NAME, "localhost"), addresses.distinct(),
            now - DAY_MS, now + VALID_MS, SelfSignedCert.randomSerial(),
        ) { tbs ->
            val s = Signature.getInstance(SelfSignedCert.Alg.ECDSA_SHA256.jca)
            s.initSign(key)
            s.update(tbs)
            s.sign()
        }
    }

    companion object {
        const val NAME = "partage.local"
        private const val ALIAS = "partage-webui-tls"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val DAY_MS = 86_400_000L

        // Apple's systems refuse a TLS server certificate valid for more than 825 days, even one trusted by hand
        private const val VALID_MS = 825L * DAY_MS

        // remade a month before it ends, with the same key
        private const val RENEW_BEFORE_MS = 30L * DAY_MS
    }
}
