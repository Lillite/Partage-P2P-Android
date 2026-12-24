package fr.lillite.partage.core.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * LG-16: subtitles from OpenSubtitles.com, through its official REST API (v1): by the file's
 * hash first (exact match, says no name), then by name when allowed (LG-19), in the preferred
 * languages. The API key and the account are the user's own (sealed by the app).
 */
class OpenSubtitles(
    private val apiKey: String,
    private val http: Http = Http.DEFAULT,
    private val base: String = BASE,
) {
    /** One HTTP exchange; replaced by a fake server in the tests. */
    fun interface Http {
        fun call(method: String, url: String, headers: Map<String, String>, body: String?): Pair<Int, String> =
            bytes(method, url, headers, body).let { (code, b) -> code to b.decodeToString() }

        /** The answer as it came, for a subtitle file whose encoding is guessed after. */
        fun bytes(method: String, url: String, headers: Map<String, String>, body: String?): Pair<Int, ByteArray>

        companion object {
            val DEFAULT = Http { method, url, headers, body ->
                val c = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
                c.requestMethod = method
                c.connectTimeout = TIMEOUT_MS
                c.readTimeout = TIMEOUT_MS
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                if (body != null) {
                    c.doOutput = true
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = c.responseCode
                code to ((if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0))
            }
        }
    }

    data class Account(val token: String, val baseUrl: String, val allowedDownloads: Int?)

    data class Found(
        val fileId: Long,
        val fileName: String,
        val language: String,
        val release: String,
        val downloads: Int,
        val hashMatch: Boolean,
        val hearingImpaired: Boolean,
        val machineMade: Boolean,
    )

    data class Download(val link: String, val fileName: String, val remaining: Int?, val resetTime: String?)

    class Failure(val code: Int, message: String) : Exception(message)

    private var account: Account? = null

    /** Signs in with the user's account (more downloads a day than the key alone). */
    fun login(user: String, password: String): Account {
        val body = buildJsonObject {
            put("username", user)
            put("password", password)
        }.toString()
        val o = json(call("POST", "$base/api/v1/login", body))
        val token = o["token"]?.jsonPrimitive?.content ?: throw Failure(0, "réponse sans jeton")
        val host = o["base_url"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val allowed = o["user"]?.jsonObject?.get("allowed_downloads")?.jsonPrimitive?.intOrNull
        return Account(token, host?.let { "https://$it" } ?: base, allowed).also { account = it }
    }

    /** The downloads the signed-in account has left today (GET /infos/user), or null when not said. */
    fun remaining(): Int? {
        val o = json(call("GET", host() + "/api/v1/infos/user", null))
        return o["data"]?.jsonObject?.get("remaining_downloads")?.jsonPrimitive?.intOrNull
    }

    /** Uses an account signed in before (its token kept by the app). */
    fun use(a: Account) {
        account = a
    }

    /**
     * Subtitles for a file: by [hash] and [size] when given, by [query] (a name) when given, in
     * [languages] (ISO 639-1, as the API wants them: sorted, comma separated). Hash matches first.
     */
    fun search(hash: String?, size: Long?, query: String?, languages: List<String>): List<Found> {
        require(hash != null || query != null) { "ni empreinte ni nom" }
        val q = buildList {
            languages.map { it.lowercase() }.distinct().sorted().takeIf { it.isNotEmpty() }?.let { add("languages" to it.joinToString(",")) }
            hash?.let { add("moviehash" to it.lowercase()) }
            if (hash != null && size != null) add("moviebytesize" to size.toString())
            query?.let { add("query" to it.lowercase()) }
        }.sortedBy { it.first }
        val url = host() + "/api/v1/subtitles?" + q.joinToString("&") { (k, v) -> k + "=" + java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
        val data = json(call("GET", url, null))["data"] as? JsonArray ?: return emptyList()
        return data.flatMap { item -> found(item.jsonObject["attributes"]?.jsonObject) }.sortedWith(compareByDescending<Found> { it.hashMatch }.thenBy { it.machineMade }.thenByDescending { it.downloads })
    }

    private fun found(a: JsonObject?): List<Found> {
        val files = a?.get("files") as? JsonArray ?: return emptyList()
        fun flag(k: String) = a[k]?.jsonPrimitive?.booleanOrNull ?: false
        return files.mapNotNull { f ->
            val fo = f.jsonObject
            fo["file_id"]?.jsonPrimitive?.longOrNull?.let { id ->
                Found(
                    fileId = id,
                    fileName = fo["file_name"]?.jsonPrimitive?.content.orEmpty(),
                    language = a["language"]?.jsonPrimitive?.content.orEmpty(),
                    release = a["release"]?.jsonPrimitive?.content.orEmpty(),
                    downloads = a["download_count"]?.jsonPrimitive?.intOrNull ?: 0,
                    hashMatch = flag("moviehash_match"),
                    hearingImpaired = flag("hearing_impaired"),
                    machineMade = flag("machine_translated") || flag("ai_translated"),
                )
            }
        }
    }

    /** The link of a subtitle file, and the downloads left today (the quota the page shows). */
    fun download(fileId: Long): Download {
        val o = json(call("POST", host() + "/api/v1/download", buildJsonObject { put("file_id", fileId) }.toString()))
        val link = o["link"]?.jsonPrimitive?.content ?: throw Failure(0, o["message"]?.jsonPrimitive?.content ?: "pas de lien")
        return Download(link, o["file_name"]?.jsonPrimitive?.content.orEmpty(), o["remaining"]?.jsonPrimitive?.intOrNull, o["reset_time"]?.jsonPrimitive?.content)
    }

    /** The subtitle text behind a download link, its encoding guessed ([SubtitleShift.decode]). */
    fun fetch(link: String): String {
        require(link.startsWith("https://")) { "lien non chiffré refusé" }
        val r = http.bytes("GET", link, mapOf("User-Agent" to USER_AGENT), null)
        if (r.first !in 200..299) throw Failure(r.first, "téléchargement refusé (${r.first})")
        if (r.second.isEmpty()) throw Failure(r.first, "fichier vide")
        return SubtitleShift.decode(r.second)
    }

    private fun host(): String = account?.baseUrl ?: base

    private fun call(method: String, url: String, body: String?): String {
        val headers = buildMap {
            put("Api-Key", apiKey)
            put("User-Agent", USER_AGENT)
            put("Accept", "application/json")
            if (body != null) put("Content-Type", "application/json")
            account?.let { put("Authorization", "Bearer " + it.token) }
        }
        val (code, text) = http.call(method, url, headers, body)
        if (code !in 200..299) {
            val msg = runCatching { json(text)["message"]?.jsonPrimitive?.content }.getOrNull()
            throw Failure(code, msg ?: "OpenSubtitles a répondu $code")
        }
        return text
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    companion object {
        const val BASE = "https://api.opensubtitles.com"

        /** The API asks each app to name itself with its version. */
        const val USER_AGENT = "Partage P2P v1"
        const val TIMEOUT_MS = 20_000

        /** The page where a user creates their API key (an account of theirs). */
        const val KEY_PAGE = "https://www.opensubtitles.com/consumers"

        /**
         * LG-19: a search by name says what is watched; for a file of a private torrent it needs
         * the user's yes, given for that search. The hash alone says no name.
         */
        fun nameAllowed(privateTorrent: Boolean, userSaidYes: Boolean): Boolean = !privateTorrent || userSaidYes

        /** The name to search by for [title] (its extension dropped), or null when [nameAllowed] says no. */
        fun query(title: String, privateTorrent: Boolean, userSaidYes: Boolean): String? =
            title.substringBeforeLast('.').takeIf { it.isNotBlank() && nameAllowed(privateTorrent, userSaidYes) }

        /**
         * A file whose hash may be asked: whole on disk ([expectedSize] when known), never a part
         * still downloading (the hash of a sparse file says nothing).
         */
        fun hashable(file: java.io.File?, expectedSize: Long): Boolean =
            file != null && file.isFile && !file.name.endsWith(".part") && file.length() >= HASH_MIN &&
                (expectedSize <= 0 || file.length() == expectedSize)

        /** One chunk of the hash (its first and last 64 KiB): a shorter file has no hash worth asking. */
        private const val HASH_MIN = 64L * 1024
    }
}
