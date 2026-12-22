package fr.lillite.partage.bittorrent.web

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** LE-3/LE-4: HTTPS on the same port; plain HTTP is sent to HTTPS ([redirect]) or refused. */
class WebTls(val context: SSLContext, val redirect: Boolean = true, val fingerprint: String = "") {
    companion object {
        /**
         * A server context on one key and its chain, the key kept where it is (the Android Keystore
         * gives a key that cannot be exported: no key store file is ever written).
         */
        fun of(key: java.security.PrivateKey, chain: List<java.security.cert.X509Certificate>, redirect: Boolean = true, fingerprint: String = ""): WebTls {
            val km = OneKey(key, chain.toTypedArray())
            return WebTls(SSLContext.getInstance("TLS").apply { init(arrayOf(km), null, null) }, redirect, fingerprint)
        }

        private const val ALIAS = "partage-web"
    }

    /** The server side only: one alias, whatever the client asks. */
    private class OneKey(private val key: java.security.PrivateKey, private val chain: Array<java.security.cert.X509Certificate>) :
        javax.net.ssl.X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?): String? = null

        // « EC », « RSA » or « RSASSA-PSS »: only the alias of a key of that kind, or the handshake picks a suite it cannot sign
        private fun fits(keyType: String?) = keyType == null || keyType.startsWith(key.algorithm) || (key.algorithm == "RSA" && keyType.startsWith("RSASSA"))

        override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = if (fits(keyType)) arrayOf(ALIAS) else null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?): String? = ALIAS.takeIf { fits(keyType) }
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, engine: javax.net.ssl.SSLEngine?): String? = ALIAS.takeIf { fits(keyType) }
        override fun getCertificateChain(alias: String?): Array<java.security.cert.X509Certificate> = chain
        override fun getPrivateKey(alias: String?): java.security.PrivateKey = key
    }
}

/**
 * The phone's only web server (LE-1..LE-11): reads requests, checks the address, the host,
 * the caller and the origin, then gives the request to its route.
 */
class WebServer(
    port: Int,
    bindAll: Boolean,
    private val auth: WebAuth,
    @Volatile var router: Router,
    private val tls: WebTls? = null,
    private val limits: HttpLimits = HttpLimits(),
    /** A route's failure, for the app's log; the client gets a 500 without the details. */
    private val onError: (String, Throwable) -> Unit = { _, _ -> },
) : AutoCloseable {
    private val server = ServerSocket(port, BACKLOG, if (bindAll) null else InetAddress.getLoopbackAddress())
    private val active = AtomicInteger()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "web-ui").apply { isDaemon = true } }

    @Volatile private var open = true

    val port: Int get() = server.localPort
    val secure: Boolean get() = tls != null

    /** LE-3: SHA-256 of the served certificate, shown in the app to check it in the browser (empty: plain HTTP). */
    val fingerprint: String get() = tls?.fingerprint.orEmpty()

    init { Thread({ loop() }, "web-ui-accept").apply { isDaemon = true }.start() }

    override fun close() {
        open = false
        runCatching { server.close() }
        pool.shutdownNow()
    }

    private fun loop() {
        while (open) {
            val s = try { server.accept() } catch (_: SocketException) { break }
            // LE-6: an address outside the allowed networks is dropped before anything is read
            if (auth.reachable(s.inetAddress) && active.incrementAndGet() <= MAX_CONNECTIONS) {
                pool.execute { serve(s) }
            } else {
                if (auth.reachable(s.inetAddress)) active.decrementAndGet()
                runCatching { s.close() }
            }
        }
    }

    private fun serve(s: Socket) {
        try {
            s.use { connection(it) }
        } catch (_: java.io.IOException) {
            // the client went away
        } finally {
            active.decrementAndGet()
        }
    }

    private fun connection(raw: Socket) {
        raw.soTimeout = READ_TIMEOUT_MS
        val t = tls
        if (t == null) return serveAll(raw, raw.getInputStream(), secure = false)
        // LE-4: a TLS record starts with 0x16 (handshake); anything else is plain HTTP
        val peek = PushbackInputStream(raw.getInputStream(), 1)
        val first = peek.read()
        if (first < 0) return
        if (first == TLS_HANDSHAKE) {
            val ssl = t.context.socketFactory.createSocket(raw, ByteArrayInputStream(byteArrayOf(first.toByte())), true) as SSLSocket
            ssl.useClientMode = false
            ssl.enabledProtocols = ssl.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
            ssl.soTimeout = READ_TIMEOUT_MS
            ssl.startHandshake()
            return serveAll(ssl, ssl.inputStream, secure = true)
        }
        peek.unread(first)
        val req = runCatching { HttpParser(peek, raw.inetAddress, false, limits).next() }.getOrNull() ?: return
        val w = HttpResponse.Writer(raw.getOutputStream(), secure = false)
        val host = req.headers["host"]
        if (t.redirect && host != null && WebHosts.ok(host)) w.write(HttpResponse.redirect("https://$host${req.target}", 308), keepAlive = false)
        else w.write(HttpResponse.text(400, "Cette adresse demande HTTPS : https://${host ?: "adresse-du-téléphone"}/"), keepAlive = false)
    }

    private fun serveAll(s: Socket, input: InputStream, secure: Boolean) {
        val parser = HttpParser(input, s.inetAddress, secure, limits)
        val w = HttpResponse.Writer(s.getOutputStream(), secure)
        var served = 0
        while (open && served < MAX_PER_CONNECTION) {
            val req = try {
                parser.next() ?: return
            } catch (e: HttpError) {
                w.write(HttpResponse.text(e.code, e.message ?: "requête refusée"), keepAlive = false)
                return
            } catch (_: SocketTimeoutException) {
                return
            }
            served++
            val keep = req.keepAlive && served < MAX_PER_CONNECTION
            w.write(answer(req), keep, head = req.method == "HEAD")
            if (!keep) return
        }
    }

    /** Every check, in order, then the route (LE-2, LE-6, LE-10). */
    fun answer(req: HttpRequest): HttpResponse {
        val (route, caller) = when (val g = gate(req)) {
            is Gate.Refused -> return g.answer
            is Gate.Open -> g.route to g.caller
        }
        return runCatching { route.handler(req, caller) }.getOrElse { e ->
            when (e) {
                is HttpError -> HttpResponse.text(e.code, e.message ?: "requête refusée")

                is IllegalArgumentException -> HttpResponse.text(400, e.message ?: "requête refusée")

                else -> {
                    onError(req.path, e)
                    HttpResponse.text(500, "Erreur interne")
                }
            }
        }
    }

    internal sealed interface Gate {
        data class Open(val route: Route, val caller: Caller?) : Gate
        data class Refused(val answer: HttpResponse) : Gate
    }

    private fun gate(req: HttpRequest): Gate {
        val route = when (val r = routeOf(req)) {
            is Gate.Refused -> return r
            is Gate.Open -> r.route
        }
        val caller = when (val id = auth.identify(req)) {
            is WebAuth.Identity.Signed -> id.caller
            WebAuth.Identity.Anonymous -> null
            WebAuth.Identity.BadKey -> return refuse(lockedOr401(req), "Clé d'API refusée")
        }
        return rights(req, route, caller) ?: Gate.Open(route, caller)
    }

    /** The host first (a name that reaches us only by DNS rebinding is refused), then the route. */
    private fun routeOf(req: HttpRequest): Gate = if (!WebHosts.ok(req.headers["host"])) {
        refuse(421, "Adresse refusée : utilisez l'adresse IP de l'appareil")
    } else {
        when (val m = router.match(req.method, req.path)) {
            is Router.Match.Found -> Gate.Open(m.route, null)
            is Router.Match.WrongMethod -> Gate.Refused(HttpResponse.text(405, "Méthode refusée").with("Allow", m.allowed.sorted().joinToString(", ")))
            Router.Match.Missing -> refuse(404, "Introuvable")
        }
    }

    /** The route's right, then LE-10: a change made by a browser must come from the page itself. */
    private fun rights(req: HttpRequest, route: Route, caller: Caller?): Gate.Refused? = when {
        route.right != Right.PUBLIC && caller == null -> refuse(lockedOr401(req), "Connexion requise")

        caller != null && !caller.allows(route.right) -> refuse(403, if (caller.full) "Réservé à l'administration" else "Compte en lecture seule")

        // a browser's cookie or trusted address must come from the page; only an API key, which a
        // web page cannot send for another site, is exempt
        changes(req) && caller?.method != AuthMethod.API_KEY && !WebHosts.sameOrigin(req.headers) -> refuse(403, "Origine refusée")

        else -> null
    }

    // qBittorrent answers 403 to an API call without a session, and its clients sign in again on a 403 (LE-14)
    private fun lockedOr401(req: HttpRequest) = if (auth.locked(req.remote.hostAddress) || req.path.startsWith("/api/v2/")) 403 else 401

    private companion object {
        const val BACKLOG = 50
        const val MAX_CONNECTIONS = 64
        const val MAX_PER_CONNECTION = 1_000
        const val READ_TIMEOUT_MS = 30_000
        const val TLS_HANDSHAKE = 0x16
    }
}

private fun refuse(code: Int, why: String) = WebServer.Gate.Refused(HttpResponse.text(code, why))

private fun changes(req: HttpRequest) = req.method != "GET" && req.method != "HEAD"

/** The Host and Origin rules (LE-10, LE-12). */
object WebHosts {
    private val IPV6 = Regex("""[0-9a-fA-F:.]+(%[\w.-]+)?""")
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val MDNS = Regex("""[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.local""", RegexOption.IGNORE_CASE)

    /** An IP address, localhost, or a « .local » name (mDNS, LE-12), with an optional port. */
    fun ok(raw: String?): Boolean {
        val h = raw?.trim() ?: return false
        if (h.startsWith("[")) return h.substringAfter('[').substringBefore(']').matches(IPV6)
        val host = h.substringBefore(':')
        return host.equals("localhost", ignoreCase = true) || host.matches(IPV4) || host.matches(MDNS)
    }

    /** Origin, else Referer, must name the same host as Host; a client that sends neither is not a browser. */
    fun sameOrigin(h: Map<String, String>): Boolean {
        val host = h["host"] ?: return false
        h["origin"]?.let { return it != "null" && it.substringAfter("://").substringBefore('/') == host }
        h["referer"]?.let { return it.substringAfter("://").substringBefore('/') == host }
        return true
    }
}
