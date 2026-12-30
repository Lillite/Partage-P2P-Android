package fr.lillite.partage.bittorrent.web

import fr.lillite.partage.core.net.Loopback
import fr.lillite.partage.core.net.WhileOpen
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * LE-3/LE-4: HTTPS on the same port; plain HTTP is sent to HTTPS ([redirect]) or refused.
 * [peek], when given, reads the first byte of a connection without taking it (MSG_PEEK on the phone),
 * -1 at the end or after the delay: TLS is then layered on the socket itself. Without it the byte is
 * read and given back by a socket of ours, which an old Conscrypt (Android 9) cannot layer on.
 */
class WebTls(
    val context: SSLContext,
    val redirect: Boolean = true,
    val fingerprint: String = "",
    val peek: ((Socket, Int) -> Int)? = null,
) {
    companion object {
        /**
         * A server context on one key and its chain, the key kept where it is (the Android Keystore
         * gives a key that cannot be exported: no key store file is ever written).
         */
        fun of(
            key: java.security.PrivateKey,
            chain: List<java.security.cert.X509Certificate>,
            redirect: Boolean = true,
            fingerprint: String = "",
            peek: ((Socket, Int) -> Int)? = null,
        ): WebTls {
            val km = OneKey(key, chain.toTypedArray())
            return WebTls(SSLContext.getInstance("TLS").apply { init(arrayOf(km), null, null) }, redirect, fingerprint, peek)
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
    /** LE-35: a link open to every network exists: an outside address is let in, for such a route only. */
    private val openToAll: () -> Boolean = { false },
) : AutoCloseable {
    private val server = ServerSocket(port, BACKLOG, if (bindAll) null else Loopback.IPV4)
    private val slots = Slots(MAX_CONNECTIONS, MAX_PER_ADDRESS)

    /** LE-35: addresses outside the allowed networks have their own few places: they never crowd out the home's. */
    private val outsideSlots = Slots(MAX_OUTSIDE, MAX_OUTSIDE_PER_ADDRESS)
    private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "web-ui").apply { isDaemon = true } }

    @Volatile private var open = true

    /** How the last connections ended (refused, nothing received, TLS error, served…), for a diagnostic. */
    private val outcomes = java.util.concurrent.ConcurrentLinkedDeque<String>()
    private val note: (String) -> Unit = { o ->
        outcomes.addLast(o)
        while (outcomes.size > MAX_OUTCOMES) outcomes.pollFirst()
    }

    /** The last connections, oldest first, each told in a few words. */
    val recentConnections: List<String> get() = outcomes.toList()

    val port: Int get() = server.localPort
    val secure: Boolean get() = tls != null

    /** LE-3: SHA-256 of the served certificate, shown in the app to check it in the browser (empty: plain HTTP). */
    val fingerprint: String get() = tls?.fingerprint.orEmpty()

    init { Thread({ loop() }, "web-ui-accept").apply { isDaemon = true }.start() }

    /** Stops listening and cuts every open connection: none is answered afterwards with old passwords or keys. */
    override fun close() {
        open = false
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }

    private fun loop() {
        while (open) {
            val s = WhileOpen.next("Télécommande", { !open || server.isClosed }) { server.accept() } ?: break
            // LE-6: an address outside the allowed networks is dropped before anything is read
            val inside = auth.reachable(s.inetAddress)
            val places = if (inside) slots else outsideSlots
            if ((inside || runCatching(openToAll).getOrDefault(false)) && places.take(s.inetAddress)) {
                sockets += s
                runCatching { pool.execute { serve(s, places) } }.onFailure {
                    sockets -= s
                    places.give(s.inetAddress)
                    runCatching { s.close() }
                }
            } else {
                val a = s.inetAddress
                note("refusée : ${a.hostAddress}")
                if (open && refusedSeen.size < MAX_REFUSED_SAID && refusedSeen.add(a)) {
                    val why = if (auth.reachable(a)) "trop de connexions" else "hors des réseaux permis"
                    onError("connexion refusée", WebRefused("${a.hostAddress} : $why"))
                }
                runCatching { s.close() }
            }
        }
    }

    /** Addresses already said as refused: the Journal learns each one once, not each knock of a scanner. */
    private val refusedSeen: MutableSet<InetAddress> = ConcurrentHashMap.newKeySet()

    private fun serve(s: Socket, places: Slots) {
        try {
            s.use { connection(it) }
        } catch (e: javax.net.ssl.SSLHandshakeException) {
            // said, so that an HTTPS that never works can be understood from the Journal
            note("poignée de main : $e")
            if (open) onError("poignée de main TLS", e)
        } catch (e: java.io.IOException) {
            // the client went away
            note("coupée : $e")
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
            // never let a connection's error reach the thread's handler: on Android it kills the app
            note("erreur : $e")
            if (open) onError("connexion", e)
        } finally {
            sockets -= s
            places.give(s.inetAddress)
        }
    }

    private fun connection(raw: Socket) {
        raw.soTimeout = READ_TIMEOUT_MS
        val t = tls ?: return serveAll(raw, raw.getInputStream(), secure = false)
        // LE-4: a TLS record starts with 0x16 (handshake); anything else is plain HTTP
        val peeker = t.peek
        val peek = PushbackInputStream(raw.getInputStream(), 1)
        // Any read error while TLS is set up is said: a client only sees « connection reset », so an
        // HTTPS that never works must be understood from the Journal, whatever the error.
        var step = "lecture du premier octet"
        val (first, ssl) = try {
            val b = if (peeker != null) peeker(raw, READ_TIMEOUT_MS) else peek.read()
            step = "poignée de main TLS"
            b to if (b == TLS_HANDSHAKE) handshake(t, raw, peeker != null, b) else null
        } catch (e: java.io.IOException) {
            note("$step : $e")
            if (open) onError(step, e)
            -1 to null
        }
        when {
            ssl != null -> {
                note("TLS ${ssl.session.protocol} établi")
                serveAll(ssl, ssl.inputStream, secure = true)
            }

            first < 0 -> note("rien reçu")

            else -> {
                note("HTTP en clair (premier octet $first)")
                if (peeker == null) peek.unread(first)
                plainOnTls(raw, peek, t)
            }
        }
    }

    /** LE-4: plain HTTP on the HTTPS port: sent to HTTPS, or refused, after one request. */
    private fun plainOnTls(raw: Socket, peek: InputStream, t: WebTls) {
        val w = HttpResponse.Writer(raw.getOutputStream(), secure = false)
        val req = try {
            HttpParser(peek, raw.inetAddress, false, limits).head()
        } catch (e: HttpError) {
            w.write(HttpResponse.text(e.code, e.message ?: "requête refusée"), keepAlive = false)
            return
        } ?: return
        if (!auth.reachable(raw.inetAddress)) {
            w.write(HttpResponse.text(404, "Introuvable"), keepAlive = false)
            return
        }
        val host = req.headers["host"]
        if (t.redirect && host != null && WebHosts.ok(host, auth.access.hosts)) w.write(HttpResponse.redirect("https://$host${req.target}", 308), keepAlive = false)
        else w.write(HttpResponse.text(400, "Cette adresse demande HTTPS : https://${host ?: "adresse-du-téléphone"}/"), keepAlive = false)
    }

    private fun serveAll(s: Socket, input: InputStream, secure: Boolean) {
        val parser = HttpParser(BufferedInputStream(input), s.inetAddress, secure, limits)
        val w = HttpResponse.Writer(s.getOutputStream(), secure)
        var served = 0
        while (open && served < MAX_PER_CONNECTION) {
            val head = try {
                parser.head() ?: return
            } catch (e: HttpError) {
                w.write(HttpResponse.text(e.code, e.message ?: "requête refusée"), keepAlive = false)
                return
            } catch (_: SocketTimeoutException) {
                return
            }
            served++
            if (!one(parser, head, w, head.keepAlive && served < MAX_PER_CONNECTION)) return
        }
    }

    /**
     * LE-1: who asks and for what is checked on the head; only then is the body read (up to 16 MiB
     * for a signed-in caller, 64 KiB without). False when the connection must close.
     */
    private fun one(parser: HttpParser, head: HttpRequest, w: HttpResponse.Writer, keepAlive: Boolean): Boolean {
        val asHead = head.method == "HEAD"
        return when (val g = gate(head)) {
            is Gate.Refused -> {
                // the body was not read: the connection cannot carry another request
                val keep = keepAlive && !head.hasBody()
                w.write(g.answer, keep, head = asHead)
                keep
            }

            is Gate.Open -> {
                val req = try {
                    parser.withBody(head, if (g.caller == null) PUBLIC_BODY else limits.bodyBytes)
                } catch (e: HttpError) {
                    w.write(HttpResponse.text(e.code, e.message ?: "requête refusée"), keepAlive = false)
                    return false
                }
                w.write(handle(req, g.route, g.caller), keepAlive, head = asHead)
                keepAlive
            }
        }
    }

    /** Every check, in order, then the route (LE-2, LE-6, LE-10). */
    fun answer(req: HttpRequest): HttpResponse = when (val g = gate(req)) {
        is Gate.Refused -> g.answer
        is Gate.Open -> handle(req, g.route, g.caller)
    }

    private fun handle(req: HttpRequest, route: Route, caller: Caller?): HttpResponse =
        runCatching { route.handler(req, caller) }.getOrElse { e ->
            when (e) {
                is HttpError -> HttpResponse.text(e.code, e.message ?: "requête refusée")

                is IllegalArgumentException -> HttpResponse.text(400, e.message ?: "requête refusée")

                else -> {
                    // a link's token is a key: never written in the log
                    onError(if (route.outside) route.path + "…" else req.path, e)
                    HttpResponse.text(500, "Erreur interne")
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
        if (route.outside && route.right == Right.PUBLIC) return Gate.Open(route, null)
        val caller = when (val id = auth.identify(req)) {
            is WebAuth.Identity.Signed -> id.caller
            WebAuth.Identity.Anonymous -> null
            WebAuth.Identity.BadKey -> return refuse(lockedOr401(auth, req), "Clé d'API refusée")
        }
        return rights(auth, req, route, caller) ?: Gate.Open(route, caller)
    }

    /**
     * A link's route first (LE-35: public, its token is the key, no session nor cookie, so no host check:
     * a link sent outside is opened under the home's public name); then an outside address gets nothing
     * else, not even a 405 or a 421 (LE-6); then the host (a name that reaches us only by DNS rebinding
     * is refused), then the route.
     */
    private fun routeOf(req: HttpRequest): Gate {
        val m = router.match(req.method, req.path)
        val link = (m as? Router.Match.Found)?.route?.takeIf { it.outside && it.right == Right.PUBLIC }
        return when {
            link != null -> Gate.Open(link, null)

            !auth.reachable(req.remote) -> refuse(404, "Introuvable")

            !WebHosts.ok(req.headers["host"], auth.access.hosts) ->
                refuse(421, "Nom refusé : utilisez l'adresse IP de l'appareil, ou ajoutez ce nom dans Réglages › Interface web")

            m is Router.Match.Found -> Gate.Open(m.route, null)

            m is Router.Match.WrongMethod -> Gate.Refused(HttpResponse.text(405, "Méthode refusée").with("Allow", m.allowed.sorted().joinToString(", ")))

            else -> refuse(404, "Introuvable")
        }
    }

    internal companion object {
        const val BACKLOG = 50
        const val MAX_CONNECTIONS = 64
        const val MAX_PER_ADDRESS = 16
        const val MAX_OUTSIDE = 8
        const val MAX_OUTSIDE_PER_ADDRESS = 2
        const val PUBLIC_BODY = 64 * 1024
        const val MAX_PER_CONNECTION = 1_000
        const val READ_TIMEOUT_MS = 30_000
        const val TLS_HANDSHAKE = 0x16
        const val MAX_REFUSED_SAID = 64
        const val MAX_OUTCOMES = 8
    }
}

/** The route's right, then LE-10: a change made by a browser must come from the page itself. */
private fun rights(auth: WebAuth, req: HttpRequest, route: Route, caller: Caller?): WebServer.Gate.Refused? = when {
    route.right != Right.PUBLIC && caller == null -> refuse(lockedOr401(auth, req), "Connexion requise")

    caller != null && !caller.allows(route.right) -> refuse(403, if (caller.full) "Réservé à l'administration" else "Compte en lecture seule")

    // a browser's cookie or trusted address must come from the page; only an API key, which a
    // web page cannot send for another site, is exempt
    changes(req) && caller?.method != AuthMethod.API_KEY && !WebHosts.sameOrigin(req.headers) -> refuse(403, "Origine refusée")

    else -> null
}

// qBittorrent answers 403 to an API call without a session, and its clients sign in again on a 403 (LE-14)
private fun lockedOr401(auth: WebAuth, req: HttpRequest) = if (auth.locked(req.remote.hostAddress) || req.path.startsWith("/api/v2/")) 403 else 401

private fun refuse(code: Int, why: String) = WebServer.Gate.Refused(HttpResponse.text(code, why))

private fun changes(req: HttpRequest) = req.method != "GET" && req.method != "HEAD"

/** The Host and Origin rules (LE-10, LE-12). */
object WebHosts {
    private val IPV6 = Regex("""[0-9a-fA-F:.]+(%[\w.-]+)?""")
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val MDNS = Regex("""[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.local""", RegexOption.IGNORE_CASE)

    /**
     * An IP address, localhost, a « .local » name (mDNS, LE-12), or one of [names] (« nas.lan », or
     * « *.lan » for every name under it), with an optional port. Any other name is refused: a page of
     * another site that reaches the phone by DNS rebinding comes under its own name.
     */
    fun ok(raw: String?, names: List<String> = emptyList()): Boolean {
        val h = raw?.trim() ?: return false
        if (h.startsWith("[")) return h.substringAfter('[').substringBefore(']').matches(IPV6)
        val host = h.substringBefore(':').lowercase()
        return host == "localhost" || host.matches(IPV4) || host.matches(MDNS) || names.any { named(host, it.trim().lowercase()) }
    }

    private fun named(host: String, name: String): Boolean = when {
        name.isEmpty() -> false
        name.startsWith("*.") -> host.endsWith(name.substring(1)) && host.length > name.length - 1
        else -> host == name
    }

    /** Origin, else Referer, must name the same host as Host; a client that sends neither is not a browser. */
    fun sameOrigin(h: Map<String, String>): Boolean {
        val host = h["host"] ?: return false
        h["origin"]?.let { return it != "null" && it.substringAfter("://").substringBefore('/') == host }
        h["referer"]?.let { return it.substringAfter("://").substringBefore('/') == host }
        return true
    }
}

/** LE-6: a connection dropped before anything is read (an I/O kind, so the app logs it as a warning). */
class WebRefused(message: String) : java.io.IOException(message)

/** LE-4: TLS on a connection whose first byte is 0x16, TLS 1.2 or 1.3 only. */
private fun handshake(t: WebTls, raw: Socket, peeked: Boolean, first: Int): SSLSocket {
    val ssl = if (peeked) tlsOn(t, raw) else tlsOver(t, raw, first)
    ssl.useClientMode = false
    ssl.sslParameters = ssl.sslParameters.apply {
        protocols = ssl.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        // The server asks no client certificate, so this checks nothing here; it keeps the socket
        // safe should one ever be asked, and states that no certificate is trusted blindly.
        endpointIdentificationAlgorithm = "HTTPS"
    }
    ssl.soTimeout = WebServer.READ_TIMEOUT_MS
    ssl.startHandshake()
    return ssl
}

/** The TLS socket over [raw] itself, whose first byte was only peeked at. */
private fun tlsOn(t: WebTls, raw: Socket): SSLSocket =
    t.context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket

/**
 * The TLS socket over [raw], whose first byte [first] was already read. Android's SSLSocketFactory has
 * no createSocket(Socket, InputStream, Boolean), so the byte is given back by a socket that reads it
 * again first; Java layers TLS over that socket's streams (the tests, a computer).
 */
private fun tlsOver(t: WebTls, raw: Socket, first: Int): SSLSocket =
    t.context.socketFactory.createSocket(Replay(raw, first), raw.inetAddress.hostAddress, raw.port, true) as SSLSocket

/** [raw] with [first] read again before the rest; a socket overrides each of these, nothing else. */
@Suppress("TooManyFunctions")
private class Replay(private val raw: Socket, first: Int) : Socket() {
    private val input = java.io.SequenceInputStream(ByteArrayInputStream(byteArrayOf(first.toByte())), raw.getInputStream())

    override fun getInputStream(): InputStream = input
    override fun getOutputStream(): java.io.OutputStream = raw.getOutputStream()
    override fun close() = raw.close()
    override fun isConnected(): Boolean = raw.isConnected
    override fun isClosed(): Boolean = raw.isClosed
    override fun isInputShutdown(): Boolean = raw.isInputShutdown
    override fun isOutputShutdown(): Boolean = raw.isOutputShutdown
    override fun shutdownInput() = raw.shutdownInput()
    override fun shutdownOutput() = raw.shutdownOutput()
    override fun getInetAddress(): InetAddress? = raw.inetAddress
    override fun getPort(): Int = raw.port
    override fun getLocalAddress(): InetAddress? = raw.localAddress
    override fun getLocalPort(): Int = raw.localPort
    override fun getRemoteSocketAddress(): java.net.SocketAddress? = raw.remoteSocketAddress
    override fun getLocalSocketAddress(): java.net.SocketAddress? = raw.localSocketAddress
    override fun getSoTimeout(): Int = raw.soTimeout
    override fun setSoTimeout(timeout: Int) {
        raw.soTimeout = timeout
    }
}

/** LE-1: connections at most, in all and from one address, so that one client cannot hold them all. */
private class Slots(private val max: Int, private val perAddress: Int) {
    private val active = AtomicInteger()
    private val byAddress = ConcurrentHashMap<InetAddress, AtomicInteger>()

    fun take(a: InetAddress): Boolean {
        val mine = byAddress.computeIfAbsent(a) { AtomicInteger() }
        val inAll = active.incrementAndGet()
        val fromIt = mine.incrementAndGet()
        if (inAll <= max && fromIt <= perAddress) return true
        give(a)
        return false
    }

    fun give(a: InetAddress) {
        active.decrementAndGet()
        byAddress.computeIfPresent(a) { _, n -> if (n.decrementAndGet() <= 0) null else n }
    }
}
