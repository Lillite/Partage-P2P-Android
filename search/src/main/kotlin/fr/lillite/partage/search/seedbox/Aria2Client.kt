package fr.lillite.partage.search.seedbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/**
 * aria2 JSON-RPC on /jsonrpc. The secret (--rpc-secret) goes first in the parameters as « token:… ».
 * aria2.addTorrent takes the .torrent in base64, aria2.addUri a magnet (alone in its list).
 */
internal class Aria2Client(
    private val config: SeedboxConfig,
    base: HttpUrl,
    private val http: OkHttpClient,
) : SeedboxClient {
    private val endpoint = if (base.encodedPath.trimEnd('/').endsWith("/jsonrpc")) base else Seedboxes.resolve(base, "jsonrpc")

    private suspend fun call(method: String, params: List<JsonElement>): JsonElement {
        val all = buildJsonArray {
            if (config.secret.isNotEmpty()) add(JsonPrimitive("token:" + config.secret))
            params.forEach { add(it) }
        }
        val body = buildJsonObject { put("jsonrpc", "2.0"); put("id", "partage"); put("method", method); put("params", all) }.toString()
        val (resp, text) = Seedboxes.call(http, Request.Builder().url(endpoint).post(body.toRequestBody("application/json".toMediaType())).build())
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        val err = o?.get("error")
        if (err != null && err !is JsonNull) {
            val msg = (err as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
            throw SeedboxException(if (msg.contains("Unauthorized", true)) "aria2 refuse le jeton secret (rpc-secret)" else "aria2 a refusé : $msg")
        }
        if (!resp.isSuccessful || o == null) throw SeedboxException("aria2 a répondu HTTP ${resp.code} : est-ce bien l'adresse JSON-RPC ?")
        return o["result"] ?: JsonNull
    }

    override suspend fun test(): SeedboxInfo {
        val v = ((call("aria2.getVersion", emptyList()) as? JsonObject) ?: throw SeedboxException("Réponse d'aria2 illisible : est-ce bien l'adresse JSON-RPC ?"))
            .get("version")?.jsonPrimitive?.contentOrNull ?: "?"
        val dir = runCatching { (call("aria2.getGlobalOption", emptyList()) as? JsonObject)?.get("dir")?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
        return SeedboxInfo("aria2 $v", dir, listOf(dir).filter { it.isNotBlank() })
    }

    /** aria2 options are all strings. */
    private fun options(o: SendOptions) = buildJsonObject {
        if (o.folder.isNotBlank()) put("dir", o.folder.trim())
        if (o.paused) put("pause", "true")
    }

    override suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult {
        call("aria2.addTorrent", listOf(JsonPrimitive(Base64.getEncoder().encodeToString(bytes)), JsonArray(emptyList()), options(options)))
        return SendResult.Added
    }

    override suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult {
        call("aria2.addUri", listOf(buildJsonArray { add(JsonPrimitive(magnet)) }, options(options)))
        return SendResult.Added
    }
}
