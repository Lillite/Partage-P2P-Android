package fr.lillite.partage.search.notify

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** LE-49: how the mail server is reached. */
enum class SmtpSecurity {
    /** Port 587: plain at first, then STARTTLS, required (never sent in clear). */
    STARTTLS,

    /** Port 465: TLS from the first byte. */
    TLS,
}

/** LE-49: a mail account the user owns; [password] is an application password, sealed by the app. */
data class SmtpAccount(
    val host: String,
    val port: Int,
    val security: SmtpSecurity,
    val user: String,
    val password: String,
    val from: String,
    val to: String,
) {
    override fun toString(): String = "SmtpAccount($host:$port, $security, $user, ***)"
}

/**
 * LE-49: a small SMTP client (RFC 5321), in the project: STARTTLS on 587 or TLS on 465, the
 * certificate always checked with the server's name, AUTH PLAIN or LOGIN (what the server offers),
 * UTF-8 subject and body (base 64). Never sends a password before TLS. The kill switch of the app
 * holds (LE-50). [tls] is the system's by default; tests give their own trust.
 */
class SmtpClient(
    private val account: SmtpAccount,
    private val tls: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val timeoutMs: Int = TIMEOUT_MS,
) {
    suspend fun send(subject: String, body: String) = withContext(Dispatchers.IO) {
        Http.KillSwitch.blocked?.invoke()?.let { throw IOException(it) }
        val a = account
        val raw = Socket()
        var s: Socket = raw
        try {
            raw.soTimeout = timeoutMs
            raw.connect(InetSocketAddress(a.host, a.port), timeoutMs)
            if (a.security == SmtpSecurity.TLS) s = wrap(raw)
            var c = Conv(s)
            c.expect(SERVICE_READY)
            var caps = c.ehlo()
            if (a.security == SmtpSecurity.STARTTLS) {
                if (caps.none { it.equals("STARTTLS", true) }) throw IOException(Texts.get("search.notify.smtp.noStarttls"))
                c.cmd("STARTTLS", SERVICE_READY)
                s = wrap(raw)
                c = Conv(s)
                caps = c.ehlo()
            }
            login(c, caps)
            c.cmd("MAIL FROM:<${address(a.from)}>", OK)
            a.to.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { c.cmd("RCPT TO:<${address(it)}>", OK, ACCEPTED_FORWARD) }
            c.cmd("DATA", START_INPUT)
            c.raw(message(subject, body))
            c.expect(OK)
            runCatching { c.cmd("QUIT", CLOSING) }
        } finally {
            runCatching { s.close() }
            runCatching { raw.close() }
        }
    }

    private fun wrap(raw: Socket): SSLSocket {
        val s = tls.createSocket(raw, account.host, account.port, true) as SSLSocket
        // the certificate must name this server, as a browser checks it
        s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        s.soTimeout = timeoutMs
        s.startHandshake()
        return s
    }

    private fun login(c: Conv, caps: List<String>) {
        val auth = caps.firstOrNull { it.startsWith("AUTH", true) }?.uppercase()?.split(' ', '=').orEmpty()
        val a = account
        val b64 = Base64.getEncoder()
        when {
            "PLAIN" in auth -> c.cmd("AUTH PLAIN " + b64.encodeToString("\u0000${a.user}\u0000${a.password}".toByteArray()), AUTH_OK, secret = true)

            "LOGIN" in auth -> {
                c.cmd("AUTH LOGIN", AUTH_CONTINUE)
                c.cmd(b64.encodeToString(a.user.toByteArray()), AUTH_CONTINUE, secret = true)
                c.cmd(b64.encodeToString(a.password.toByteArray()), AUTH_OK, secret = true)
            }

            else -> throw IOException(Texts.get("search.notify.smtp.noAuth"))
        }
    }

    private fun message(subject: String, body: String): String {
        val a = account
        val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())
        val domain = address(a.from).substringAfter('@', "partage.local")
        val text = Base64.getMimeEncoder(LINE, "\r\n".toByteArray()).encodeToString(body.replace("\r\n", "\n").replace("\n", "\r\n").toByteArray())
        return buildString {
            append("From: ").append(address(a.from)).append("\r\n")
            append("To: ").append(a.to.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ") { address(it) }).append("\r\n")
            append("Subject: =?UTF-8?B?").append(Base64.getEncoder().encodeToString(subject.toByteArray())).append("?=\r\n")
            append("Date: ").append(date).append("\r\n")
            append("Message-ID: <").append(UUID.randomUUID()).append('@').append(domain).append(">\r\n")
            append("MIME-Version: 1.0\r\n")
            append("Content-Type: text/plain; charset=UTF-8\r\n")
            append("Content-Transfer-Encoding: base64\r\n")
            append("Auto-Submitted: auto-generated\r\n")
            append("\r\n")
            // base 64 lines never start with a dot: no dot-stuffing needed
            append(text).append("\r\n.\r\n")
        }
    }

    /** One SMTP conversation over a socket; replies read whole (multi-line « 250-… »). */
    private class Conv(s: Socket) {
        private val input = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
        private val out: OutputStream = s.getOutputStream()

        fun raw(text: String) {
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
        }

        fun reply(): Pair<Int, List<String>> {
            val lines = ArrayList<String>()
            while (true) {
                val l = input.readLine() ?: throw IOException(Texts.get("search.notify.smtp.closed"))
                if (l.length < CODE_LEN || lines.size >= MAX_LINES) throw IOException(Texts.get("search.notify.smtp.bad", l.take(SHOWN)))
                lines += l.drop(CODE_LEN + 1)
                if (l.getOrNull(CODE_LEN) != '-') return (l.take(CODE_LEN).toIntOrNull() ?: 0) to lines
            }
        }

        fun expect(vararg codes: Int): List<String> {
            val (code, lines) = reply()
            if (code !in codes) throw IOException(Texts.get("search.notify.smtp.refused", code, lines.lastOrNull().orEmpty().take(SHOWN)))
            return lines
        }

        /** [secret]: the refusal never repeats what was sent. */
        fun cmd(line: String, vararg codes: Int, secret: Boolean = false): List<String> {
            raw("$line\r\n")
            return try {
                expect(*codes)
            } catch (e: IOException) {
                if (secret) throw IOException(Texts.get("search.notify.smtp.authRefused", e.message.orEmpty()), e) else throw e
            }
        }

        fun ehlo(): List<String> = cmd("EHLO partage.local", OK)
    }

    companion object {
        const val TIMEOUT_MS = 30_000
        private const val SERVICE_READY = 220
        private const val OK = 250
        private const val ACCEPTED_FORWARD = 251
        private const val CLOSING = 221
        private const val AUTH_OK = 235
        private const val AUTH_CONTINUE = 334
        private const val START_INPUT = 354
        private const val CODE_LEN = 3
        private const val SHOWN = 200
        private const val MAX_LINES = 100
        private const val LINE = 76

        /** « Nom <a@b> » or « a@b » → « a@b »; nothing that could break a command line. */
        fun address(text: String): String {
            require(text.none { it == '\r' || it == '\n' }) { Texts.get("search.notify.smtp.badAddress", text.take(SHOWN).replace(Regex("[\\r\\n]"), " ")) }
            val inside = text.substringAfter('<', text).substringBefore('>').trim()
            require(Regex("""[^\s<>@\r\n]+@[^\s<>@\r\n]+""").matches(inside)) { Texts.get("search.notify.smtp.badAddress", inside.take(SHOWN)) }
            return inside
        }
    }
}
