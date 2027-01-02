package fr.lillite.partage.search

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

/**
 * Tells a site's sign-in page from a real answer. The address alone is not enough: many sites with a
 * key check it at the very address of the search, and others serve every page from « index.php ».
 */
object SignInPages {
    /** Parameters that only say where to go back to after the sign-in. */
    private val RETURN = setOf("returnto", "return", "redirect", "back", "next")

    /** The request [asked] was sent on ([answered]) to the sign-in page ([loginPath], when it is fixed) or to another page that asks for a password. */
    fun sentThere(asked: String, answered: String, loginPath: String?, body: String): Boolean {
        val from = asked.toHttpUrlOrNull()
        val to = answered.toHttpUrlOrNull()
        if (from == null || to == null || from == to) return false
        val arrived = samePath(answered, loginPath) && (!samePath(asked, loginPath) || marked(from, to, loginPath.orEmpty()))
        return arrived || isForm(body)
    }

    /** One address serves every page: [to] has what the sign-in page adds to it, and [from] had not. */
    private fun marked(from: HttpUrl, to: HttpUrl, loginPath: String): Boolean {
        val login = "http://x/${loginPath.trimStart('/')}".toHttpUrlOrNull() ?: return false
        val marks = pairs(login).filter { (k, v) -> v.isNotEmpty() && k.lowercase() !in RETURN }
        return marks.isNotEmpty() && pairs(to).containsAll(marks) && !pairs(from).containsAll(marks)
    }

    /** Whether [url] is at the path of the sign-in, whatever its parameters. */
    fun samePath(url: String, loginPath: String?): Boolean {
        val path = loginPath?.substringBefore('?')?.trim('/').orEmpty()
        return path.isNotEmpty() && url.substringBefore('?').substringBefore('#').trimEnd('/').endsWith("/$path")
    }

    /** A page that asks for a password, to someone who is not signed in yet. */
    fun isForm(body: String): Boolean {
        if (!body.contains("password", ignoreCase = true)) return false
        val page = Jsoup.parse(body)
        return page.selectFirst("input[type=password]") != null && page.select("a[href]").none { SIGN_OUT.containsMatchIn(it.attr("href")) }
    }

    private val SIGN_OUT = Regex("log-?_?(out|off)|sign-?_?out|disconnect|deconn", RegexOption.IGNORE_CASE)

    private fun pairs(u: HttpUrl): Set<Pair<String, String>> = (0 until u.querySize).mapTo(HashSet()) { u.queryParameterName(it) to u.queryParameterValue(it).orEmpty() }
}
