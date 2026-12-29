package fr.lillite.partage.qbt

import android.os.Bundle
import android.os.ParcelFileDescriptor
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.LocalHosts
import fr.lillite.partage.python.contrat.PythonContract
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.I2pSites
import fr.lillite.partage.search.qbt.QbtNetGuard
import fr.lillite.partage.search.qbt.QbtPlugin
import fr.lillite.partage.search.qbt.QbtSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The requests of one search (or download) of one plugin, made by the app (LD-39): the Python
 * extension has no Internet, so every page a plugin reads comes from here, through the app's own
 * client (VPN kill switch, I2P router for « .i2p », HTTPS only on the Internet, the app's DNS).
 *
 * On top of that: this phone and the local network are refused unless the user allowed it for
 * this plugin (checked on the name and on every address it resolves to, redirections included),
 * the cookies live for this search only, and the body comes back through a pipe, never through the
 * binder (a page can be a few megabytes).
 */
class QbtHttpBridge(private val plugin: QbtPlugin, base: OkHttpClient = Http.client) {
    private val cookies = ConcurrentHashMap<String, List<Cookie>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Extensions qBittorrent"))

    private val jar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            this@QbtHttpBridge.cookies.merge(url.host, cookies) { old, new -> old.filter { o -> new.none { it.name == o.name } } + new }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookies.values.flatten().filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
    }

    private val client: OkHttpClient = base.newBuilder()
        .cookieJar(jar)
        .apply {
            if (!plugin.localNetwork) {
                dns(NoLocal(base.dns))
                // refused before connecting: a service of the local network never sees the plugin
                socketFactory(QbtSockets { appProxies() })
                // the address really reached, on every hop: the last word (see QbtNetGuard)
                addNetworkInterceptor(QbtNetGuard())
            }
        }
        .build()

    /** Requests made, and waiting at the same time: counted here, the plugin's own count cannot be trusted. */
    private val made = AtomicInteger()
    private val running = AtomicInteger()

    /** Bodies still being written, and their pages: closed when the search ends, so that no writer stays blocked. */
    private val open = ConcurrentHashMap.newKeySet<java.io.Closeable>()

    /**
     * Refuses early a name that resolves to this phone or the local network; [QbtNetGuard] checks the
     * address really reached. The I2P router's proxy is let through by its own name only (« localhost »).
     */
    private class NoLocal(private val inner: Dns) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val router = runCatching { I2pSites.proxy?.invoke() }.getOrNull()
            val found = inner.lookup(hostname)
            if (router != null && router.isUnresolved && hostname == router.hostString) return found
            if (found.any { LocalHosts.reachesLocal(it) }) throw UnknownHostException(LOCAL_REFUSED)
            return found
        }
    }

    /** Makes the request in [request] (a [PythonContract.MSG_HTTP]) and gives the answer to send back. */
    fun answer(request: Bundle): Bundle = try {
        answerOnce(request)
    } finally {
        // read or not (refused, too many), the form's pipe is closed: the extension's writer never waits
        closeBody(request)
    }

    private fun answerOnce(request: Bundle): Bundle {
        if (made.incrementAndGet() > PythonContract.MAX_REQUESTS) return failed("trop de requêtes pour une seule recherche (${PythonContract.MAX_REQUESTS})")
        if (running.incrementAndGet() > PythonContract.MAX_PARALLEL_REQUESTS) {
            running.decrementAndGet()
            return failed("trop de requêtes en même temps (${PythonContract.MAX_PARALLEL_REQUESTS})")
        }
        return try {
            runCatching { answerOf(execute(requestOf(request))) }.getOrElse { e -> failed(why(e)) }
        } finally {
            running.decrementAndGet()
        }
    }

    private fun failed(why: String) = Bundle().apply { putString(PythonContract.KEY_ERROR, why) }

    /** The plugin's request as OkHttp's, once its address and method are accepted. */
    private fun requestOf(request: Bundle): Request {
        val asked = request.getString(PythonContract.KEY_URL)?.toHttpUrlOrNull() ?: refuse("adresse illisible")
        // plain HTTP never leaves for the Internet: asked over HTTPS instead (most sites answer both)
        val url = if (asked.scheme == "http" && !LocalHosts.isLocalHost(asked.host) && !LocalHosts.isI2pHost(asked.host)) {
            asked.newBuilder().scheme("https").build()
        } else {
            asked
        }
        if (!plugin.localNetwork && LocalHosts.isLocalHost(url.host)) refuse(LOCAL_REFUSED)
        val method = request.getString(PythonContract.KEY_METHOD)?.uppercase()?.takeIf { it in METHODS } ?: refuse("méthode refusée")
        // the form a plugin sends comes through a pipe, like pages (never through the binder)
        val body = bodyOf(request)
        val builder = Request.Builder().url(url)
        val type = headersInto(builder, request.getStringArray(PythonContract.KEY_HEADERS).orEmpty())?.toMediaTypeOrNull()
        val payload = if (method == "GET" || method == "HEAD") null else (body ?: ByteArray(0)).toRequestBody(type)
        return builder.method(method, payload).build()
    }

    /** Copies the plugin's headers (OkHttp sets some itself); returns its Content-Type. */
    private fun headersInto(builder: Request.Builder, flat: Array<out String?>): String? {
        var type: String? = null
        for (i in 0 until flat.size - 1 step 2) {
            val name = flat[i]?.trim()
            val value = flat[i + 1]
            // OkHttp unzips a page only when it asked for gzip itself: its own Accept-Encoding is kept
            when {
                name == null || value == null -> Unit
                name.equals("Content-Type", true) -> type = value
                name.lowercase() !in DROPPED -> runCatching { builder.addHeader(name, value) }
            }
        }
        return type
    }

    private fun execute(request: Request): Response {
        val response = I2pSites.newCall(client, request).execute()
        if (!plugin.localNetwork && LocalHosts.isLocalHost(response.request.url.host)) {
            response.close()
            refuse(LOCAL_REFUSED)
        }
        // the app does not follow HTTPS → HTTP: say so, never hand the plugin a « 302 » as a page
        if (response.isRedirect) {
            response.close()
            refuse("redirection refusée (de HTTPS vers HTTP, ou vers une adresse illisible)")
        }
        return response
    }

    /** Status, headers and final address in the bundle; the body through a pipe, written while the extension reads. */
    private fun answerOf(response: Response): Bundle {
        val headers = ArrayList<String>()
        response.headers.forEach { (n, v) ->
            headers += n
            headers += v
        }
        val pipe = ParcelFileDescriptor.createPipe()
        val writer = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        open += writer
        open += response
        scope.launch {
            try {
                response.use { r -> runCatching { writer.use { out -> copyAtMost(r.body.byteStream(), out) } } }
            } finally {
                open -= writer
                open -= response
            }
        }
        return Bundle().apply {
            putInt(PythonContract.KEY_STATUS, response.code)
            putString(PythonContract.KEY_REASON, response.message)
            putString(PythonContract.KEY_URL, response.request.url.toString())
            putStringArray(PythonContract.KEY_HEADERS, headers.toTypedArray())
            putParcelable(PythonContract.KEY_PIPE, pipe[0])
        }
    }

    /** The search is over: bodies still being written stop (closing unblocks a writer the extension no longer reads). */
    fun close() {
        scope.cancel()
        open.toList().forEach { runCatching { it.close() } }
        open.clear()
    }

    companion object {
        const val LOCAL_REFUSED = QbtNetGuard.LOCAL_REFUSED
        private val METHODS = setOf("GET", "POST", "HEAD", "PUT")
        private val DROPPED = setOf("host", "content-length", "connection", "accept-encoding", "transfer-encoding", "proxy-authorization")

        /** Our copy of the read end, once the answer is sent: the extension has its own. */
        @Suppress("DEPRECATION")
        fun closeSent(answer: Bundle) {
            val pipe = answer.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_PIPE) ?: return
            runCatching { pipe.close() }
        }

        private fun refuse(why: String): Nothing = throw IOException(why)

        /** The form of a request nobody makes (search over): its pipe closed, so that the extension's writer stops. */
        @Suppress("DEPRECATION")
        fun closeBody(request: Bundle) {
            runCatching {
                request.classLoader = ParcelFileDescriptor::class.java.classLoader
                request.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_BODY_PIPE)?.close()
            }
        }

        @Suppress("DEPRECATION")
        private fun bodyOf(request: Bundle): ByteArray? {
            request.classLoader = ParcelFileDescriptor::class.java.classLoader
            val pipe = request.getParcelable<ParcelFileDescriptor>(PythonContract.KEY_BODY_PIPE) ?: return null
            val out = java.io.ByteArrayOutputStream()
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val buf = ByteArray(16 * 1024)
                var n = input.read(buf)
                while (n >= 0) {
                    out.write(buf, 0, n)
                    if (out.size() > PythonContract.MAX_POST) refuse("données envoyées trop grosses")
                    n = input.read(buf)
                }
            }
            return out.toByteArray()
        }

        /** The proxies the app connects through: the I2P router, and a proxy set on the phone. */
        private fun appProxies(): List<java.net.InetSocketAddress> {
            val router = runCatching { I2pSites.proxy?.invoke() }.getOrNull()
            val system = runCatching { java.net.ProxySelector.getDefault()?.select(java.net.URI("https://example.com/")) }.getOrNull().orEmpty()
                .mapNotNull { it.address() as? java.net.InetSocketAddress }
            return listOfNotNull(router) + system
        }

        /** A page bigger than the extension's limit stops just past it (the extension then says « too big »). */
        private fun copyAtMost(input: java.io.InputStream, out: java.io.OutputStream) {
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (total <= PythonContract.MAX_BODY) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
        }

        /** An error in the words of the app (the plugin gets it as urllib's URLError). */
        fun why(e: Throwable): String = when (e) {
            is UnknownHostException -> if (e.message == LOCAL_REFUSED) LOCAL_REFUSED else "site introuvable (${e.message})"

            // OkHttp wraps what the network interceptor throws
            else -> generateSequence(e) { it.cause }.firstOrNull { it.message == LOCAL_REFUSED }?.let { LOCAL_REFUSED } ?: (e.message ?: e.javaClass.simpleName)
        }
    }
}
