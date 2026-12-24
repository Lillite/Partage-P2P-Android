package fr.lillite.partage.ed2k

/** Kad settings (Réglages › eMule › Kad); read every few seconds. */
data class KadConfig(
    /** Publish our files (keywords, sources, notes). */
    val publish: Boolean = true,
    /** Act as buddy for firewalled clients when we are open. */
    val serveBuddy: Boolean = true,
    /** Most answers kept from one keyword search (eMule: 300). */
    val maxResults: Int = 0,
    /** Kad keyword searches at the same time (read at start). */
    val parallelSearches: Int = 5,
    /** Contacts of one /24 allowed in a bucket of the routing table (eMule: 2). */
    val perSubnet: Int = 2,
    /** nodes.dat addresses tried in order when Kad has no contact left. */
    val nodesUrls: List<String> = Ed2kEngine.DEFAULT_NODES_URLS,
    /** RS-74, RS-76: what the harvest of the live feed may do now. */
    val harvest: HarvestConfig = HarvestConfig(),
    /** RS-1 to RS-7, RS-34: how the searches reach more files (on by default: RS-1 and RS-4, what the bench kept). */
    val search: SearchTuning = SearchTuning(),
    /**
     * RS-44: announce Kad 0x05 again, with its old packets only (no obfuscation of ours, no verify
     * keys, no TCP Kad opcodes, no AICH on keywords), to cut an interoperability problem of
     * Kad 0x0a (eMule 0.72a's version, the default). Read at Kad's start.
     */
    val legacyKad05: Boolean = false,
)

/** One line of the Kad screen's search list. */
data class KadSearchInfo(
    /** "Mots-clés", "Sources", "Notes", "Publication", "Buddy", "Amorçage"… */
    val kind: String,
    /** Keyword, file name or Kad ID. */
    val key: String,
    /** Answers (files, sources, notes), or nodes known while it runs. */
    val answers: Int,
    val startedAt: Long,
    val running: Boolean,
)

data class KadBucket(val live: Int, val replacements: Int)

/** Everything the Kad screen shows; built on demand. */
data class KadDetails(
    val kadId: String,
    val udpPort: Int,
    val contacts: Int,
    val replacements: Int,
    /** Routing table, farthest bucket first. */
    val buckets: List<KadBucket>,
    /** null while the first check runs. */
    val tcpFirewalled: Boolean?,
    val udpOpen: Boolean,
    val firewallChecking: Boolean,
    val externalAddress: String?,
    val buddy: BuddyState,
    val publish: KadPublishStats,
    val searches: List<KadSearchInfo>,
    /** What we store for others: keyword files, sources, notes. */
    val stored: Triple<Int, Int, Int>,
    val droppedRequests: Long,
    val bannedIps: Int,
    val refusedContacts: Long,
    /** Contacts once a minute, last 24 h, oldest first. */
    val history: List<Int>,
)

/** A source that put us in its waiting queue (we ask again every 29 min). */
data class QueuedSource(
    val md4Hex: String,
    val address: String,
    val rank: Int,
    val since: Long,
    /** Last OP_REASKACK received over UDP; 0 when none. */
    val lastUdpAnswer: Long,
    val udpAnswers: Int,
    val udp: Boolean,
    /** Connection kept open (we are firewalled): reasks go over TCP. */
    val kept: Boolean = false,
    val tcpReasks: Int = 0,
)
