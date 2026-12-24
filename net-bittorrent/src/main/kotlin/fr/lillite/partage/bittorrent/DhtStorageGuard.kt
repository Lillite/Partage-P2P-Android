package fr.lillite.partage.bittorrent

/**
 * RS-22: a memory guard for the DHT store. libtorrent has no global cap on the peers its DHT keeps
 * for the other nodes: [BtSettings.dhtMaxPeers] applies to each torrent (to its IPv4 and its IPv6
 * peers separately) and [BtSettings.dhtMaxTorrents] to the number of torrents. While the stored
 * peers (libtorrent's `dht.dht_peers` counter) pass [budget], [TorrentEngine] sends lower limits
 * ([limits]) through its usual settings path, never into the saved settings; once they fall below
 * [RESTORE_PERCENT] % of the budget, the user's limits come back (hysteresis). Lower limits only
 * refuse new entries: what is stored stays until it expires, 45 minutes after its last announce.
 * Plain Kotlin, tested on the JVM.
 */
object DhtStorageGuard {
    /**
     * Memory of one stored peer (libtorrent's peer_entry: endpoint, time, seed flag), in bytes. The
     * vectors that hold them grow by doubling and shrink late, so the heap can take up to twice this.
     */
    const val PEER_ENTRY_BYTES = 40

    /** Stored peers allowed before the guard lowers the limits: 100 000, about 4 MB (up to 8 MB of heap). */
    const val PEER_BUDGET = 100_000

    /** Share of the phone's memory the stored peers may take (1/256: 4 MiB on a 1 GiB phone). */
    const val RAM_SHARE = 256

    /** Lowest budget, whatever the phone. */
    const val MIN_BUDGET = 10_000

    /** The user's limits come back once the stored peers fall below this share of the budget. */
    const val RESTORE_PERCENT = 75

    /** Peers per torrent and family while the guard holds (the lowest value of the settings screen). */
    val GUARD_PEERS = BtSettings.DHT_MAX_PEERS_RANGE.first

    /** The limits sent while the guard holds. */
    data class Limits(val torrents: Int, val peers: Int)

    /** The budget for [phone]: [PEER_BUDGET], lower on a phone with little memory; [PEER_BUDGET] without a phone. */
    fun budget(phone: ActiveLimits.Phone? = ActiveLimits.phone): Int {
        val ram = phone?.totalRam ?: return PEER_BUDGET
        if (ram <= 0) return PEER_BUDGET
        return (ram / RAM_SHARE / PEER_ENTRY_BYTES).coerceIn(MIN_BUDGET.toLong(), PEER_BUDGET.toLong()).toInt()
    }

    /**
     * Whether the guard holds after reading [storedPeers], [wasGuarded] being its state before: on
     * above [budget], off below [RESTORE_PERCENT] % of it, unchanged in between.
     */
    fun guarded(wasGuarded: Boolean, storedPeers: Long, budget: Int): Boolean = when {
        storedPeers > budget -> true
        storedPeers < budget.toLong() * RESTORE_PERCENT / 100 -> false
        else -> wasGuarded
    }

    /**
     * Limits that cap new growth past [budget]: [GUARD_PEERS] peers in each of the two families of a
     * torrent, and no new torrent beyond what the budget holds at that rate. Torrents and peers
     * already stored are not trimmed (libtorrent has no eviction): re-announces keep them, the rest
     * expire 45 minutes after their last announce, so the store falls back towards the budget
     * without a hard bound.
     */
    fun limits(budget: Int): Limits = Limits(
        torrents = (budget / (2 * GUARD_PEERS)).coerceIn(BtSettings.DHT_MAX_TORRENTS_RANGE),
        peers = GUARD_PEERS,
    )

    /** [s] with [l] applied, never above the user's own values; [s] itself when the guard is off. */
    fun apply(s: BtSettings, l: Limits?): BtSettings =
        if (l == null) s else s.copy(dhtMaxTorrents = minOf(s.dhtMaxTorrents, l.torrents), dhtMaxPeers = minOf(s.dhtMaxPeers, l.peers))
}

/**
 * What the settings pack is made from: the alternative speeds when [alt], the bootstrap nodes of
 * [plan] (RS-38: the saved list keeps every node) and the DHT storage [guard] (RS-22: the saved
 * limits are not touched). Plain Kotlin (kept out of TorrentEngine.kt, whose file class loads libtorrent), tested on the JVM.
 */
internal fun packBase(s: BtSettings, alt: Boolean, plan: DhtBootstrap.Plan, guard: DhtStorageGuard.Limits?): BtSettings {
    val speeds = if (alt) s.copy(downloadLimit = s.altDownloadLimit, uploadLimit = s.altUploadLimit) else s
    return DhtStorageGuard.apply(speeds.copy(dhtBootstrapNodes = plan.start), guard)
}
