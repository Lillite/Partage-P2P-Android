package fr.lillite.partage.bittorrent

import kotlinx.serialization.Serializable
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.choking_algorithm_t
import org.libtorrent4j.swig.settings_pack.enc_level
import org.libtorrent4j.swig.settings_pack.enc_policy
import org.libtorrent4j.swig.settings_pack.int_types
import org.libtorrent4j.swig.settings_pack.seed_choking_algorithm_t
import org.libtorrent4j.swig.settings_pack.string_types

@Serializable
enum class Encryption {
    /** Never encrypt: only for networks that block encrypted traffic. */
    DISABLED,
    /** Encrypt when the peer supports it, accept plain peers too: the most peers. */
    PREFERRED,
    /** Only encrypted connections: fewer peers, harder to throttle or inspect. */
    REQUIRED,
}

/**
 * How libtorrent reads and writes the files. Memory-mapped files (libtorrent's mmap back-end)
 * are not offered: on Android's shared storage (FUSE) a fault on a mapped page kills the app.
 */
@Serializable
enum class DiskIo {
    /** pread/pwrite on a pool of threads ([BtSettings.aioThreads], [BtSettings.hashingThreads]). */
    PREAD,
    /** Portable C file functions on one thread: slower, kept as a fallback. */
    POSIX,
}

@Serializable
enum class ProxyType { NONE, SOCKS4, SOCKS5, HTTP, I2P }

@Serializable
enum class IpVersion { BOTH, IPV4, IPV6 }

/** How upload slots are given out while downloading. */
@Serializable
enum class Choker { FIXED_SLOTS, RATE_BASED }

/** How upload slots are given out while seeding. */
@Serializable
enum class SeedChoker { ROUND_ROBIN, FASTEST_UPLOAD, ANTI_LEECH }

/** Bandwidth sharing between TCP and uTP peers. */
@Serializable
enum class MixedMode { PREFER_TCP, PEER_PROPORTIONAL }

/**
 * Ready-made sets of values. A profile fills every field; the user can then change
 * any of them one by one. [MAX_SPEED] is sized for recent high-end phones
 * (8 GB of RAM or more, fast UFS storage, Wi-Fi 6/7).
 */
@Serializable
enum class BtProfile(val label: String) {
    MAX_SPEED("Vitesse maximale"),
    BALANCED("Équilibré"),
    BATTERY("Économie de batterie"),
    MOBILE_DATA("Données mobiles"),
    POOR_LINK("Connexion instable");

    companion object {
        /** Best starting profile for a phone with this much memory. */
        fun recommended(totalRamBytes: Long): BtProfile =
            if (totalRamBytes >= 7L * 1024 * 1024 * 1024) MAX_SPEED else BALANCED
    }
}

/**
 * Every engine setting the app exposes. Rates are in bytes per second, 0 = unlimited.
 * Converted to a libtorrent settings pack by [toSettingsPack]; [rawOverrides] lets an
 * expert set any other libtorrent setting by its name.
 */
@Serializable
data class BtSettings(
    val profile: BtProfile = BtProfile.BALANCED,

    // Connection
    val listenPort: Int = 0,
    val randomPortOnStart: Boolean = false,
    val upnp: Boolean = true,
    val natpmp: Boolean = true,
    val showNatErrors: Boolean = false,
    val tcpIncoming: Boolean = true,
    val tcpOutgoing: Boolean = true,
    val utpIncoming: Boolean = true,
    val utpOutgoing: Boolean = true,
    val mixedMode: MixedMode = MixedMode.PREFER_TCP,
    val ipVersion: IpVersion = IpVersion.BOTH,
    /** Network interface name or address to bind to (for example a VPN's `tun0`); empty = all. */
    val networkInterface: String = "",
    val seedingOutgoingConnections: Boolean = true,
    val connectionsLimit: Int = 500,
    val connectionsPerTorrent: Int = 200,
    val uploadSlots: Int = 20,
    val uploadSlotsPerTorrent: Int = 8,
    val connectionsPerSecond: Int = 30,
    val peerConnectTimeout: Int = 10,
    val peerTimeout: Int = 120,
    val requestTimeout: Int = 30,
    val multipleConnectionsPerIp: Boolean = false,
    val blockPrivilegedPorts: Boolean = false,

    // Peer discovery
    val dht: Boolean = true,
    /** Crawl the DHT (BEP 51) and fetch metadata (BEP 9) to build a local search index. */
    val dhtIndexer: Boolean = false,
    /** Let the indexer run on mobile data too (off: Wi-Fi only, to spare the data plan and battery). */
    val dhtIndexerOnMobile: Boolean = false,
    val dhtBootstrapNodes: List<String> = DHT_ROUTERS,
    val dhtExtendedRoutingTable: Boolean = true,
    val dhtMaxPeersReply: Int = 100,
    val dhtSearchBranching: Int = 10,
    val dhtAggressiveLookups: Boolean = true,
    val pex: Boolean = true,
    val lsd: Boolean = true,
    val announceToAllTrackers: Boolean = true,
    val announceToAllTiers: Boolean = true,
    val preferUdpTrackers: Boolean = true,
    val numWant: Int = 200,
    val addFallbackTrackers: Boolean = true,
    val fallbackTrackersUrl: String = Trackers.LIST_URL,
    val boostBelowPeers: Int = 15,
    val boostIntervalMinutes: Int = 5,
    val reannounceOnIpChange: Boolean = true,
    val validateHttpsTrackers: Boolean = true,
    val ssrfMitigation: Boolean = true,

    // Rates
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
    val rateLimitIpOverhead: Boolean = false,
    /** Alternative limits ("turtle"), on by hand or on a timetable. Bytes per second, 0 = unlimited. */
    val altSpeed: Boolean = false,
    val altDownloadLimit: Int = 1024 * 1024,
    val altUploadLimit: Int = 256 * 1024,
    val schedule: RateSchedule = RateSchedule(),
    val choker: Choker = Choker.RATE_BASED,
    val seedChoker: SeedChoker = SeedChoker.FASTEST_UPLOAD,

    // Download and queue
    val queueing: Boolean = true,
    val activeDownloads: Int = 5,
    val activeSeeds: Int = 4,
    val activeLimit: Int = 13,
    val ignoreSlowTorrents: Boolean = true,
    val slowDownRate: Int = 4 * 1024,
    val slowUpRate: Int = 4 * 1024,
    val prioritizePartialPieces: Boolean = true,
    val pieceExtentAffinity: Boolean = true,
    val strictEndGame: Boolean = true,
    val wholePiecesThreshold: Int = 20,
    val maxOutRequestQueue: Int = 1500,
    val autoSequential: Boolean = true,
    val maxPeerlistSize: Int = 8000,

    // Disk and memory
    /** Read at engine start: changing it applies at the next start. */
    val diskIo: DiskIo = DiskIo.PREAD,
    val aioThreads: Int = 4,
    val hashingThreads: Int = 2,
    val maxQueuedDiskMiB: Int = 4,
    val checkingMemBlocks: Int = 256,
    val sendBufferKiB: Int = 1024,
    val sendBufferLowKiB: Int = 64,
    val sendBufferFactor: Int = 150,
    val filePoolSize: Int = 100,

    // Seeding
    /** Stop seeding auto-managed torrents at this ratio (1.5 = 150 %); 0 = never. */
    val shareRatioLimit: Float = 0f,
    /** Stop seeding auto-managed torrents after this many minutes; 0 = never. */
    val seedTimeLimitMinutes: Int = 0,

    // Security and privacy
    val encryption: Encryption = Encryption.PREFERRED,
    val anonymousMode: Boolean = false,
    val proxyType: ProxyType = ProxyType.NONE,
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    val proxyUser: String = "",
    val proxyPassword: String = "",
    val proxyPeers: Boolean = true,
    val proxyTrackers: Boolean = true,
    val proxyHostnames: Boolean = true,
    val applyIpFilterToTrackers: Boolean = true,
    /** Block list loaded from a file or URL (eMule .dat, PeerGuardian .p2p, CIDR). */
    val ipFilterEnabled: Boolean = false,
    val ipFilterUrl: String = "",

    // Expert
    val alertQueueSize: Int = 5000,
    /** Any libtorrent setting by name, for example `"unchoke_interval" to "10"`. */
    val rawOverrides: Map<String, String> = emptyMap(),
) {
    /** Same settings with the connection and queue values of [p], keeping the user's other choices. */
    fun withProfile(p: BtProfile): BtSettings = preset(p).let { base ->
        copy(
            profile = p,
            connectionsLimit = base.connectionsLimit, connectionsPerTorrent = base.connectionsPerTorrent,
            uploadSlots = base.uploadSlots, uploadSlotsPerTorrent = base.uploadSlotsPerTorrent,
            connectionsPerSecond = base.connectionsPerSecond, activeDownloads = base.activeDownloads,
            activeSeeds = base.activeSeeds, activeLimit = base.activeLimit, numWant = base.numWant,
            maxOutRequestQueue = base.maxOutRequestQueue, maxPeerlistSize = base.maxPeerlistSize,
            aioThreads = base.aioThreads, hashingThreads = base.hashingThreads, maxQueuedDiskMiB = base.maxQueuedDiskMiB,
            checkingMemBlocks = base.checkingMemBlocks, sendBufferKiB = base.sendBufferKiB, filePoolSize = base.filePoolSize,
            dhtSearchBranching = base.dhtSearchBranching, dhtAggressiveLookups = base.dhtAggressiveLookups,
        )
    }

    fun toSettingsPack(): SettingsPack {
        val p = SettingsPack()
        fun b(k: bool_types, v: Boolean) = p.setBoolean(k.swigValue(), v)
        fun i(k: int_types, v: Int) = p.setInteger(k.swigValue(), v)
        fun s(k: string_types, v: String) = p.setString(k.swigValue(), v)

        // Connection
        val port = listenPort.coerceIn(0, 65535)
        val host4 = networkInterface.ifBlank { "0.0.0.0" }
        val host6 = networkInterface.ifBlank { "[::]" }
        val ifaces = when (ipVersion) {
            IpVersion.BOTH -> if (networkInterface.isBlank()) "0.0.0.0:$port,[::]:$port" else "$host4:$port"
            IpVersion.IPV4 -> "$host4:$port"
            IpVersion.IPV6 -> "$host6:$port"
        }
        s(string_types.listen_interfaces, ifaces)
        if (networkInterface.isNotBlank()) s(string_types.outgoing_interfaces, networkInterface)
        b(bool_types.enable_upnp, upnp)
        b(bool_types.enable_natpmp, natpmp)
        b(bool_types.enable_incoming_tcp, tcpIncoming)
        b(bool_types.enable_outgoing_tcp, tcpOutgoing)
        b(bool_types.enable_incoming_utp, utpIncoming)
        b(bool_types.enable_outgoing_utp, utpOutgoing)
        i(int_types.mixed_mode_algorithm, mixedMode.ordinal)
        b(bool_types.seeding_outgoing_connections, seedingOutgoingConnections)
        i(int_types.connections_limit, connectionsLimit)
        i(int_types.unchoke_slots_limit, uploadSlots)
        i(int_types.connection_speed, connectionsPerSecond)
        i(int_types.torrent_connect_boost, 30)
        i(int_types.peer_connect_timeout, peerConnectTimeout)
        i(int_types.peer_timeout, peerTimeout)
        i(int_types.request_timeout, requestTimeout)
        i(int_types.piece_timeout, requestTimeout)
        b(bool_types.allow_multiple_connections_per_ip, multipleConnectionsPerIp)
        b(bool_types.no_connect_privileged_ports, blockPrivilegedPorts)
        b(bool_types.close_redundant_connections, true)
        b(bool_types.smooth_connects, true)
        i(int_types.max_failcount, 3)
        i(int_types.min_reconnect_time, 30)

        // Discovery
        b(bool_types.enable_dht, dht)
        s(string_types.dht_bootstrap_nodes, dhtBootstrapNodes.joinToString(","))
        b(bool_types.dht_extended_routing_table, dhtExtendedRoutingTable)
        i(int_types.dht_max_peers_reply, dhtMaxPeersReply)
        i(int_types.dht_search_branching, dhtSearchBranching)
        b(bool_types.dht_aggressive_lookups, dhtAggressiveLookups)
        i(int_types.dht_announce_interval, 10 * 60)
        b(bool_types.dht_restrict_routing_ips, true)
        b(bool_types.dht_restrict_search_ips, true)
        b(bool_types.enable_lsd, lsd)
        b(bool_types.announce_to_all_trackers, announceToAllTrackers)
        b(bool_types.announce_to_all_tiers, announceToAllTiers)
        b(bool_types.prefer_udp_trackers, preferUdpTrackers)
        i(int_types.num_want, numWant)
        i(int_types.max_concurrent_http_announces, 50)
        i(int_types.stop_tracker_timeout, 2)
        i(int_types.tracker_backoff, 150)
        b(bool_types.enable_ip_notifier, reannounceOnIpChange)
        b(bool_types.validate_https_trackers, validateHttpsTrackers)
        b(bool_types.ssrf_mitigation, ssrfMitigation)
        b(bool_types.allow_idna, false)

        // Rates
        i(int_types.download_rate_limit, downloadLimit.coerceAtLeast(0))
        i(int_types.upload_rate_limit, uploadLimit.coerceAtLeast(0))
        b(bool_types.rate_limit_ip_overhead, rateLimitIpOverhead)
        i(int_types.choking_algorithm, when (choker) {
            Choker.FIXED_SLOTS -> choking_algorithm_t.fixed_slots_choker
            Choker.RATE_BASED -> choking_algorithm_t.rate_based_choker
        }.swigValue())
        i(int_types.seed_choking_algorithm, when (seedChoker) {
            SeedChoker.ROUND_ROBIN -> seed_choking_algorithm_t.round_robin
            SeedChoker.FASTEST_UPLOAD -> seed_choking_algorithm_t.fastest_upload
            SeedChoker.ANTI_LEECH -> seed_choking_algorithm_t.anti_leech
        }.swigValue())

        // Queue: -1 means no limit in libtorrent.
        i(int_types.active_downloads, if (queueing) activeDownloads else -1)
        i(int_types.active_seeds, if (queueing) activeSeeds else -1)
        i(int_types.active_limit, if (queueing) activeLimit else -1)
        b(bool_types.dont_count_slow_torrents, ignoreSlowTorrents)
        i(int_types.inactive_down_rate, slowDownRate)
        i(int_types.inactive_up_rate, slowUpRate)
        i(int_types.auto_manage_interval, 15)
        b(bool_types.prioritize_partial_pieces, prioritizePartialPieces)
        b(bool_types.piece_extent_affinity, pieceExtentAffinity)
        b(bool_types.strict_end_game_mode, strictEndGame)
        i(int_types.whole_pieces_threshold, wholePiecesThreshold)
        i(int_types.max_out_request_queue, maxOutRequestQueue)
        b(bool_types.auto_sequential, autoSequential)
        i(int_types.max_peerlist_size, maxPeerlistSize)
        i(int_types.max_paused_peerlist_size, maxPeerlistSize / 4)

        // Disk and memory
        i(int_types.aio_threads, aioThreads)
        i(int_types.hashing_threads, hashingThreads)
        i(int_types.max_queued_disk_bytes, maxQueuedDiskMiB * 1024 * 1024)
        i(int_types.checking_mem_usage, checkingMemBlocks)
        i(int_types.send_buffer_watermark, sendBufferKiB * 1024)
        i(int_types.send_buffer_low_watermark, sendBufferLowKiB * 1024)
        i(int_types.send_buffer_watermark_factor, sendBufferFactor)
        i(int_types.file_pool_size, filePoolSize)

        // Seeding
        i(int_types.share_ratio_limit, if (shareRatioLimit > 0f) (shareRatioLimit * 100).toInt() else Int.MAX_VALUE)
        i(int_types.seed_time_limit, if (seedTimeLimitMinutes > 0) seedTimeLimitMinutes * 60 else Int.MAX_VALUE)

        // Security
        val policy = when (encryption) {
            Encryption.DISABLED -> enc_policy.pe_disabled
            Encryption.PREFERRED -> enc_policy.pe_enabled
            Encryption.REQUIRED -> enc_policy.pe_forced
        }
        i(int_types.out_enc_policy, policy.swigValue())
        i(int_types.in_enc_policy, policy.swigValue())
        i(int_types.allowed_enc_level, (if (encryption == Encryption.REQUIRED) enc_level.pe_rc4 else enc_level.pe_both).swigValue())
        b(bool_types.prefer_rc4, encryption == Encryption.REQUIRED)
        b(bool_types.anonymous_mode, anonymousMode)
        b(bool_types.apply_ip_filter_to_trackers, applyIpFilterToTrackers)
        applyProxy(p)

        i(int_types.max_metadata_size, 64 * 1024 * 1024)
        i(int_types.alert_queue_size, alertQueueSize)

        rawOverrides.forEach { (name, value) -> RawSettings.apply(p, name, value) }
        return p
    }

    private fun applyProxy(p: SettingsPack) {
        fun i(k: int_types, v: Int) = p.setInteger(k.swigValue(), v)
        fun s(k: string_types, v: String) = p.setString(k.swigValue(), v)
        fun b(k: bool_types, v: Boolean) = p.setBoolean(k.swigValue(), v)
        // libtorrent proxy_type_t: 0 none, 1 socks4, 2 socks5, 3 socks5_pw, 4 http, 5 http_pw, 6 i2p_proxy
        val auth = proxyUser.isNotBlank()
        val type = when (proxyType) {
            ProxyType.NONE -> 0
            ProxyType.SOCKS4 -> 1
            ProxyType.SOCKS5 -> if (auth) 3 else 2
            ProxyType.HTTP -> if (auth) 5 else 4
            ProxyType.I2P -> 6
        }
        if (proxyType == ProxyType.I2P) {
            s(string_types.i2p_hostname, proxyHost)
            i(int_types.i2p_port, proxyPort)
            b(bool_types.allow_i2p_mixed, true)
            return
        }
        i(int_types.proxy_type, type)
        if (type == 0) return
        s(string_types.proxy_hostname, proxyHost)
        i(int_types.proxy_port, proxyPort)
        s(string_types.proxy_username, proxyUser)
        s(string_types.proxy_password, proxyPassword)
        b(bool_types.proxy_peer_connections, proxyPeers)
        b(bool_types.proxy_tracker_connections, proxyTrackers)
        b(bool_types.proxy_hostnames, proxyHostnames)
    }

    companion object {
        val DHT_ROUTERS = listOf(
            "dht.libtorrent.org:25401",
            "router.bittorrent.com:6881",
            "router.utorrent.com:6881",
            "dht.transmissionbt.com:6881",
            "dht.aelitis.com:6881",
            "router.bitcomet.com:6881",
        )

        /** All values of a profile. */
        fun preset(p: BtProfile): BtSettings = when (p) {
            BtProfile.MAX_SPEED -> BtSettings(
                profile = p, dhtIndexer = true, connectionsLimit = 1500, connectionsPerTorrent = 400, uploadSlots = 50, uploadSlotsPerTorrent = 16,
                connectionsPerSecond = 100, activeDownloads = 10, activeSeeds = 10, activeLimit = 40, numWant = 400,
                maxOutRequestQueue = 2000, maxPeerlistSize = 20000, aioThreads = 8, hashingThreads = 4, maxQueuedDiskMiB = 64,
                checkingMemBlocks = 2048, sendBufferKiB = 4096, filePoolSize = 500, dhtSearchBranching = 16,
            )
            BtProfile.BALANCED -> BtSettings(profile = p)
            BtProfile.BATTERY -> BtSettings(
                profile = p, connectionsLimit = 150, connectionsPerTorrent = 60, uploadSlots = 8, uploadSlotsPerTorrent = 4,
                connectionsPerSecond = 10, activeDownloads = 3, activeSeeds = 2, activeLimit = 6, numWant = 100,
                maxOutRequestQueue = 500, maxPeerlistSize = 3000, aioThreads = 2, hashingThreads = 1, maxQueuedDiskMiB = 2,
                checkingMemBlocks = 128, sendBufferKiB = 512, filePoolSize = 40, dhtSearchBranching = 5, dhtAggressiveLookups = false,
            )
            BtProfile.MOBILE_DATA -> BtSettings(
                profile = p, connectionsLimit = 120, connectionsPerTorrent = 60, uploadSlots = 8, uploadSlotsPerTorrent = 4,
                connectionsPerSecond = 15, activeDownloads = 3, activeSeeds = 2, activeLimit = 6, numWant = 100,
                maxOutRequestQueue = 800, maxPeerlistSize = 4000, aioThreads = 4, hashingThreads = 2, maxQueuedDiskMiB = 8,
                checkingMemBlocks = 256, sendBufferKiB = 1024, filePoolSize = 60, dhtSearchBranching = 8,
            )
            BtProfile.POOR_LINK -> BtSettings(
                profile = p, connectionsLimit = 50, connectionsPerTorrent = 30, uploadSlots = 4, uploadSlotsPerTorrent = 2,
                connectionsPerSecond = 8, activeDownloads = 1, activeSeeds = 1, activeLimit = 3, numWant = 50,
                maxOutRequestQueue = 300, maxPeerlistSize = 2000, aioThreads = 2, hashingThreads = 1, maxQueuedDiskMiB = 2,
                checkingMemBlocks = 128, sendBufferKiB = 256, filePoolSize = 40, dhtSearchBranching = 5,
                peerConnectTimeout = 20, requestTimeout = 60, peerTimeout = 240,
            )
        }
    }
}

/** Sets any libtorrent setting by its name, as listed in libtorrent's documentation. */
object RawSettings {
    private const val STRING_BASE = 0
    private const val INT_BASE = 0x4000
    private const val BOOL_BASE = 0x8000

    data class Entry(val name: String, val key: Int, val kind: Kind)
    enum class Kind { STRING, INT, BOOL }

    /** Every setting libtorrent knows, with its type. Used by the expert editor. */
    val all: List<Entry> by lazy {
        buildList {
            fun scan(base: Int, max: Int, kind: Kind) {
                for (k in base until max) {
                    val n = runCatching { libtorrent.name_for_setting(k) }.getOrNull()
                    if (!n.isNullOrEmpty()) add(Entry(n, k, kind))
                }
            }
            scan(STRING_BASE, string_types.max_string_setting_internal.swigValue(), Kind.STRING)
            scan(INT_BASE, int_types.max_int_setting_internal.swigValue(), Kind.INT)
            scan(BOOL_BASE, bool_types.max_bool_setting_internal.swigValue(), Kind.BOOL)
        }
    }

    private val byName by lazy { all.associateBy { it.name } }

    /** Value of a setting in [p], as text. */
    fun valueOf(p: SettingsPack, e: Entry): String = runCatching {
        when (e.kind) {
            Kind.STRING -> p.swig().get_str(e.key)
            Kind.INT -> p.swig().get_int(e.key).toString()
            Kind.BOOL -> p.swig().get_bool(e.key).toString()
        }
    }.getOrDefault("?")

    /** Returns false when the name is unknown or the value has the wrong type. */
    fun apply(p: SettingsPack, name: String, value: String): Boolean {
        val e = byName[name.trim()] ?: return false
        return when (e.kind) {
            Kind.STRING -> { p.setString(e.key, value); true }
            Kind.INT -> value.trim().toIntOrNull()?.let { p.setInteger(e.key, it); true } ?: false
            Kind.BOOL -> when (value.trim().lowercase()) {
                "true", "1", "oui", "on" -> { p.setBoolean(e.key, true); true }
                "false", "0", "non", "off" -> { p.setBoolean(e.key, false); true }
                else -> false
            }
        }
    }
}
