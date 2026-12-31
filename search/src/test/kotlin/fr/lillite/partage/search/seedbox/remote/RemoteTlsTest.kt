package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.core.files.deleteTree
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** LE-44: trust on first use of a self-signed certificate, and a clear refusal once it changes. */
class RemoteTlsTest {
    /** A self-signed certificate made by the JDK's keytool, for a name that is not the address used. */
    private fun selfSigned(alias: String): Pair<SSLContext, X509Certificate> {
        val dir = Files.createTempDirectory("tofu").toFile()
        val ks = File(dir, "k.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", alias, "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
            "-dname", "CN=nas.example", "-storetype", "PKCS12", "-keystore", ks.path, "-storepass", "motdepasse", "-keypass", "motdepasse",
        ).redirectErrorStream(true).start()
        assertEquals(p.inputStream.bufferedReader().readText(), 0, p.waitFor())
        val store = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "motdepasse".toCharArray()) } }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "motdepasse".toCharArray()) }
        dir.deleteTree()
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) } to store.getCertificate(alias) as X509Certificate
    }

    // by its address too: s.url() names the host « localhost », which can resolve to ::1 where nothing listens
    private fun get(http: OkHttpClient, s: MockWebServer) =
        http.newCall(Request.Builder().url(s.url("/").newBuilder().host("127.0.0.1").build()).build()).execute().use { it.code }

    @Test fun anUnknownCertificateIsRefusedWithItsFingerprintThenTrusted() {
        val (ctx, cert) = selfSigned("a")
        serveTls(ctx.socketFactory).use { s ->
            repeat(2) { s.enqueue(MockResponse.Builder().body("ok").build()) }
            val base = OkHttpClient()
            val refused = runCatching { get(RemoteTls.pinned(base, ""), s) }.exceptionOrNull()
            val u = untrustedIn(refused)
            assertNotNull("refusal: $refused", u)
            assertEquals(RemoteTls.fingerprint(cert), u!!.fingerprint)
            assertFalse(u.changed)
            assertTrue(u.fingerprint.matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")))
            // trusted: accepted although the certificate names another host
            assertEquals(200, get(RemoteTls.pinned(base, u.fingerprint.lowercase()), s))
        }
    }

    @Test fun aChangedCertificateIsRefusedAndSaidChanged() {
        val (first, firstCert) = selfSigned("a")
        val (second, _) = selfSigned("b")
        val pin = RemoteTls.fingerprint(firstCert)
        serveTls(first.socketFactory).use { s ->
            s.enqueue(MockResponse.Builder().body("ok").build())
            assertEquals(200, get(RemoteTls.pinned(OkHttpClient(), pin), s))
        }
        serveTls(second.socketFactory).use { s ->
            s.enqueue(MockResponse.Builder().body("ok").build())
            val u = untrustedIn(runCatching { get(RemoteTls.pinned(OkHttpClient(), pin), s) }.exceptionOrNull())
            assertNotNull(u)
            assertTrue(u!!.changed)
            assertFalse(u.fingerprint == pin)
        }
    }
}
