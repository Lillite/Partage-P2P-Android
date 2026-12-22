package fr.lillite.partage.bittorrent.web

import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** Raw HTTP exchanges with the server, so every byte the tests send is the one they wrote. */
internal object WebTestKit {
    const val CRLF = "\r\n"

    data class Answer(val code: Int, val headers: Map<String, String>, val body: String)

    /** A request: its lines, an empty line, then the body. */
    fun http(vararg lines: String, body: String = ""): String = lines.joinToString(CRLF) + CRLF + CRLF + body

    fun send(port: Int, raw: String, host: String = "127.0.0.1"): Answer = Socket(host, port).use { s ->
        s.soTimeout = 10_000
        s.getOutputStream().apply {
            write(raw.toByteArray(Charsets.UTF_8))
            flush()
        }
        read(s.getInputStream())
    }

    fun read(input: InputStream): Answer {
        val head = StringBuilder()
        while (!head.endsWith(CRLF + CRLF)) {
            val c = input.read()
            if (c < 0) break
            head.append(c.toChar())
        }
        val lines = head.toString().trim().split(CRLF)
        val code = lines.first().split(' ')[1].toInt()
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val len = headers["content-length"]?.toInt() ?: 0
        val body = ByteArray(len)
        var off = 0
        while (off < len) {
            val r = input.read(body, off, len - off)
            if (r < 0) break
            off += r
        }
        return Answer(code, headers, body.decodeToString())
    }

    fun get(path: String, vararg extra: String) = http("GET $path HTTP/1.1", "Host: 127.0.0.1", "Connection: close", *extra)

    fun post(path: String, body: String, vararg extra: String, type: String = "application/x-www-form-urlencoded") = http(
        "POST $path HTTP/1.1", "Host: 127.0.0.1", "Connection: close", "Content-Type: $type",
        "Content-Length: ${body.toByteArray().size}", *extra, body = body,
    )

    /** A self-signed certificate made by the JDK's keytool, as the app makes one in the Keystore. */
    fun testTls(): SSLContext {
        val dir = Files.createTempDirectory("tls").toFile()
        val ks = File(dir, "k.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "web", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=partage.local",
            "-ext", "SAN=ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12", "-keystore", ks.path, "-storepass", "secret12", "-keypass", "secret12",
        ).redirectErrorStream(true).start()
        check(p.waitFor() == 0) { p.inputStream.readBytes().decodeToString() }
        val store = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "secret12".toCharArray()) } }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "secret12".toCharArray()) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    }

    val LOOP: InetAddress = InetAddress.getLoopbackAddress()
}
