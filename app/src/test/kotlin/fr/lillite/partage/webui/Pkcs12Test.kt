package fr.lillite.partage.webui

import fr.lillite.partage.bittorrent.web.WebTls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** LE-3: a certificate imported as a PKCS#12 file serves HTTPS; a wrong password or a bare certificate is refused clearly. */
class Pkcs12Test {
    private fun p12(dir: File, vararg extra: String): File {
        val f = File(dir, "web.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "web", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=nas.maison", "-validity", "30",
            "-storetype", "PKCS12", "-keystore", f.path, "-storepass", "secret12", "-keypass", "secret12", *extra,
        ).redirectErrorStream(true).start()
        check(p.waitFor() == 0) { p.inputStream.readBytes().decodeToString() }
        return f
    }

    @Test fun importedKeyServes() {
        val dir = Files.createTempDirectory("p12").toFile()
        val (key, chain) = Pkcs12.read(p12(dir).readBytes(), "secret12")
        assertEquals("RSA", key.algorithm)
        assertEquals("CN=nas.maison", chain.first().subjectX500Principal.name)
        val tls = WebTls.of(key, chain)
        val engine = tls.context.createSSLEngine().apply { useClientMode = false }
        assertTrue(engine.enabledCipherSuites.isNotEmpty())
    }

    @Test fun wrongPasswordOrNoKeyIsSaidClearly() {
        val dir = Files.createTempDirectory("p12b").toFile()
        val bytes = p12(dir).readBytes()
        val wrong = runCatching { Pkcs12.read(bytes, "faux") }.exceptionOrNull()
        assertEquals("Fichier PKCS#12 illisible ou mot de passe faux", wrong?.message)
        // a file of certificates only
        val ks = java.security.KeyStore.getInstance("PKCS12").apply { load(bytes.inputStream(), "secret12".toCharArray()) }
        val cert = ks.getCertificate("web")
        val bare = java.security.KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setCertificateEntry("c", cert)
        }
        val out = java.io.ByteArrayOutputStream().also { bare.store(it, "secret12".toCharArray()) }.toByteArray()
        assertEquals("Ce fichier ne contient aucune clé privée", runCatching { Pkcs12.read(out, "secret12") }.exceptionOrNull()?.message)
    }
}
