package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Route
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.util.UUID

/**
 * LE-5, LE-23: a read-only caller (guest, read-only key) sees what happens, never a secret. The
 * addresses that may hold one (a tracker's passkey, an indexer's key in a link, a private feed's
 * link) keep only their scheme and host; a magnet keeps its hash and name.
 */
object QbtSecrets {
    private val KEYS = setOf("magnet_uri", "tracker", "url", "torrentURL", "fileUrl", "descrLink", "link", "origUrl")
    private val json = Json

    /** [r] as a read-only caller may see it: JSON answers with their addresses cut down. */
    fun forReader(r: HttpResponse): HttpResponse {
        if (r.type?.startsWith("application/json") != true || r.body.isEmpty()) return r
        val tree = runCatching { json.parseToJsonElement(r.body.decodeToString()) }.getOrNull() ?: return r
        return HttpResponse(r.code, r.type, json.encodeToString(JsonElement.serializer(), scrub(tree)).toByteArray(), r.headers, r.file)
    }

    /** Every route, its answers cut down for read-only callers. */
    fun guard(routes: List<Route>): List<Route> = routes.map { route ->
        Route(route.methods, route.path, route.right, route.prefix) { req, caller ->
            val answer = route.handler(req, caller)
            if (caller != null && !caller.full) forReader(answer) else answer
        }
    }

    internal fun scrub(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(
            e.mapValues { (k, v) ->
                when {
                    v !is JsonPrimitive || !v.isString -> scrub(v)
                    k in KEYS -> JsonPrimitive(shown(v.content))
                    k == "id" -> JsonPrimitive(opaque(v.content))
                    else -> v
                }
            },
        )

        is JsonArray -> JsonArray(e.map { v -> if (v is JsonPrimitive && v.isString) JsonPrimitive(shown(v.content)) else scrub(v) })

        else -> e
    }

    /**
     * An RSS article's id is often its download link, key included: a stable name in its place, so the
     * reader still tells the articles apart. An id that is no address stays as it is.
     */
    internal fun opaque(id: String): String = if (id.any { it in "/=?" }) UUID.nameUUIDFromBytes(id.toByteArray()).toString() else id

    /** « https://tracker.example/abc/announce?passkey=… » → « https://tracker.example/ » ; a magnet → its hash and name. */
    fun shown(url: String): String {
        if (url.isEmpty()) return url
        if (url.startsWith("magnet:", ignoreCase = true)) {
            val keep = url.substringAfter('?', "").split('&').filter { it.startsWith("xt=") || it.startsWith("dn=") }
            return "magnet:?" + keep.joinToString("&")
        }
        val u = runCatching { URI(url) }.getOrNull()
        // « ** [DHT] ** » and the like are not addresses: kept as they are
        val host = u?.host ?: return if ("://" in url) "" else url
        val port = if (u.port > 0) ":${u.port}" else ""
        return "${u.scheme}://$host$port/"
    }
}
