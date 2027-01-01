package fr.lillite.partage.search.cardigann

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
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
            id to Probe(b("vivant"), b("conseille"), b("navigateur"), o["copie"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty())
        }.toMap()
    }.getOrDefault(emptyMap())

    /**
     * RS-159: the sites searched by default. The app's own list, plus every public site the probe
     * advises (alive, fast, reliable, not adult); minus the sites it saw as a fake copy (RS-164:
     * turned off, never taken out of the list). A site of the app's own list that the probe could
     * not reach stays: many sites turn away the robot's machines and not the phones, and the ticket
     * of the robot says it. A site that needs an account is never turned on this way, and a blocked
     * clone never.
     */
    fun defaultOn(base: Set<String>, blocked: Set<String>, sites: List<CardigannCatalog.Site>, probes: Map<String, Probe>): Set<String> {
        if (probes.isEmpty()) return base
        val public = sites.filterNot { it.needsAccount }.map { it.id }.toSet()
        val advised = probes.filter { (id, p) -> p.advised && id in public }.keys
        return (base + advised).filterNot { it in blocked || probes[it]?.copy.orEmpty().isNotEmpty() }.toSet()
    }
}
