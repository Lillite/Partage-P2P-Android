package fr.lillite.partage.search.cardigann

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * RS-159, RS-162, RS-164: what the weekly probe of the project's robot (sites-publics.yml, branch
 * « donnees-sites ») says of each public site: alive, advised (fast, reliable, not adult, no sign
 * of a fake copy), needing a browser (an anti-robot check, never got round: RS-166), and the signs
 * of a fake copy. The app reads it with its weekly list of sites; a site the probe never saw keeps
 * the app's own choice.
 */
object SiteProbes {
    @Serializable
    data class Probe(
        val alive: Boolean = false,
        val advised: Boolean = false,
        val browser: Boolean = false,
        /** RS-164: « redirection », « programme », « sans-liens ». */
        val copy: List<String> = emptyList(),
    )

    /** Where the app reads the probe: the branch on GitHub, then the same file through a mirror. */
    val URLS = listOf(
        "https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/donnees-sites/sites-publics.json",
        "https://cdn.jsdelivr.net/gh/Lillite/Partage-P2P-Android@donnees-sites/sites-publics.json",
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** The probes of the file [text], by site; empty when it is not a probe file of a version known here. */
    fun parse(text: String): Map<String, Probe> = runCatching {
        val root = json.parseToJsonElement(text) as JsonObject
        if (root["version"]?.jsonPrimitive?.content != "1") return emptyMap()
        val sites = root["sites"] as? JsonObject ?: return emptyMap()
        sites.mapNotNull { (id, v) ->
            val o = v as? JsonObject ?: return@mapNotNull null
            fun b(k: String) = o[k]?.jsonPrimitive?.booleanOrNull == true
            val copy = (o["copie"] as? JsonArray)?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }.orEmpty()
            id to Probe(b("vivant"), b("conseille"), b("navigateur"), copy)
        }.toMap().takeIf(::plausible).orEmpty()
    }.getOrDefault(emptyMap())

    /** The share of sites with a sign of a copy above which the whole file is not believed. */
    const val MOST_SIGNS = 0.4

    /** The sign that also counts for a site of the app's own list: a program to install is never a false alarm. */
    const val PROGRAM = "programme"

    /**
     * A file where most sites look like copies was not read from the real sites (a proxy, a captive
     * portal, a network fault of the robot's machine): it is not believed, and every site keeps the
     * app's own choice.
     */
    private fun plausible(probes: Map<String, Probe>): Boolean {
        val reached = probes.values.count { it.alive || it.copy.isNotEmpty() }
        return reached == 0 || probes.values.count { it.copy.isNotEmpty() } <= reached * MOST_SIGNS
    }

    /** Names that say a site is for adults, glued to other words too (« PornoLab », « XXXClub »). */
    private val ADULT = Regex("""(porn|xxx|hentai|sukebei|18\+|\bsex|\badult|\bjav\b)""", RegexOption.IGNORE_CASE)

    /** The site's own words say it is for adults. */
    fun adult(site: CardigannCatalog.Site): Boolean = ADULT.containsMatchIn(site.name) || ADULT.containsMatchIn(site.description)

    /**
     * RS-164: the signs of a copy that count for [id]. For a site of the app's own list [base], only a
     * program to install: a home page without links (a search box, a page filled by script, a page
     * refused to the robot's machines) or a move to a new address is usual there, and the site stays
     * on and unmarked.
     */
    fun signs(id: String, base: Set<String>, probes: Map<String, Probe>): List<String> {
        val all = probes[id]?.copy.orEmpty()
        return if (id in base) all.filter { it == PROGRAM } else all
    }

    /**
     * RS-157: the sites « Tout allumer » turns on among [ids]: never one that needs an account, one
     * the app keeps off on purpose ([off]: built-in source already searched, adult, cracked software,
     * I2P, HTTP only), one that looks like a copy, or one for adults.
     */
    fun safeToTurnOn(
        ids: Collection<String>,
        sites: List<CardigannCatalog.Site>,
        off: Set<String>,
        base: Set<String>,
        probes: Map<String, Probe>,
    ): List<String> {
        val byId = sites.associateBy { it.id }
        return ids.filter { id ->
            val s = byId[id]
            s != null && !s.needsAccount && id !in off && !adult(s) && signs(id, base, probes).isEmpty()
        }
    }

    /**
     * RS-159: the sites searched by default. The app's own list [base], plus every public site the
     * probe advises (alive, fast, reliable, not adult) that the app does not keep off on purpose
     * ([off]); minus the sites that show a sign of a fake copy ([signs]; RS-164: turned off, never
     * taken out of the list). A site of the app's own list that the probe could not reach stays:
     * many sites turn away the robot's machines and not the phones. A site that needs an account is
     * never turned on this way, and a blocked clone never.
     */
    fun defaultOn(
        base: Set<String>,
        blocked: Set<String>,
        off: Set<String>,
        sites: List<CardigannCatalog.Site>,
        probes: Map<String, Probe>,
    ): Set<String> {
        if (probes.isEmpty()) return base
        val public = sites.filterNot { it.needsAccount || adult(it) }.map { it.id }.toSet()
        val advised = probes.filter { (id, p) -> p.advised && id in public && id !in off }.keys
        return (base + advised).filterNot { it in blocked || signs(it, base, probes).isNotEmpty() }.toSet()
    }
}
