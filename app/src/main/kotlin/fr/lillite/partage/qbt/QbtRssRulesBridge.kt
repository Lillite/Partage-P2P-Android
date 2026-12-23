package fr.lillite.partage.qbt

import fr.lillite.partage.bittorrent.qbtapi.QbtRssRules
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.search.RssAutomation
import fr.lillite.partage.search.RssRule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The automatic download rules of rss/ (rules, setRule, renameRule, removeRule, matchingArticles,
 * cloneRule, exportRules, importRules) on the app's own rules (LE-23). A field a client leaves
 * out keeps its value, as in qBittorrent; the fields the app has no use for are answered with
 * qBittorrent's defaults.
 */
class QbtRssRulesBridge(
    private val rss: RssAutomation,
    /** Checks a rule's save folder as every other folder of the API ([fr.lillite.partage.bittorrent.qbtapi.QbtPaths]). */
    private val checkFolder: (String) -> String = { it },
) : QbtRssRules {
    override fun rules(): JsonObject = JsonObject(rss.rules.associate { it.name to ruleJson(it) })

    private fun ruleJson(r: RssRule): JsonObject = buildJsonObject {
        put("enabled", r.enabled)
        put("mustContain", r.mustContain)
        put("mustNotContain", r.mustNotContain)
        put("useRegex", r.regex)
        put("episodeFilter", r.episodeFilter)
        put("smartFilter", r.smartEpisodes)
        put("previouslyMatchedEpisodes", JsonArray(emptyList()))
        putJsonArray("affectedFeeds") { r.feeds.forEach { u -> add(JsonPrimitive(rss.feeds.firstOrNull { it.url == u }?.let { shownUrl(rss, it) } ?: u)) } }
        put("ignoreDays", 0)
        put("lastMatch", "")
        put("addPaused", r.startPaused)
        put("assignedCategory", r.category)
        put("savePath", r.savePath)
        putJsonObject("torrentParams") {
            put("category", r.category)
            put("save_path", r.savePath)
            put("stopped", r.startPaused)
        }
    }

    override fun setRule(name: String, def: JsonObject) {
        if (name.isBlank()) throw HttpError(400, "ruleName vide")
        val old = rss.rules.firstOrNull { it.name == name } ?: RssRule(name)
        val feeds = (def["affectedFeeds"] as? JsonArray)?.mapNotNull(::resolveFeed)?.toSet()
        val next = withPlaces(withWords(old, RuleDef(def)), RuleDef(def)).let { if (feeds != null) it.copy(feeds = feeds) else it }
        if (next.savePath.isNotBlank() && next.savePath != old.savePath) checkFolder(next.savePath)
        if (next.regex) runCatching { Regex(next.mustContain) }.onFailure { throw HttpError(400, "Expression régulière invalide : ${it.message}") }
        rss.setRules(rss.rules.filter { it.name != name } + next)
    }

    /** A feed named as rules() shows it, by its address, or by the app's own reference. */
    private fun resolveFeed(e: JsonElement): String? {
        val v = runCatching { e.jsonPrimitive.content }.getOrNull() ?: return null
        return rss.feeds.firstOrNull { shownUrl(rss, it) == v || it.url == v || rss.realUrl(it) == v }?.url
    }

    override fun renameRule(from: String, to: String) {
        val r = rss.rules.firstOrNull { it.name == from } ?: conflict("Règle introuvable : $from")
        if (to.isBlank() || rss.rules.any { it.name == to }) conflict("Ce nom est déjà pris : $to")
        rss.setRules(rss.rules.map { if (it === r) it.copy(name = to) else it })
    }

    override fun removeRule(name: String) {
        if (rss.rules.none { it.name == name }) conflict("Règle introuvable : $name")
        rss.setRules(rss.rules.filter { it.name != name })
    }

    override fun matching(name: String): JsonObject {
        val r = rss.rules.firstOrNull { it.name == name } ?: conflict("Règle introuvable : $name")
        return JsonObject(
            rss.feeds.filter { r.feeds.isEmpty() || it.url in r.feeds }.associate { f ->
                f.name to buildJsonArray {
                    rss.items[f.url].orEmpty()
                        .filter { RssAutomation.matches(r, it.title) && RssAutomation.episodeAllowed(r.episodeFilter, it.title) }
                        .forEach { add(JsonPrimitive(it.title)) }
                }
            }.filterValues { it.isNotEmpty() },
        )
    }
}

/** The fields of one rule as a client sent them; null = not sent. */
private class RuleDef(private val def: JsonObject) {
    private val params = def["torrentParams"] as? JsonObject

    fun text(k: String) = (def[k] as? JsonPrimitive)?.contentOrNull

    fun flag(k: String) = (def[k] as? JsonPrimitive)?.booleanOrNull

    fun param(k: String) = (params?.get(k) as? JsonPrimitive)?.contentOrNull
}

private fun withWords(old: RssRule, d: RuleDef) = old.copy(
    enabled = d.flag("enabled") ?: old.enabled,
    mustContain = d.text("mustContain") ?: old.mustContain,
    mustNotContain = d.text("mustNotContain") ?: old.mustNotContain,
    regex = d.flag("useRegex") ?: old.regex,
    episodeFilter = d.text("episodeFilter") ?: old.episodeFilter,
    smartEpisodes = d.flag("smartFilter") ?: old.smartEpisodes,
)

// qBittorrent 4.x sends assignedCategory, savePath and addPaused; 5.x their torrentParams twins
private fun withPlaces(old: RssRule, d: RuleDef) = old.copy(
    category = d.text("assignedCategory") ?: d.param("category") ?: old.category,
    savePath = d.text("savePath") ?: d.param("save_path") ?: old.savePath,
    startPaused = d.flag("addPaused") ?: d.param("stopped")?.toBooleanStrictOrNull() ?: old.startPaused,
)
