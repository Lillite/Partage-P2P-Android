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
    val QUARANTINED = setOf(ServerOrigin.SERVER, ServerOrigin.CLIENT, ServerOrigin.LINK, ServerOrigin.SECONDARY, ServerOrigin.RISKY)

    /** UDP status answers, at least a minute apart, before a learnt server is used. */
    const val ANSWERS_NEEDED = 2

    /** A server that claims this many users and no file at all is not a real index. */
    internal const val EMPTY_INDEX_USERS = 1_000L

    fun isMainList(url: String): Boolean =
        runCatching { URI(url.trim()).host?.lowercase()?.trimEnd('.') }.getOrNull() in MAIN_LIST_HOSTS

    /**
     * Servers never used on their own (SV-6: they are kept in the list and shown as less safe; the
     * user may still connect to one or force it), each with the reason shown to the user.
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

    /** Why [e] is never used on its own (shown as less safe, SV-2); null when it may be. */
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
        return checks(e, all)
    }

    /** The quarantine checks, whatever the user chose (so that the level stays shown, SV-2). */
    private fun checks(e: ServerEntry, all: List<ServerEntry>): String? = excluded(e) ?: when {
        e.origin == ServerOrigin.RISKY -> RiskyServers.of(e)?.reason ?: OLD_CATALOGUE
        e.origin !in QUARANTINED -> null
        e.answers < ANSWERS_NEEDED -> checkingReason(e)
        else -> failedCheck(e, all)
    }

    internal fun checkingReason(e: ServerEntry) = "en vérification : ${e.answers}/$ANSWERS_NEEDED réponse(s) UDP"

    /** A check that a learnt server failed although it answered: empty index or borrowed name. */
    internal fun failedCheck(e: ServerEntry, all: List<ServerEntry>): String? {
        if (e.users >= EMPTY_INDEX_USERS && e.files == 0L) return "annonce ${e.users} utilisateurs et aucun fichier : pas un vrai index"
        val n = norm(e.name)
        if (n.isNotEmpty() && e.name != e.host && !GENERIC_NAME.matches(e.name.trim())) {
            all.firstOrNull { o -> o.host != e.host && norm(o.name) == n && (o.origin !in QUARANTINED || o.forced || o.static) }
                ?.let { return "porte le nom de ${it.name} (${it.id}) sans en avoir l'adresse" }
        }
        return null
    }

    /** Reason shown for a server whose address eMule Security's IP filter blocks (SV-9). */
    const val IP_FILTER_REASON = "adresse bloquée par le filtre IP (il contient la liste des faux serveurs connus d'eMule Security)"

    /**
     * SV-1 to SV-4: the level shown for [e], its reason and the cautious signals. [all] is the
     * whole list, [ipFiltered] whether the IP filter blocks its address. The level says what the
     * server is, not whether it is used: a server the user added, made static or forced keeps its
     * level (and stays used, SV-5).
     */
    fun safety(e: ServerEntry, all: List<ServerEntry>, ipFiltered: Boolean = false): SafetyVerdict =
        ServerVerdicts.safety(e, all, ipFiltered, all.groupBy { it.files })

    /** SV-1 for a whole list: the file-count index is built once (no O(n²) on big lists). */
    fun safetyOfAll(all: List<ServerEntry>, ipFiltered: (ServerEntry) -> Boolean = { false }): Map<String, SafetyVerdict> {
        val byFiles = all.groupBy { it.files }
        return all.associate { it.id to ServerVerdicts.safety(it, all, ipFiltered(it), byFiles) }
    }

    /** Reason of an entry saved from an older catalogue whose address is no longer in it. */
    const val OLD_CATALOGUE = "ancienne entrée du catalogue des serveurs moins sûrs"

    /** SV-4: cautious signals; they never keep a server out (SV-5). */
    fun signals(e: ServerEntry, all: List<ServerEntry>): List<String> = ServerVerdicts.signals(e, all.groupBy { it.files })
}

/** SV-1: what the app knows of a server's trustworthiness. */
enum class ServerSafety(val label: String) {
    SAFE("Sûr"), CHECKING("En vérification"), RISKY("Moins sûr"),
}

/** SV-1: a server's level, its reason (null when safe), its cautious signals and, for the catalogue, the source. */
data class SafetyVerdict(
    val level: ServerSafety,
    val reason: String?,
    val signals: List<String> = emptyList(),
    val source: String? = null,
)

/** SV-1 to SV-4: the level, reason and cautious signals behind [ServerTrust.safety]. */
internal object ServerVerdicts {
    fun safety(e: ServerEntry, all: List<ServerEntry>, ipFiltered: Boolean, byFiles: Map<Long, List<ServerEntry>>): SafetyVerdict {
        val signals = signals(e, byFiles)
        val learnt = e.origin in ServerTrust.QUARANTINED
        val answered = e.answers >= ServerTrust.ANSWERS_NEEDED
        val risky = riskyReason(e, all, ipFiltered, learnt && answered)
        val chosen = e.static || e.forced
        return when {
            risky != null -> SafetyVerdict(ServerSafety.RISKY, risky.first, signals, risky.second)
            learnt && !answered && !chosen -> SafetyVerdict(ServerSafety.CHECKING, ServerTrust.checkingReason(e), signals)
            else -> SafetyVerdict(ServerSafety.SAFE, null, signals)
        }
    }

    /** Reason and source of a less safe server, or null; the first match wins. */
    private fun riskyReason(e: ServerEntry, all: List<ServerEntry>, ipFiltered: Boolean, checked: Boolean): Pair<String, String?>? {
        RiskyServers.of(e)?.let { return it.reason to it.source }
        val reason = ServerTrust.excluded(e)
            ?: ServerTrust.OLD_CATALOGUE.takeIf { e.origin == ServerOrigin.RISKY }
            ?: ServerTrust.IP_FILTER_REASON.takeIf { ipFiltered }
            ?: if (checked) ServerTrust.failedCheck(e, all) else null
        return reason?.let { it to null }
    }

    /** A famous name taken again: it gives no trust (Razorback 4, see the sources report). */
    private val FAMOUS_NAME = Regex("""razorback|e-?mule\W*security|lugdunum""", RegexOption.IGNORE_CASE)

    /** Words that reassure without proving anything. */
    // Word edges by lookarounds: \b is ASCII-only on the JVM and would miss « sécurisé ».
    private val REASSURING = Regex(
        """(?<![\p{L}\p{N}])(security|secure|s[eé]curis[eé]|official|officiel|safe|trusted|legal|l[eé]gal|verified|v[eé]rifi[eé]|fake[\s-]*free|no[\s-]*fakes?)(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )

    /** Below this many files per user, a server with [EMPTY_INDEX_USERS] users or more looks thin. */
    private const val FEW_FILES_PER_USER = 5L

    /** Two servers with this many files or more and exactly the same count copy one index. */
    private const val MIRROR_MIN_FILES = 10_000L

    fun signals(e: ServerEntry, byFiles: Map<Long, List<ServerEntry>>): List<String> = buildList {
        if (FAMOUS_NAME.containsMatchIn(e.name)) add("reprend un nom célèbre : un nom ne prouve rien")
        if (REASSURING.containsMatchIn(e.name)) add("nom rassurant (« sûr », « officiel »…) : un nom n'est pas une garantie")
        if (e.lastSeen > 0 && !e.supportsObfuscation) add("ne gère pas l'obfuscation (aucun faux serveur connu ne la gérait)")
        if (e.lastSeen > 0 && e.version.isEmpty()) add("version du logiciel inconnue")
        if (e.users >= ServerTrust.EMPTY_INDEX_USERS && e.files > 0 && e.files < e.users * FEW_FILES_PER_USER) {
            add("beaucoup d'utilisateurs pour peu de fichiers (${e.files / maxOf(1, e.users)} par utilisateur)")
        }
        if (e.files >= MIRROR_MIN_FILES) {
            byFiles[e.files]?.firstOrNull { o -> o.host != e.host }
                ?.let { add("exactement autant de fichiers que ${it.name} (${it.id}) : copie ou miroir d'un autre index") }
        }
    }
}
