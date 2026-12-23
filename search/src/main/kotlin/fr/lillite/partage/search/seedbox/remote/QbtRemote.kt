package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.seedbox.QbittorrentClient
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxException
import fr.lillite.partage.search.seedbox.SendOptions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/**
 * LE-41: qBittorrent's Web API 2.x (and Partage P2P's own, LE-43). Since Web API 2.11 (qBittorrent
 * 5.0) a torrent is started and stopped by torrents/start and torrents/stop; before, by
 * torrents/resume and torrents/pause: the version is read once and the right pair is used.
 * Signing in, the session cookie (SID or QBT_SID_<port>), the Referer and an API key when one is
 * given are those of the seedbox sending ([QbittorrentClient]).
 */
@Suppress("TooManyFunctions") // one function per verb of the RemoteClient contract
internal class QbtRemote(config: SeedboxConfig, base: HttpUrl, http: OkHttpClient) : RemoteClient {
    private val api = QbittorrentClient(config, base, http)
    private var webApi: List<Int>? = null

    private suspend fun get(path: String, query: Map<String, String> = emptyMap()) = api.request(path, null, query)

    private suspend fun post(path: String, vararg form: Pair<String, String>) =
        api.request(path, FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())

    private suspend fun json(path: String, query: Map<String, String> = emptyMap()): kotlinx.serialization.json.JsonElement {
        // the call's own errors (password, certificate, unreachable) are kept as they are; only the parsing is said here
        val text = get(path, query)
        return runCatching { Json.parseToJsonElement(text) }.getOrElse { throw SeedboxException(Texts.get("search.remote.unreadable", "qBittorrent", path), it) }
    }

    override val priorities = listOf(RemotePriority.SKIP, RemotePriority.NORMAL, RemotePriority.HIGH)

    /** Web API version as numbers (« 2.11.4 » → [2, 11, 4]), read once. */
    private suspend fun webApi(): List<Int> = webApi ?: get("app/webapiVersion").trim().split('.').map { it.toIntOrNull() ?: 0 }.also { webApi = it }

    /** qBittorrent 5.0 renamed pause/resume (Web API 2.11). */
    internal suspend fun startStopNames(): Pair<String, String> =
        if (compareVersions(webApi(), listOf(2, 11)) >= 0) "torrents/start" to "torrents/stop" else "torrents/resume" to "torrents/pause"

    override suspend fun status(): RemoteStatus {
        val version = get("app/version").trim()
        val t = json("transfer/info").jsonObject
        val alt = optional { get("transfer/speedLimitsMode").trim() == "1" } ?: false
        val free = optional { json("sync/maindata", mapOf("rid" to "0")).jsonObject["server_state"]?.jsonObject?.long("free_space_on_disk") }
        return RemoteStatus(
            version = "qBittorrent $version",
            down = t.long("dl_info_speed") ?: 0,
            up = t.long("up_info_speed") ?: 0,
            downLimit = (t.long("dl_rate_limit") ?: 0).coerceAtLeast(0),
            upLimit = (t.long("up_rate_limit") ?: 0).coerceAtLeast(0),
            altSpeed = alt,
            freeSpace = free,
        )
    }

    override suspend fun torrents(): List<RemoteTorrent> = json("torrents/info").jsonArray.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        RemoteTorrent(
            hash = o.str("hash") ?: return@mapNotNull null,
            name = o.str("name").orEmpty(),
            size = o.long("size") ?: o.long("total_size") ?: 0,
            progress = o.double("progress") ?: 0.0,
            down = o.long("dlspeed") ?: 0,
            up = o.long("upspeed") ?: 0,
            state = qbtState(o.str("state").orEmpty()),
            // 8640000 s (100 days) is qBittorrent's « infinite »
            eta = o.long("eta")?.takeIf { it in 0 until QBT_INFINITE },
            peers = o.int("num_leechs") ?: 0,
            seeds = o.int("num_seeds") ?: 0,
            ratio = o.double("ratio") ?: 0.0,
            addedOn = o.long("added_on") ?: 0,
            category = o.str("category").orEmpty(),
        )
    }

    // already there counts as added: nothing to do on the client
    override suspend fun addMagnet(magnet: String, options: SendOptions) {
        api.sendMagnet(magnet, options)
    }

    override suspend fun addTorrent(bytes: ByteArray, fileName: String, options: SendOptions) {
        api.sendTorrent(bytes, fileName, options)
    }

    override suspend fun start(hashes: List<String>) {
        post(startStopNames().first, "hashes" to hashes.joinToString("|"))
    }

    override suspend fun stop(hashes: List<String>) {
        post(startStopNames().second, "hashes" to hashes.joinToString("|"))
    }

    override suspend fun remove(hashes: List<String>, deleteFiles: Boolean) {
        post("torrents/delete", "hashes" to hashes.joinToString("|"), "deleteFiles" to deleteFiles.toString())
    }

    override suspend fun recheck(hashes: List<String>) {
        post("torrents/recheck", "hashes" to hashes.joinToString("|"))
    }

    override suspend fun reannounce(hashes: List<String>) {
        post("torrents/reannounce", "hashes" to hashes.joinToString("|"))
    }

    override suspend fun setTorrentLimits(hashes: List<String>, down: Long, up: Long) {
        val h = hashes.joinToString("|")
        post("torrents/setDownloadLimit", "hashes" to h, "limit" to down.coerceAtLeast(0).toString())
        post("torrents/setUploadLimit", "hashes" to h, "limit" to up.coerceAtLeast(0).toString())
    }

    override suspend fun setGlobalLimits(down: Long, up: Long) {
        post("transfer/setDownloadLimit", "limit" to down.coerceAtLeast(0).toString())
        post("transfer/setUploadLimit", "limit" to up.coerceAtLeast(0).toString())
    }

    override suspend fun setAltSpeed(on: Boolean) {
        // the API only toggles: read first, so that asking twice never turns it back
        if ((get("transfer/speedLimitsMode").trim() == "1") != on) post("transfer/toggleSpeedLimitsMode")
    }

    override suspend fun files(hash: String): List<RemoteFile> = json("torrents/files", mapOf("hash" to hash)).jsonArray.mapIndexedNotNull { i, e ->
        val o = e as? JsonObject ?: return@mapIndexedNotNull null
        RemoteFile(o.int("index") ?: i, o.str("name").orEmpty(), o.long("size") ?: 0, o.double("progress") ?: 0.0, qbtPriority(o.int("priority") ?: 1))
    }

    override suspend fun setPriority(hash: String, indexes: List<Int>, priority: RemotePriority) {
        post("torrents/filePrio", "hash" to hash, "id" to indexes.joinToString("|"), "priority" to qbtPriorityValue(priority).toString())
    }

    override suspend fun trackers(hash: String): List<RemoteTracker> = json("torrents/trackers", mapOf("hash" to hash)).jsonArray.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val url = o.str("url").orEmpty()
        // « ** [DHT] ** », « ** [PeX] ** », « ** [LSD] **  »: not trackers
        if (url.startsWith("**")) return@mapNotNull null
        RemoteTracker(url, qbtTrackerState(o.int("status")), o.int("num_peers") ?: 0, o.int("num_seeds") ?: 0, o.str("msg").orEmpty())
    }

    override suspend fun peers(hash: String): List<RemotePeer> {
        val peers = json("sync/torrentPeers", mapOf("hash" to hash, "rid" to "0")).jsonObject["peers"] as? JsonObject ?: return emptyList()
        return peers.map { (key, v) ->
            val o = v.jsonObject
            RemotePeer(key, o.str("client").orEmpty(), o.double("progress") ?: 0.0, o.long("dl_speed") ?: 0, o.long("up_speed") ?: 0, o.str("flags").orEmpty())
        }
    }

    private companion object {
        const val QBT_INFINITE = 8_640_000L
    }
}

/** qBittorrent's states (4.x and 5.x names). */
internal fun qbtState(s: String): RemoteState = when (s) {
    "downloading", "forcedDL" -> RemoteState.DOWNLOADING
    "uploading", "forcedUP" -> RemoteState.SEEDING
    "pausedDL", "pausedUP", "stoppedDL", "stoppedUP" -> RemoteState.STOPPED
    "queuedDL", "queuedUP" -> RemoteState.QUEUED
    "checkingDL", "checkingUP", "checkingResumeData", "allocating" -> RemoteState.CHECKING
    "stalledDL", "stalledUP" -> RemoteState.STALLED
    "metaDL", "forcedMetaDL" -> RemoteState.METADATA
    "moving" -> RemoteState.MOVING
    "error", "missingFiles" -> RemoteState.ERROR
    else -> RemoteState.UNKNOWN
}

/** qBittorrent's file priorities: 0 skip, 1 normal, 6 high, 7 highest. */
internal fun qbtPriority(p: Int): RemotePriority = when {
    p <= 0 -> RemotePriority.SKIP
    p >= 6 -> RemotePriority.HIGH
    else -> RemotePriority.NORMAL
}

internal fun qbtPriorityValue(p: RemotePriority): Int = when (p) {
    RemotePriority.SKIP -> 0
    RemotePriority.LOW, RemotePriority.NORMAL -> 1
    RemotePriority.HIGH -> 6
}

/** Compares dotted versions: [2, 11, 4] against [2, 11] gives 0 or more. */
internal fun compareVersions(a: List<Int>, b: List<Int>): Int {
    for (i in 0 until maxOf(a.size, b.size)) {
        val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (d != 0) return d
    }
    return 0
}


/** torrents/trackers « status »: 0 disabled, 1 not contacted, 2 working, 3 updating, 4 not working. */
internal fun qbtTrackerState(status: Int?): RemoteTrackerState = when (status) {
    0 -> RemoteTrackerState.DISABLED
    1 -> RemoteTrackerState.NOT_CONTACTED
    2 -> RemoteTrackerState.WORKING
    3 -> RemoteTrackerState.UPDATING
    4 -> RemoteTrackerState.NOT_WORKING
    else -> RemoteTrackerState.UNKNOWN
}
