package fr.lillite.partage.core.net

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * TM-11: asks the outside test service whether a TCP port of our public IPv4 address is reached.
 * Always over IPv4: on mobile data the usual request leaves over IPv6 and tests another address.
 * The service allows one request a minute, so these wait for their turn. Blocking.
 */
class OutsideTest(
    private val url: String = "https://ifconfig.co/port/",
    private val gapMs: Long = 61_000,
    private val timeoutMs: Int = 15_000,
) {
    private var last = 0L

    /** True or false as the service says; null when it did not answer. */
    @Synchronized
    fun reached(port: Int): Boolean? {
        val wait = last + gapMs - System.nanoTime() / 1_000_000
        if (last != 0L && wait > 0) Thread.sleep(wait)
        return try {
            answer(get(URI(url + port)))
        } catch (_: IOException) {
            null
        } finally {
            last = System.nanoTime() / 1_000_000
        }
    }

    private fun get(u: URI): String {
        NetGuard.check()
        val tls = u.scheme == "https"
        val port = if (u.port > 0) u.port else if (tls) 443 else 80
        val address = InetAddress.getAllByName(u.host).firstOrNull { it is Inet4Address } ?: throw IOException("IPv4")
        Socket().use { plain ->
            plain.soTimeout = timeoutMs
            plain.connect(InetSocketAddress(address, port), timeoutMs)
            val s = if (tls) secured(plain, u.host, port) else plain
            val request = listOf("GET ${u.path} HTTP/1.0", "Host: ${u.host}", "Accept: application/json", "User-Agent: PartageP2P", "Connection: close", "", "")
            s.getOutputStream().write(request.joinToString("\r\n").toByteArray())
            return String(s.getInputStream().readNBytesUpTo(MAX_ANSWER), Charsets.UTF_8)
        }
    }

    private fun secured(plain: Socket, host: String, port: Int): SSLSocket {
        val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, port, true) as SSLSocket
        // the certificate must be the one of that very name
        s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        s.startHandshake()
        return s
    }

    private companion object {
        const val MAX_ANSWER = 16_384
        val STATUS = Regex("""^HTTP/1\.\d 200 """)
        val REACHABLE = Regex(""""reachable"\s*:\s*(true|false)""")

        fun answer(http: String): Boolean? = if (STATUS.containsMatchIn(http)) REACHABLE.find(http)?.groupValues?.get(1)?.toBoolean() else null

        fun java.io.InputStream.readNBytesUpTo(max: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val b = ByteArray(2_048)
            while (out.size() < max) {
                val n = read(b)
                if (n < 0) break
                out.write(b, 0, n)
            }
            return out.toByteArray()
        }
    }
}
