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

    /** Refuses « .i2p » without a router; gives the others nothing to do. */
    val guard: Interceptor = Interceptor { chain ->
        val req = chain.request()
        if (!isI2p(req.url.host)) return@Interceptor chain.proceed(req)
        if (proxy?.invoke() == null) throw IOException(Texts.get("search.i2p.noRouter", req.url.host))
        val response = try {
            chain.withConnectTimeout(CONNECT_S, TimeUnit.SECONDS).withReadTimeout(READ_S, TimeUnit.SECONDS).proceed(req)
        } catch (e: java.net.ConnectException) {
            // the router's proxy does not answer yet (router starting) or any more
            throw IOException(Texts.get("search.i2p.notReady", req.url.host), e)
        }
        routerError(response)?.let { why -> response.close(); throw IOException(why) }
        response
    }

    /**
     * The router answers in place of a site it could not reach (no tunnel yet, unknown name, site
     * offline) with its own page and a 5xx code: said in words rather than as « HTTP 500 ».
     */
    internal fun routerError(r: Response): String? {
        if (r.code < 500) return null
        val host = r.request.url.host
        val body = runCatching { r.peekBody(16_384).string() }.getOrDefault("")
        val fromRouter = body.contains("i2pd", ignoreCase = true) || body.contains("I2P", ignoreCase = false) ||
            r.header("Server").orEmpty().contains("i2p", ignoreCase = true)
        if (!fromRouter) return null
        return when {
            body.contains("not found in addressbook", ignoreCase = true) || body.contains("Host not found", ignoreCase = true) ||
                body.contains("unknown host", ignoreCase = true) -> Texts.get("search.i2p.unknownHost", host)

            else -> Texts.get("search.i2p.unreachable", host, r.code)
        }
    }
}
