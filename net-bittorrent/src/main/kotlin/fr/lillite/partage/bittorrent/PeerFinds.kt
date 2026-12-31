package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts

/**
 * What told us about a peer (BD-13). libtorrent marks its own finds ([bit], peer_info::source); the
 * app adds the networks it asks itself and gives to libtorrent.
 */
enum class PeerOrigin(private val labelKey: String, internal val bit: Int = 0) {
    TRACKER("bt.peerOrigin.tracker", 1),
    DHT("bt.peerOrigin.dht", 2),
    PEX("bt.peerOrigin.pex", 4),
    LSD("bt.peerOrigin.lsd", 8),
    RESUME("bt.peerOrigin.resume", 16),
    INCOMING("bt.peerOrigin.incoming", 32),
    WEBTORRENT("bt.peerOrigin.webtorrent"),
    VUZE("bt.peerOrigin.vuze"),
    I2P_DHT("bt.peerOrigin.i2pDht"),
    I2P_TRACKER("bt.peerOrigin.i2pTracker"),
    TRIBLER("bt.peerOrigin.tribler"),
    MANUAL("bt.peerOrigin.manual"),
    ;

    val label: String get() = Texts.get(labelKey)

    /** libtorrent does not tell which I2P peer is which: whether these answered is not known. */
    val reachKnown: Boolean get() = this != I2P_DHT && this != I2P_TRACKER

    /** Finds peers of a torrent, but cannot be searched for torrents: said in the app, so that nobody waits for results. */
    val peersOnly: Boolean get() = this == VUZE || this == I2P_DHT || this == I2P_TRACKER

    companion object {
        /** The origins of a peer libtorrent lists, from its source and flags. */
        fun of(source: Int, flags: Int): Set<PeerOrigin> = entries.filterTo(LinkedHashSet()) { it.bit != 0 && source and it.bit != 0 }.apply {
            // a WebRTC peer comes from a WebSocket tracker: its own network
            if (flags and PeerFlags.RTC != 0) {
                remove(TRACKER)
                add(WEBTORRENT)
            }
        }
    }
}

/**
 * One origin's part (BD-13): peers it [found], of which [reached] answered us; [alone] of the found and
 * [aloneReached] of the reached came from it only: what would be lost without it.
 */
data class OriginCount(val origin: PeerOrigin, val found: Int, val reached: Int, val alone: Int, val aloneReached: Int)

private fun ip(address: String) = address.substringBeforeLast(':')

/** The IP address of a known peer, who found it, whether it answered. */
private class FoundPeer(val ip: String) {
    val origins: MutableSet<PeerOrigin> = java.util.EnumSet.noneOf(PeerOrigin::class.java)
    var reached = false

    /** Only known by the port it called us from: its real one, once a network tells it, takes its place. */
    var callerOnly = false

    /** The port it last called us from, when it is known by another. */
    var calledFrom: String? = null
}

/** Sums of [OriginCount], one peer at a time. */
private class Tally {
    private val sums = java.util.EnumMap<PeerOrigin, IntArray>(PeerOrigin::class.java)
    var found = 0
        private set
    var reached = 0
        private set

    fun add(p: FoundPeer) {
        found++
        if (p.reached) reached++
        val alone = p.origins.size == 1
        for (o in p.origins) add(o, intArrayOf(1, if (p.reached) 1 else 0, if (alone) 1 else 0, if (alone && p.reached) 1 else 0))
    }

    fun add(other: Tally) {
        found += other.found
        reached += other.reached
        other.sums.forEach { (o, n) -> add(o, n) }
    }

    fun counts(): List<OriginCount> = sums.map { (o, n) -> OriginCount(o, n[0], n[1], n[2], n[3]) }

    private fun add(o: PeerOrigin, n: IntArray) {
        val sum = sums.getOrPut(o) { IntArray(4) }
        n.forEachIndexed { i, v -> sum[i] += v }
    }
}

/** The peers of a torrent, the least recently seen first. */
private class Swarm {
    val peers = LinkedHashMap<String, FoundPeer>(16, 0.75f, true)

    /** The last peer known at each IP address, and the one behind each port peers called us from. */
    private val byIp = HashMap<String, String>()
    private val callers = HashMap<String, String>()

    /** What was counted of the peers no longer remembered. */
    val gone = Tally()

    /** The address under which the peer that calls from [address] is known. */
    fun known(address: String, calling: Boolean): String? = when {
        address in peers -> address

        calling -> callers[address] ?: byIp[ip(address)]

        // it had called us before a network told its real port
        else -> byIp[ip(address)]?.takeIf { peers[it]?.callerOnly == true }
    }

    fun put(address: String, p: FoundPeer) {
        peers[address] = p
        byIp[p.ip] = address
    }

    fun drop(address: String): FoundPeer? {
        val p = peers.remove(address) ?: return null
        byIp.remove(p.ip, address)
        p.calledFrom?.let { callers.remove(it) }
        return p
    }

    fun calls(p: FoundPeer, address: String, from: String) {
        if (address == from || p.calledFrom == from) return
        p.calledFrom?.let { callers.remove(it) }
        p.calledFrom = from
        callers[from] = address
    }

    fun tally(): Tally = Tally().also { t ->
        t.add(gone)
        peers.values.forEach(t::add)
    }
}

/**
 * Remembers, for this run of the app, who found each peer of each torrent (BD-13). It only watches: no
 * peer is added, dropped or preferred because of it. A peer found several ways keeps every origin.
 *
 * libtorrent only tells the origin of the peers it has a connection with, open or being tried: a
 * peer it knows but never tried is not counted, nor one tried between two looks. One that calls us does
 * so from a port of its own making: it is taken for the peer already known at that IP address, so
 * several callers behind one address (a mobile operator, a VPN) count as one.
 *
 * Past the caps, the least recently seen are forgotten but stay in the sums: one that comes back
 * later counts again.
 */
class PeerFinds(private val maxPerTorrent: Int = 5_000, private val maxInAll: Int = 50_000) {
    private var inAll = 0
    private val torrents = HashMap<String, Swarm>()
    private var missing = emptySet<String>()

    /** The network [origin] gave the peer [address] (« ip:port », or an I2P destination hash) for torrent [id]. */
    @Synchronized fun found(id: String, address: String, origin: PeerOrigin) {
        peer(id, address, calling = false).origins += origin
    }

    /** libtorrent lists the peer [address] with [origins]; [open]: it answered (no longer being tried); [calling]: it called us. */
    @Synchronized fun seen(id: String, address: String, origins: Set<PeerOrigin>, open: Boolean, calling: Boolean = false) {
        if (origins.isEmpty() && torrents[id]?.known(address, calling) == null) return
        val p = peer(id, address, calling)
        p.origins += origins
        if (calling) p.origins += PeerOrigin.INCOMING
        if (open) p.reached = true
    }

    /** Per origin, those with at least one peer, for torrent [id]. */
    @Synchronized fun of(id: String): List<OriginCount> = torrents[id]?.tally()?.counts().orEmpty()

    /** All torrents together: a peer of two torrents counts twice. */
    @Synchronized fun total(): List<OriginCount> = Tally().also { t -> torrents.values.forEach { t.add(it.tally()) } }.counts()

    /** Peers of torrent [id], each once: found, and reached. */
    @Synchronized fun peers(id: String): Pair<Int, Int> = torrents[id]?.tally()?.let { it.found to it.reached } ?: (0 to 0)

    @Synchronized fun forget(id: String) {
        inAll -= torrents.remove(id)?.peers?.size ?: 0
    }

    /** Only the torrents [ids] exist. One missing twice in a row goes: one just added may not be listed yet. */
    @Synchronized fun keepOnly(ids: Set<String>) {
        val now = torrents.keys - ids
        now.filter { it in missing }.forEach { forget(it) }
        missing = now
    }

    /** Torrent [old] is known by [id] from now on (a hybrid magnet, once its file list is in). */
    @Synchronized fun rename(old: String, id: String) {
        val was = torrents[old] ?: return
        forget(old)
        for ((address, p) in was.peers) {
            val now = peer(id, address, calling = p.callerOnly)
            now.origins += p.origins
            now.reached = now.reached || p.reached
        }
        if (was.gone.found > 0) torrents.getOrPut(id) { Swarm() }.gone.add(was.gone)
    }

    private fun peer(id: String, address: String, calling: Boolean): FoundPeer {
        val swarm = torrents.getOrPut(id) { Swarm() }
        val known = swarm.known(address, calling)
        if (known != null) {
            val p = swarm.peers.getValue(known)
            when {
                calling -> swarm.calls(p, known, address)

                known != address -> realPort(swarm, p, known, address)

                // it called from its real port
                else -> p.callerOnly = false
            }
            return p
        }
        makeRoom(swarm)
        inAll++
        return FoundPeer(ip(address)).also {
            it.callerOnly = calling
            swarm.put(address, it)
        }
    }

    /** [p], known by the port [from] it called us from, really listens on [address]. */
    private fun realPort(swarm: Swarm, p: FoundPeer, from: String, address: String) {
        val called = p.calledFrom ?: from
        swarm.drop(from)
        p.callerOnly = false
        p.calledFrom = null
        swarm.put(address, p)
        swarm.calls(p, address, called)
    }

    private fun makeRoom(swarm: Swarm) {
        val from = when {
            swarm.peers.size >= maxPerTorrent -> swarm
            inAll >= maxInAll -> torrents.values.maxBy { it.peers.size }
            else -> return
        }
        from.gone.add(from.drop(from.peers.keys.first()) ?: return)
        inAll--
    }

    companion object {
        /** The address peers are told apart by: the same peer, written by a network or by libtorrent, gives the same. */
        fun address(ip: String, port: Int): String {
            val bare = ip.removePrefix("[").substringBefore(']').substringBefore('%').lowercase()
            if (':' !in bare) return "$bare:$port"
            return "[" + runCatching { java.net.InetAddress.getByName(bare).hostAddress }.getOrDefault(bare).substringBefore('%') + "]:$port"
        }
    }
}
