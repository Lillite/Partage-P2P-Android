package fr.lillite.partage.core.cast

import fr.lillite.partage.core.files.deleteTree
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/** A self-signed certificate made by the JDK's keytool, as a Chromecast has one of its own. */
internal object CastTestTls {
    private const val PASS = "essai-cast"

    fun keyStore(alias: String = "tv"): KeyStore {
        val dir = kotlin.io.path.createTempDirectory("cast-tls").toFile()
        val file = File(dir, "tv.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", alias, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=essai",
            "-validity", "2", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASS, "-keypass", PASS,
        ).redirectErrorStream(true).start()
        val log = p.inputStream.readBytes().decodeToString()
        check(p.waitFor() == 0) { "keytool : $log" }
        return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASS.toCharArray()) } }.also { dir.deleteTree() }
    }

    fun server(ks: KeyStore): SSLServerSocket {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PASS.toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        return ctx.serverSocketFactory.createServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()) as SSLServerSocket
    }

    /**
     * #287: a Cast device PKI of the tests made by keytool, the same shape as Google's: a root CA, an
     * intermediate CA (pathlen 0, keyCertSign) and a device certificate (RSA 2048, digitalSignature,
     * clientAuth) whose common name is [device]. Ten years, so the date never gets in the way.
     */
    class DevicePki(val root: X509Certificate, val chain: List<X509Certificate>, val key: PrivateKey)

    fun devicePki(device: String = "Essai FA8FCA000001", audioOnly: Boolean = false, eku: String = "clientAuth"): DevicePki {
        val dir = kotlin.io.path.createTempDirectory("cast-pki").toFile()
        try {
            val ks = File(dir, "pki.p12").path
            fun tool(vararg a: String, input: ByteArray? = null): ByteArray {
                val p = ProcessBuilder(listOf(File(System.getProperty("java.home"), "bin/keytool").path) + a + listOf("-storetype", "PKCS12", "-keystore", ks, "-storepass", PASS, "-keypass", PASS))
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
                p.outputStream.use { o -> input?.let { o.write(it) } }
                val out = p.inputStream.readBytes()
                check(p.waitFor() == 0) { "keytool ${a.first()} a échoué" }
                return out
            }
            fun pair(alias: String, cn: String, vararg ext: String) =
                tool("-genkeypair", "-alias", alias, "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=$cn", "-validity", "3650", *ext)
            fun signed(alias: String, by: String, vararg ext: String): ByteArray =
                tool("-gencert", "-alias", by, "-validity", "3650", "-rfc", *ext, input = tool("-certreq", "-alias", alias))
            pair("racine", "Racine Cast des essais", "-ext", "bc:c=ca:true", "-ext", "ku:c=keyCertSign,cRLSign")
            pair("ica", "ICA des essais")
            val ica = signed("ica", "racine", "-ext", "bc:c=ca:true,pathlen:0", "-ext", "ku:c=keyCertSign,cRLSign")
            tool("-importcert", "-alias", "ica", "-noprompt", input = tool("-exportcert", "-alias", "racine", "-rfc") + ica)
            pair("appareil", device)
            // certificatePolicies { 1.3.6.1.4.1.11129.2.5.2 }: audio only
            val policy = if (audioOnly) arrayOf("-ext", "2.5.29.32=300e300c060a2b06010401d679020502") else emptyArray()
            val leaf = signed("appareil", "ica", "-ext", "ku:c=digitalSignature,keyEncipherment", "-ext", "eku=$eku", *policy)
            val cf = CertificateFactory.getInstance("X.509")
            val store = KeyStore.getInstance("PKCS12").apply { File(ks).inputStream().use { load(it, PASS.toCharArray()) } }
            return DevicePki(
                store.getCertificate("racine") as X509Certificate,
                listOf(cf.generateCertificate(leaf.inputStream()) as X509Certificate, cf.generateCertificate(ica.inputStream()) as X509Certificate),
                store.getKey("appareil", PASS.toCharArray()) as PrivateKey,
            )
        } finally {
            dir.deleteTree()
        }
    }

    fun fingerprint(ks: KeyStore, alias: String = "tv"): String = CastTrust.fingerprint(ks.getCertificate(alias) as java.security.cert.X509Certificate)
}
