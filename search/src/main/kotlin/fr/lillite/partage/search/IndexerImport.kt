package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * RS-18: every indexer of a whole Prowlarr or Jackett, each as its own Torznab source (its own
 * pages, state and switch), instead of one address that waits for the slowest site of all.
 *
 * Prowlarr lists them at `/api/v1/indexer` (key in the `X-Api-Key` header), each answering
 * Torznab at `/{id}/api`. Jackett lists the configured ones with `t=indexers&configured=true` on its
 * `all` endpoint, each answering at `/api/v2.0/indexers/{id}/results/torznab/api`. Only torrent
 * indexers that are switched on in the instance are taken (Prowlarr also holds Usenet ones).
 */
object IndexerImport {
    /** One indexer of the instance: its name, its own Torznab address, and whether it is private. */
    data class Found(val id: String, val name: String, val torznabUrl: String, val private: Boolean)

    enum class Kind { PROWLARR, JACKETT }

    /**
     * The instance's address as typed: without the API path a user may have copied with it (cut
     * at the first « api » segment of the path, never in the host), nor its query.
     */
    fun base(url: String): String {
        val u = url.trim().toHttpUrlOrNull() ?: error(Texts.get("search.import.reponseIllisible"))
        val segs = u.pathSegments.filter { it.isNotEmpty() }
        val keep = segs.indexOfFirst { it.equals("api", ignoreCase = true) }.let { if (it < 0) segs else segs.take(it) }
        val b = u.newBuilder().query(null).fragment(null).encodedPath("/")
        keep.forEach { b.addPathSegment(it) }
        return b.build().toString().trimEnd('/')
    }

    suspend fun list(kind: Kind, url: String, apiKey: String, client: OkHttpClient = Http.client): List<Found> {
        val base = base(url)
        return when (kind) {
            Kind.PROWLARR -> parseProwlarr(Http.get(client, "$base/api/v1/indexer", headers = mapOf("X-Api-Key" to apiKey)), base)

            Kind.JACKETT -> {
                val list = "$base/api/v2.0/indexers/all/results/torznab/api".toHttpUrl().newBuilder()
                    .addQueryParameter("apikey", apiKey).addQueryParameter("t", "indexers")
                    .addQueryParameter("configured", "true").build()
                parseJackett(Http.get(client, list.toString()), base)
            }
        }
    }

    fun parseProwlarr(json: String, base: String): List<Found> {
        val arr = Json.parseToJsonElement(json) as? JsonArray ?: error(Texts.get("search.import.reponseIllisible"))
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val enabled = o["enable"]?.jsonPrimitive?.booleanOrNull ?: true
            val torrent = o["protocol"]?.jsonPrimitive?.contentOrNull?.equals("torrent", ignoreCase = true) ?: true
            if (!enabled || !torrent) return@mapNotNull null
            val privacy = o["privacy"]?.jsonPrimitive?.contentOrNull?.lowercase()
            Found(id.toString(), name, "$base/$id/api", privacy == "private" || privacy == "semiprivate")
        }
    }

    fun parseJackett(xml: String, base: String): List<Found> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        doc.selectFirst("error")?.let { error(it.attr("description").ifBlank { Texts.get("search.import.reponseIllisible") }) }
        val root = doc.selectFirst("indexers") ?: error(Texts.get("search.import.reponseIllisible"))
        return root.select("indexer").mapNotNull { i ->
            val id = i.attr("id").takeIf { it.isNotBlank() && it != "all" } ?: return@mapNotNull null
            if (i.attr("configured").isNotEmpty() && !i.attr("configured").equals("true", ignoreCase = true)) return@mapNotNull null
            // ids are site names (« 1337x », « yts »): only these characters can be put in the path
            if (!id.matches(Regex("[A-Za-z0-9._-]+"))) return@mapNotNull null
            val name = i.selectFirst("title")?.text()?.takeIf { it.isNotBlank() } ?: id
            val type = i.selectFirst("type")?.text()?.lowercase()
            Found(id, name, "$base/api/v2.0/indexers/$id/results/torznab/api", type == "private" || type == "semi-private")
        }
    }
}
