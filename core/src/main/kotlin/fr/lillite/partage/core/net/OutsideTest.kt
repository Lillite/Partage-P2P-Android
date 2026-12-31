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
 * TM-11: the outside test service allows one request a minute, for the whole app. The user's own
 * port test asks it for several ports in a row, as it always did: only the opening waits for its turn,
 * and the user's test waits when the opening has just asked, rather than get no answer.
 */
class OutsideTurn(private val gapMs: Long = 61_000) {
    private var lastOpening = 0L
    private var lastAny = 0L

    @Synchronized
    fun opening() {
        pause(lastAny)
        lastOpening = now()
        lastAny = lastOpening
    }

    @Synchronized
    fun user() {
        pause(lastOpening)
        lastAny = now()
    }

    private fun pause(last: Long) {
        val wait = last + gapMs - now()
        if (last != 0L && wait > 0) Thread.sleep(wait)
    }

    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        val shared = OutsideTurn()
    }
}

/**
 * TM-11: asks the outside test service whether a TCP port of our public IPv4 address is reached.
 * Always over IPv4: on mobile data the usual request leaves over IPv6 and tests another address.
 * Blocking, for a minute when another test has just been made.
 */
class OutsideTest(
    private val url: String = "https://ifconfig.co/port/",
    private val turn: OutsideTurn = OutsideTurn.shared,
    private val timeoutMs: Int = 15_000,
) {
    /**
     * True or false as the service says; null when it did not answer, or when it saw another address
     * than [expected]: it then tested someone else's port. The request leaves from [bind] (null: any).
     */
    fun reached(port: Int, bind: InetAddress? = null, expected: InetAddress? = null): Boolean? {
        turn.opening()
        return try {
            val http = get(URI(url + port), bind)
            val seen = IP.find(http)?.groupValues?.get(1)
            if (expected != null && seen != null && seen != expected.hostAddress) null else answer(http)
        } catch (_: IOException) {
            null
        }
    }

    private fun get(u: URI, bind: InetAddress?): String {
        NetGuard.check()
        val tls = u.scheme == "https"
        val port = if (u.port > 0) u.port else if (tls) 443 else 80
        val address = InetAddress.getAllByName(u.host).firstOrNull { it is Inet4Address } ?: throw IOException("IPv4")
        Socket().use { plain ->
            return NetGuard.through(plain) {
                if (bind != null) plain.bind(InetSocketAddress(bind, 0))
                plain.soTimeout = timeoutMs
                plain.connect(InetSocketAddress(address, port), timeoutMs)
                val s = if (tls) secured(plain, u.host, port) else plain
                val request = listOf("GET ${u.path} HTTP/1.0", "Host: ${u.host}", "Accept: application/json", "User-Agent: PartageP2P", "Connection: close", "", "")
                s.getOutputStream().write(request.joinToString("\r\n").toByteArray())
                String(s.getInputStream().readNBytesUpTo(MAX_ANSWER), Charsets.UTF_8)
            }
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
        val IP = Regex(""""ip"\s*:\s*"([^"]*)"""")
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
