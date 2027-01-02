package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxException
import fr.lillite.partage.search.seedbox.SeedboxRefused
import fr.lillite.partage.search.seedbox.Seedboxes
import fr.lillite.partage.search.seedbox.SendOptions
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/**
 * LE-42: Transmission's RPC. Since 4.1 (RPC 6.0.0) it speaks JSON-RPC 2.0 with snake_case names
 * (« torrent_get », « hash_string »), and says so in the X-Transmission-Rpc-Version header of its
 * first 409 answer; before, the older protocol (« torrent-get », « hashString », « arguments »).
 * Names are written here in the new form and turned into the old one when the server is older.
 * The X-Transmission-Session-Id token of a 409 is kept and renewed whenever the server asks again.
 */
@Suppress("TooManyFunctions") // one function per verb of the RemoteClient contract
internal class TransmissionRemote(private val config: SeedboxConfig, base: HttpUrl, private val http: OkHttpClient) : RemoteClient {
    private val rpc = when {
        base.encodedPath.trimEnd('/').endsWith("/rpc") -> base
        "/transmission/" in base.encodedPath -> Seedboxes.resolve(base.newBuilder().encodedPath(base.encodedPath.substringBefore("/transmission/") + "/").build(), "transmission/rpc")
        else -> Seedboxes.resolve(base, "transmission/rpc")
    }
    private var session: String? = null

    /** null until the first answer says which protocol the server speaks. */
    internal var jsonRpc: Boolean? = null
        private set
    private var nextId = 1
    private val lock = Mutex()

    /** One call; [params] use the new names. The answer's keys are turned back into the new names. */
    internal suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject = lock.withLock {
        repeat(3) {
            val modern = jsonRpc ?: true
            val body = if (modern) {
                jsonOf("jsonrpc" to JsonPrimitive("2.0"), "method" to JsonPrimitive(method), "params" to params, "id" to JsonPrimitive(nextId++))
            } else {
                jsonOf("method" to JsonPrimitive(method.replace('_', '-')), "arguments" to toLegacy(params))
            }
            val b = Request.Builder().url(rpc).post(body.toString().toRequestBody("application/json".toMediaType()))
            if (config.username.isNotEmpty() || config.secret.isNotEmpty()) b.header("Authorization", Credentials.basic(config.username, config.secret, Charsets.UTF_8))
            session?.let { b.header(SESSION, it) }
            val (resp, text) = Seedboxes.call(http, b.build())
            when (resp.code) {
                409 -> {
                    session = resp.header(SESSION) ?: throw SeedboxException(Texts.get("search.seedbox.tr.noToken"))
                    // the version header exists since RPC 6.0.0 (Transmission 4.1): JSON-RPC 2.0
                    if (jsonRpc == null) jsonRpc = speaksJsonRpc(resp.header(RPC_VERSION))
                }

                401 -> throw SeedboxRefused(Texts.get("search.seedbox.tr.login"))

                403 -> throw SeedboxRefused(Texts.get("search.seedbox.tr.whitelist"))

                in 200..299 -> answer(text, modern)?.let { return it }

                else -> throw SeedboxException(Texts.get("search.remote.http", "Transmission", resp.code))
            }
        }
        throw SeedboxException(Texts.get("search.seedbox.tr.badToken"))
    }

    /** The result, or null when an older server without the 409 step did not understand JSON-RPC 2.0: asked again the old way. */
    private fun answer(text: String, modern: Boolean): JsonObject? {
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: throw SeedboxException(Texts.get("search.seedbox.tr.unreadable"))
        val isJsonRpc = o.containsKey("jsonrpc")
        if (modern && !isJsonRpc && jsonRpc == null) {
            jsonRpc = false
            return null
        }
        jsonRpc = modern && isJsonRpc
        return if (modern && isJsonRpc) jsonRpcResult(o) else legacyResult(o)
    }

    private fun jsonRpcResult(o: JsonObject): JsonObject {
        o.obj("error")?.let { e ->
            val detail = e.obj("data")?.str("error_string")
            throw SeedboxException(Texts.get("search.remote.refused", "Transmission", detail ?: e.str("message") ?: "${e.int("code")}"))
        }
        return o.obj("result") ?: JsonObject(emptyMap())
    }

    private fun legacyResult(o: JsonObject): JsonObject {
        val result = o.str("result")
        if (result != "success") throw SeedboxException(Texts.get("search.remote.refused", "Transmission", result ?: "?"))
        return fromLegacy(o.obj("arguments") ?: JsonObject(emptyMap())) as JsonObject
    }

    private fun ids(hashes: List<String>) = buildJsonObject { put("ids", JsonArray(hashes.map(::JsonPrimitive))) }

    override suspend fun status(): RemoteStatus {
        val s = call("session_get")
        val st = call("session_stats")
        val kb = 1000L
        val alt = s.bool("alt_speed_enabled") == true
        // the limit in force: the alternative one when « tortue » is on
        val down = if (alt) s.long("alt_speed_down") else s.long("speed_limit_down").takeIf { s.bool("speed_limit_down_enabled") == true }
        val up = if (alt) s.long("alt_speed_up") else s.long("speed_limit_up").takeIf { s.bool("speed_limit_up_enabled") == true }
        // download-dir-free-space is deprecated since 4.0: « free_space » on the download folder first
        val free = s.str("download_dir")?.let { dir -> optional { call("free_space", jsonOf("path" to JsonPrimitive(dir))).long("size_bytes") } }
        return RemoteStatus(
            version = "Transmission " + (s.str("version") ?: "?").substringBefore(" ("),
            protocol = if (jsonRpc == true) "JSON-RPC 2.0" else "RPC",
            down = st.long("download_speed") ?: 0,
            up = st.long("upload_speed") ?: 0,
            downLimit = (down ?: 0) * kb,
            upLimit = (up ?: 0) * kb,
            altSpeed = alt,
            freeSpace = free ?: s.long("download_dir_free_space"),
        )
    }

    override suspend fun torrents(): List<RemoteTorrent> =
        call("torrent_get", jsonOf("fields" to JsonArray(LIST_FIELDS.map(::JsonPrimitive)))).array("torrents").mapNotNull { (it as? JsonObject)?.let(::trTorrent) }

    override suspend fun addMagnet(magnet: String, options: SendOptions) = add(options) { put("filename", JsonPrimitive(magnet)) }

    override suspend fun addTorrent(bytes: ByteArray, fileName: String, options: SendOptions) =
        add(options) { put("metainfo", JsonPrimitive(Base64.getEncoder().encodeToString(bytes))) }

    private suspend fun add(options: SendOptions, what: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        val a = call("torrent_add", buildJsonObject {
            what()
            put("paused", JsonPrimitive(options.paused))
            if (options.folder.isNotBlank()) put("download_dir", JsonPrimitive(options.folder.trim()))
            if (options.label.isNotBlank()) put("labels", JsonArray(listOf(JsonPrimitive(options.label.trim()))))
            if (options.sequential) put("sequential_download", JsonPrimitive(true))
        })
        if (!a.containsKey("torrent_added") && !a.containsKey("torrent_duplicate")) throw SeedboxException(Texts.get("search.seedbox.tr.notAdded"))
    }

    override suspend fun start(hashes: List<String>) {
        call("torrent_start", ids(hashes))
    }

    override suspend fun stop(hashes: List<String>) {
        call("torrent_stop", ids(hashes))
    }

    override suspend fun remove(hashes: List<String>, deleteFiles: Boolean) {
        call("torrent_remove", jsonOf("ids" to JsonArray(hashes.map(::JsonPrimitive)), "delete_local_data" to JsonPrimitive(deleteFiles)))
    }

    override suspend fun recheck(hashes: List<String>) {
        call("torrent_verify", ids(hashes))
    }

    override suspend fun reannounce(hashes: List<String>) {
        call("torrent_reannounce", ids(hashes))
    }

    override suspend fun setTorrentLimits(hashes: List<String>, down: Long, up: Long) {
        call("torrent_set", buildJsonObject {
            put("ids", JsonArray(hashes.map(::JsonPrimitive)))
            put("download_limited", JsonPrimitive(down > 0))
            if (down > 0) put("download_limit", JsonPrimitive(kb(down)))
            put("upload_limited", JsonPrimitive(up > 0))
            if (up > 0) put("upload_limit", JsonPrimitive(kb(up)))
        })
    }

    override suspend fun setGlobalLimits(down: Long, up: Long) {
        // as in qBittorrent, the limits in force are set: the alternative ones while « tortue » is on
        if (call("session_get", jsonOf("fields" to JsonArray(listOf(JsonPrimitive("alt_speed_enabled"))))).bool("alt_speed_enabled") == true) {
            call("session_set", buildJsonObject {
                if (down > 0) put("alt_speed_down", JsonPrimitive(kb(down)))
                if (up > 0) put("alt_speed_up", JsonPrimitive(kb(up)))
            })
            return
        }
        call("session_set", buildJsonObject {
            put("speed_limit_down_enabled", JsonPrimitive(down > 0))
            if (down > 0) put("speed_limit_down", JsonPrimitive(kb(down)))
            put("speed_limit_up_enabled", JsonPrimitive(up > 0))
            if (up > 0) put("speed_limit_up", JsonPrimitive(kb(up)))
        })
    }

    override suspend fun setAltSpeed(on: Boolean) {
        call("session_set", buildJsonObject { put("alt_speed_enabled", JsonPrimitive(on)) })
    }

    private suspend fun one(hash: String, vararg fields: String): JsonObject =
        call("torrent_get", jsonOf("ids" to JsonArray(listOf(JsonPrimitive(hash))), "fields" to JsonArray(fields.map(::JsonPrimitive))))
            .array("torrents").firstOrNull() as? JsonObject ?: throw SeedboxException(Texts.get("search.remote.noTorrent", "Transmission"))

    override suspend fun files(hash: String): List<RemoteFile> {
        val t = one(hash, "files", "file_stats")
        val stats = t.array("file_stats")
        return t.array("files").mapIndexedNotNull { i, e ->
            val f = e as? JsonObject ?: return@mapIndexedNotNull null
            val st = stats.getOrNull(i) as? JsonObject
            val size = f.long("length") ?: 0
            val done = f.long("bytes_completed") ?: 0
            val prio = when {
                st?.bool("wanted") == false -> RemotePriority.SKIP
                (st?.int("priority") ?: 0) > 0 -> RemotePriority.HIGH
                (st?.int("priority") ?: 0) < 0 -> RemotePriority.LOW
                else -> RemotePriority.NORMAL
            }
            RemoteFile(i, f.str("name").orEmpty(), size, if (size > 0) done.toDouble() / size else 1.0, prio)
        }
    }

    override suspend fun setPriority(hash: String, indexes: List<Int>, priority: RemotePriority) {
        val list = JsonArray(indexes.map(::JsonPrimitive))
        call("torrent_set", buildJsonObject {
            put("ids", JsonArray(listOf(JsonPrimitive(hash))))
            if (priority == RemotePriority.SKIP) {
                put("files_unwanted", list)
            } else {
                put("files_wanted", list)
                put(
                    when (priority) {
                        RemotePriority.HIGH -> "priority_high"
                        RemotePriority.LOW -> "priority_low"
                        else -> "priority_normal"
                    },
                    list,
                )
            }
        })
    }

    override suspend fun trackers(hash: String): List<RemoteTracker> = one(hash, "tracker_stats").array("tracker_stats").mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        RemoteTracker(
            o.str("announce").orEmpty(),
            when {
                // « last_announce_succeeded » is false too for a tracker never asked yet
                o.bool("has_announced") == false -> RemoteTrackerState.NOT_CONTACTED

                o.bool("last_announce_succeeded") == true -> RemoteTrackerState.WORKING

                else -> RemoteTrackerState.NOT_WORKING
            },
            (o.int("leecher_count") ?: 0).coerceAtLeast(0),
            (o.int("seeder_count") ?: 0).coerceAtLeast(0),
            o.str("last_announce_result").orEmpty(),
        )
    }

    override suspend fun peers(hash: String): List<RemotePeer> = one(hash, "peers").array("peers").mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        RemotePeer(
            "${o.str("address").orEmpty()}:${o.int("port") ?: 0}",
            o.str("client_name").orEmpty(),
            o.double("progress") ?: 0.0,
            o.long("rate_to_client") ?: 0,
            o.long("rate_to_peer") ?: 0,
            o.str("flag_str").orEmpty(),
        )
    }

    companion object {
        const val SESSION = "X-Transmission-Session-Id"
        const val RPC_VERSION = "X-Transmission-Rpc-Version"

        val LIST_FIELDS = listOf(
            "hash_string", "name", "total_size", "size_when_done", "percent_done", "rate_download", "rate_upload", "status", "error",
            "error_string", "eta", "peers_getting_from_us", "peers_sending_to_us", "upload_ratio", "added_date", "labels",
            "metadata_percent_complete",
        )

        private fun kb(bytes: Long) = (bytes + 999) / 1000
    }
}

/** One torrent of « torrent_get », or null without a hash. */
internal fun trTorrent(o: JsonObject): RemoteTorrent? {
    val hash = o.str("hash_string") ?: return null
    val failed = o.int0("error") != 0
    return RemoteTorrent(
        hash = hash,
        name = o.str("name").orEmpty(),
        size = o.long("size_when_done") ?: o.long0("total_size"),
        progress = o.double0("percent_done"),
        down = o.long0("rate_download"),
        up = o.long0("rate_upload"),
        state = if (failed) RemoteState.ERROR else trState(o.int("status") ?: -1, o.double("metadata_percent_complete") ?: 1.0),
        eta = o.long("eta")?.takeIf { it >= 0 },
        peers = o.int0("peers_getting_from_us"),
        seeds = o.int0("peers_sending_to_us"),
        ratio = o.double0("upload_ratio").coerceAtLeast(0.0),
        addedOn = o.long0("added_date"),
        category = trLabel(o),
        error = if (failed) o.str("error_string").orEmpty() else "",
    )
}

/** The first label: the page shows it as the category. */
private fun trLabel(o: JsonObject): String = (o.array("labels").firstOrNull() as? JsonPrimitive)?.content.orEmpty()

/** A JSON object of these pairs. */
internal fun jsonOf(vararg pairs: Pair<String, JsonElement>) = JsonObject(mapOf(*pairs))

/** The X-Transmission-Rpc-Version header (« 6.0.0 » and later) means JSON-RPC 2.0; without it, the older protocol. */
internal fun speaksJsonRpc(header: String?): Boolean = (header?.substringBefore('.')?.trim()?.toIntOrNull() ?: 0) >= JSON_RPC_MAJOR

private const val JSON_RPC_MAJOR = 6

/** Transmission's « status »: 0 stopped, 1 queued to check, 2 checking, 3 queued to download, 4 downloading, 5 queued to seed, 6 seeding. */
internal fun trState(status: Int, metadata: Double): RemoteState = when (status) {
    0 -> RemoteState.STOPPED
    1, 2 -> RemoteState.CHECKING
    3, 5 -> RemoteState.QUEUED
    4 -> if (metadata < 1.0) RemoteState.METADATA else RemoteState.DOWNLOADING
    6 -> RemoteState.SEEDING
    else -> RemoteState.UNKNOWN
}

/**
 * The older protocol's names for the new snake_case ones: camelCase for torrent fields, kebab-case
 * for session settings and request arguments (as rpc-spec.md of Transmission 4.0 lists them).
 */
internal val LEGACY_NAMES = mapOf(
    "hash_string" to "hashString", "total_size" to "totalSize", "size_when_done" to "sizeWhenDone", "percent_done" to "percentDone",
    "rate_download" to "rateDownload", "rate_upload" to "rateUpload", "error_string" to "errorString",
    "peers_getting_from_us" to "peersGettingFromUs", "peers_sending_to_us" to "peersSendingToUs", "upload_ratio" to "uploadRatio",
    "added_date" to "addedDate", "metadata_percent_complete" to "metadataPercentComplete", "file_stats" to "fileStats",
    "bytes_completed" to "bytesCompleted", "tracker_stats" to "trackerStats", "last_announce_succeeded" to "lastAnnounceSucceeded",
    "last_announce_result" to "lastAnnounceResult", "leecher_count" to "leecherCount", "seeder_count" to "seederCount",
    "client_name" to "clientName", "rate_to_client" to "rateToClient", "rate_to_peer" to "rateToPeer", "flag_str" to "flagStr",
    "download_limit" to "downloadLimit", "download_limited" to "downloadLimited", "upload_limit" to "uploadLimit",
    "upload_limited" to "uploadLimited", "sequential_download" to "sequentialDownload",
    "delete_local_data" to "delete-local-data", "files_wanted" to "files-wanted", "files_unwanted" to "files-unwanted",
    "priority_high" to "priority-high", "priority_normal" to "priority-normal", "priority_low" to "priority-low",
    "download_dir" to "download-dir", "download_dir_free_space" to "download-dir-free-space",
    "speed_limit_down" to "speed-limit-down", "speed_limit_down_enabled" to "speed-limit-down-enabled",
    "speed_limit_up" to "speed-limit-up", "speed_limit_up_enabled" to "speed-limit-up-enabled",
    "alt_speed_enabled" to "alt-speed-enabled", "alt_speed_down" to "alt-speed-down", "alt_speed_up" to "alt-speed-up",
    "download_speed" to "downloadSpeed", "upload_speed" to "uploadSpeed",
    "torrent_added" to "torrent-added", "torrent_duplicate" to "torrent-duplicate",
    "has_announced" to "hasAnnounced", "size_bytes" to "size-bytes",
)

private val MODERN_NAMES = LEGACY_NAMES.entries.associate { (k, v) -> v to k }

/** Keys and field names (« fields » values) into the older protocol's names. */
internal fun toLegacy(e: JsonElement): JsonElement = rename(e, LEGACY_NAMES)

/** The older protocol's answer with the new names. */
internal fun fromLegacy(e: JsonElement): JsonElement = rename(e, MODERN_NAMES)

private fun rename(e: JsonElement, names: Map<String, String>): JsonElement = when (e) {
    is JsonObject -> JsonObject(
        e.entries.associate { (k, v) ->
            // the names asked in « fields » are renamed too; any other string (a label, a hash) never
            val renamed = if (k == "fields" && v is JsonArray) JsonArray(v.map { f -> (f as? JsonPrimitive)?.let { JsonPrimitive(names[it.content] ?: it.content) } ?: f }) else rename(v, names)
            (names[k] ?: k) to renamed
        },
    )

    is JsonArray -> JsonArray(e.map { rename(it, names) })

    else -> e
}
