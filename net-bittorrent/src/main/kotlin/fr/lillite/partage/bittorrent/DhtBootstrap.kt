package fr.lillite.partage.bittorrent

/**
 * RS-38: the bootstrap nodes the DHT starts from. The user's list ([BtSettings.dhtBootstrapNodes])
 * is never shortened: a node the « Veille nœuds DHT » robot found mute ([CATALOGUE_MUTE]), or whose
 * name did not resolve on this phone at the previous start ([DhtRoutersCheck], kept by
 * [TorrentEngine]), is only skipped when the session starts, and shown as skipped. The nodes the
 * robot found alive ([CATALOGUE_ALIVE]) that the list lacks are added beside it, only when the list
 * holds public nodes of the catalogue (a private list, for a test network for instance, stays as it is).
 * Plain Kotlin, tested on the JVM.
 */
object DhtBootstrap {
    /** Day of the robot's last report copied here (`.github/workflows/veille-dht-amorcage.yml`). */
    const val CATALOGUE_CHECKED = "2026-12-21"

    /**
     * Mute for at least two Mondays in a row, kept in [BtSettings.DHT_ROUTERS]: « host:port » → what
     * the robot saw. Same keys as MUETS_CONNUS in `.github/scripts/dht_amorcage.py` (its self-test
     * checks it); taken out of both once the robot says it answers again.
     */
    val CATALOGUE_MUTE: Map<String, String> = linkedMapOf(
        "dht.aelitis.com:6881" to "no answer to the DHT ping since 14 Dec. 2026",
        "router.bitcomet.com:6881" to "DNS name unknown since 14 Dec. 2026",
        "dht.anacrolix.link:42069" to "DNS name unknown since 14 Dec. 2026",
        "router.bittorrent.cloud:42069" to "DNS name unknown since 14 Dec. 2026",
    )

    /** Nodes that answered the robot's DHT ping (BEP 5) at [CATALOGUE_CHECKED]. */
    val CATALOGUE_ALIVE: List<String> = listOf(
        "dht.libtorrent.org:25401",
        "router.bittorrent.com:6881",
        "router.utorrent.com:6881",
        "dht.transmissionbt.com:6881",
    )

    /**
     * What a start uses: [start] goes to libtorrent; [skipped] are nodes of the list left out this
     * time (still in the list); [added] come from the catalogue.
     */
    data class Plan(val start: List<String>, val skipped: List<String> = emptyList(), val added: List<String> = emptyList())

    /**
     * The start list from the user's [nodes], [locallyDead] (host names that did not resolve at the
     * previous start), the catalogue's [mute] and [alive] nodes. Never empty when [nodes] is not: if
     * every node would be skipped, the whole list is tried as before.
     */
    fun plan(
        nodes: List<String>,
        locallyDead: Set<String>,
        mute: Set<String> = CATALOGUE_MUTE.keys,
        alive: List<String> = CATALOGUE_ALIVE,
    ): Plan {
        val list = nodes.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy(::key)
        fun dead(n: String) = key(n) in mute || DhtRoutersCheck.host(n)?.let { it in locallyDead } == true
        val skipped = list.filter(::dead)
        val known = list.map(::key).toSet()
        val catalogue = (mute + alive.map(::key)).toSet()
        val added = if (list.none { key(it) in catalogue }) emptyList() else alive.filter { key(it) !in known && !dead(it) }
        val start = list.filterNot(::dead) + added
        return if (start.isEmpty()) Plan(list) else Plan(start, skipped, added)
    }

    /**
     * The plan for [s] with [recorded] (the host names that did not resolve at the previous start).
     * The record is ignored where the check at start does not run ([DhtRoutersCheck.allowed]: proxy,
     * I2P, anonymous mode): it could not be refreshed there, so an old record would hold forever.
     */
    fun planFor(s: BtSettings, recorded: Set<String>): Plan =
        plan(s.dhtBootstrapNodes, if (DhtRoutersCheck.allowed(s)) recorded else emptySet())

    /**
     * Time from the session start to [DHT_HUNDRED_NODES] nodes in the routing table, 0 until then;
     * [fromSaved]: the session started from a saved routing table (a fresh one is slower to fill).
     */
    data class HundredNodes(val ms: Long = 0L, val fromSaved: Boolean = false)

    /** « Host:Port » compared without case or spaces. */
    internal fun key(node: String): String = node.trim().lowercase()

    /** The record of the previous start: one host name a line. */
    fun parseRecord(text: String): Set<String> =
        text.lineSequence().map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

    /**
     * What to keep after a check at start: the hosts that did not resolve. Null when nothing resolved
     * at all (no network or DNS down): the previous record stays, the phone learnt nothing.
     */
    fun recordOf(r: DhtRoutersCheck.Result): String? =
        if (r.alive.isEmpty()) null else r.dead.joinToString("\n", postfix = if (r.dead.isEmpty()) "" else "\n")
}
