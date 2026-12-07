package fr.lillite.partage.bittorrent

import org.libtorrent4j.SettingsPack
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.choking_algorithm_t
import org.libtorrent4j.swig.settings_pack.enc_level
import org.libtorrent4j.swig.settings_pack.enc_policy
import org.libtorrent4j.swig.settings_pack.int_types
import org.libtorrent4j.swig.settings_pack.seed_choking_algorithm_t
import org.libtorrent4j.swig.settings_pack.string_types

enum class Encryption {
    /** Encrypt when the peer supports it, accept plain peers too: the most peers. */
    PREFERRED,
    /** Only encrypted connections: fewer peers, harder to throttle or inspect. */
    REQUIRED,
}

/** How hard the phone may work. Chosen from the active network and the user's settings. */
enum class LinkProfile(val connections: Int, val perTorrent: Int, val halfOpen: Int, val activeDownloads: Int) {
    WIFI(connections = 500, perTorrent = 200, halfOpen = 40, activeDownloads = 5),
    MOBILE(connections = 120, perTorrent = 60, halfOpen = 15, activeDownloads = 3),
    /** Bad or lossy link: few connections and one download at a time, so each one finishes. */
    POOR(connections = 50, perTorrent = 30, halfOpen = 8, activeDownloads = 1),
}

data class TorrentOptions(
    val listenPort: Int = 0,
    val profile: LinkProfile = LinkProfile.WIFI,
    val encryption: Encryption = Encryption.PREFERRED,
    val anonymousMode: Boolean = false,
    val dht: Boolean = true,
    val lsd: Boolean = true,
    val portMapping: Boolean = true,
    val utp: Boolean = true,
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
    val fallbackTrackers: Boolean = true,
) {
    fun toSettings(): SettingsPack {
        val p = SettingsPack()
        fun b(k: bool_types, v: Boolean) = p.setBoolean(k.swigValue(), v)
        fun i(k: int_types, v: Int) = p.setInteger(k.swigValue(), v)

        // Discovery: every mechanism that finds peers without a tracker.
        b(bool_types.enable_dht, dht)
        b(bool_types.enable_lsd, lsd)
        b(bool_types.enable_upnp, portMapping)
        b(bool_types.enable_natpmp, portMapping)
        p.setString(string_types.dht_bootstrap_nodes.swigValue(), DHT_ROUTERS.joinToString(","))
        b(bool_types.dht_extended_routing_table, true)
        i(int_types.dht_max_peers_reply, 100)
        i(int_types.dht_search_branching, 10)
        i(int_types.dht_announce_interval, 10 * 60)

        // Trackers: ask all of them in parallel, not tier by tier.
        b(bool_types.announce_to_all_trackers, true)
        b(bool_types.announce_to_all_tiers, true)
        b(bool_types.prefer_udp_trackers, true)
        i(int_types.num_want, 200)
        i(int_types.max_concurrent_http_announces, 50)
        i(int_types.stop_tracker_timeout, 2)
        i(int_types.tracker_backoff, 150)

        // Transports.
        b(bool_types.enable_outgoing_utp, utp)
        b(bool_types.enable_incoming_utp, utp)
        b(bool_types.enable_outgoing_tcp, true)
        b(bool_types.enable_incoming_tcp, true)
        if (listenPort > 0) p.listenInterfaces("0.0.0.0:$listenPort,[::]:$listenPort")

        // Connections, scaled to the link.
        p.connectionsLimit(profile.connections)
        i(int_types.connection_speed, profile.halfOpen)
        i(int_types.torrent_connect_boost, 30)
        p.maxPeerlistSize(8000)
        i(int_types.max_paused_peerlist_size, 2000)
        i(int_types.min_reconnect_time, 30)
        i(int_types.peer_connect_timeout, 10)
        i(int_types.peer_timeout, 120)
        b(bool_types.close_redundant_connections, true)
        b(bool_types.smooth_connects, true)
        i(int_types.max_failcount, 3)

        // Pieces: finish what was started, so rare torrents become usable sooner.
        b(bool_types.prioritize_partial_pieces, true)
        b(bool_types.piece_extent_affinity, true)
        b(bool_types.strict_end_game_mode, true)
        i(int_types.request_timeout, 30)
        i(int_types.piece_timeout, 30)
        i(int_types.max_out_request_queue, 1500)
        i(int_types.whole_pieces_threshold, 20)

        // Choking: reward fast peers, which raises our download rate in return.
        i(int_types.choking_algorithm, choking_algorithm_t.rate_based_choker.swigValue())
        i(int_types.seed_choking_algorithm, seed_choking_algorithm_t.fastest_upload.swigValue())
        i(int_types.mixed_mode_algorithm, 0) // prefer TCP when bandwidth is shared with uTP

        // Queue: slow torrents must not block fast ones.
        p.activeDownloads(profile.activeDownloads)
        p.activeSeeds(4)
        p.activeLimit(profile.activeDownloads + 8)
        b(bool_types.dont_count_slow_torrents, true)
        i(int_types.inactive_down_rate, 4 * 1024)
        i(int_types.inactive_up_rate, 4 * 1024)
        i(int_types.auto_manage_interval, 15)

        // Buffers sized for phones.
        p.maxQueuedDiskBytes(4 * 1024 * 1024)
        p.sendBufferWatermark(1024)
        i(int_types.checking_mem_usage, 256)
        i(int_types.aio_threads, 4)
        i(int_types.hashing_threads, 2)

        // Security.
        val policy = if (encryption == Encryption.REQUIRED) enc_policy.pe_forced else enc_policy.pe_enabled
        i(int_types.out_enc_policy, policy.swigValue())
        i(int_types.in_enc_policy, policy.swigValue())
        i(int_types.allowed_enc_level, (if (encryption == Encryption.REQUIRED) enc_level.pe_rc4 else enc_level.pe_both).swigValue())
        b(bool_types.prefer_rc4, encryption == Encryption.REQUIRED)
        b(bool_types.validate_https_trackers, true)
        b(bool_types.ssrf_mitigation, true)
        b(bool_types.no_connect_privileged_ports, false)
        b(bool_types.allow_idna, false)
        b(bool_types.anonymous_mode, anonymousMode)
        b(bool_types.dht_restrict_routing_ips, true)
        b(bool_types.dht_restrict_search_ips, true)
        b(bool_types.dht_enforce_node_id, false)
        i(int_types.max_metadata_size, 64 * 1024 * 1024)

        p.downloadRateLimit(downloadLimit)
        p.uploadRateLimit(uploadLimit)
        p.alertQueueSize(5000)
        return p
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
    }
}
