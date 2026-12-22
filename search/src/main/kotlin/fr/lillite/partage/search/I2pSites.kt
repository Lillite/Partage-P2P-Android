package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * LD-41 (BU-174): sites hosted on I2P (« .i2p » and « .b32.i2p » names) are searched through
 * the I2P router, never through the Internet.
 *
 * - [proxy] gives the HTTP proxy of the router (the built-in i2pd, or another I2P app chosen by
 *   the user); null while no router runs.
 * - [selector] sends every « .i2p » request of [Http.client] (and of the clients made from it) to
 *   that proxy: the name is resolved by I2P, never by a DNS server.
 * - [guard] refuses a « .i2p » request while no router runs, so that OkHttp never falls back to a
 *   direct connection (which would ask a DNS server for the name), and gives I2P the longer delays
 *   it needs (tunnels take seconds to build).
 *
 * Every source of the app (Torznab, RSS, page, Prowlarr definitions, feeds) therefore works on I2P
 * as soon as its address is a « .i2p » one, with the same protections as on the Internet.
 */
object I2pSites {
    /** The router's HTTP proxy, or null while none runs. Set by the app. */
    @Volatile var proxy: (() -> InetSocketAddress?)? = null

    /** Delays on I2P: a first request builds tunnels, which takes far longer than on the Internet. */
    const val CONNECT_S = 60
    const val READ_S = 120
    const val CALL_S = 180L

    /** The HTTP proxy port of I2P and i2pd, for an I2P app given as BitTorrent's I2P proxy. */
    const val HTTP_PROXY_PORT = 4444

    /**
     * « hôte:port » typed by the user (the form « http://127.0.0.1:4444 » of the I2P guides too),
     * or null when it is not one. An address or « localhost » is kept as an address (never asked
     * of a DNS server); a name is resolved when the proxy is used.
     */
    fun parseProxy(text: String): InetSocketAddress? {
        val t = text.trim().substringAfter("://").trimEnd('/')
        if ('/' in t || t.any { it.isWhitespace() }) return null
        val host = t.substringBeforeLast(':', "").removePrefix("[").removeSuffix("]")
        val port = t.substringAfterLast(':', "").toIntOrNull()
        val usable = host.isNotEmpty() && port != null && port in 1..65_535
        if (!usable || isI2p(host)) return null
        val local = host.equals("localhost", ignoreCase = true)
        val literal = local || IP_V4.matches(host) || ':' in host
        if (!literal) return InetSocketAddress.createUnresolved(host, port)
        return runCatching { InetSocketAddress(java.net.InetAddress.getByName(if (local) "127.0.0.1" else host), port) }.getOrNull()
    }

    private val IP_V4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /**
     * A call of [client] for [request]; on I2P the whole call gets the time a first request needs
     * to build tunnels (the client's own limit is for the Internet). Requests made outside
     * [Http.get], [Http.fetch] and the others go through here.
     */
    fun newCall(client: okhttp3.OkHttpClient, request: okhttp3.Request): okhttp3.Call = client.newCall(request).also {
        if (isI2p(request.url.host)) it.timeout().timeout(CALL_S, TimeUnit.SECONDS)
    }

    /** True for a name only I2P can resolve. */
    fun isI2p(host: String?): Boolean = fr.lillite.partage.core.LocalHosts.isI2pHost(host)

    /** True for an address on I2P, templates included (« {q} » in the address). */
    fun isI2pUrl(url: String): Boolean = isI2p(url.trim().toHttpUrlOrNull()?.host)

    /**
     * True for a search source whose site is on I2P: a Prowlarr/Jackett definition by its own
     * address, any other source by the address the user gave it ([addressOf], by source name).
     */
    fun onI2p(source: fr.lillite.partage.core.SearchSource, addressOf: (String) -> String?): Boolean = when (source) {
        is fr.lillite.partage.search.cardigann.CardigannSource -> isI2pUrl(source.site)
        else -> addressOf(source.name)?.let(::isI2pUrl) ?: false
    }

    /** Where a request for [uri] goes: I2P names to the router's proxy, the rest as before. */
    val selector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            if (isI2p(uri?.host)) {
                // No router: a proxy that cannot be reached rather than a direct connection (the
                // guard has refused the request already; this is the last safety).
                val at = proxy?.invoke() ?: return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("i2p.invalid", 1)))
                return listOf(Proxy(Proxy.Type.HTTP, at))
            }
            return systemDefault?.select(uri) ?: listOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            if (!isI2p(uri?.host)) systemDefault?.connectFailed(uri, sa, ioe)
        }
    }

    /** The phone's own proxy setting, kept for every site that is not on I2P. */
    private val systemDefault: ProxySelector? = runCatching { ProxySelector.getDefault() }.getOrNull()?.takeIf { it !== selector }

    /**
     * An I2P name the proxy selector can read: letters, digits, dots and dashes only. OkHttp asks
     * the selector through java.net.URI, which reads no host in a name like « a_b.i2p »; such a
     * name would then go straight out, so it is refused.
     */
    fun plainName(host: String): Boolean = PLAIN.matches(host.lowercase())

    private val PLAIN = Regex("[a-z0-9.-]+")

    /** Refuses « .i2p » without a router; gives the others nothing to do. */
    val guard: Interceptor = Interceptor { chain ->
        val req = chain.request()
        if (!isI2p(req.url.host)) return@Interceptor chain.proceed(req)
        if (!plainName(req.url.host)) throw IOException(Texts.get("search.i2p.badName", req.url.host))
        if (proxy?.invoke() == null) throw IOException(Texts.get("search.i2p.noRouter", req.url.host))
        val response = try {
            chain.withConnectTimeout(CONNECT_S, TimeUnit.SECONDS).withReadTimeout(READ_S, TimeUnit.SECONDS).proceed(req)
        } catch (e: java.net.ConnectException) {
            // the router's proxy does not answer yet (router starting) or any more
            throw IOException(Texts.get("search.i2p.notReady", req.url.host), e)
        }
        routerError(response)?.let { why ->
            response.close()
            throw IOException(why)
        }
        response
    }

    /**
     * Redirections never cross between I2P and the Internet: an I2P site sending to an Internet
     * address would learn the phone's real address (and the name would be resolved by a DNS
     * server); an Internet site sending to I2P is followed only through a router. A network
     * interceptor, because redirections are followed after the application ones ([guard]), and
     * placed first: the answer is refused before any connection to the next address.
     */
    val redirectGuard: Interceptor = Interceptor { chain ->
        val req = chain.request()
        val r = chain.proceed(req)
        if (!r.isRedirect) return@Interceptor r
        val target = r.header("Location")?.let { req.url.resolve(it) } ?: return@Interceptor r
        val from = isI2p(req.url.host)
        val to = isI2p(target.host)
        val why = when {
            from && !to -> Texts.get("search.i2p.leaves", req.url.host, target.host)
            to && !plainName(target.host) -> Texts.get("search.i2p.badName", target.host)
            to && !from && proxy?.invoke() == null -> Texts.get("search.i2p.noRouter", target.host)
            else -> null
        }
        if (why != null) {
            r.close()
            throw IOException(why)
        }
        r
    }

    /**
     * The router answers in place of a site it could not reach (no tunnel yet, unknown name, site
     * offline) with its own page and a 5xx code: said in words rather than as « HTTP 500 ».
     */
    internal fun routerError(r: Response): String? {
        if (r.code < 500) return null
        val host = r.request.url.host
        val body = runCatching { r.peekBody(16_384).string() }.getOrDefault("").lowercase()
        // Only the proxies' own pages (i2pd, Java I2P), not any error page of an I2P site.
        val fromRouter = ROUTER_PAGES.any { it in body } || r.header("Server").orEmpty().contains("i2p", ignoreCase = true)
        if (!fromRouter) return null
        return when {
            UNKNOWN_HOST.any { it in body } -> Texts.get("search.i2p.unknownHost", host)
            else -> Texts.get("search.i2p.unreachable", host, r.code)
        }
    }

    /** Markers of the proxies' own error pages: i2pd's HTTP proxy, Java I2P's HTTP proxy. */
    private val ROUTER_PAGES = listOf("i2pd http proxy", "i2pd webconsole", "i2p http proxy", "eepsite unreachable", "website unreachable", "eepsite not found", "website not found", "outproxy")

    /** Their words for a name the address book does not know. */
    private val UNKNOWN_HOST = listOf("not found in addressbook", "host not found", "unknown host", "eepsite not found", "website not found")
}
