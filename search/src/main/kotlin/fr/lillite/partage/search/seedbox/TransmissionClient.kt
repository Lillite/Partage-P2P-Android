package fr.lillite.partage.search.seedbox

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/**
 * Transmission RPC (2.x to 4.x): POST on /transmission/rpc, Basic authentication when set, and the
 * X-Transmission-Session-Id token given by a first 409 answer, then sent with every request.
 */
internal class TransmissionClient(
    private val config: SeedboxConfig,
    base: HttpUrl,
    private val http: OkHttpClient,
) : SeedboxClient {
    // The address of the web interface or of the RPC itself both work.
    private val rpc = when {
        base.encodedPath.trimEnd('/').endsWith("/rpc") -> base
        // The address of the web page, as copied from the browser: …/transmission/web/
        "/transmission/" in base.encodedPath -> Seedboxes.resolve(base.newBuilder().encodedPath(base.encodedPath.substringBefore("/transmission/") + "/").build(), "transmission/rpc")
        else -> Seedboxes.resolve(base, "transmission/rpc")
    }
    private var session: String? = null
    private val lock = Mutex()

    private suspend fun rpc(method: String, arguments: JsonObject): JsonObject = lock.withLock {
        val body = buildJsonObject { put("method", method); put("arguments", arguments) }.toString()
            .toRequestBody("application/json".toMediaType())
        repeat(2) {
            val b = Request.Builder().url(rpc).post(body)
            if (config.username.isNotEmpty() || config.secret.isNotEmpty()) b.header("Authorization", Credentials.basic(config.username, config.secret, Charsets.UTF_8))
            session?.let { b.header(SESSION, it) }
            val (resp, text) = Seedboxes.call(http, b.build())
            when (resp.code) {
                409 -> session = resp.header(SESSION) ?: throw SeedboxException("Transmission n'a pas donné de jeton de session")
                401 -> throw SeedboxException("Transmission refuse l'identifiant ou le mot de passe")
                403 -> throw SeedboxException("Transmission refuse cet appareil (liste blanche d'adresses ou nom d'hôte non autorisé)")
                in 200..299 -> {
                    val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                        ?: throw SeedboxException("Réponse de Transmission illisible : est-ce bien son adresse ?")
                    val result = o["result"]?.jsonPrimitive?.contentOrNull
                    if (result != "success") throw SeedboxException("Transmission a refusé : ${result ?: "erreur"}")
                    return o["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                }
                else -> throw SeedboxException("Transmission a répondu HTTP ${resp.code}")
            }
        }
        throw SeedboxException("Transmission n'accepte pas le jeton de session")
    }

    override suspend fun test(): SeedboxInfo {
        val a = rpc("session-get", buildJsonObject { put("fields", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("version")); add(kotlinx.serialization.json.JsonPrimitive("download-dir")) }) })
        val dir = a["download-dir"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return SeedboxInfo("Transmission " + (a["version"]?.jsonPrimitive?.contentOrNull ?: "?"), dir, listOf(dir).filter { it.isNotBlank() })
    }

    override suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult =
        add(options) { put("metainfo", Base64.getEncoder().encodeToString(bytes)) }

    override suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult =
        add(options) { put("filename", magnet) }

    private suspend fun add(options: SendOptions, what: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): SendResult {
        val a = rpc("torrent-add", buildJsonObject {
            what()
            put("paused", options.paused)
            if (options.folder.isNotBlank()) put("download-dir", options.folder.trim())
            if (options.label.isNotBlank()) put("labels", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(options.label.trim())) })
        })
        return when {
            a.containsKey("torrent-duplicate") -> SendResult.Duplicate
            a.containsKey("torrent-added") -> SendResult.Added
            else -> throw SeedboxException("Transmission n'a pas confirmé l'ajout")
        }
    }

    companion object {
        const val SESSION = "X-Transmission-Session-Id"
    }
}
