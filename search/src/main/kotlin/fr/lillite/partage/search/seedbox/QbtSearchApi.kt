package fr.lillite.partage.search.seedbox

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.RequestBody

/**
 * RS-19: qBittorrent's search API (WebUI API v2, its « search » methods): the plugins installed
 * on the seedbox, run by its Python. [request] is the client's own call (login, CSRF Referer).
 */
class QbtSearchApi internal constructor(private val request: suspend (String, RequestBody?) -> String) {
    /** Starts a search on the plugins switched on in the seedbox; gives its id. */
    suspend fun searchStart(pattern: String, category: String = "all"): Int {
        val body = FormBody.Builder().add("pattern", pattern).add("plugins", "enabled").add("category", category).build()
        val text = request("search/start", body)
        return Json.parseToJsonElement(text).jsonObject["id"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: throw SeedboxException(Texts.get("search.seedbox.qb.searchStart", text.trim().take(120)))
    }

    /** One page of the results found so far, from [offset], and whether the search still runs. */
    suspend fun searchResults(id: Int, offset: Int, limit: Int): QbtSearchPage {
        val body = FormBody.Builder().add("id", id.toString()).add("limit", limit.toString()).add("offset", offset.toString()).build()
        return QbtSearchPage.parse(request("search/results", body))
    }

    /** Stops then removes the search, so it does not stay on the seedbox (one at a time there). */
    suspend fun searchEnd(id: Int) {
        val body = { FormBody.Builder().add("id", id.toString()).build() }
        runCatching { request("search/stop", body()) }
        runCatching { request("search/delete", body()) }
    }

    /** The plugins switched on in the seedbox (search/plugins): an empty list says there are none. */
    suspend fun searchPlugins(): List<String> =
        (Json.parseToJsonElement(request("search/plugins", null)) as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { it["enabled"]?.jsonPrimitive?.contentOrNull != "false" }
            .mapNotNull { it["fullName"]?.jsonPrimitive?.contentOrNull ?: it["name"]?.jsonPrimitive?.contentOrNull }
}
