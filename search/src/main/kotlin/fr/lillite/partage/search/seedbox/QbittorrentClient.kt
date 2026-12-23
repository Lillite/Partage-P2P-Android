package fr.lillite.partage.search.seedbox

import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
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
 * qBittorrent Web API v2 (4.1 and later).
 * Login: an API key (5.2+, « Authorization: Bearer qbt_… », no session), or /api/v2/auth/login with
 * the WebUI user name and password (session cookie). Every request carries a Referer on the same
 * host, as the WebUI's CSRF protection requires.
 */
internal class QbittorrentClient(
    private val config: SeedboxConfig,
    private val base: HttpUrl,
    private val http: OkHttpClient,
) : SeedboxClient {
    private val apiKey = config.secret.trim().takeIf { it.startsWith("qbt_") }
    private var cookie: String? = null
    private val lock = Mutex()

    private fun url(path: String, query: Map<String, String> = emptyMap()) =
        Seedboxes.resolve(base, "api/v2/$path").newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
    private fun referer() = base.newBuilder().encodedPath("/").query(null).build().toString()

    private suspend fun login() {
        if (apiKey != null) return
        val req = Request.Builder().url(url("auth/login")).header("Referer", referer())
            .post(FormBody.Builder().add("username", config.username).add("password", config.secret).build()).build()
        val (resp, body) = Seedboxes.call(http, req)
        when {
            resp.code == 403 -> throw SeedboxException(Texts.get("search.seedbox.qb.banned"))
            resp.code == 401 || body.trim() == "Fails." -> throw SeedboxException(Texts.get("search.seedbox.qb.login"))
            !resp.isSuccessful -> throw SeedboxException(Texts.get("search.seedbox.qb.http", resp.code))
        }
        // The cookie name changes with the setup (SID, QBT_SID_<port>): the one the server set is kept.
        val pairs = resp.headers("Set-Cookie").mapNotNull { it.substringBefore(';').trim().takeIf { c -> '=' in c } }
        // A proxy in front may set its own cookie too: qBittorrent's (SID, QBT_SID_<port>) is taken first, all are sent.
        cookie = pairs.sortedByDescending { it.substringBefore('=').let { n -> n == "SID" || n.startsWith("QBT_SID") } }
            .joinToString("; ").ifEmpty { null }
            ?: throw SeedboxException(Texts.get("search.seedbox.qb.noSession"))
    }

    /** LE-41: one call of the Web API, logged in first (API key, or a session renewed once when it expired). */
    internal suspend fun request(path: String, body: RequestBody? = null, query: Map<String, String> = emptyMap()): String = lock.withLock {
        if (apiKey == null && cookie == null) login()
        repeat(2) { attempt ->
            val b = Request.Builder().url(url(path, query)).header("Referer", referer())
            if (apiKey != null) b.header("Authorization", "Bearer $apiKey") else b.header("Cookie", cookie!!)
            if (body != null) b.post(body)
            val (resp, text) = Seedboxes.call(http, b.build())
            when {
                resp.isSuccessful -> return text
                // Session expired: one new login, then the same request again.
                resp.code == 403 && apiKey == null && attempt == 0 -> {
                    cookie = null
                    login()
                }

                else -> throw failure(resp.code, text, path)
            }
        }
        throw SeedboxException(Texts.get("search.seedbox.qb.refused"))
    }

    /** What a refused call says, by HTTP code. */
    private fun failure(code: Int, text: String, path: String): Exception = when {
        code == 401 || code == 403 -> SeedboxException(if (apiKey != null) Texts.get("search.seedbox.qb.apiKey") else Texts.get("search.seedbox.qb.refused"))

        code == 409 && path == "torrents/add" ->
            if (text.contains("exist", true) || text.contains("already", true) || text.isBlank()) {
                DuplicateSignal()
            } else {
                SeedboxException(Texts.get("search.seedbox.qb.notAdded", text.trim().take(160)))
            }

        code == 415 -> SeedboxException(Texts.get("search.seedbox.qb.invalid"))

        else -> SeedboxException(Texts.get("search.seedbox.qb.answered", code, text.trim().take(120).let { if (it.isEmpty()) "" else Texts.get("search.seedbox.detail", it) }))
    }

    private class DuplicateSignal : RuntimeException()

    /** RS-19: the seedbox's own search, through the same login. */
    val search = QbtSearchApi { path, body -> request(path, body) }

    override suspend fun test(): SeedboxInfo {
        val version = request("app/version").trim()
        val folder = runCatching { request("app/defaultSavePath").trim() }.getOrDefault("")
        val cats = runCatching { Json.parseToJsonElement(request("torrents/categories")).jsonObject }.getOrNull()
        val labels = cats?.keys?.sorted().orEmpty()
        val folders = (listOf(folder) + cats?.values?.mapNotNull { (it as? JsonObject)?.get("savePath")?.jsonPrimitive?.contentOrNull }.orEmpty())
            .filter { it.isNotBlank() }.distinct()
        // Only categories: the choice is sent as a category (tags are another thing in qBittorrent).
        return SeedboxInfo("qBittorrent $version", folder, folders, labels)
    }

    override suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult =
        add(options) { it.addFormDataPart("torrents", fileName, bytes.toRequestBody(Seedboxes.TORRENT_MIME.toMediaType())) }

    override suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult =
        add(options) { it.addFormDataPart("urls", magnet) }

    private suspend fun add(options: SendOptions, content: (MultipartBody.Builder) -> Unit): SendResult {
        val b = MultipartBody.Builder().setType(MultipartBody.FORM)
        content(b)
        if (options.folder.isNotBlank()) b.addFormDataPart("savepath", options.folder.trim())
        if (options.label.isNotBlank()) b.addFormDataPart("category", options.label.trim())
        // « paused » before 5.0, « stopped » since: both are sent, each version reads its own.
        b.addFormDataPart("paused", options.paused.toString())
        b.addFormDataPart("stopped", options.paused.toString())
        if (options.sequential) b.addFormDataPart("sequentialDownload", "true")
        val text = try {
            request("torrents/add", b.build())
        } catch (_: DuplicateSignal) {
            return SendResult.Duplicate
        }
        // Older versions answer 200 « Fails. » for any refused add, without saying why.
        if (text.trim() == "Fails.") throw SeedboxException(Texts.get("search.seedbox.qb.rejected"))
        return SendResult.Added
    }
}
