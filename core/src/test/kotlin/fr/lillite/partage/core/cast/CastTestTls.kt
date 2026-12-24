package fr.lillite.partage.core.cast

import java.io.File
import java.security.KeyStore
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
        return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASS.toCharArray()) } }.also { dir.deleteRecursively() }
    }

    fun server(ks: KeyStore): SSLServerSocket {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PASS.toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        return ctx.serverSocketFactory.createServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()) as SSLServerSocket
    }

    fun fingerprint(ks: KeyStore, alias: String = "tv"): String = CastTrust.fingerprint(ks.getCertificate(alias) as java.security.cert.X509Certificate)
}
