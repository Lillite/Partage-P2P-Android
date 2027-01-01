package fr.lillite.partage.search

import fr.lillite.partage.core.files.deleteTree
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File

/**
 * PF-F1 / PF-F2: a disk cache for the pictures of the media databases (posters, covers) only.
 *
 * - Only this client has a cache; the shared [Http.client] (searches, RSS, trackers, APIs) never has one.
 * - What the site says decides how long a picture is kept (Cache-Control), never longer.
 * - Checked on every hop, redirections included, on the request really sent (cookies added): never
 *   kept are an address with a query (keys travel there), a request with credentials or cookies, a
 *   site the user opened in the app, an I2P site, an answer that sets a cookie.
 * - Emptied at each start of the app: the addresses of the pictures say which works were looked up,
 *   so nothing of it outlives the session it was made in.
 */
object PublicImages {
    const val MAX_BYTES = 50L * 1024 * 1024

    @Volatile var client: OkHttpClient = Http.client
        private set

    /** Called once by the app with its cache folder (emptied first); before that, no cache. */
    fun install(dir: File, maxBytes: Long = MAX_BYTES) {
        dir.deleteTree()
        client = Http.client.newBuilder().cache(Cache(dir, maxBytes)).addNetworkInterceptor(NeverKeepPrivate).build()
    }

    /** Back to no cache (tests). */
    internal fun reset() {
        client.cache?.close()
        client = Http.client
    }

    /** True when the request of one hop may be kept on disk. */
    fun mayKeep(request: Request): Boolean =
        request.url.query == null &&
            request.header("Authorization") == null &&
            request.header("Cookie") == null &&
            !I2pSites.isI2p(request.url.host) &&
            SiteAccess.cookieJar.loadForRequest(request.url).isEmpty()

    /**
     * A network interceptor: it sees each hop as sent. The cache, above it, does not store an
     * answer marked no-store.
     */
    internal object NeverKeepPrivate : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val res = chain.proceed(req)
            // A cookie set by the answer stays in it: the cookie jar, above the cache, still reads it.
            return if (mayKeep(req) && res.header("Set-Cookie") == null) res
            else res.newBuilder().header("Cache-Control", "no-store").build()
        }
    }
}
