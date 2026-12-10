package fr.lillite.partage.search.seedbox

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/**
 * Flood (web interface in front of rTorrent, qBittorrent, Transmission or Deluge): POST
 * /api/auth/authenticate with the Flood account (session cookie), then /api/torrents/add-files
 * (base64 .torrent) or /api/torrents/add-urls. 200 = added, 207 = partly, 202 = nothing added.
 */
internal class FloodClient(
    private val config: SeedboxConfig,
    private val base: HttpUrl,
    private val http: OkHttpClient,
) : SeedboxClient {
    private var cookie: String? = null
    private val lock = Mutex()

    private suspend fun login() {
        val body = buildJsonObject { put("username", config.username); put("password", config.secret) }.toString()
        val (resp, _) = Seedboxes.call(http, Request.Builder().url(Seedboxes.resolve(base, "api/auth/authenticate")).post(body.toRequestBody(JSON)).build())
        when {
            resp.code == 401 -> throw SeedboxException("Flood refuse l'identifiant ou le mot de passe")
            !resp.isSuccessful -> throw SeedboxException("Flood a répondu HTTP ${resp.code} à la connexion : est-ce bien son adresse ?")
        }
        cookie = resp.headers("Set-Cookie").mapNotNull { it.substringBefore(';').trim().takeIf { c -> '=' in c } }.joinToString("; ").ifEmpty { null }
            ?: throw SeedboxException("Flood n'a pas ouvert de session")
    }

    private suspend fun request(path: String, body: JsonObject?): Pair<Int, String> = lock.withLock {
        if (cookie == null) login()
        repeat(2) { attempt ->
            val b = Request.Builder().url(Seedboxes.resolve(base, path)).header("Cookie", cookie!!)
            if (body != null) b.post(body.toString().toRequestBody(JSON))
            val (resp, text) = Seedboxes.call(http, b.build())
            when {
                resp.code == 401 && attempt == 0 -> { cookie = null; login() }
                resp.code == 401 -> throw SeedboxException("Flood refuse la connexion")
                resp.code == 403 -> throw SeedboxException("Flood refuse ce dossier de destination (hors des dossiers autorisés)")
                resp.code >= 400 -> throw SeedboxException("Flood a répondu HTTP ${resp.code}")
                else -> return resp.code to text
            }
        }
        throw SeedboxException("Flood refuse la connexion")
    }

    /** Flood's documented call here is the login itself: a session opened means the address and account are right. */
    override suspend fun test(): SeedboxInfo {
        lock.withLock { login() }
        return SeedboxInfo("Flood", "")
    }

    private fun common(o: SendOptions): JsonObject = buildJsonObject {
        if (o.folder.isNotBlank()) put("destination", o.folder.trim())
        put("tags", buildJsonArray { if (o.label.isNotBlank()) add(JsonPrimitive(o.label.trim())) })
        put("start", !o.paused)
        put("isSequential", o.sequential)
    }

    private fun result(code: Int): SendResult = when (code) {
        202 -> throw SeedboxException("Flood n'a rien ajouté (torrent déjà présent ou refusé par le client)")
        else -> SendResult.Added
    }

    override suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult {
        val body = JsonObject(common(options) + ("files" to buildJsonArray { add(JsonPrimitive(Base64.getEncoder().encodeToString(bytes))) }))
        return result(request("api/torrents/add-files", body).first)
    }

    override suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult {
        val body = JsonObject(common(options) + ("urls" to JsonArray(listOf(JsonPrimitive(magnet)))))
        return result(request("api/torrents/add-urls", body).first)
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
