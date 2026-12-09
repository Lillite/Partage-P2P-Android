package fr.lillite.partage.ed2k

import java.net.URI

/**
 * Which servers the app trusts, from the eMule sources report (9 Dec. 2026,
 * https://claude.ai/artifact/UVyrLNPo3h4kPx3u5r1jMa, section « Serveurs à écarter »).
 *
 * No public list of fake servers is kept up to date any more; eMule Security's IP filter is the
 * only maintained protection. So instead of refusing every server learnt from another server or
 * a web page (aMule's advice, which loses new real servers and so search results), such a server
 * waits in quarantine until it has shown it is a real one: it answered the UDP status request
 * twice, it indexes files, its name is not borrowed from another server. A server from one of the
 * main lists, the app's own list or added by the user is trusted at once.
 */
object ServerTrust {
    /** Lists checked by their maintainers (hand-checked or probed every few hours). */
    private val MAIN_LIST_HOSTS = setOf(
        "upd.emule-security.org", "shortypower.org", "aed2k.shortypower.org",
        "telemacore.github.io", "gruk.org", "www.gruk.org",
    )

    /** Origins that wait in quarantine until the checks pass. */
    val QUARANTINED = setOf(ServerOrigin.SERVER, ServerOrigin.CLIENT, ServerOrigin.LINK, ServerOrigin.SECONDARY)

    /** UDP status answers, at least a minute apart, before a learnt server is used. */
    const val ANSWERS_NEEDED = 2

    /** A server that claims this many users and no file at all is not a real index. */
    private const val EMPTY_INDEX_USERS = 1_000L

    fun isMainList(url: String): Boolean =
        runCatching { URI(url.trim()).host?.lowercase()?.trimEnd('.') }.getOrNull() in MAIN_LIST_HOSTS

    /**
     * Servers never added from a list, a server or a link (the user may still add one by hand),
     * each with the reason shown to the user.
     */
    private val EXCLUDED_NAMES = listOf(
        Regex("""^\W*razorback\s*[23](\b|[.\s])""", RegexOption.IGNORE_CASE) to
            "nom des serveurs Razorback 2 saisis en février 2006 : tout serveur qui le porte depuis est un clone d'usurpation",
    )

    /** Addresses: the original Razorback servers, a usurper, and dead addresses that blogs keep copying. */
    private val EXCLUDED_HOSTS: Map<String, String> = buildMap {
        put("195.245.244.243", "Razorback 2 d'origine, saisi le 21 février 2006")
        put("195.245.244.244", "Razorback 2.1 d'origine, saisi le 21 février 2006")
        put("77.120.115.66", "même adresse publiée sous deux noms (« eMule Security No4 » et « UsenetNL.biz ») : usurpation du nom eMule Security")
        val dead = "adresse morte (absente des quatre sondes publiques du 9 déc. 2026) encore recopiée par des blogs"
        listOf(
            "91.200.42.46", "91.200.42.47", "91.200.42.119", "45.82.80.155", "95.211.73.65", "213.155.20.16",
            "145.239.2.134", "92.38.184.138", "95.217.134.86", "92.38.163.210", "45.67.231.239",
            "212.83.184.152", "62.210.28.77", "88.190.202.44", "176.103.48.36", "193.169.87.52",
            "5.188.6.125", "45.142.215.35", "185.105.3.69", "37.15.60.69",
        ).forEach { put(it, dead) }
        val dead2010 = "familles « Master Server », « Sharing Kingdom » et « StormShare » (port 4500), mortes depuis 2010"
        for (prefix in listOf("83.233.30.", "83.233.165.", "195.242.152.", "195.242.153.", "194.126.175.", "83.140.191.")) put(prefix, dead2010)
    }

    /** Why [e] is never taken from a list, a server or a link; null when it may be. */
    fun excluded(e: ServerEntry): String? {
        EXCLUDED_NAMES.firstOrNull { (re, _) -> re.containsMatchIn(e.name) }?.let { return it.second }
        EXCLUDED_HOSTS[e.host]?.let { return it }
        // Whole /24 families end with a dot; only their port-4500 servers are concerned.
        if (e.port == 4500) EXCLUDED_HOSTS.entries.firstOrNull { (k, _) -> k.endsWith('.') && e.host.startsWith(k) }?.let { return it.value }
        return null
    }

    private val GENERIC_NAME = Regex("""^(e[dD]2[kK]|e[dD]onkey|eserver)( server)?$""", RegexOption.IGNORE_CASE)

    private fun norm(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Why [e] is not used yet, or null when it is. [all] is the whole list (to find a borrowed
     * name). The user's own servers, static ones and those the user forced are always used.
     */
    fun quarantine(e: ServerEntry, all: List<ServerEntry>): String? {
        if (e.origin == ServerOrigin.USER || e.static || e.forced) return null
        excluded(e)?.let { return it }
        if (e.origin !in QUARANTINED) return null
        if (e.answers < ANSWERS_NEEDED) return "en vérification : ${e.answers}/$ANSWERS_NEEDED réponse(s) UDP"
        if (e.users >= EMPTY_INDEX_USERS && e.files == 0L) return "annonce ${e.users} utilisateurs et aucun fichier : pas un vrai index"
        val n = norm(e.name)
        if (n.isNotEmpty() && e.name != e.host && !GENERIC_NAME.matches(e.name.trim())) {
            all.firstOrNull { o -> o.host != e.host && norm(o.name) == n && (o.origin !in QUARANTINED || o.forced || o.static) }
                ?.let { return "porte le nom de ${it.name} (${it.id}) sans en avoir l'adresse" }
        }
        return null
    }
}
