package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Downloads found by a search that the torrent engine cannot fetch on its own: links behind a
 * details page (Cardigann definitions), and .torrent files of sites opened in the app's page,
 * which need the user's cookies.
 */
object SearchDownloads {
    sealed interface Result {
        data class Magnet(val uri: String) : Result
        class Torrent(val bytes: ByteArray) : Result
    }

    private const val MAX_TORRENT = 10 * 1024 * 1024
    private val pending = object : LinkedHashMap<String, DownloadSource>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DownloadSource>?) = size > 5000
    }

    /** Called by the sources: [url] is a details page that [source] knows how to read. */
    fun remember(url: String, source: DownloadSource) { synchronized(pending) { pending[url] = source } }

    /** True when [url] must go through [resolve] rather than straight to the engine. */
    fun handles(url: String): Boolean {
        if (!url.startsWith("http", true)) return false
        if (synchronized(pending) { pending.containsKey(url) }) return true
        // LD-41: a .torrent on I2P goes through the app's client (the I2P router), never the engine's own fetch
        if (I2pSites.isI2pUrl(url)) return true
        return url.toHttpUrlOrNull()?.host?.let { SiteAccess.pass(it) } != null
    }

    suspend fun resolve(url: String, client: OkHttpClient = Http.client): Result {
        val source = synchronized(pending) { pending[url] }
        source?.download(url)?.let { return it }
        val target = source?.resolveDownload(url) ?: url
        if (target.startsWith("magnet:", true)) return Result.Magnet(target)
        return torrent(target, client, source?.downloadHeaders(target).orEmpty())
    }

    /** DG-79: whether what a web page offers to download is a .torrent file, by its kind, its name or its address. */
    fun isTorrent(url: String, disposition: String?, type: String?): Boolean =
        type?.substringBefore(';')?.trim().equals("application/x-bittorrent", true) ||
            disposition.orEmpty().contains(".torrent", true) ||
            url.toHttpUrlOrNull()?.encodedPath.orEmpty().endsWith(".torrent", true)

    /** DG-79: a .torrent touched in the app's web page, asked as that page would: with [cookies] it has for [url], and its identity. */
    suspend fun fromPage(url: String, cookies: String?, userAgent: String, client: OkHttpClient = Http.client): Result =
        // the page's own cookies, not those kept from an earlier visit
        torrent(url, client.newBuilder().cookieJar(CookieJar.NO_COOKIES).build(), buildMap {
            put("User-Agent", userAgent)
            if (!cookies.isNullOrBlank()) put("Cookie", cookies)
        }, SiteAccess.AsThePage)

    /** A .torrent file with the site's cookies; a redirection to a magnet gives the magnet. */
    suspend fun torrent(url: String, client: OkHttpClient = Http.client, headers: Map<String, String> = emptyMap(), identity: SiteAccess.AsThePage? = null): Result = withContext(Dispatchers.IO) {
        val c = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        var target = url
        // A key in the headers only goes to the site that gave it, never to a redirection elsewhere nor in the clear.
        val from = url.toHttpUrlOrNull()
        repeat(6) {
            val u = target.toHttpUrlOrNull() ?: throw IOException(Texts.get("search.dl.unsupported"))
            val rb = Request.Builder().tag(SiteAccess.AsThePage::class.java, identity).url(u).header("User-Agent", Http.BROWSER_UA).header("Referer", u.newBuilder().encodedPath("/").query(null).build().toString())
            if (u.host == from?.host && (u.isHttps || !from.isHttps)) headers.forEach { (k, v) -> rb.header(k, v) }
            I2pSites.newCall(c, rb.build()).execute().use { r ->
                when {
                    r.isRedirect -> {
                        val loc = r.header("Location") ?: throw IOException(Texts.get("search.dl.noLocation"))
                        if (loc.startsWith("magnet:", true)) return@withContext Result.Magnet(loc)
                        target = u.resolve(loc)?.toString() ?: throw IOException(Texts.get("search.dl.badRedirect"))
                    }
                    r.isSuccessful -> {
                        val src = r.body.source()
                        src.request(MAX_TORRENT + 1L)
                        if (src.buffer.size > MAX_TORRENT) throw IOException(Texts.get("search.dl.tooBig"))
                        val bytes = src.buffer.readByteArray()
                        if (bytes.isEmpty() || bytes[0] != 'd'.code.toByte()) {
                            val text = String(bytes, Charsets.UTF_8)
                            Regex("magnet:\\?xt=urn:bt[im]h:[^\"'<\\s]+", RegexOption.IGNORE_CASE).find(text)?.let {
                                return@withContext Result.Magnet(org.jsoup.parser.Parser.unescapeEntities(it.value, false))
                            }
                            throw IOException(Texts.get("search.dl.notTorrent"))
                        }
                        return@withContext Result.Torrent(bytes)
                    }
                    else -> throw IOException("HTTP ${r.code}")
                }
            }
        }
        throw IOException(Texts.get("search.dl.tooManyRedirects"))
    }
}
