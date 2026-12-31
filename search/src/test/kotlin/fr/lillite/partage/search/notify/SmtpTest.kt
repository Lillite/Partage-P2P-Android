package fr.lillite.partage.search.notify

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.util.Base64
import java.util.Collections
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/** LE-49: STARTTLS on 587, TLS on 465, AUTH PLAIN and LOGIN, the certificate checked, never a password in clear. */
class SmtpTest {
    /** A key and certificate made by the JDK's keytool for [name] (« localhost » or another). */
    private fun cert(name: String): KeyStore {
        val dir = Files.createTempDirectory("smtp").toFile()
        val ks = File(dir, "k.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "s", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
            "-dname", "CN=$name", "-ext", "SAN=dns:$name", "-storetype", "PKCS12", "-keystore", ks.path,
            "-storepass", "motdepasse", "-keypass", "motdepasse",
        ).redirectErrorStream(true).start()
        assertEquals(p.inputStream.bufferedReader().readText(), 0, p.waitFor())
        return KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "motdepasse".toCharArray()) } }.also { dir.deleteTree() }
    }

    private fun serverCtx(ks: KeyStore) = SSLContext.getInstance("TLS").apply {
        init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "motdepasse".toCharArray()) }.keyManagers, null, null)
    }

    /** The phone's trust: only this certificate (as the system would trust a real one). */
    private fun clientCtx(ks: KeyStore) = SSLContext.getInstance("TLS").apply {
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("s", ks.getCertificate("s"))
        }
        init(null, TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }.trustManagers, null)
    }

    /** A fake mail server: what it read, and whether each line came over TLS. */
    private class Fake(val tls: SSLContext, val implicitTls: Boolean, val auth: String, val starttls: Boolean = true) : AutoCloseable {
        val server = ServerSocket(0)
        val lines: MutableList<Pair<Boolean, String>> = Collections.synchronizedList(ArrayList())
        var data = ""
        val port get() = server.localPort

        init {
            thread(isDaemon = true) { runCatching { server.accept().use(::talk) } }
        }

        private fun wrap(s: Socket) = (tls.socketFactory.createSocket(s, null, s.port, true) as SSLSocket).apply {
            useClientMode = false
            startHandshake()
        }

        /** The socket in use (plain, then TLS after STARTTLS) and its reader. */
        private var s: Socket? = null
        private var secure = false
        private var r: BufferedReader? = null

        private fun use(socket: Socket, tls: Boolean) {
            s = socket
            secure = tls
            r = BufferedReader(InputStreamReader(socket.getInputStream()))
        }

        private fun say(t: String) = s!!.getOutputStream().run {
            write("$t\r\n".toByteArray())
            flush()
        }

        private fun read(): String? = r!!.readLine()?.also { lines += secure to it }

        private fun talk(first: Socket) {
            if (implicitTls) use(wrap(first), true) else use(first, false)
            say("220 test ESMTP")
            while (true) {
                val l = read() ?: return
                if (!answer(l)) return
            }
        }

        /** One command; false after QUIT. */
        private fun answer(l: String): Boolean {
            when {
                l.startsWith("EHLO") -> say("250-test\r\n250-" + (if (starttls && !secure) "STARTTLS\r\n250-" else "") + "AUTH $auth\r\n250 8BITMIME")

                l == "STARTTLS" -> {
                    say("220 go")
                    use(wrap(s!!), true)
                }

                l.startsWith("AUTH PLAIN ") -> say("235 ok")

                l == "AUTH LOGIN" -> {
                    say("334 VXNlcm5hbWU6")
                    read()
                    say("334 UGFzc3dvcmQ6")
                    read()
                    say("235 ok")
                }

                l == "DATA" -> {
                    say("354 go")
                    data = generateSequence { r!!.readLine() }.takeWhile { it != "." }.joinToString("\n")
                    say("250 queued")
                }

                l == "QUIT" -> {
                    say("221 bye")
                    return false
                }

                else -> say("250 ok")
            }
            return true
        }

        override fun close() = server.close()
    }

    private fun account(port: Int, security: SmtpSecurity) =
        SmtpAccount("localhost", port, security, "moi@example.org", "mdp-application", "Moi <moi@example.org>", "toi@example.org, lui@example.org")

    @Test fun starttlsThenAuthPlainNeverInClear() = runBlocking {
        // runBlocking on the test's own thread: no Android main thread here
        val ks = cert("localhost")
        Fake(serverCtx(ks), implicitTls = false, auth = "PLAIN LOGIN").use { f ->
            SmtpClient(account(f.port, SmtpSecurity.STARTTLS), clientCtx(ks).socketFactory).send("Sujet é", "Ligne 1\n.ligne avec point")
            val auth = f.lines.first { it.second.startsWith("AUTH") }
            assertTrue("AUTH après TLS", auth.first)
            assertEquals("\u0000moi@example.org\u0000mdp-application", String(Base64.getDecoder().decode(auth.second.removePrefix("AUTH PLAIN "))))
            assertFalse("rien en clair après EHLO sauf STARTTLS", f.lines.filter { !it.first }.any { it.second.startsWith("AUTH") || it.second.startsWith("MAIL") })
            assertEquals(2, f.lines.count { it.second.startsWith("RCPT TO:<") })
            assertTrue(f.data.contains("Subject: =?UTF-8?B?" + Base64.getEncoder().encodeToString("Sujet é".toByteArray()) + "?="))
            val body = f.data.substringAfter("\n\n").replace("\n", "")
            assertEquals("Ligne 1\r\n.ligne avec point", String(Base64.getMimeDecoder().decode(body)))
        }
    }

    @Test fun implicitTlsAndAuthLogin() = runBlocking {
        // runBlocking on the test's own thread: no Android main thread here
        val ks = cert("localhost")
        Fake(serverCtx(ks), implicitTls = true, auth = "LOGIN").use { f ->
            SmtpClient(account(f.port, SmtpSecurity.TLS), clientCtx(ks).socketFactory).send("s", "b")
            assertTrue(f.lines.all { it.first })
            assertTrue(f.lines.any { it.second == Base64.getEncoder().encodeToString("mdp-application".toByteArray()) })
        }
    }

    @Test fun noStarttlsOfferedMeansNothingSent() = runBlocking {
        // runBlocking on the test's own thread: no Android main thread here
        val ks = cert("localhost")
        Fake(serverCtx(ks), implicitTls = false, auth = "PLAIN", starttls = false).use { f ->
            val e = runCatching { SmtpClient(account(f.port, SmtpSecurity.STARTTLS), clientCtx(ks).socketFactory).send("s", "b") }.exceptionOrNull()
            assertTrue("$e", e?.message.orEmpty().contains("STARTTLS"))
            assertFalse(f.lines.any { it.second.startsWith("AUTH") })
        }
    }

    @Test fun aCertificateForAnotherNameIsRefused() = runBlocking {
        // runBlocking on the test's own thread: no Android main thread here
        val other = cert("autre.example")
        Fake(serverCtx(other), implicitTls = true, auth = "PLAIN").use { f ->
            val e = runCatching { SmtpClient(account(f.port, SmtpSecurity.TLS), clientCtx(other).socketFactory).send("s", "b") }.exceptionOrNull()
            assertTrue("$e", e is javax.net.ssl.SSLException)
            assertFalse(f.lines.any { it.second.startsWith("AUTH") })
        }
    }

    @Test fun addressesCannotInjectCommands() {
        assertEquals("a@b.fr", SmtpClient.address("Nom <a@b.fr>"))
        assertTrue(runCatching { SmtpClient.address("a@b.fr>\r\nRCPT TO:<c@d.fr") }.isFailure)
        assertEquals("SmtpAccount(h:1, TLS, u, ***)", SmtpAccount("h", 1, SmtpSecurity.TLS, "u", "secret", "a@b", "c@d").toString())
    }
}
