package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.Encryption
import fr.lillite.partage.bittorrent.ProxyType
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** One qBittorrent preference tied to the app's setting of the same meaning (LE-15). */
class QbtPref(
    val key: String,
    val read: (BtSettings) -> JsonElement,
    val write: ((BtSettings, JsonElement) -> BtSettings)? = null,
)

/**
 * app/preferences and app/setPreferences (LE-15). Every qBittorrent preference the app has an
 * equivalent for is read from and written to that setting; the others are answered with
 * qBittorrent's default and ignored when written ([ignored] names them for the log).
 */
object QbtPrefs {
    /** A read-only one ([set] null): shown as the app has it, never changed from outside. */
    private fun bool(key: String, get: (BtSettings) -> Boolean, set: ((BtSettings, Boolean) -> BtSettings)? = null) =
        QbtPref(key, { JsonPrimitive(get(it)) }, set?.let { w -> { s, v -> v.jsonPrimitive.booleanOrNull?.let { w(s, it) } ?: s } })

    private fun int(key: String, get: (BtSettings) -> Int, set: ((BtSettings, Int) -> BtSettings)? = null) =
        QbtPref(key, { JsonPrimitive(get(it)) }, set?.let { w -> { s, v -> v.jsonPrimitive.intOrNull?.let { w(s, it) } ?: s } })

    /** A limit in bytes per second, where qBittorrent writes 0 for « none ». */
    private fun rate(key: String, get: (BtSettings) -> Int, set: (BtSettings, Int) -> BtSettings) =
        int(key, { get(it).coerceAtLeast(0) }, { s, v -> set(s, v.coerceAtLeast(0)) })

    private val encryption = QbtPref(
        "encryption",
        { JsonPrimitive(encryptionCode(it.encryption)) },
        { s, v ->
            when (v.jsonPrimitive.intOrNull) {
                0 -> s.copy(encryption = Encryption.PREFERRED)
                1 -> s.copy(encryption = Encryption.REQUIRED)
                2 -> s.copy(encryption = Encryption.DISABLED)
                else -> s
            }
        },
    )

    private val proxyType = QbtPref(
        "proxy_type",
        { JsonPrimitive(proxyName(it.proxyType)) },
    )

    private fun encryptionCode(e: Encryption) = when (e) {
        Encryption.PREFERRED -> 0
        Encryption.REQUIRED -> 1
        Encryption.DISABLED -> 2
    }

    // the app's I2P proxy is its own router, not a proxy qBittorrent knows
    private fun proxyName(p: ProxyType) = when (p) {
        ProxyType.NONE, ProxyType.I2P -> "None"
        ProxyType.SOCKS4 -> "SOCKS4"
        ProxyType.SOCKS5 -> "SOCKS5"
        ProxyType.HTTP -> "HTTP"
    }

    private val ratio = QbtPref(
        "max_ratio",
        { JsonPrimitive(if (it.shareRatioLimit > 0) it.shareRatioLimit.toDouble() else -1.0) },
        { s, v -> v.jsonPrimitive.doubleOrNull?.let { s.copy(shareRatioLimit = if (it < 0) 0f else it.toFloat()) } ?: s },
    )

    /** In the order qBittorrent lists them; the app's setting keeps its own bounds. */
    val all: List<QbtPref> = listOf(
        int("listen_port", { it.listenPort }, { s, v -> s.copy(listenPort = v.coerceIn(0, 65_535)) }),
        bool("random_port", { it.randomPortOnStart }, { s, v -> s.copy(randomPortOnStart = v) }),
        bool("upnp", { it.upnp && it.natpmp }, { s, v -> s.copy(upnp = v, natpmp = v) }),
        int("max_connec", { it.connectionsLimit }, { s, v -> s.copy(connectionsLimit = v) }),
        int("max_connec_per_torrent", { it.connectionsPerTorrent }, { s, v -> s.copy(connectionsPerTorrent = v) }),
        int("max_uploads", { it.uploadSlots }, { s, v -> s.copy(uploadSlots = v) }),
        int("max_uploads_per_torrent", { it.uploadSlotsPerTorrent }, { s, v -> s.copy(uploadSlotsPerTorrent = v) }),
        rate("dl_limit", { it.downloadLimit }, { s, v -> s.copy(downloadLimit = v) }),
        rate("up_limit", { it.uploadLimit }, { s, v -> s.copy(uploadLimit = v) }),
        rate("alt_dl_limit", { it.altDownloadLimit }, { s, v -> s.copy(altDownloadLimit = v) }),
        rate("alt_up_limit", { it.altUploadLimit }, { s, v -> s.copy(altUploadLimit = v) }),
        bool("scheduler_enabled", { it.schedule.enabled }, { s, v -> s.copy(schedule = s.schedule.copy(enabled = v)) }),
        bool("limit_lan_peers", { it.limitLanPeers }, { s, v -> s.copy(limitLanPeers = v) }),
        bool("limit_tcp_overhead", { it.rateLimitIpOverhead }, { s, v -> s.copy(rateLimitIpOverhead = v) }),
        bool("dht", { it.dht }, { s, v -> s.copy(dht = v) }),
        bool("pex", { it.pex }, { s, v -> s.copy(pex = v) }),
        bool("lsd", { it.lsd }, { s, v -> s.copy(lsd = v) }),
        encryption,
        bool("anonymous_mode", { it.anonymousMode }, { s, v -> s.copy(anonymousMode = v) }),
        bool("queueing_enabled", { it.queueing }, { s, v -> s.copy(queueing = v) }),
        int("max_active_downloads", { it.activeDownloads }, { s, v -> s.copy(activeDownloads = v) }),
        int("max_active_uploads", { it.activeSeeds }, { s, v -> s.copy(activeSeeds = v) }),
        int("max_active_torrents", { it.activeLimit }, { s, v -> s.copy(activeLimit = v) }),
        bool("dont_count_slow_torrents", { it.ignoreSlowTorrents }, { s, v -> s.copy(ignoreSlowTorrents = v) }),
        int("slow_torrent_dl_rate_threshold", { it.slowDownRate / 1024 }, { s, v -> s.copy(slowDownRate = BtSettings.rateBytes(v.toLong())) }),
        int("slow_torrent_ul_rate_threshold", { it.slowUpRate / 1024 }, { s, v -> s.copy(slowUpRate = BtSettings.rateBytes(v.toLong())) }),
        bool("max_ratio_enabled", { it.shareRatioLimit > 0 }, { s, v -> if (v) s else s.copy(shareRatioLimit = 0f) }),
        ratio,
        bool("max_seeding_time_enabled", { it.seedTimeLimitMinutes > 0 }, { s, v -> if (v) s else s.copy(seedTimeLimitMinutes = 0) }),
        int("max_seeding_time", { if (it.seedTimeLimitMinutes > 0) it.seedTimeLimitMinutes else -1 }, { s, v -> s.copy(seedTimeLimitMinutes = v.coerceAtLeast(0)) }),
        proxyType,
        QbtPref("proxy_ip", { JsonPrimitive(it.proxyHost) }),
        QbtPref("proxy_port", { JsonPrimitive(it.proxyPort) }),
        bool("add_trackers_enabled", { it.addFallbackTrackers }, { s, v -> s.copy(addFallbackTrackers = v) }),
        bool("announce_to_all_trackers", { it.announceToAllTrackers }, { s, v -> s.copy(announceToAllTrackers = v) }),
        bool("announce_to_all_tiers", { it.announceToAllTiers }, { s, v -> s.copy(announceToAllTiers = v) }),
        bool("preallocate_all", { it.preallocate }, { s, v -> s.copy(preallocate = v) }),
        bool("incomplete_files_ext", { it.organize.partSuffix }, { s, v -> s.copy(organize = s.organize.copy(partSuffix = v)) }),
        bool("temp_path_enabled", { it.organize.incompleteFolder.isNotBlank() }),
        QbtPref("temp_path", { JsonPrimitive(it.organize.incompleteFolder) }),
        bool("recheck_completed_torrents", { it.recheckOnCompletion }, { s, v -> s.copy(recheckOnCompletion = v) }),
        bool("validate_https_tracker_certificate", { it.validateHttpsTrackers }, { s, v -> s.copy(validateHttpsTrackers = v) }),
        bool("ssrf_mitigation", { it.ssrfMitigation }, { s, v -> s.copy(ssrfMitigation = v) }),
        int("max_concurrent_http_announces", { it.maxConcurrentHttpAnnounces }, { s, v -> s.copy(maxConcurrentHttpAnnounces = v) }),
        int("stop_tracker_timeout", { it.stopTrackerTimeout }, { s, v -> s.copy(stopTrackerTimeout = v) }),
        int("peer_turnover", { it.peerTurnover }, { s, v -> s.copy(peerTurnover = v) }),
        int("peer_turnover_cutoff", { it.peerTurnoverCutoff }, { s, v -> s.copy(peerTurnoverCutoff = v) }),
        int("peer_turnover_interval", { it.peerTurnoverIntervalSeconds }, { s, v -> s.copy(peerTurnoverIntervalSeconds = v) }),
        int("request_queue_size", { it.maxOutRequestQueue }, { s, v -> s.copy(maxOutRequestQueue = v) }),
        int("send_buffer_watermark", { it.sendBufferKiB }, { s, v -> s.copy(sendBufferKiB = v) }),
        int("send_buffer_low_watermark", { it.sendBufferLowKiB }, { s, v -> s.copy(sendBufferLowKiB = v) }),
        int("send_buffer_watermark_factor", { it.sendBufferFactor }, { s, v -> s.copy(sendBufferFactor = v) }),
        int("file_pool_size", { it.filePoolSize }, { s, v -> s.copy(filePoolSize = v) }),
        int("checking_memory_use", { it.checkingMemBlocks * 16 / 1024 }),
        int("hashing_threads", { it.hashingThreads }, { s, v -> s.copy(hashingThreads = v) }),
        int("async_io_threads", { it.aioThreads }, { s, v -> s.copy(aioThreads = v) }),
        int("save_resume_data_interval", { it.resumeSaveIntervalMinutes }, { s, v -> s.copy(resumeSaveIntervalMinutes = v) }),
        bool("enable_multi_connections_from_same_ip", { it.multipleConnectionsPerIp }, { s, v -> s.copy(multipleConnectionsPerIp = v) }),
        int("outgoing_ports_min", { it.outgoingPortMin }, { s, v -> s.copy(outgoingPortMin = v) }),
        int("outgoing_ports_max", { if (it.outgoingPortCount > 0) it.outgoingPortMin + it.outgoingPortCount - 1 else 0 }),
        bool("upnp_lease_duration_enabled", { it.upnpLeaseSeconds > 0 }),
        int("upnp_lease_duration", { it.upnpLeaseSeconds }, { s, v -> s.copy(upnpLeaseSeconds = v) }),
        int("peer_tos", { it.peerDscp shl 2 }),
        int("socket_backlog_size", { it.listenQueueSize }, { s, v -> s.copy(listenQueueSize = v) }),
        int("connection_speed", { it.connectionsPerSecond }, { s, v -> s.copy(connectionsPerSecond = v) }),
        bool("block_peers_on_privileged_ports", { it.blockPrivilegedPorts }, { s, v -> s.copy(blockPrivilegedPorts = v) }),
    )

    private val byKey = all.associateBy { it.key }

    /** Keys a qBittorrent client may send that the app has nothing for. */
    fun ignored(keys: Set<String>): Set<String> = keys - byKey.filterValues { it.write != null }.keys - LOCAL_KEYS

    /** The whole preferences object: the app's values, plus [extra] (save path, web UI port…). */
    fun read(s: BtSettings, extra: Map<String, JsonElement>): JsonObject = JsonObject(all.associate { it.key to it.read(s) } + extra)

    fun apply(s: BtSettings, values: JsonObject): BtSettings = values.entries.fold(s) { acc, (k, v) ->
        byKey[k]?.write?.let { w -> runCatching { w(acc, v) }.getOrDefault(acc) } ?: acc
    }

    /** Written elsewhere than the BitTorrent settings (by [QbtAppRoutes]). */
    val LOCAL_KEYS = setOf("save_path")
}
