package fr.lillite.partage

import kotlinx.serialization.Serializable

/** How the web pages opened inside the app look (Réglages › Apparence et affichage › Pages web). */
@Serializable
data class WebPageSettings(
    /** AF-31: dark web pages: "app" (dark when the app is), "always" or "never". */
    val dark: String = "app",
    /** AF-32: two-finger zoom also on the sites that forbid it. */
    val forceZoom: Boolean = true,
    /** AF-33: text size of the web pages in percent, on top of the phone's (50 to 200). */
    val textPercent: Int = 100,
    /** AF-34: sites kept in their own light colours, whatever [dark] says. */
    val lightSites: Set<String> = emptySet(),
    /** AF-34: sites whose zoom is never forced. */
    val ownZoomSites: Set<String> = emptySet(),
)

/** Pure rules of the web pages' look, without Android: tested on the JVM. */
object WebPages {
    val DARK = listOf("app", "always", "never")
    val TEXT_RANGE = 50..200

    /** What one page gets. */
    data class Look(val dark: Boolean, val forceZoom: Boolean, val textPercent: Int)

    fun normalized(s: WebPageSettings) = s.copy(
        dark = if (s.dark in DARK) s.dark else "app",
        textPercent = (Math.round(s.textPercent / Display.STEP.toFloat()) * Display.STEP).coerceIn(TEXT_RANGE),
    )

    /** The site of an address, as kept in the exceptions: no « www. », lower case; null when there is none. */
    fun siteOf(url: String?): String? =
        ADDRESS.find(url.orEmpty().trim())?.groupValues?.get(1)?.substringAfterLast('@')
            // the port goes, an IPv6 address keeps its brackets
            ?.replace(Regex(""":\d*$"""), "")?.lowercase()?.removeSuffix(".")?.removePrefix("www.")?.takeIf { it.isNotEmpty() }

    /** By hand: java.net.URI refuses addresses that browsers open (« a_b.exemple.org », « /a|b »). */
    private val ADDRESS = Regex("""^https?://([^/?#\\]*)""", RegexOption.IGNORE_CASE)

    /** [site] is one of [sites], or a part of one of them (« login.exemple.org » for « exemple.org »). */
    fun isIn(site: String?, sites: Set<String>): Boolean = site != null && sites.any { covers(it, site) }

    private fun covers(kept: String, site: String) = site == kept || site.endsWith(".$kept")

    /** [site] added to [sites], or everything that covers it taken out. */
    fun with(sites: Set<String>, site: String, excepted: Boolean): Set<String> =
        if (excepted) { if (isIn(site, sites)) sites else sites + site } else sites.filterNot { covers(it, site) }.toSet()

    /** For the diagnostic: how many sites have an exception, never which ones. */
    fun withoutSites(s: WebPageSettings): WebPageSettings {
        fun counted(sites: Set<String>) = if (sites.isEmpty()) sites else setOf("${sites.size} site(s)")
        return s.copy(lightSites = counted(s.lightSites), ownZoomSites = counted(s.ownZoomSites))
    }

    /** The look asked for [site], the app itself being dark or not. */
    fun look(s: WebPageSettings, site: String?, appDark: Boolean): Look {
        val dark = s.dark == "always" || (s.dark != "never" && appDark)
        return Look(dark && !isIn(site, s.lightSites), s.forceZoom && !isIn(site, s.ownZoomSites), s.textPercent)
    }

    /**
     * AF-35: a request that only an anti-robot check makes. The page that makes it is left alone: no
     * script is added to it, the forced zoom waits for the next page.
     */
    fun isRobotCheck(url: String): Boolean {
        val u = url.substringBefore('#').substringBefore('?').lowercase()
        val host = siteOf(u) ?: return false
        val path = u.substringAfter("://").substringAfter('/', "")
        if (isIn(host, CHECK_HOSTS)) return true
        // Cloudflare's silent measure, added to ordinary pages too: not a check to pass
        if (path.startsWith("cdn-cgi/challenge-platform/")) return "/jsd/" !in path
        return CHECK_WORDS.any { it in path }
    }

    private val CHECK_HOSTS = setOf(
        "challenges.cloudflare.com", "hcaptcha.com", "recaptcha.net", "captcha-delivery.com", "arkoselabs.com", "funcaptcha.com",
        "geetest.com", "friendlycaptcha.com", "friendlycaptcha.eu", "captcha.awswaf.com", "token.awswaf.com", "ddos-guard.net",
    )
    private val CHECK_WORDS = listOf("captcha", "turnstile", ".well-known/ddos-guard", ".within.website/x/cmd/anubis")
}
