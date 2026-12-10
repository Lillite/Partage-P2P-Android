package fr.lillite.partage.search.seedbox

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Synology Download Station Web API: SYNO.API.Auth login (session DownloadStation, sid returned in
 * the answer, sent as _sid), then SYNO.DownloadStation.Task create with the file (multipart, file
 * last) or the magnet (uri). Credentials always go in the POST body, never in the address.
 */
internal class SynologyClient(
    private val config: SeedboxConfig,
    private val base: HttpUrl,
    private val http: OkHttpClient,
) : SeedboxClient {
    private var sid: String? = null
    private val lock = Mutex()
    /** Where each API lives on this NAS (DSM 7 moves them to entry.cgi), from SYNO.API.Info; null = not asked yet. */
    private var paths: Map<String, String>? = null

    private fun url(cgi: String) = Seedboxes.resolve(base, "webapi/$cgi")

    /** The path of [api] as the NAS gives it, or the one of the official guide when it does not answer. */
    private suspend fun path(api: String, fallback: String): String {
        if (paths == null) {
            paths = runCatching {
                val (resp, text) = Seedboxes.call(http, Request.Builder().url(url("query.cgi")).post(
                    FormBody.Builder().add("api", "SYNO.API.Info").add("version", "1").add("method", "query")
                        .add("query", "SYNO.API.Auth,SYNO.DownloadStation.Task,SYNO.DownloadStation.Info").build(),
                ).build())
                if (!resp.isSuccessful) emptyMap() else {
                    val data = (Json.parseToJsonElement(text) as? JsonObject)?.get("data") as? JsonObject
                    data?.mapNotNull { (k, v) -> ((v as? JsonObject)?.get("path") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()
                }
            }.getOrDefault(emptyMap())
        }
        return paths?.get(api) ?: fallback
    }

    private suspend fun post(cgi: String, body: RequestBody): JsonObject {
        val (resp, text) = Seedboxes.call(http, Request.Builder().url(url(cgi)).post(body).build())
        if (!resp.isSuccessful) throw SeedboxException("Le NAS a répondu HTTP ${resp.code}")
        return runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: throw SeedboxException("Réponse du NAS illisible : est-ce bien l'adresse de DSM ?")
    }

    private fun error(o: JsonObject): Int? =
        if ((o["success"] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull == true) null
        else ((o["error"] as? JsonObject)?.get("code") as? kotlinx.serialization.json.JsonPrimitive)?.intOrNull ?: -1

    private suspend fun login() {
        val o = post(path("SYNO.API.Auth", "auth.cgi"), FormBody.Builder()
            .add("api", "SYNO.API.Auth").add("version", "2").add("method", "login")
            .add("account", config.username).add("passwd", config.secret)
            .add("session", "DownloadStation").add("format", "sid").build())
        when (error(o)) {
            null -> sid = (o["data"] as? JsonObject)?.get("sid")?.jsonPrimitive?.contentOrNull ?: throw SeedboxException("Le NAS n'a pas ouvert de session")
            400 -> throw SeedboxException("Le NAS refuse le compte ou le mot de passe")
            401 -> throw SeedboxException("Ce compte du NAS est désactivé")
            402 -> throw SeedboxException("Ce compte n'a pas le droit d'utiliser Download Station")
            403, 404 -> throw SeedboxException("Ce compte demande la validation en deux étapes : créez un compte dédié sans elle pour l'appli")
            407 -> throw SeedboxException("Le NAS a bloqué cette adresse (blocage automatique après trop d'essais)")
            else -> throw SeedboxException("Le NAS refuse la connexion (code ${error(o)})")
        }
    }

    /** Runs [build] with a fresh session if the old one expired (codes 106, 107, 119). */
    private suspend fun withSession(api: String, fallback: String, build: (String) -> RequestBody): JsonObject {
        val cgi = path(api, fallback)
        if (sid == null) login()
        var o = post(cgi, build(sid!!))
        if (error(o) in setOf(106, 107, 119)) { login(); o = post(cgi, build(sid!!)) }
        if (error(o) == 105) throw SeedboxException("Ce compte du NAS n'a pas le droit de faire cela dans Download Station")
        return o
    }

    /** Each operation opens its own session and closes it, so that sessions never pile up on the NAS. */
    private suspend fun <T> session(block: suspend () -> T): T = lock.withLock {
        try {
            block()
        } finally {
            sid?.let { s ->
                sid = null
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching {
                        post(path("SYNO.API.Auth", "auth.cgi"), FormBody.Builder().add("api", "SYNO.API.Auth").add("version", "2")
                            .add("method", "logout").add("session", "DownloadStation").add("_sid", s).build())
                    }
                }
            }
        }
    }

    override suspend fun test(): SeedboxInfo = session {
        val info = withSession(INFO, "DownloadStation/info.cgi") { s ->
            FormBody.Builder().add("api", "SYNO.DownloadStation.Info").add("version", "1").add("method", "getinfo").add("_sid", s).build()
        }
        error(info)?.let { throw SeedboxException("Download Station ne répond pas (code $it) : est-il installé ?") }
        val version = (info["data"] as? JsonObject)?.get("version_string")?.jsonPrimitive?.contentOrNull ?: "?"
        val dir = runCatching {
            val c = withSession(INFO, "DownloadStation/info.cgi") { s ->
                FormBody.Builder().add("api", "SYNO.DownloadStation.Info").add("version", "2").add("method", "getconfig").add("_sid", s).build()
            }
            (c["data"] as? JsonObject)?.get("default_destination")?.jsonPrimitive?.contentOrNull
        }.getOrNull().orEmpty()
        SeedboxInfo("Download Station $version", dir, listOf(dir).filter { it.isNotBlank() })
    }

    private fun created(o: JsonObject): SendResult = when (val e = error(o)) {
        null -> SendResult.Added
        401 -> throw SeedboxException("Download Station a atteint son nombre maximal de tâches")
        402 -> throw SeedboxException("Download Station n'a pas le droit d'écrire dans ce dossier")
        403 -> throw SeedboxException("Ce dossier n'existe pas sur le NAS (il doit commencer par un dossier partagé)")
        406 -> throw SeedboxException("Download Station n'a pas de dossier par défaut : choisissez-en un")
        else -> throw SeedboxException("Download Station a refusé (code $e)")
    }

    override suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult = session {
        created(withSession(TASK, "DownloadStation/task.cgi") { s ->
            val b = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("api", "SYNO.DownloadStation.Task").addFormDataPart("version", "2")
                .addFormDataPart("method", "create").addFormDataPart("_sid", s)
            if (options.folder.isNotBlank()) b.addFormDataPart("destination", options.folder.trim().trimStart('/'))
            // The file must be the last field.
            b.addFormDataPart("file", fileName, bytes.toRequestBody(Seedboxes.TORRENT_MIME.toMediaType()))
            b.build()
        })
    }

    override suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult = session {
        created(withSession(TASK, "DownloadStation/task.cgi") { s ->
            val b = FormBody.Builder().add("api", "SYNO.DownloadStation.Task").add("version", "2")
                .add("method", "create").add("_sid", s).add("uri", magnet)
            if (options.folder.isNotBlank()) b.add("destination", options.folder.trim().trimStart('/'))
            b.build()
        })
    }

    private companion object {
        const val TASK = "SYNO.DownloadStation.Task"
        const val INFO = "SYNO.DownloadStation.Info"
    }
}
