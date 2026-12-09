package fr.lillite.partage.search.seedbox

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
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
 * Deluge 2 web interface JSON-RPC: POST on /json, auth.login with the web password (session
 * cookie _session_id), then the web interface is connected to its daemon (web.connect) if needed.
 */
internal class DelugeClient(
    private val config: SeedboxConfig,
    base: HttpUrl,
    private val http: OkHttpClient,
) : SeedboxClient {
    private val endpoint = if (base.encodedPath.trimEnd('/').endsWith("/json")) base else Seedboxes.resolve(base, "json")
    private var cookie: String? = null
    private var id = 0
    /** The web interface is linked to its daemon: not asked again for each call. */
    private var linked = false
    private val lock = Mutex()

    private class RpcError(message: String) : Exception(message)

    private suspend fun raw(method: String, params: JsonArray): JsonElement {
        val body = buildJsonObject { put("method", method); put("params", params); put("id", ++id) }.toString()
            .toRequestBody("application/json".toMediaType())
        val b = Request.Builder().url(endpoint).post(body).header("Accept", "application/json")
        cookie?.let { b.header("Cookie", it) }
        val (resp, text) = Seedboxes.call(http, b.build())
        if (!resp.isSuccessful) throw SeedboxException("Deluge a répondu HTTP ${resp.code}")
        resp.headers("Set-Cookie").firstNotNullOfOrNull { it.substringBefore(';').takeIf { c -> c.startsWith("_session_id=") } }?.let { cookie = it }
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw SeedboxException("Réponse de Deluge illisible : est-ce bien l'adresse de son interface web ?")
        val err = o["error"]
        if (err != null && err !is JsonNull) {
            val msg = (err as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: err.toString()
            throw RpcError(msg)
        }
        return o["result"] ?: JsonNull
    }

    /** Logged in and connected to a daemon, once per client. */
    private suspend fun ready() {
        if (cookie == null) {
            val ok = try {
                raw("auth.login", buildJsonArray { add(JsonPrimitive(config.secret)) })
            } catch (e: RpcError) {
                throw SeedboxException("Deluge refuse la connexion : ${e.message}")
            }
            if ((ok as? JsonPrimitive)?.booleanOrNull != true) { cookie = null; linked = false; throw SeedboxException("Deluge refuse le mot de passe de l'interface web") }
        }
        if (linked) return
        val connected = (raw("web.connected", JsonArray(emptyList())) as? JsonPrimitive)?.booleanOrNull == true
        if (connected) { linked = true; return }
        val hosts = raw("web.get_hosts", JsonArray(emptyList())) as? JsonArray
        val host = hosts?.firstOrNull()?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
            ?: throw SeedboxException("L'interface web de Deluge n'a aucun démon configuré (Gestionnaire de connexions)")
        raw("web.connect", buildJsonArray { add(JsonPrimitive(host)) })
        linked = true
    }

    private suspend fun call(method: String, params: JsonArray): JsonElement = lock.withLock {
        try { ready() } catch (e: RpcError) { throw SeedboxException("Deluge : ${e.message}") }
        try {
            raw(method, params)
        } catch (e: RpcError) {
            // Session lost (web interface restarted): one new login, then the same call again.
            if (e.message?.contains("Not authenticated", true) == true) {
                cookie = null; linked = false; ready(); raw(method, params)
            } else throw e
        }
    }

    override suspend fun test(): SeedboxInfo {
        // Login and daemon errors are shown as they are; only the optional details below may fail quietly.
        lock.withLock {
            try { ready() } catch (e: RpcError) { throw SeedboxException("Deluge : ${e.message}") }
        }
        val version = runCatching { call("daemon.get_version", JsonArray(emptyList())).jsonPrimitive.content }.getOrDefault("?")
        val dir = runCatching { call("core.get_config_value", buildJsonArray { add(JsonPrimitive("download_location")) }).jsonPrimitive.content }.getOrDefault("")
        val labels = runCatching { call("label.get_labels", JsonArray(emptyList())).jsonArray.map { it.jsonPrimitive.content } }.getOrDefault(emptyList())
        return SeedboxInfo("Deluge $version", dir, listOf(dir).filter { it.isNotBlank() }, labels)
    }

    override suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult =
        add(options, "core.add_torrent_file") {
            add(JsonPrimitive(fileName)); add(JsonPrimitive(Base64.getEncoder().encodeToString(bytes)))
        }

    override suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult =
        add(options, "core.add_torrent_magnet") { add(JsonPrimitive(magnet)) }

    private suspend fun add(options: SendOptions, method: String, first: kotlinx.serialization.json.JsonArrayBuilder.() -> Unit): SendResult {
        val opts = buildJsonObject {
            put("add_paused", options.paused)
            if (options.folder.isNotBlank()) put("download_location", options.folder.trim())
            if (options.sequential) put("sequential_download", true)
        }
        val result = try {
            call(method, buildJsonArray { first(); add(opts) })
        } catch (e: RpcError) {
            if (e.message?.contains("already", true) == true) return SendResult.Duplicate
            throw SeedboxException("Deluge a refusé : ${e.message}")
        }
        val torrentId = (result as? JsonPrimitive)?.contentOrNull
        // The label needs the Label plugin (labels in lower case, created first): without it, the torrent is still added.
        if (torrentId != null && options.label.isNotBlank()) {
            val l = options.label.trim().lowercase()
            try { call("label.add", buildJsonArray { add(JsonPrimitive(l)) }) } catch (e: RpcError) { /* already there, or no plugin */ }
            try {
                call("label.set_torrent", buildJsonArray { add(JsonPrimitive(torrentId)); add(JsonPrimitive(l)) })
            } catch (e: RpcError) {
                return SendResult.AddedWithoutLabel
            }
        }
        return SendResult.Added
    }
}
