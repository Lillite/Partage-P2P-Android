package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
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
import org.libtorrent4j.swig.settings_pack.suggest_mode_t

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

/** DG-47: the profile at work, and the user's own when another one takes its place (mobile data, « Connexion instable »). */
internal fun profileText(active: BtProfile, chosen: BtProfile): String =
    when (active) {
        chosen -> "« ${active.label} »"
        BtProfile.MOBILE_DATA -> "« ${active.label} » (automatique, le vôtre : « ${chosen.label} »)"
        else -> "« ${active.label} » (à la place du vôtre : « ${chosen.label} »)"
    }

/**
 * Ready-made sets of values. A profile fills every field; the user can then change
 * any of them one by one. [MAX_SPEED] is sized for recent high-end phones
 * (8 GB of RAM or more, fast UFS storage, Wi-Fi 6/7).
 */
@Serializable
enum class BtProfile(private val labelKey: String) {
    MAX_SPEED("bt.btSettings.vitesseMaximale"),
    BALANCED("bt.btSettings.equilibre"),
    BATTERY("bt.btSettings.economieBatterie"),
    MOBILE_DATA("bt.btRates.donneesMobiles"),
    POOR_LINK("bt.btSettings.connexionInstable");
    val label: String get() = Texts.get(labelKey)


    companion object {
        /** Best starting profile for a phone with this much memory. */
        fun recommended(totalRamBytes: Long): BtProfile =
            if (totalRamBytes >= 7L * 1024 * 1024 * 1024) MAX_SPEED else BALANCED
    }
}

/** BD-5: Tribler peers saved at the old default (30) take the measured one, once; a value set by hand stays. */
fun BtSettings.withMeasuredTribler(): BtSettings = if (triblerPeersRev >= 1) this
else copy(triblerMaxPeers = if (triblerMaxPeers == BtSettings.TRIBLER_PEERS_BEFORE) BtSettings.TRIBLER_PEERS else triblerMaxPeers, triblerPeersRev = 1)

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
    /**
     * OPT-17: pace of new connections while a download starts or lacks peers, held back by [protectBox].
     * Measured (400 sources, 1,000 silent peers, 30 s): 100/s → 780 MiB received, 200/s → 912, 500/s → 988.
     */
    val connectBurstPerSecond: Int = 200,
    /**
     * OPT-17: peers called but silent so far that do not count in [connectionsPerTorrent], so that
     * the dead ones do not keep the live ones out; 0 = they all count (libtorrent's own way).
     */
    val unansweredPerTorrent: Int = 200,
    /** OPT-16: fewer calls as soon as the box stops answering ([BoxGuard]). */
    val protectBox: Boolean = true,
    /**
     * Seconds a peer has to answer. Most known peers are gone and never answer: each holds a slot
     * that long, so shorter is faster. Measured (OPT-13, 400 sources and 1,000 silent peers, 30 s):
     * 120 s → 11.1 MiB/s, 10 s and 3 s for the first µTP packet → 12.9, 6 s and 1.5 s → 15.4.
     * 6 s still leaves three tries of TCP's own (at 0, 1 and 3 s).
     */
    val peerConnectTimeout: Int = CONNECT_SECONDS,
    /**
     * Peers contacted at once when a torrent starts, beyond the per-second pace; best equal to
     * [connectionsPerTorrent] (everyone known is tried at once). Measured (StartTest, 200 dead
     * peers and 1 seed, 9 runs): 30 → 3.4 s on average to the first data, 100 → 2.2 s (1 s or
     * 4-5 s, depending on where the seed falls), 200 → 1.0 s every time, as long as the known
     * peers fit in [connectionsPerTorrent]. Beyond it, dead attempts can hold every slot and the
     * seed waits for one [peerConnectTimeout] (StartTest.deadPeersBeyondTheSlots).
     */
    val torrentConnectBoost: Int = 200,
    val peerTimeout: Int = 120,
    val requestTimeout: Int = 30,
    val multipleConnectionsPerIp: Boolean = false,
    val blockPrivilegedPorts: Boolean = false,
    /** First local port of outgoing connections; 0 = chosen by the system. */
    val outgoingPortMin: Int = 0,
    /** Number of ports from [outgoingPortMin]; 0 = no range. */
    val outgoingPortCount: Int = 0,
    /** DSCP value (type of service) of peer traffic, 0 to 63. */
    val peerDscp: Int = 1,
    /** Socket buffers in KiB; 0 = system default. */
    val socketSendBufferKiB: Int = 0,
    val socketRecvBufferKiB: Int = 0,
    /** Pending incoming connections the system keeps before they are accepted. */
    val listenQueueSize: Int = 30,
    /** NAT-PMP / PCP gateway address; empty = the default gateway. */
    val natpmpGateway: String = "",
    val natpmpLeaseSeconds: Int = 3600,
    /** UPnP mapping lifetime; 0 = permanent (for routers that refuse a duration). */
    val upnpLeaseSeconds: Int = 3600,
    val upnpIgnoreNonRouters: Boolean = false,

    // ---- CX-42 (connexion) : réglages de libtorrent jusque-là fixés dans le code, proposés à l'écran.
    // Défauts = valeurs appliquées jusqu'ici (celles de libtorrent, sauf min_reconnect_time déjà à 30 s) :
    // aucun délai plus court que celui de libtorrent, rien de baissé.
    /** Failed connections before a peer is dropped from the list (libtorrent: 3). */
    val maxFailcount: Int = 3,
    /** Seconds before a peer that failed is tried again. */
    val minReconnectSeconds: Int = 30,
    /** Seconds for a peer to finish the BitTorrent handshake (libtorrent: 10). */
    val handshakeTimeout: Int = 10,
    /** Seconds without any interest either way before a peer is let go (libtorrent: 600). */
    val inactivityTimeout: Int = 600,
    /** Connections that cannot be useful (two seeds) are closed, the slot goes to someone else. */
    val closeRedundantConnections: Boolean = true,
    /** New connections spread over time rather than in bursts (gentler on the box). */
    val smoothConnects: Boolean = true,
    /** Milliseconds for a µTP peer to answer the first packet (libtorrent: 3000), then TCP is tried: see [peerConnectTimeout]; left as is, shortened on a quick line ([UtpWait]). */
    val utpConnectTimeoutMs: Int = UTP_CONNECT_MS,
    /** Times the first µTP packet is sent again before giving up (libtorrent: 2). */
    val utpSynResends: Int = 2,
    /** Peers kept for a paused torrent; 0 = a quarter of the active list (as before). Never fewer by default. */
    val pausedPeerlistSize: Int = 0,
    /** Ports tried after the chosen one when it is taken on the phone (libtorrent: 10). */
    val maxRetryPortBind: Int = 10,
    /** Every chosen port taken: the system picks a free one rather than not listening at all. */
    val listenSystemPortFallback: Boolean = true,
    // ---- fin CX-42

    // Peer discovery
    val dht: Boolean = true,
    /** Crawl the DHT (BEP 51) and fetch metadata (BEP 9) to build a local search index. */
    val dhtIndexer: Boolean = false,
    /** Let the indexer run on mobile data too (off: Wi-Fi only, to spare the data plan and battery). */
    val dhtIndexerOnMobile: Boolean = false,
    /** RS-8: the index also learns the torrents other nodes look up or announce through us (no extra request). */
    val dhtPassiveHarvest: Boolean = true,
    /** RS-9/RS-13: on the charger, the indexer asks more nodes per second and fetches more metadata at once. */
    val dhtCrawlBoost: Boolean = true,
    /**
     * RS-10: reads the swarm of the DHT index's torrents from the DHT (BEP 33 scrape), so their
     * results show sources like a site's. One scrape every 2 s at most (10 s outside a search), never
     * for a private torrent.
     */
    val dhtScrape: Boolean = true,
    /**
     * RS-55: while the app is on screen, the index runs at full power (up to 50 nodes asked per
     * second, up to 64 metadata fetches at once), even off the charger; it slows down when the phone
     * warms up. In the background the usual pace stays.
     */
    val dhtFullPowerForeground: Boolean = true,
    /** RS-55: the full power on screen applies on mobile data too (off: Wi-Fi only, for a small plan). */
    val dhtFullPowerMobile: Boolean = true,
    /**
     * RS-50: the index reads metadata itself (BEP 9 over plain TCP, peers from a DHT search) instead
     * of adding a temporary torrent to libtorrent. Never used with a proxy, a bound interface,
     * forced encryption or anonymous mode: libtorrent fetches then, as before.
     */
    val dhtFastMetadata: Boolean = true,
    /**
     * RS-56: every public torrent the app sees elsewhere (public sites' results, public feeds, the
     * user's own public torrents, other users' shared indexes) joins the DHT index. Never a private one.
     */
    val indexEverything: Boolean = true,
    /**
     * RS-57: once a day at most per tracker, on Wi-Fi only, the full scrape of the public HTTP
     * trackers that offer one (opentracker) feeds the index with live torrents. A tracker that
     * refuses is never asked again.
     */
    val trackerFullScrape: Boolean = true,
    /** RS-58: a torrent whose metadata cannot be read is kept by the name a DHT node gives (« n »). */
    val dhtNames: Boolean = true,
    /**
     * RS-12: most bytes per second the DHT may send (libtorrent's dht_upload_rate_limit, 8 000 by
     * default). Mobile data keeps 8 Kio/s (Engines.torrentSettings).
     */
    val dhtUploadRateLimitKiB: Int = 64,
    val dhtBootstrapNodes: List<String> = DHT_ROUTERS,
    val dhtExtendedRoutingTable: Boolean = true,
    val dhtMaxPeersReply: Int = 100,
    val dhtSearchBranching: Int = 10,
    val dhtAggressiveLookups: Boolean = true,
    /** BEP 43: the node looks up and announces but answers no query, so others keep it out of their tables. */
    val dhtReadOnly: Boolean = false,
    /** Read-only DHT on mobile data only: less traffic and battery, the same peers found. */
    val dhtReadOnlyOnMobile: Boolean = true,
    /** WebTorrent (WebRTC): peers of browser swarms, through wss:// trackers. */
    val webtorrent: Boolean = true,
    /** Add the public WebTorrent trackers (wss://) to public torrents. */
    val addWebTorrentTrackers: Boolean = true,
    /** WebRTC offers per WebTorrent tracker announce. */
    val webtorrentOffers: Int = 10,
    val webtorrentTimeoutSeconds: Int = 120,
    /** STUN server (host:port) WebRTC uses to cross NATs. */
    val webtorrentStunServer: String = "stun.l.google.com:19302",
    /**
     * BD-7: STUN servers used, in this order, while [webtorrentStunServer] does not answer (checked
     * every 30 min and after each change of network); empty = never fall back.
     */
    val webtorrentStunFallbacks: List<String> = fr.lillite.partage.core.net.StunFallback.DEFAULT,
    val maxWebSeedConnections: Int = 3,
    /**
     * RS-47: libtorrent settings left unused before, now adjustable; their defaults stay libtorrent's
     * (no bench showed a gain in changing them). Seconds between two scrapes of a queued torrent
     * (the queue uses its swarm to choose), and the shortest a tracker is scraped again.
     */
    val autoScrapeIntervalSeconds: Int = 1800,
    val autoScrapeMinIntervalSeconds: Int = 300,
    /** RS-47: seconds between two local network announces (LSD, BEP 14) of a torrent. */
    val lsdIntervalSeconds: Int = 300,
    /** RS-47: the DHT keeps the nodes whose id matches their address (BEP 42) first. */
    val dhtPreferVerifiedNodeIds: Boolean = true,
    /** RS-47: BEP 42 enforced: a node whose id does not match its address is not kept at all. */
    val dhtEnforceNodeId: Boolean = false,
    /** RS-47: nodes on addresses no one should use (« dark internet ») are left out of the DHT. */
    val dhtIgnoreDarkInternet: Boolean = true,
    /**
     * RS-22: torrents, peers per torrent and BEP 44 items the DHT keeps for the other nodes
     * (libtorrent's dht_max_torrents, dht_max_peers, dht_max_dht_items: 2 000, 500 and 700 by
     * default). libtorrent reports an announce ([org.libtorrent4j.alerts.DhtAnnounceAlert]) before
     * it stores it, so these limits do not change what the DHT index hears: the only gain is better
     * answers to the other nodes (more get_peers answered with peers, at most [dhtMaxPeersReply] a
     * reply), which keeps us in their routing tables. When [dhtMaxTorrents] is reached, announces for
     * new torrents are dropped (nothing is evicted); every peer expires 45 minutes after its last
     * announce. Memory: about 40 bytes a stored peer, [dhtMaxPeers] applying to the IPv4 and the IPv6
     * peers of a torrent separately; no global cap in libtorrent, hence [DhtStorageGuard], which
     * lowers the first two while the stored peers pass its budget. Mobile data and a poor link keep
     * libtorrent's values ([withMobileDhtStorage]).
     */
    val dhtMaxTorrents: Int = 10_000,
    /** RS-22: peers kept for each torrent announced to us, IPv4 and IPv6 each (libtorrent: 500, kept: never less than before). */
    val dhtMaxPeers: Int = 500,
    /**
     * RS-22: BEP 44 items kept for the other nodes (libtorrent: 700), applied to the immutable and
     * the mutable table each: at about 1.2 to 1.3 kB an item, some 5 MB when both are full at 2 000.
     */
    val dhtMaxDhtItems: Int = 2_000,
    val maxConcurrentHttpAnnounces: Int = 50,
    val stopTrackerTimeout: Int = 2,
    val pex: Boolean = true,
    val lsd: Boolean = true,
    val announceToAllTrackers: Boolean = true,
    val announceToAllTiers: Boolean = true,
    val preferUdpTrackers: Boolean = true,
    val numWant: Int = 200,
    /**
     * Every working public tracker (catalogue checked each day, [PublicTrackers]) on every public
     * torrent, from the moment it is added. Never on a private torrent.
     */
    val addFallbackTrackers: Boolean = true,
    /** The user's own list of trackers (HTTPS), added like the catalogue. */
    val fallbackTrackersUrl: String = Trackers.LIST_URL,
    /** Public trackers over HTTP and HTTPS (a server that also answers over UDP is used over UDP). */
    val publicTrackersHttp: Boolean = true,
    /** I2P public trackers (with the built-in I2P router or an external one). */
    val publicTrackersI2p: Boolean = true,
    /** Trackers reachable over IPv6 only, when the device has IPv6. */
    val publicTrackersIpv6: Boolean = true,
    /** Yggdrasil trackers (200::/7), when a Yggdrasil address exists on the device. */
    val publicTrackersYggdrasil: Boolean = true,
    /**
     * A public tracker that, after 3 announces, knows nobody for a torrent rests 24 hours for that
     * torrent only ([fr.lillite.partage.core.trackers.TrackerRest]); back at once when the torrent
     * lacks peers. Never for a tracker that knows the torrent, nor for a torrent we seed alone.
     */
    val publicTrackersRest: Boolean = true,
    /** Trackers met in torrents and magnets are tested, then added like the catalogue's. */
    val harvestTrackers: Boolean = true,
    /** A public torrent created here carries every public tracker (one per tier). */
    val publicTrackersOnCreate: Boolean = true,
    val boostBelowPeers: Int = 15,
    val boostIntervalMinutes: Int = 5,
    val reannounceOnIpChange: Boolean = true,
    val validateHttpsTrackers: Boolean = true,
    val ssrfMitigation: Boolean = true,

    // ---- LD-40 (DHT Vuze/BiglyBT) : seconde DHT, celle de BiglyBT et Vuze, à côté de celle de libtorrent.
    /**
     * Looks up and announces the public torrents on the Vuze/BiglyBT DHT too (LD-40): peers that only
     * BiglyBT and Vuze users announce there. Never a private or I2P torrent; off by itself with a
     * proxy or the anonymous mode (its UDP would leave beside them), bound to the chosen interface.
     */
    val vuzeDht: Boolean = true,
    /** The Vuze DHT on IPv6 too (its own IPv6 network, seeded by dht6.biglybt.com). */
    val vuzeDhtIpv6: Boolean = true,
    // ---- fin LD-40

    // ---- LF-10 : torrents mutables (BEP 46)
    /** Minutes between two readings of each BEP 46 link followed (BEP 44 items live about two hours in the DHT). */
    val mutableCheckMinutes: Int = 30,
    /** LF-27: the signed item of each link followed is put again in the DHT every hour, so that it outlives an absent publisher. */
    val mutableKeepAlive: Boolean = true,
    // ---- fin LF-10

    // ---- LF-15 : fusion d'essaims (BiglyBT)
    /** Two torrents of the list holding the same file share the pieces already checked (each piece checked again by libtorrent). */
    val swarmMerge: Boolean = true,
    /** Fills the copies of the file a torrent does not download too (priority « skip »), so that every copy is complete. */
    val swarmMergeAllCopies: Boolean = false,
    /** Same name as well as same size (v2 files always match by their file root). */
    val swarmMergeSameName: Boolean = false,
    /** Bytes two sizes may differ by and still be taken for the same file (0: exactly the same size). */
    val swarmMergeTolerance: Int = 0,
    // ---- fin LF-15

    // ---- LF-14 : annuaire des torrents
    /** The user's public torrents (never private ones) are published in the DHT for the members who follow them (opt-in). */
    val torrentDirectory: Boolean = false,
    // ---- fin LF-14

    // ---- LF-16 : cross-seed
    /** For each finished torrent, the sources are searched once for torrents with the same files. */
    val crossSeed: Boolean = true,
    /** A torrent found with the same files is added for seeding (after a full check) without asking. */
    val crossSeedAuto: Boolean = true,
    // ---- fin LF-16
    // ---- LF-18 (chat BiglyBT) : salons de discussion d'azmsgsync sur la DHT Vuze.
    /**
     * BiglyBT's chat rooms on the Vuze DHT (LF-18): a room per public torrent and BiglyBT's general
     * rooms, joined only when opened. Never for a private or I2P torrent; off with the Vuze DHT.
     */
    val vuzeChat: Boolean = true,
    // ---- fin LF-18
    // ---- LH-7 à LH-10 (réseau Tribler, lot 7a) : la recherche décentralisée de Tribler, sans site.
    /**
     * Searches Tribler's network too (Content Discovery, IPv8): each search goes to 20 Tribler peers,
     * who see its words, not who we are beyond our address. Off by itself with a proxy or the anonymous
     * mode (its UDP would leave beside them), bound to BitTorrent's chosen interface.
     */
    val tribler: Boolean = true,
    /** Answers the searches of Tribler peers, from the torrents learned on Tribler only (never ours). */
    val triblerAnswer: Boolean = true,
    /** How many torrents learned on Tribler are kept, to find them again at once and to answer others. */
    val triblerStoreSize: Int = 20_000,
    /**
     * Tribler peers kept at most. BD-5, measured on the « reseaux » bench (20 min): 30 peers, 1 813 torrents learned and
     * 643 answers to one search; 60, 2 046 and 738; 100, 2 915 and 822, for about 14 packets a second in all. Each
     * search still goes to 20 of them only, so no peer gets more from us.
     */
    val triblerMaxPeers: Int = 100,
    /** The UDP port of the Tribler node; 0: drawn once and kept. */
    val triblerPort: Int = 0,
    // ---- fin LH-7 à LH-10

    // ---- LH-13 à LH-18 (tunnels anonymes de Tribler, lot 7b)
    /**
     * Runs Tribler's tunnels with the Tribler node, for the torrents marked anonymous: no circuit is
     * built while none needs one. Needs the Tribler node (see [tribler]).
     */
    val triblerTunnels: Boolean = true,
    /** Relays of a new anonymous torrent, 1 to 3 (1, as Tribler: each relay divides the speed). */
    val triblerHops: Int = 1,
    /** New torrents are anonymous unless the add screen says otherwise. */
    val triblerAnonymousByDefault: Boolean = false,
    /** LH-16: relay the circuits of other Tribler users (off: we carry nobody). */
    val triblerRelay: Boolean = false,
    /** LH-16: be an exit for others: their traffic leaves from our address (off by default). */
    val triblerExit: Boolean = false,
    /** LH-16: relay (and exit) only on Wi-Fi or Ethernet, while charging. */
    val triblerRelayWifiCharging: Boolean = true,
    /** LH-16: what we carry for others at most, KiB/s on average over a minute (above it: no new circuit for 5 min); 0: none. */
    val triblerRelayCeilingKiB: Int = 512,
    /** LH-18: Tribler searches leave through a circuit (and a key drawn for them) while the tunnels have one. */
    val triblerSearchThroughTunnels: Boolean = true,
    // ---- fin LH-13 à LH-18

    // Rates
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
    /**
     * Lowers the upload limit by itself when sending clogs the line (round trips to DHT nodes far
     * above those of the idle line), and raises it again once the line is free ([AutoUpload]).
     */
    val autoUploadLimit: Boolean = true,
    val rateLimitIpOverhead: Boolean = false,
    /** Speed limits also cover peers on the local network (by default they are left free). */
    val limitLanPeers: Boolean = false,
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
    /**
     * First and last pieces of each wanted file before the others (as qBittorrent's option):
     * a video can be previewed and an archive's index read early. About 1 % of each file,
     * so the rarest-first order that keeps swarms healthy still drives everything else.
     */
    val firstLastPiecesFirst: Boolean = true,
    val maxPeerlistSize: Int = 8000,
    /** Peer turnover: share of peers replaced (%) when the torrent is below [peerTurnoverCutoff] % of its rate cap. */
    val peerTurnover: Int = 4,
    val peerTurnoverCutoff: Int = 90,
    val peerTurnoverIntervalSeconds: Int = 300,
    /** Suggest pieces still in our read cache to peers (BEP 6 suggest). */
    val suggestPieces: Boolean = false,
    /** Announce a piece this many ms before it is fully written; 0 = off. */
    val predictivePieceAnnounceMs: Int = 0,

    // Disk and memory
    /** Read at engine start: changing it applies at the next start. */
    val diskIo: DiskIo = DiskIo.PREAD,
    val aioThreads: Int = 4,
    /**
     * Threads that check pieces (pread back-end); 0 = one per processor core, up to 8. Measured
     * on a 4-core machine (1 GB, pread): 1 thread 555 MB/s, 2 → 1 065 MB/s, 4 → 1 834 MB/s.
     */
    val hashingThreads: Int = 0,
    val maxQueuedDiskMiB: Int = 4,
    val checkingMemBlocks: Int = 256,
    val sendBufferKiB: Int = 1024,
    val sendBufferLowKiB: Int = 64,
    val sendBufferFactor: Int = 150,
    val filePoolSize: Int = 100,
    /** Reserve the whole size of new files when a torrent is added (less fragmentation, full space taken at once). */
    val preallocate: Boolean = false,
    /** Close the least recently used open file every N seconds; 0 = never. */
    val closeFileIntervalSeconds: Int = 0,
    /** How often resume data of changed torrents is saved. */
    val resumeSaveIntervalMinutes: Int = 5,
    /** Check the whole torrent again when it finishes. */
    val recheckOnCompletion: Boolean = false,
    /** Warn before adding a torrent that does not fit, and pause downloads when free space falls under [minFreeSpaceMiB]. */
    val checkFreeSpace: Boolean = true,
    val minFreeSpaceMiB: Int = 512,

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
    /** Ban for 3 hours a peer that takes over 1.5 times the torrent while claiming under half of it (never a source). */
    val banOverDownloaders: Boolean = true,
    /** Block list loaded from a file or URL (eMule .dat, PeerGuardian .p2p, CIDR). */
    val ipFilterEnabled: Boolean = false,
    val ipFilterUrl: String = "",
    /** I2P router built into the app (i2pd, own process); its SAM bridge is 127.0.0.1:[I2P_SAM_PORT]. */
    val i2pBuiltIn: Boolean = false,
    /** Torrents found on I2P and on the public network use both (more sources, less anonymity). */
    val i2pMixed: Boolean = true,
    /** DHT of i2psnark on I2P: peers of I2P torrents without any tracker. */
    val i2pDht: Boolean = true,
    /**
     * IP-1/IP-3: the catalogue of I2P torrents (full scrape of I2P's open trackers, hashes heard on
     * the I2P DHT, their file lists read over I2P), searchable as « Catalogue I2P ». Wi-Fi only,
     * unless the DHT index may run on mobile data too.
     */
    val i2pCatalogue: Boolean = true,
    /** Built-in router bandwidth (KB/s), share of it for other users' tunnels, transit on or off. */
    val i2pBandwidthKBps: Int = 512,
    val i2pSharePercent: Int = 50,
    val i2pTransit: Boolean = true,
    /** I2P tunnels (SAM session): count 1-16 and hops 0-7 each way. */
    val i2pInboundQuantity: Int = 3,
    val i2pOutboundQuantity: Int = 3,
    val i2pInboundLength: Int = 3,
    val i2pOutboundLength: Int = 3,

    // Expert
    val alertQueueSize: Int = 5000,
    /** [ActiveLimits.ACTIVE_REV] once the active limits were moved to this phone's measured safe value (RS-92, [withMeasuredActive]). */
    val activeRev: Int = 0,
    /** [CONNECT_REV] once the connection delays saved before were moved (OPT-13, [withFasterConnects]). */
    val connectRev: Int = 0,
    /** 1 once the Tribler peers saved at the old default were moved to the measured one (BD-5, [withMeasuredTribler]). */
    val triblerPeersRev: Int = 0,
    /** Any libtorrent setting by name, for example `"unchoke_interval" to "10"`. */
    val rawOverrides: Map<String, String> = emptyMap(),
    /** Lot 3a: incomplete folder, exclusions, suffix, copies of the .torrent, rules, presets, watched folders, end actions (Réglages › BitTorrent › Organisation). */
    val organize: BtOrganizeSettings = BtOrganizeSettings(),
    /** Lot 3b: trackers, rates, planning, automation and security (Réglages › BitTorrent › Automatisation, Débits avancés, Sécurité). */
    val automation: BtAutomationSettings = BtAutomationSettings(),
) {
    /** Same settings with the connection and queue values of [p], keeping the user's other choices. */
    fun withProfile(p: BtProfile): BtSettings = preset(p).let { base ->
        copy(
            profile = p,
            connectionsLimit = base.connectionsLimit, connectionsPerTorrent = base.connectionsPerTorrent,
            uploadSlots = base.uploadSlots, uploadSlotsPerTorrent = base.uploadSlotsPerTorrent,
            connectionsPerSecond = base.connectionsPerSecond, torrentConnectBoost = base.torrentConnectBoost, activeDownloads = base.activeDownloads,
            connectBurstPerSecond = base.connectBurstPerSecond, unansweredPerTorrent = base.unansweredPerTorrent,
            activeSeeds = base.activeSeeds, activeLimit = base.activeLimit, numWant = base.numWant,
            maxOutRequestQueue = base.maxOutRequestQueue, maxPeerlistSize = base.maxPeerlistSize,
            aioThreads = base.aioThreads, hashingThreads = base.hashingThreads, maxQueuedDiskMiB = base.maxQueuedDiskMiB,
            checkingMemBlocks = base.checkingMemBlocks, sendBufferKiB = base.sendBufferKiB, filePoolSize = base.filePoolSize,
            dhtSearchBranching = base.dhtSearchBranching, dhtAggressiveLookups = base.dhtAggressiveLookups,
            multipleConnectionsPerIp = base.multipleConnectionsPerIp, boostBelowPeers = base.boostBelowPeers,
            dhtIndexer = base.dhtIndexer, dhtIndexerOnMobile = base.dhtIndexerOnMobile,
        ).withConnectDelaysOf(p, base, from = profile)
    }

    /** A poor link needs its longer connection delays (OPT-13) and gives them back when left; the other profiles keep the user's. */
    private fun withConnectDelaysOf(p: BtProfile, base: BtSettings, from: BtProfile): BtSettings = when {
        p == BtProfile.POOR_LINK -> copy(
            peerConnectTimeout = maxOf(peerConnectTimeout, base.peerConnectTimeout), utpConnectTimeoutMs = maxOf(utpConnectTimeoutMs, base.utpConnectTimeoutMs),
        )

        from == BtProfile.POOR_LINK -> copy(
            peerConnectTimeout = if (peerConnectTimeout in setOf(10, 20)) base.peerConnectTimeout else peerConnectTimeout,
            utpConnectTimeoutMs = if (utpConnectTimeoutMs == 3000) base.utpConnectTimeoutMs else utpConnectTimeoutMs,
        )

        else -> this
    }

    /**
     * Moves saved settings to [p]'s preset field by field, only where a field still holds the
     * value of one of [olds] (the preset as earlier versions shipped it): a value the user changed
     * stays (a field changed by hand does not change [profile]).
     */
    fun movedToProfile(p: BtProfile, olds: List<BtSettings>): BtSettings = preset(p).let { n ->
        fun <T> m(cur: T, was: (BtSettings) -> T, now: T): T = if (olds.any { was(it) == cur }) now else cur
        copy(
            connectionsLimit = m(connectionsLimit, { it.connectionsLimit }, n.connectionsLimit),
            connectionsPerTorrent = m(connectionsPerTorrent, { it.connectionsPerTorrent }, n.connectionsPerTorrent),
            uploadSlots = m(uploadSlots, { it.uploadSlots }, n.uploadSlots),
            uploadSlotsPerTorrent = m(uploadSlotsPerTorrent, { it.uploadSlotsPerTorrent }, n.uploadSlotsPerTorrent),
            connectionsPerSecond = m(connectionsPerSecond, { it.connectionsPerSecond }, n.connectionsPerSecond),
            connectBurstPerSecond = m(connectBurstPerSecond, { it.connectBurstPerSecond }, n.connectBurstPerSecond),
            unansweredPerTorrent = m(unansweredPerTorrent, { it.unansweredPerTorrent }, n.unansweredPerTorrent),
            torrentConnectBoost = m(torrentConnectBoost, { it.torrentConnectBoost }, n.torrentConnectBoost),
            activeDownloads = m(activeDownloads, { it.activeDownloads }, n.activeDownloads),
            activeSeeds = m(activeSeeds, { it.activeSeeds }, n.activeSeeds),
            activeLimit = m(activeLimit, { it.activeLimit }, n.activeLimit),
            numWant = m(numWant, { it.numWant }, n.numWant),
            maxOutRequestQueue = m(maxOutRequestQueue, { it.maxOutRequestQueue }, n.maxOutRequestQueue),
            maxPeerlistSize = m(maxPeerlistSize, { it.maxPeerlistSize }, n.maxPeerlistSize),
            aioThreads = m(aioThreads, { it.aioThreads }, n.aioThreads),
            hashingThreads = m(hashingThreads, { it.hashingThreads }, n.hashingThreads),
            maxQueuedDiskMiB = m(maxQueuedDiskMiB, { it.maxQueuedDiskMiB }, n.maxQueuedDiskMiB),
            checkingMemBlocks = m(checkingMemBlocks, { it.checkingMemBlocks }, n.checkingMemBlocks),
            sendBufferKiB = m(sendBufferKiB, { it.sendBufferKiB }, n.sendBufferKiB),
            filePoolSize = m(filePoolSize, { it.filePoolSize }, n.filePoolSize),
            dhtSearchBranching = m(dhtSearchBranching, { it.dhtSearchBranching }, n.dhtSearchBranching),
            dhtAggressiveLookups = m(dhtAggressiveLookups, { it.dhtAggressiveLookups }, n.dhtAggressiveLookups),
            multipleConnectionsPerIp = m(multipleConnectionsPerIp, { it.multipleConnectionsPerIp }, n.multipleConnectionsPerIp),
            boostBelowPeers = m(boostBelowPeers, { it.boostBelowPeers }, n.boostBelowPeers),
            dhtIndexer = m(dhtIndexer, { it.dhtIndexer }, n.dhtIndexer),
            dhtIndexerOnMobile = m(dhtIndexerOnMobile, { it.dhtIndexerOnMobile }, n.dhtIndexerOnMobile),
        )
    }

    /**
     * OPT-13: connection delays saved before, moved once: the old defaults, and a delay over
     * [CONNECT_SECONDS_LONG] whoever set it (« plus haut » looked like more, and every silent peer
     * held its slot up to two minutes). Set again afterwards, it stays. « Connexion faible » keeps its own.
     * OPT-17 (revision 2): settings saved before the two values of the fast start get their profile's.
     */
    fun withFasterConnects(): BtSettings {
        if (connectRev >= CONNECT_REV) return this
        if (connectRev < 1) return withShorterDelays().copy(connectRev = 1).withFasterConnects()
        val base = preset(profile)
        return copy(
            // values lowered by hand are followed too, now and later: [effectiveBurst], [effectiveUnanswered]
            connectBurstPerSecond = base.connectBurstPerSecond,
            unansweredPerTorrent = base.unansweredPerTorrent,
            connectRev = CONNECT_REV,
        )
    }

    /**
     * [connectBurstPerSecond] as used: a pace lowered by hand is meant to spare the box, so the start
     * is not faster than it as long as the start's own value was left alone.
     */
    val effectiveBurst: Int get() {
        val base = presetBeforeRs92(profile)
        return if (connectBurstPerSecond == base.connectBurstPerSecond && connectionsPerSecond < base.connectionsPerSecond) connectionsPerSecond else connectBurstPerSecond
    }

    /**
     * [unansweredPerTorrent] as used: left alone, it shrinks with the connections lowered by hand; and one
     * torrent never fills [connectionsLimit] with silent peers, which would leave the others none.
     */
    val effectiveUnanswered: Int get() {
        val base = presetBeforeRs92(profile)
        val share = minOf(1.0, connectionsPerTorrent.toDouble() / base.connectionsPerTorrent, connectionsLimit.toDouble() / base.connectionsLimit)
        val wanted = when {
            unansweredPerTorrent != base.unansweredPerTorrent -> unansweredPerTorrent
            connectionsPerSecond < base.connectionsPerSecond -> 0
            else -> (unansweredPerTorrent * share).toInt()
        }
        return wanted.coerceAtMost((connectionsLimit - connectionsPerTorrent).coerceAtLeast(0))
    }

    /**
     * The two values above worked out for good, before others are scaled for a moment (processor limiter):
     * one that would read as left alone is moved by one, so that it no longer follows them.
     */
    fun withStartResolved(): BtSettings {
        val base = presetBeforeRs92(profile)
        fun settled(v: Int, untouched: Int) = if (v == untouched && v > 0) v - 1 else v
        return copy(
            connectBurstPerSecond = settled(effectiveBurst, base.connectBurstPerSecond),
            unansweredPerTorrent = settled(effectiveUnanswered, base.unansweredPerTorrent),
        )
    }

    private fun withShorterDelays(): BtSettings {
        if (profile == BtProfile.POOR_LINK) return this
        return copy(
            peerConnectTimeout = if (peerConnectTimeout == 10 || peerConnectTimeout > CONNECT_SECONDS_LONG) CONNECT_SECONDS else peerConnectTimeout,
            utpConnectTimeoutMs = if (utpConnectTimeoutMs == 3000) UTP_CONNECT_MS else utpConnectTimeoutMs,
        )
    }

    /** RS-12: on mobile data the DHT keeps libtorrent's own ceiling (8 Kio/s), whatever the Wi-Fi value. */
    fun withMobileDhtCap(): BtSettings = copy(dhtUploadRateLimitKiB = dhtUploadRateLimitKiB.coerceAtMost(MOBILE_DHT_KIB))

    /**
     * RS-22: on mobile data and a poor link the DHT accepts no more than libtorrent's defaults. Only
     * new entries are refused: what is already stored stays until it expires (45 minutes for peers).
     */
    fun withMobileDhtStorage(): BtSettings = copy(
        dhtMaxTorrents = dhtMaxTorrents.coerceAtMost(LIBTORRENT_DHT_MAX_TORRENTS),
        dhtMaxPeers = dhtMaxPeers.coerceAtMost(LIBTORRENT_DHT_MAX_PEERS),
        dhtMaxDhtItems = dhtMaxDhtItems.coerceAtMost(LIBTORRENT_DHT_MAX_ITEMS),
    )

    /** [hashingThreads], with 0 turned into one per core (at most 8). */
    val effectiveHashingThreads: Int
        get() = if (hashingThreads > 0) hashingThreads else Runtime.getRuntime().availableProcessors().coerceIn(1, 8)

    /**
     * How the app's own requests (tracker lists, catalogue, tests of harvested trackers, FTP web
     * seeds) leave the phone when a proxy is set for BitTorrent: through it, never beside it.
     * [java.net.Proxy.NO_PROXY] without a clearnet proxy; null when Java cannot use the proxy set
     * (a user name: no per-connection login) and the request must not be made at all.
     */
    fun sideProxy(): java.net.Proxy? {
        if (proxyType == ProxyType.NONE || proxyType == ProxyType.I2P) return java.net.Proxy.NO_PROXY
        if (proxyHost.isBlank() || proxyPort !in 1..65535) return java.net.Proxy.NO_PROXY
        if (proxyUser.isNotBlank()) return null
        val at = java.net.InetSocketAddress.createUnresolved(proxyHost.trim(), proxyPort)
        return java.net.Proxy(if (proxyType == ProxyType.HTTP) java.net.Proxy.Type.HTTP else java.net.Proxy.Type.SOCKS, at)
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
        // native patch 0022, known by its name only
        RawSettings.apply(p, HALF_OPEN, unansweredPerTorrent.coerceIn(0, UNANSWERED_MAX).toString())
        // libtorrent keeps it in one byte: 256 became 0 and 500 became 244
        i(int_types.torrent_connect_boost, torrentConnectBoost.coerceIn(0, CONNECT_BOOST_MAX))
        i(int_types.peer_connect_timeout, peerConnectTimeout)
        i(int_types.peer_timeout, peerTimeout)
        i(int_types.request_timeout, requestTimeout)
        i(int_types.piece_timeout, requestTimeout)
        b(bool_types.allow_multiple_connections_per_ip, multipleConnectionsPerIp)
        b(bool_types.no_connect_privileged_ports, blockPrivilegedPorts)
        i(int_types.outgoing_port, outgoingPortMin.coerceIn(0, 65535))
        i(int_types.num_outgoing_ports, if (outgoingPortMin > 0) outgoingPortCount.coerceIn(0, 65535 - outgoingPortMin) else 0)
        i(int_types.peer_dscp, peerDscp.coerceIn(0, 63))
        i(int_types.send_socket_buffer_size, socketSendBufferKiB.coerceAtLeast(0) * 1024)
        i(int_types.recv_socket_buffer_size, socketRecvBufferKiB.coerceAtLeast(0) * 1024)
        i(int_types.listen_queue_size, listenQueueSize.coerceIn(1, 10_000))
        s(string_types.natpmp_gateway, natpmpGateway.trim())
        i(int_types.natpmp_lease_duration, natpmpLeaseSeconds.coerceAtLeast(60))
        i(int_types.upnp_lease_duration, upnpLeaseSeconds.coerceAtLeast(0))
        b(bool_types.upnp_ignore_nonrouters, upnpIgnoreNonRouters)
        // CX-42
        b(bool_types.close_redundant_connections, closeRedundantConnections)
        b(bool_types.smooth_connects, smoothConnects)
        i(int_types.max_failcount, maxFailcount.coerceIn(1, 100))
        i(int_types.min_reconnect_time, minReconnectSeconds.coerceIn(1, 3600))
        i(int_types.handshake_timeout, handshakeTimeout.coerceIn(1, 600))
        i(int_types.inactivity_timeout, inactivityTimeout.coerceIn(10, 86_400))
        i(int_types.utp_connect_timeout, utpConnectTimeoutMs.coerceIn(100, 60_000))
        i(int_types.utp_syn_resends, utpSynResends.coerceIn(1, 50))
        i(int_types.max_retry_port_bind, maxRetryPortBind.coerceIn(0, 1000))
        b(bool_types.listen_system_port_fallback, listenSystemPortFallback)

        // Discovery
        b(bool_types.enable_dht, dht)
        s(string_types.dht_bootstrap_nodes, dhtBootstrapNodes.joinToString(","))
        b(bool_types.dht_extended_routing_table, dhtExtendedRoutingTable)
        i(int_types.dht_max_peers_reply, dhtMaxPeersReply)
        i(int_types.dht_search_branching, dhtSearchBranching)
        i(int_types.dht_upload_rate_limit, dhtUploadRateLimitKiB.coerceIn(1, 1024) * 1024)
        b(bool_types.dht_aggressive_lookups, dhtAggressiveLookups)
        b(bool_types.dht_read_only, dhtReadOnly)
        // RS-28: no WebRTC offer in anonymous mode
        i(int_types.max_webtorrent_offers, webTorrentOffers(this))
        i(int_types.webtorrent_connection_timeout, webtorrentTimeoutSeconds.coerceIn(5, 3600))
        s(string_types.webtorrent_stun_server, webtorrentStunServer.trim())
        i(int_types.max_web_seed_connections, maxWebSeedConnections.coerceIn(0, 100))
        // RS-47: scrape of the queued torrents (BEP 48), never below one minute
        i(int_types.auto_scrape_interval, autoScrapeIntervalSeconds.coerceIn(60, 86_400))
        i(int_types.auto_scrape_min_interval, autoScrapeMinIntervalSeconds.coerceIn(60, 86_400))
        // BEP 14: at most one local announce per minute per torrent
        i(int_types.local_service_announce_interval, lsdIntervalSeconds.coerceIn(60, 3_600))
        b(bool_types.dht_prefer_verified_node_ids, dhtPreferVerifiedNodeIds)
        b(bool_types.dht_enforce_node_id, dhtEnforceNodeId)
        b(bool_types.dht_ignore_dark_internet, dhtIgnoreDarkInternet)
        // RS-22: DHT storage, always within the ranges of the screen (bounded memory)
        i(int_types.dht_max_torrents, dhtMaxTorrents.coerceIn(DHT_MAX_TORRENTS_RANGE))
        i(int_types.dht_max_peers, dhtMaxPeers.coerceIn(DHT_MAX_PEERS_RANGE))
        i(int_types.dht_max_dht_items, dhtMaxDhtItems.coerceIn(DHT_MAX_ITEMS_RANGE))
        i(int_types.dht_announce_interval, 10 * 60)
        b(bool_types.dht_restrict_routing_ips, true)
        b(bool_types.dht_restrict_search_ips, true)
        b(bool_types.enable_lsd, lsd)
        // RS-85: every active torrent announces itself (DHT, local network, trackers). libtorrent's
        // hidden caps (88, 60 and 1 600 auto-managed torrents) left the rest unannounced; -1 is none.
        // The queue settings above still decide which torrents are active.
        i(int_types.active_dht_limit, -1)
        i(int_types.active_lsd_limit, -1)
        i(int_types.active_tracker_limit, -1)
        b(bool_types.announce_to_all_trackers, announceToAllTrackers)
        b(bool_types.announce_to_all_tiers, announceToAllTiers)
        b(bool_types.prefer_udp_trackers, preferUdpTrackers)
        i(int_types.num_want, numWant)
        i(int_types.max_concurrent_http_announces, maxConcurrentHttpAnnounces.coerceIn(1, 1000))
        i(int_types.stop_tracker_timeout, stopTrackerTimeout.coerceIn(0, 60))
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
        i(int_types.max_paused_peerlist_size, if (pausedPeerlistSize > 0) pausedPeerlistSize.coerceAtMost(maxPeerlistSize.coerceAtLeast(1)) else maxPeerlistSize / 4)
        i(int_types.peer_turnover, peerTurnover.coerceIn(0, 100))
        i(int_types.peer_turnover_cutoff, peerTurnoverCutoff.coerceIn(0, 100))
        i(int_types.peer_turnover_interval, peerTurnoverIntervalSeconds.coerceIn(10, 86_400))
        i(int_types.suggest_mode, if (suggestPieces) suggest_mode_t.suggest_read_cache.swigValue() else suggest_mode_t.no_piece_suggestions.swigValue())
        i(int_types.predictive_piece_announce, predictivePieceAnnounceMs.coerceIn(0, 10_000))

        // Disk and memory
        i(int_types.aio_threads, aioThreads)
        i(int_types.hashing_threads, effectiveHashingThreads)
        i(int_types.max_queued_disk_bytes, maxQueuedDiskMiB.coerceIn(1, QUEUED_DISK_MAX_MIB) * 1024 * 1024)
        i(int_types.checking_mem_usage, checkingMemBlocks)
        i(int_types.send_buffer_watermark, sendBufferKiB * 1024)
        i(int_types.send_buffer_low_watermark, sendBufferLowKiB * 1024)
        i(int_types.send_buffer_watermark_factor, sendBufferFactor)
        i(int_types.file_pool_size, filePoolSize)
        i(int_types.close_file_interval, closeFileIntervalSeconds.coerceAtLeast(0))

        // Seeding
        // LC-20: with another action than a pause, the app checks the general limits itself
        val ours = organize.customLimitAction
        i(int_types.share_ratio_limit, if (shareRatioLimit > 0f && !ours) (shareRatioLimit * 100).toInt() else Int.MAX_VALUE)
        i(int_types.seed_time_limit, if (seedTimeLimitMinutes > 0 && !ours) seedTimeLimitMinutes * 60 else Int.MAX_VALUE)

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
        // I2P goes through a SAM bridge, beside (not instead of) the clearnet proxy: the built-in
        // router, or the I2P app given as "proxy" I2P.
        if (i2pBuiltIn && proxyType != ProxyType.I2P) {
            s(string_types.i2p_hostname, "127.0.0.1")
            i(int_types.i2p_port, I2P_SAM_PORT)
            b(bool_types.allow_i2p_mixed, i2pMixed)
            i(int_types.i2p_inbound_quantity, i2pInboundQuantity.coerceIn(1, 16))
            i(int_types.i2p_outbound_quantity, i2pOutboundQuantity.coerceIn(1, 16))
            i(int_types.i2p_inbound_length, i2pInboundLength.coerceIn(0, 7))
            i(int_types.i2p_outbound_length, i2pOutboundLength.coerceIn(0, 7))
        }
        if (proxyType == ProxyType.I2P) {
            s(string_types.i2p_hostname, proxyHost)
            i(int_types.i2p_port, proxyPort)
            b(bool_types.allow_i2p_mixed, i2pMixed)
            i(int_types.i2p_inbound_quantity, i2pInboundQuantity.coerceIn(1, 16))
            i(int_types.i2p_outbound_quantity, i2pOutboundQuantity.coerceIn(1, 16))
            i(int_types.i2p_inbound_length, i2pInboundLength.coerceIn(0, 7))
            i(int_types.i2p_outbound_length, i2pOutboundLength.coerceIn(0, 7))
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
        /** BD-5: Tribler peers by default, the best measured on the bench (see [triblerMaxPeers]). */
        const val TRIBLER_PEERS = 100

        /** BD-5: the default before the measure, moved once by [withMeasuredTribler]. */
        const val TRIBLER_PEERS_BEFORE = 30

        /** Connections on mobile data (see [preset], MOBILE_DATA). */
        const val MOBILE_CONNECTIONS = 500
        const val MOBILE_CONNECTIONS_PER_TORRENT = 200
        /** RS-12: DHT send ceiling on mobile data (libtorrent's default, 8 000 o/s, rounded to Kio). */
        const val MOBILE_DHT_KIB = 8
        /** RS-22: libtorrent's own DHT storage limits, kept on mobile data ([withMobileDhtStorage]). */
        const val LIBTORRENT_DHT_MAX_TORRENTS = 2_000
        const val LIBTORRENT_DHT_MAX_PEERS = 500
        const val LIBTORRENT_DHT_MAX_ITEMS = 700
        /** RS-22: ranges of the screen, also enforced on the settings pack. */
        val DHT_MAX_TORRENTS_RANGE = 100..20_000
        val DHT_MAX_PEERS_RANGE = 50..500
        val DHT_MAX_ITEMS_RANGE = 100..10_000

        /** SAM port of the built-in I2P router (127.0.0.1 only). */
        const val I2P_SAM_PORT = 7656
        /** HTTP proxy of the built-in I2P router, to reach .i2p sites. */
        const val I2P_HTTP_PROXY_PORT = 4444

        val DHT_ROUTERS = listOf(
            "dht.libtorrent.org:25401",
            "router.bittorrent.com:6881",
            "router.utorrent.com:6881",
            "dht.transmissionbt.com:6881",
            "dht.aelitis.com:6881",
            "router.bitcomet.com:6881",
            // added 9 Dec. 2026 (cahier « trackers publics » : nœuds d'amorçage en service)
            "router.silotis.us:6881",
            "dht.anacrolix.link:42069",
            "router.bittorrent.cloud:42069",
        )

        /** OPT-15: what the engine really takes. Rates: whole KiB/s, in bytes, in its signed 32 bits. */
        const val RATE_MAX = Int.MAX_VALUE / 1024 * 1024

        /** A rate typed in KiB/s, in bytes: past [RATE_MAX] it stays there instead of coming back low or negative. */
        fun rateBytes(kib: Long): Int = (kib.coerceIn(0, RATE_MAX / 1024L) * 1024).toInt()

        /** libtorrent keeps torrent_connect_boost in one byte. */
        const val CONNECT_BOOST_MAX = 255

        /** 2,048 MiB is one byte past its signed 32 bits: the write queue became the smallest one. */
        const val QUEUED_DISK_MAX_MIB = 2047

        /** OPT-13: default seconds for a peer to answer, and milliseconds for its first µTP packet. */
        const val CONNECT_SECONDS = 6
        const val UTP_CONNECT_MS = 1500

        /** Past this, a delay is not patience for a slow peer but slots held by the silent ones. */
        const val CONNECT_SECONDS_LONG = 20
        const val CONNECT_REV = 2

        /** OPT-17: name in libtorrent of [unansweredPerTorrent] (native patch 0022), and its highest value. */
        const val HALF_OPEN = "half_open_limit"
        const val UNANSWERED_MAX = 5000

        /** Routers added to [DHT_ROUTERS] on 9 Dec. 2026: given to settings saved before. */
        val DHT_ROUTERS_ADDED_DEC_2026 = listOf("router.silotis.us:6881", "dht.anacrolix.link:42069", "router.bittorrent.cloud:42069")

        /** All values of a profile. */
        /**
         * MAX_SPEED as earlier versions shipped it (before 9 Dec. 2026), for [movedToProfile]:
         * 4 hashing threads and no connect boost saved (the default) until the optimisations.
         */
        val MAX_SPEED_BEFORE_DEC_2026: List<BtSettings> get() = MAX_SPEED_DEC_2026_EARLY.let { listOf(it, it.copy(hashingThreads = 4, torrentConnectBoost = BtSettings().torrentConnectBoost)) }

        private val MAX_SPEED_DEC_2026_EARLY: BtSettings get() = BtSettings(
            profile = BtProfile.MAX_SPEED, dhtIndexer = true, dhtIndexerOnMobile = false, connectionsLimit = 1500, connectionsPerTorrent = 400,
            uploadSlots = 50, uploadSlotsPerTorrent = 16, connectionsPerSecond = 100, torrentConnectBoost = 400, activeDownloads = 10,
            activeSeeds = 10, activeLimit = 40, numWant = 400, maxOutRequestQueue = 2000, maxPeerlistSize = 20000, aioThreads = 8,
            hashingThreads = 0, maxQueuedDiskMiB = 64, checkingMemBlocks = 2048, sendBufferKiB = 4096, filePoolSize = 500,
            dhtSearchBranching = 16, dhtAggressiveLookups = true, multipleConnectionsPerIp = false, boostBelowPeers = 15,
        )

        /** The preset of [p], its active limits raised to the phone's measured safe value (RS-92, [ActiveLimits.raised]). */
        fun preset(p: BtProfile): BtSettings = ActiveLimits.raised(presetBeforeRs92(p)).copy(connectRev = CONNECT_REV, triblerPeersRev = 1)

        /** The preset of [p] as shipped before RS-92: fixed active limits, for [withMeasuredActive]. */
        fun presetBeforeRs92(p: BtProfile): BtSettings = when (p) {
            // Everything at its useful maximum (maintainer's rule, 9 Dec. 2026: nothing to touch). Values past
            // these gain nothing measured or exhaust the router (see BtSettingsCatalog).
            BtProfile.MAX_SPEED -> BtSettings(
                profile = p, dhtIndexer = true, dhtIndexerOnMobile = true, connectionsLimit = 2000, connectionsPerTorrent = 500,
                uploadSlots = 50, uploadSlotsPerTorrent = 16, connectionsPerSecond = 100, torrentConnectBoost = 500,
                connectBurstPerSecond = 500, unansweredPerTorrent = 1000,
                activeDownloads = 20, activeSeeds = 50, activeLimit = 200, numWant = 400, multipleConnectionsPerIp = true,
                boostBelowPeers = 50, maxOutRequestQueue = 2000, maxPeerlistSize = 50000, aioThreads = 8, hashingThreads = 0,
                maxQueuedDiskMiB = 64, checkingMemBlocks = 2048, sendBufferKiB = 4096, filePoolSize = 500, dhtSearchBranching = 16,
            )
            BtProfile.BALANCED -> BtSettings(profile = p)
            BtProfile.BATTERY -> BtSettings(
                profile = p, connectionsLimit = 150, connectionsPerTorrent = 60, uploadSlots = 8, uploadSlotsPerTorrent = 4,
                connectionsPerSecond = 10, connectBurstPerSecond = 10, unansweredPerTorrent = 0, torrentConnectBoost = 30, activeDownloads = 3, activeSeeds = 2, activeLimit = 6, numWant = 100,
                maxOutRequestQueue = 500, maxPeerlistSize = 3000, aioThreads = 2, hashingThreads = 1, maxQueuedDiskMiB = 2,
                checkingMemBlocks = 128, sendBufferKiB = 512, filePoolSize = 40, dhtSearchBranching = 5, dhtAggressiveLookups = false,
            )
            // Mobile data, « à fond » too (maintainer's choice of 9 Dec. 2026): every value of
            // [MAX_SPEED] except the number of connections. That one is a real limit, not caution:
            // behind a carrier's shared address (CGNAT) every peer takes one of the few hundred
            // ports the carrier gives the phone, shared with eMule and every other app; past it,
            // new connections (and the phone's other apps) fail.
            BtProfile.MOBILE_DATA -> presetBeforeRs92(BtProfile.MAX_SPEED).copy(
                profile = p, connectionsLimit = MOBILE_CONNECTIONS, connectionsPerTorrent = MOBILE_CONNECTIONS_PER_TORRENT,
                torrentConnectBoost = MOBILE_CONNECTIONS_PER_TORRENT,
                // the carrier's few hundred ports: peers called count too, and no faster start
                connectBurstPerSecond = 100, unansweredPerTorrent = 0,
            )
            BtProfile.POOR_LINK -> BtSettings(
                profile = p, connectionsLimit = 50, connectionsPerTorrent = 30, uploadSlots = 4, uploadSlotsPerTorrent = 2,
                connectionsPerSecond = 8, connectBurstPerSecond = 8, unansweredPerTorrent = 0, torrentConnectBoost = 30, activeDownloads = 1, activeSeeds = 1, activeLimit = 3, numWant = 50,
                maxOutRequestQueue = 300, maxPeerlistSize = 2000, aioThreads = 2, hashingThreads = 1, maxQueuedDiskMiB = 2,
                checkingMemBlocks = 128, sendBufferKiB = 256, filePoolSize = 40, dhtSearchBranching = 5,
                peerConnectTimeout = 20, utpConnectTimeoutMs = 3000, requestTimeout = 60, peerTimeout = 240,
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

/** BD-5: Tribler peers saved at the old default (30) take the measured one, once; a value set by hand stays. */
fun BtSettings.withMeasuredTribler(): BtSettings = if (triblerPeersRev >= 1) {
    this
} else {
    copy(triblerMaxPeers = if (triblerMaxPeers == BtSettings.TRIBLER_PEERS_BEFORE) BtSettings.TRIBLER_PEERS else triblerMaxPeers, triblerPeersRev = 1)
}
