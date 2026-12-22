package fr.lillite.partage.search.qbt

import fr.lillite.partage.core.LocalHosts
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.Proxy

/**
 * LD-39: keeps a qBittorrent plugin off this phone and the local network unless the user allowed it
 * for that plugin. A network interceptor: it sees every hop (redirections included) with the address
 * OkHttp really connected to, whatever the name, its DNS answer or its spelling (« 127.1 », « [::] »).
 *
 * Through a proxy (the I2P router for « .i2p », a proxy the user set for the app), the connection is
 * to that proxy, which the app chose: the site's own name is judged instead.
 */
class QbtNetGuard : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        if (LocalHosts.isLocalHost(host)) throw IOException(LOCAL_REFUSED)
        val route = chain.connection()?.route()
        if (route != null && route.proxy.type() == Proxy.Type.DIRECT) {
            val reached = route.socketAddress.address
            if (reached == null || LocalHosts.isLocalAddress(reached)) throw IOException(LOCAL_REFUSED)
        }
        return chain.proceed(request)
    }

    companion object {
        const val LOCAL_REFUSED = "adresse de ce téléphone ou du réseau local refusée (à autoriser dans les réglages de cette extension)"
    }
}
