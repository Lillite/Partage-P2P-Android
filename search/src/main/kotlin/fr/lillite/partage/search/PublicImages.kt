package fr.lillite.partage.search

import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * PF-F1 / PF-F2: a disk cache for the pictures of the media databases (posters, covers) only.
 *
 * - Only this client has a cache; the shared [Http.client] (searches, RSS, trackers, APIs) never has one.
 * - What the site says decides how long a picture is kept (Cache-Control), never longer.
 * - Never kept: an address with a query (keys travel there), a request with credentials, a site the
 *   user opened in the app (its cookies may personalize the answer), an I2P site.
 */
object PublicImages {
    const val MAX_BYTES = 50L * 1024 * 1024

    @Volatile var client: OkHttpClient = Http.client
        private set

    /** Called once by the app with its cache folder; before that, pictures are fetched without a cache. */
    fun install(dir: File, maxBytes: Long = MAX_BYTES) {
        client = Http.client.newBuilder().cache(Cache(dir, maxBytes)).addInterceptor(NeverKeepPrivate).build()
    }

    /** True when a request may be kept on disk. */
    fun mayKeep(request: Request): Boolean =
        request.url.query == null &&
            request.header("Authorization") == null &&
            request.header("Cookie") == null &&
            !I2pSites.isI2p(request.url.host) &&
            SiteAccess.cookieJar.loadForRequest(request.url).isEmpty()

    internal object NeverKeepPrivate : Interceptor {
        private val noStore = CacheControl.Builder().noStore().build()

        override fun intercept(chain: Interceptor.Chain) = chain.request().let { req ->
            chain.proceed(if (mayKeep(req)) req else req.newBuilder().cacheControl(noStore).build())
        }
    }
}
