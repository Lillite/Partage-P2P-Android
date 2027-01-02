package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import kotlin.coroutines.coroutineContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Http {
    /**
     * Shared client: HTTPS by default, short timeouts, bounded bodies. No cookies, except for the
     * sites the user opened in the app's page ([SiteAccess]).
     */
    val dns = FallbackDns()

    val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(SiteAccess.cookieJar)
        .addInterceptor(KillSwitch)
        // LD-41: « .i2p » sites through the I2P router only, never a DNS lookup nor a direct connection
        .addInterceptor(I2pSites.guard)
        .proxySelector(I2pSites.selector)
        .addInterceptor(SiteAccess.interceptor)
        // PF-F4: Brotli and gzip answers, last application interceptor so it sees the final headers
        .addInterceptor(Compression)
        // LD-41: first network interceptor: a redirection between I2P and the Internet is refused before any connection
        .addNetworkInterceptor(I2pSites.redirectGuard)
        .addNetworkInterceptor(LocalOnlyCleartext)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followSslRedirects(false)
        // Sites blocked by the operator's DNS stay reachable (encrypted DNS as a fallback).
        .dns(dns)
        // CX-18: the addresses of a name are raced (Happy Eyeballs): a dead IPv6 route costs 250 ms, not the timeout.
        // OkHttp 5 does it by default; said here so that no later change turns it off unnoticed.
        .fastFallback(true)
        // PF-F3: up to 64 requests at once, 5 per site (a site never sees more than a browser would);
        // OkHttp's defaults, said here so that no later change lowers them unnoticed
        .dispatcher(
            okhttp3.Dispatcher().apply {
                maxRequests = MAX_REQUESTS
                maxRequestsPerHost = MAX_PER_HOST
            },
        )
        // PF-F5/F6/F4: where each request's time went, connection reused or not, protocol (detailed Journal only)
        .eventListenerFactory(HttpTiming)
        .build()

    /**
     * PF-F4: asks for Brotli as well as gzip (browsers do, CDNs answer smaller) and decodes both.
     * Left to OkHttp's own gzip when the caller set its encoding, or asks for a range of a file
     * (a resumed download must get the file's own bytes).
     */
    internal object Compression : okhttp3.Interceptor {
        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            val req = chain.request()
            return if (req.header("Range") != null || req.header("Accept-Encoding") != null) chain.proceed(req)
            else okhttp3.brotli.BrotliInterceptor.intercept(chain)
        }
    }

    const val MAX_REQUESTS = 64
    const val MAX_PER_HOST = 5

    /**
     * The app's kill switch (CF-83): while the VPN is down and the user asked for it, no request
     * to a site leaves the phone (searches, RSS, media databases), so that none goes out without
     * the VPN. [blocked] says why, or null when requests may go.
     */
    object KillSwitch : okhttp3.Interceptor {
        /** The same rule for the requests that do not use this client (NetGuard, VP-5). */
        var blocked: (() -> String?)? by fr.lillite.partage.core.net.NetGuard::blocked

        /** Every call whose answer may still be read (an answer being read keeps its call; the others go by themselves). */
        private val live: MutableSet<okhttp3.Call> =
            java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap()))

        /** VP-6: ends the requests under way (this client's, and those of the clients built from it), big downloads too. */
        fun cut() {
            synchronized(live) { live.toList().also { live.clear() } }.forEach { it.cancel() }
            client.dispatcher.cancelAll()
            dns.cut()
        }

        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            live += chain.call() // first: a cut between the two lines sees it
            blocked?.invoke()?.let { why -> throw IOException(why) }
            return chain.proceed(chain.request())
        }
    }

    /**
     * Plain HTTP is allowed by the system only so that servers on the user's own network work.
     * Each hop (redirections included) is checked against the address really connected to:
     * HTTP to the Internet is refused, even through a name that a DNS points elsewhere.
     */
    object LocalOnlyCleartext : okhttp3.Interceptor {
        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            val req = chain.request()
            if (!req.isHttps) {
                val addr = chain.connection()?.route()?.socketAddress?.address
                val local = if (addr != null) fr.lillite.partage.core.LocalHosts.isLocalAddress(addr)
                    else fr.lillite.partage.core.LocalHosts.isLocalHost(req.url.host)
                if (!local) throw IOException(Texts.get("search.http.httpNonChiffre", req.url.host))
            }
            return chain.proceed(req)
        }
    }

    const val MAX_BODY = 8L * 1024 * 1024

    /** Sites that only answer browsers (HTML pages behind a CDN) get a browser identity. */
    const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    /** A path for the log: long keys in it (UNIT3D's « /rss/12.<key> », passkeys) are masked. */
    internal fun maskPath(path: String): String = PATH_KEY.replace(path, "***")
    private val PATH_KEY = Regex("[A-Za-z0-9]{24,}")

    /** A GET; LD-33: with a feed's own [headers] (cookies, identifiers), never logged. */
    suspend fun get(client: OkHttpClient, url: String, userAgent: String = "PartageP2P", headers: Map<String, String> = emptyMap()): String =
        execute(if (headers.isEmpty()) client else FeedAuth.sameHostOnly(client, url, headers.keys), Request.Builder().url(url).header("User-Agent", userAgent)
            .header("Accept-Language", "fr,en;q=0.8").apply { headers.forEach { (k, v) -> header(k, v) } }.build())

    /** A JSON request with the site's [headers] (API keys), for trackers with an API. */
    suspend fun postJsonWith(client: OkHttpClient, url: String, json: String, headers: Map<String, String>): String =
        execute(FeedAuth.sameHostOnly(client, url, headers.keys), Request.Builder().url(url).header("User-Agent", "PartageP2P").apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(json.toRequestBody("application/json".toMediaType())).build())

    /** A request with a raw [body] of [contentType] (IGDB's query language, logins…) and the site's [headers]. */
    suspend fun postText(client: OkHttpClient, url: String, body: String, contentType: String, headers: Map<String, String>): String =
        execute(FeedAuth.sameHostOnly(client, url, headers.keys), Request.Builder().url(url).header("User-Agent", "PartageP2P").apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toRequestBody(contentType.toMediaType())).build())

    /**
     * Downloads a big file (data dumps) straight to [target], through a temporary file so a cut
     * download never replaces a good copy. Returns the bytes written.
     */
    suspend fun download(client: OkHttpClient, url: String, target: java.io.File, headers: Map<String, String> = emptyMap(), maxBytes: Long = 2L shl 30): Long =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(url).header("User-Agent", "PartageP2P")
            headers.forEach { (k, v) -> b.header(k, v) }
            // A data dump takes minutes: no limit on the whole call, only on each read; cancelled with the caller.
            val big = client.newBuilder().callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS).readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
            val call = big.newCall(b.build())
            val tmp = java.io.File(target.path + ".part")
            coroutineScope {
                // reading blocks its thread: something else has to cut the connection when the caller gives up
                val stop = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
                try {
                    call.execute().use { r -> BigDownload.save(r, tmp, target, maxBytes) }
                } catch (e: IOException) {
                    ensureActive() // cut by the caller giving up: a cancellation, not a failure of the network
                    throw e
                } finally {
                    stop.cancel()
                    tmp.delete()
                }
            }
        }

    suspend fun postJson(client: OkHttpClient, url: String, json: String): String =
        execute(client, Request.Builder().url(url).header("User-Agent", "PartageP2P")
            .post(json.toRequestBody("application/json".toMediaType())).build())

    /**
     * Any request: GET with [query] arguments or POST with them as a form, extra [headers], and a
     * page read in [charset] (sites in windows-1251 and others). Returns the body and the final address.
     */
    suspend fun fetch(
        client: OkHttpClient,
        url: String,
        method: String = "GET",
        form: List<Pair<String, String>> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        charset: java.nio.charset.Charset = Charsets.UTF_8,
        userAgent: String = BROWSER_UA,
    ): Pair<String, String> {
        val b = Request.Builder().header("User-Agent", userAgent).header("Accept-Language", "fr,en;q=0.8")
        headers.forEach { (k, v) -> b.header(k, v) }
        if (method.equals("POST", true)) {
            val body = okhttp3.FormBody.Builder(charset).apply { form.forEach { (k, v) -> add(k, v) } }.build()
            b.url(url).post(body)
        } else b.url(url)
        var finalUrl = url
        val text = execute(FeedAuth.sameHostOnly(client, url, headers.keys), b.build(), charset) { finalUrl = it }
        return text to finalUrl
    }

    private suspend fun execute(
        client: OkHttpClient,
        request: Request,
        charset: java.nio.charset.Charset = Charsets.UTF_8,
        onFinalUrl: (String) -> Unit = {},
    ): String {
        val t0 = System.currentTimeMillis()
        val response = try {
            send(client, request, t0)
        } catch (e: javax.net.ssl.SSLException) {
            // A blocking operator may lead the name to its own server: once, the address from encrypted DNS.
            // The certificate is checked just as strictly the second time. Only when the secure connection
            // could not even be set up (nothing was sent yet), and only for a read (GET), never a form or login.
            // LD-41: never for an I2P name, which no DNS server may be asked
            val dnsOf = (client.dns as? FallbackDns)?.takeUnless { I2pSites.isI2p(request.url.host) }
            val beforeSending = e is javax.net.ssl.SSLHandshakeException || e is javax.net.ssl.SSLPeerUnverifiedException
            if (dnsOf != null && beforeSending && request.method == "GET" && kotlinx.coroutines.withContext(Dispatchers.IO) { dnsOf.distrust(request.url.host) })
                try { send(client, request, t0) } catch (e2: javax.net.ssl.SSLException) { throw tlsError(request.url.host, e2) }
            else throw tlsError(request.url.host, e)
        }
        return readBody(request, response, t0, charset, onFinalUrl)
    }

    /** What a failed secure connection means, in words; the connection stays refused. */
    fun tlsError(host: String, e: javax.net.ssl.SSLException): IOException {
        val m = (e.message.orEmpty() + " " + e.cause?.message.orEmpty())
        val why = when {
            e is javax.net.ssl.SSLPeerUnverifiedException || m.contains("not verified", true) ->
                Texts.get("search.http.sonCertificatFait")
            m.contains("UNSUPPORTED_PROTOCOL") || m.contains("protocol_version", true) || m.contains("PROTOCOL_VERSION") ->
                Texts.get("search.http.accepteAncienChiffrement")
            m.contains("certification path", true) || m.contains("CERTIFICATE_VERIFY_FAILED") || m.contains("Trust anchor", true) ->
                Texts.get("search.http.sonCertificatReconnu")
            m.contains("expired", true) -> Texts.get("search.http.sonCertificatExpire")
            else -> Texts.get("search.http.connexionChiffreeEchoue")
        }
        return IOException(Texts.get("search.http.connexionSecuriseeImpossible", host, why), e)
    }

    private suspend fun send(client: OkHttpClient, request: Request, t0: Long = System.currentTimeMillis()): Response {
        val call = I2pSites.newCall(client, request)
        return suspendCancellableCoroutine<Response> { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    fr.lillite.partage.core.Journal.event(fr.lillite.partage.core.Journal.Level.INFO, "HTTP", "Échec ${request.method} ${request.url.host} : ${e.javaClass.simpleName} ${e.message ?: ""}",
                        "hote" to request.url.host, "ms" to System.currentTimeMillis() - t0)
                    cont.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
            })
        }
    }

    private suspend fun readBody(
        request: Request,
        response: Response,
        t0: Long,
        charset: java.nio.charset.Charset,
        onFinalUrl: (String) -> Unit,
    ): String {
        // Reading the body is network I/O: never on the caller's thread (it may be the main thread).
        return withContext(Dispatchers.IO) { response.use { r ->
            fr.lillite.partage.core.Journal.debug("HTTP") { "${request.method} ${request.url.scheme}://${request.url.host}${maskPath(request.url.encodedPath)} → ${r.code} en ${System.currentTimeMillis() - t0} ms" }
            if (!r.isSuccessful) fr.lillite.partage.core.Journal.event(fr.lillite.partage.core.Journal.Level.INFO, "HTTP", "${request.method} ${request.url.host} → HTTP ${r.code}",
                "hote" to request.url.host, "code" to r.code, "ms" to System.currentTimeMillis() - t0)
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}" + if (r.code == 403 || r.code == 503) Texts.get("search.http.siteProtegeContre") else "")
            val body = r.body.source()
            body.request(MAX_BODY + 1)
            if (body.buffer.size > MAX_BODY) throw IOException(Texts.get("search.http.reponseTropVolumineuse"))
            onFinalUrl(r.request.url.toString())
            body.buffer.readString(charset)
        } }
    }
}
