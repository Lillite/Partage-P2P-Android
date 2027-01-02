package fr.lillite.partage.search

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.security.SealedFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Access to sites that want a person in front of them: Cloudflare's « Just a moment… », a captcha,
 * a login. The user passes the check once in the app's own page (a WebView); the cookies and the
 * browser identity of that page are kept here and sent by every search request to that site, as a
 * browser would. Nothing is solved automatically: when the site asks again, the source says so.
 *
 * Only sites with a pass get cookies: every other request stays cookie-less.
 */
object SiteAccess {
    /** What the in-app page left for one site: its cookies (name=value) and the browser identity they are bound to. */
    @Serializable
    data class Pass(val host: String, val cookies: Map<String, String>, val userAgent: String, val savedAt: Long) {
        /**
         * FX-31: why this access may be refused, for the log: its age (Cloudflare's own lasts 30 minutes
         * unless the site chose otherwise) and whether it holds Cloudflare's cookie. Never a cookie's value.
         */
        internal fun refused(check: String, now: Long = System.currentTimeMillis()): String =
            "$host : $check redemandée, accès enregistré il y a ${((now - savedAt) / 60_000).coerceAtLeast(0)} min, " +
                (if (CLEARANCE in cookies) "avec" else "sans") + " le cookie de Cloudflare"
    }

    private val passes = ConcurrentHashMap<String, Pass>()
    private val _sites = MutableStateFlow<List<Pass>>(emptyList())
    /** Sites with a pass, for the settings screen. */
    val sites: StateFlow<List<Pass>> = _sites.asStateFlow()

    private var seal: (ByteArray) -> ByteArray = { it }
    private var open: (ByteArray) -> ByteArray = { it }

    /**
     * Where passes are kept, sealed by [seal] (the Android Keystore in the app): cookies of a
     * logged-in site are as good as its password.
     */
    fun init(file: File, seal: (ByteArray) -> ByteArray, open: (ByteArray) -> ByteArray) {
        this.seal = seal
        this.open = open
        sealed = SealedFile(file, TAG).also { s -> s.read(::decode)?.forEach { passes[it.host] = it } }
        publish()
    }

    private var sealed: SealedFile? = null

    /** Held from a reading of the file to the write that follows: what was just read is never written over. */
    private val lock = Any()

    /** Whether the accesses a passing Keystore error hid at the start were just read; [now]: before a change, never put off. */
    private fun readAgain(now: Boolean = true): Boolean {
        val missed = if (now) sealed?.retry(::decode) else sealed?.retrySometimes(::decode)
        missed?.forEach { passes.putIfAbsent(it.host, it) }
        return missed != null
    }

    private fun decode(raw: ByteArray): List<Pass> = PublicSources.json.decodeFromString(ListSerializer(Pass.serializer()), String(open(raw), Charsets.UTF_8))

    /** Registrable part used as key: "www.1337x.to" and "1337x.to" share a pass. */
    fun key(host: String): String = host.lowercase().removePrefix("www.")

    /** The pass for [host] or one of its parent domains. */
    fun pass(host: String): Pass? {
        synchronized(lock) { if (readAgain(now = false)) publish() }
        var h = key(host)
        while (true) {
            passes[h]?.let { return it }
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return null
            h = h.substring(dot + 1)
        }
    }

    /** Keeps what the in-app page got: [cookieHeader] as WebView's CookieManager gives it ("a=1; b=2"). */
    fun save(host: String, cookieHeader: String, userAgent: String, now: Long = System.currentTimeMillis()) {
        val cookies = cookieHeader.split(';').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
        }.toMap()
        if (cookies.isEmpty()) return
        synchronized(lock) {
            readAgain()
            passes[key(host)] = Pass(key(host), cookies, userAgent, now)
            persist()
        }
        Journal.i(TAG, "Accès enregistré pour ${key(host)} (${cookies.size} cookies)")
    }

    fun forget(host: String) = synchronized(lock) {
        readAgain()
        passes.remove(key(host))
        persist { passes.remove(key(host)) }
    }

    private fun update(host: String, name: String, value: String) {
        if (pass(host) == null) return
        synchronized(lock) {
            readAgain()
            val p = pass(host) ?: return
            if (p.cookies[name] == value) return
            passes[p.host] = p.copy(cookies = p.cookies + (name to value))
            persist()
        }
    }

    private fun publish() { _sites.value = passes.values.sortedBy { it.host } }

    /** [again]: the change, for what is read again at the last moment. */
    private fun persist(again: () -> Unit = {}) {
        publish()
        val s = sealed ?: return
        runCatching {
            s.replace({ readAgain().also { if (it) again() } }) { seal(PublicSources.json.encodeToString(ListSerializer(Pass.serializer()), passes.values.toList()).toByteArray(Charsets.UTF_8)) }
        }.onFailure { Journal.w(TAG, "Accès aux sites non enregistrés : ${it.message}") }
    }

    /** Cookies only for sites with a pass; a cookie the site renews (cf_clearance…) replaces the old one. */
    val cookieJar = object : CookieJar {
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val p = pass(url.host) ?: return emptyList()
            return p.cookies.map { (n, v) -> Cookie.Builder().name(n).value(v).domain(url.host).path("/").build() }
        }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (pass(url.host) == null) return
            cookies.forEach { update(url.host, it.name, it.value) }
        }
    }

    /** DG-79: on a request made with the open page's own cookies and identity, newer than those of the pass. */
    object AsThePage

    /**
     * Sends the browser identity of the pass (Cloudflare ties its cookie to it), and turns a check
     * page into [NeedsVerification] instead of « HTTP 403 ».
     */
    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val p = pass(req.url.host)
        val out = if (p != null && req.tag(AsThePage::class.java) == null) req.newBuilder().header("User-Agent", p.userAgent).build() else req
        val res = chain.proceed(out)
        val check = challenge(res)
        if (check != null) {
            res.close()
            if (p != null) Journal.i(TAG, p.refused(check))
            throw NeedsVerification(
                // FX-28: an address with a key in it is never opened in the web page
                req.url.toString().takeIf { req.method == "GET" && !RssAutomation.looksPrivate(it) } ?: frontPage(req.url.toString()).orEmpty(),
                if (p == null) Texts.get("search.access.once", check) else Texts.get("search.access.again", check),
            )
        }
        res
    }

    /** What kind of check [res] is, or null for a normal answer. */
    fun challenge(res: Response): String? {
        if (res.header("cf-mitigated")?.equals("challenge", true) == true) return "Vérification Cloudflare"
        if (res.code != 403 && res.code != 503 && res.code != 429) return null
        val server = res.header("Server").orEmpty().lowercase()
        val body = runCatching { res.peekBody(64 * 1024).string() }.getOrDefault("")
        return when {
            "challenge-platform" in body || "cf-chl" in body || "Just a moment" in body -> "Vérification Cloudflare"
            "ddos-guard" in server || "ddos-guard" in body.lowercase() -> "Vérification DDoS-Guard"
            "captcha" in body.lowercase() -> "Captcha"
            else -> null
        }
    }

    private const val TAG = "Accès sites"
    private const val CLEARANCE = "cf_clearance"
}

/** DG-73: what may be opened in a web page for [url]: itself, or its site's front page when it may hold a key. */
fun pageToOpen(url: String): String {
    val u = url.toHttpUrlOrNull() ?: return "about:blank"
    val named = u.username.isNotEmpty() || u.password.isNotEmpty()
    return if (named || RssAutomation.looksPrivate(url)) frontPage(url) ?: "about:blank" else url
}

/** FX-28: the front page of the site of [url], without the rest of the address nor a name and password in it. */
fun frontPage(url: String): String? =
    url.toHttpUrlOrNull()?.newBuilder()?.username("")?.password("")?.encodedPath("/")?.query(null)?.fragment(null)?.build()?.toString()

/** The site of a web address, read as leniently as the web page does; null when it is not one. */
fun siteOf(url: String?): String? = url?.toHttpUrlOrNull()?.host
