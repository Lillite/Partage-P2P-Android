package fr.lillite.partage.search

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * LD-34 (BU-118): a feed whose items link to a web page instead of the .torrent: [pattern] (a
 * regular expression on the page address) and [replacement] (with « $1 », « $2 »… for its groups)
 * give the .torrent address. Example: « /torrent/(\d+)/.* » → « /download/$1.torrent ».
 */
@Serializable
data class LinkRewrite(val pattern: String, val replacement: String) {
    /** The rewritten address, or null when the pattern does not match (or does not compile). */
    fun apply(link: String): String? {
        val re = compiled ?: return null
        if (!re.containsMatchIn(link)) return null
        val out = runCatching { re.replace(link, replacement) }.getOrNull()?.takeIf { it != link } ?: return null
        // only an address the app can open: a web address or a magnet
        return out.takeIf { o -> listOf("https://", "http://", "magnet:").any { o.startsWith(it, ignoreCase = true) } }
    }

    /** Compiled once per rule, not per item. */
    @Transient private val compiled: Regex? = runCatching { Regex(pattern) }.getOrNull()

    val valid: Boolean get() = pattern.isNotBlank() && compiled != null

    companion object {
        /**
         * An item without a magnet nor a .torrent gets one from its page and the first rule that
         * matches; an item that has one keeps it.
         */
        fun applyTo(item: RssItem, rules: List<LinkRewrite>): RssItem {
            if (rules.isEmpty() || item.magnet != null || item.torrentUrl != null) return item
            val page = item.page ?: return item
            val url = rules.firstNotNullOfOrNull { it.apply(page) } ?: return item
            return if (url.startsWith("magnet:", ignoreCase = true)) item.copy(magnet = url) else item.copy(torrentUrl = url)
        }

        /** What [rules] make of the first [items], for the preview of the rule screen. */
        fun preview(items: List<RssItem>, rules: List<LinkRewrite>, max: Int = 5): List<Pair<String, String?>> =
            items.mapNotNull { it.page }.take(max).map { p -> p to rules.firstNotNullOfOrNull { it.apply(p) } }
    }
}

/**
 * LD-33 (BU-117): cookies, headers and identifiers sent with a feed. Their values are sealed like
 * private feed addresses (« scelle:… » references, Android Keystore on the phone), never written
 * in clear in rss.json, never in the log.
 */
object FeedAuth {
    /** Header names that carry a secret: their value is never shown, only « •••• ». */
    private val SECRET = setOf("cookie", "authorization", "x-api-key", "api-key", "apikey")

    /** A header name and value a server accepts (no line break: no header injection). */
    fun valid(name: String, value: String): Boolean =
        name.isNotBlank() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' } &&
            value.all { it == '\t' || it in ' '..'~' }

    fun isSecret(name: String): Boolean = name.lowercase() in SECRET || "token" in name.lowercase() || "key" in name.lowercase()

    /** LD-33: a redirect to another host never carries the feed's cookies and headers. */
    fun sameHostOnly(client: OkHttpClient, url: String, names: Set<String>): OkHttpClient {
        if (names.isEmpty()) return client
        val host = url.toHttpUrlOrNull()?.host ?: return client
        return client.newBuilder().addNetworkInterceptor { chain ->
            val req = chain.request()
            chain.proceed(if (bare(req.url.host) == bare(host)) req else req.newBuilder().apply { names.forEach { removeHeader(it) } }.build())
        }.build()
    }

    private fun bare(host: String): String = host.lowercase().removePrefix("www.")

    /** Cookies typed as « a=1; b=2 » or one per line, as one Cookie header value. */
    fun cookieHeader(text: String): String = text.split(';', '\n').map { it.trim() }.filter { '=' in it }.joinToString("; ")

    /** What the screen shows of a header. */
    fun shown(name: String, value: String): String = if (isSecret(name)) "••••" else value

    /** How to get the cookie of a site, step by step (rule of the project for every key screen). */
    val COOKIE_GUIDE = """
        1. Ouvrez le site dans un navigateur sur ordinateur et connectez-vous.
        2. Ouvrez les outils de développement (touche F12), onglet « Réseau » (Network).
        3. Rechargez la page, touchez la première requête, puis « En-têtes de requête ».
        4. Copiez la valeur de la ligne « Cookie » et collez-la ici.
        Le cookie est gardé chiffré sur le téléphone et n'est jamais écrit dans le journal.
    """.trimIndent()
}
