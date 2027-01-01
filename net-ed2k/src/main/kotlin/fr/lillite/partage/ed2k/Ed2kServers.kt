package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import org.dkf.jed2k.PeerInfo
import org.dkf.jed2k.Session
import org.dkf.jed2k.alert.Alert
import org.dkf.jed2k.alert.ServerConectionClosed
import org.dkf.jed2k.alert.ServerIdAlert
import org.dkf.jed2k.alert.ServerInfoAlert
import org.dkf.jed2k.alert.ServerListAlert
import org.dkf.jed2k.alert.ServerMessageAlert
import org.dkf.jed2k.alert.ServerStatusAlert
import org.dkf.jed2k.exception.BaseErrorCode
import org.dkf.jed2k.exception.ErrorCode
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.SearchEntry
import org.dkf.jed2k.protocol.server.search.SearchRequest
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** How servers are used; read live, so Wi-Fi / mobile data changes apply at once. */
data class ServerPolicy(
    /** False: no server at all, Kad only. */
    val connect: Boolean = true,
    /** Connect on start and reconnect after a drop. */
    val autoConnect: Boolean = true,
    /** Only static (favourite) servers for the TCP logins. */
    val favoritesOnly: Boolean = false,
    /** Secondary logins kept beside the primary one (0 and up, [ALL_SERVERS] for all of them). */
    val secondary: Int = 3,
    /** Search sent by UDP to every server of the list. */
    val globalSearch: Boolean = true,
    /** Sources asked by UDP of every server of the list; also enables the status pings. */
    val udpSources: Boolean = true,
    /** Servers tried first on the current network (favourites for Wi-Fi or for mobile data). */
    val preferred: Set<String> = emptySet(),
) {
    companion object {
        /** SV-35: [secondary] for « all ». A plain big number: an older version brings it back to its own limit. */
        const val ALL_SERVERS = 1000
    }
}

/** One TCP server link: the primary one or a secondary one. */
data class ServerSlot(
    val entry: ServerEntry,
    val primary: Boolean,
    val since: Long,
    val clientId: Int = 0,
    val users: Long = 0,
    val files: Long = 0,
    val loggedIn: Boolean = false,
)

/**
 * Everything about servers while eMule runs: the primary login (ID, search), the
 * secondary logins (sources and callbacks from several servers at once), and the UDP
 * side with every server of the list (status, sources, global search).
 *
 * Called from the engine loop only (one thread), except the UDP listener.
 */
internal class Ed2kServers(
    val list: ServerList,
    private val policy: () -> ServerPolicy,
    private val now: () -> Long = System::currentTimeMillis,
    /** Where the last server that gave us a high ID is kept (CX-14); null keeps it in memory only. */
    private val lastHighFile: java.io.File? = null,
    /** TM-7: what was asked of each server for sources lately is kept there. */
    asksFile: java.io.File? = null,
    /** SV-37: the servers that refused us are kept there. */
    restsFile: java.io.File? = null,
) {
    /** Last server that gave a high ID, and when (ms): tried first at the next start (CX-14). */
    @Volatile private var lastHighRead = false
    @Volatile private var lastHighValue: Pair<String, Long>? = null
    /** Read on first use (the engine thread), not when the engine is built. */
    private var lastHigh: Pair<String, Long>?
        get() {
            if (!lastHighRead) {
                lastHighValue = runCatching {
                    lastHighFile?.takeIf { it.isFile }?.readText()?.trim()?.split('\t')?.takeIf { it.size == 2 }
                        ?.let { (id, at) -> at.toLongOrNull()?.let { id to it } }
                }.getOrNull()
                lastHighRead = true
            }
            return lastHighValue
        }
        set(v) { lastHighValue = v; lastHighRead = true }

    /** The memory is used for the first connection of a start only; reconnections keep the usual order. */
    @Volatile private var firstConnectionDone = false

    internal val lastHighId: String? get() = lastHigh?.first

    private fun rememberHigh(id: String) {
        val t = now()
        if (lastHigh?.first == id && t - (lastHigh?.second ?: 0) < 3_600_000L) return
        lastHigh = id to t
        lastHighFile?.let { f -> runCatching { f.writeTextAtomically("$id\t$t") }.onFailure { Journal.w(TAG, "Dernier serveur non mémorisé : ${it.message}") } }
    }

    /**
     * The last server that gave a high ID, when it may go before the usual order: still in the
     * list and allowed, not busy, not just failed, seen within [LAST_HIGH_MAX_AGE], and of the
     * same priority (and favourite rank) as the one the usual order would pick, so the user's
     * priorities always win.
     */
    private fun lastHighCandidate(c: List<ServerEntry>, usual: ServerEntry?, busy: Set<String>): ServerEntry? {
        val (id, at) = lastHigh?.takeUnless { firstConnectionDone } ?: return null
        val age = now() - at
        // too old, or dated in the future (clock moved back): not trusted
        val fresh = age <= LAST_HIGH_MAX_AGE && age >= -24 * 3_600_000L
        val e = c.firstOrNull { it.id == id }?.takeIf { fresh && usable(it, busy) } ?: return null
        return e.takeIf { usual == null || !outranks(usual, e) }
    }

    /** Free to dial now: not busy, not just failed, not resting after repeated failures. */
    private fun usable(e: ServerEntry, busy: Set<String>): Boolean =
        e.id !in busy && !recentlyFailed(e.id) && e.fails < BACKOFF_FAILS

    /** [usual] must go before [e]: higher priority, static against non-static, or a favourite of the user. */
    private fun outranks(usual: ServerEntry, e: ServerEntry): Boolean {
        val higher = ServerList.prioRank(e.priority) > ServerList.prioRank(usual.priority)
        val staticFirst = usual.static && !e.static
        val pref = policy().preferred
        val favourite = pref.isNotEmpty() && usual.id in pref && e.id !in pref
        return higher || staticFirst || favourite
    }

    private var session: Session? = null
    @Volatile private var udp: ServerUdp? = null
    private val slots = ConcurrentHashMap<String, ServerSlot>()
    /** Servers the user picked: tried first, in this order. */
    @Volatile private var preferred: ServerEntry? = null
    /** When each server was last asked for its status; negative once settled (answered or failed). */
    private val lastPing = ConcurrentHashMap<String, Long>()
    private val described = HashSet<String>()
    private var pingQueue = ArrayDeque<ServerEntry>()
    /** SV-16: servers whose status the user asked for, asked at the next tick. */
    private val pingAsked = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private var udpSourcesQueue = ArrayDeque<String>()
    private var lastUdpSources = 0L
    private val asks = SourceAsks(asksFile).also { a ->
        a.load(now())
        a.alias = ::addressId
    }
    private val firstRound = FirstRound(asks)
    private var lastAsksSave = 0L

    /** A first round asked servers since the last save: if Android kills the app now, they must not be asked again. */
    private var roundUnsaved = false
    @Volatile private var lastAnswer = 0L
    private var lastPrune = 0L
    private var lastSave = 0L
    private val messages = CopyOnWriteArrayList<String>()
    private val searchListeners = CopyOnWriteArrayList<(String, List<SearchEntry>) -> Unit>()
    /**
     * Links closed on purpose, counted by server (ticket #202): the same server opened twice in a
     * row closes two of its links, and each close takes one mark.
     */
    private val closing = ClosingLinks()
    /** Called after each server login (primary or secondary): our files are offered to it. */
    @Volatile var onLogin: (String) -> Unit = {}
    /** Off after the user disconnects by hand, until they pick a server again. */
    @Volatile private var userStopped = false

    /** EM-14: the user left the servers by hand; automatic repairs must not reconnect them. */
    val stoppedByUser: Boolean get() = userStopped

    /**
     * True while the first login should wait for the router's ports (CX-7): eMule does the same
     * with UPnP, so the server sees an open port and gives a high ID at once. The engine bounds it.
     */
    @Volatile var waitPorts: () -> Boolean = { false }

    /**
     * DG-51: the phone has a network. Without one, no server is dialled or asked, and what fails says
     * nothing about the servers: a night in airplane mode used to try one server per second and count
     * each try against it, until the servers left the list. Read under this object's lock: it must not block.
     */
    @Volatile var online: () -> Boolean = { true }

    /** Servers whose link was closed because the phone changed network (CX-1): no failure, same server again. */
    private val networkDropped = ConcurrentHashMap.newKeySet<String>()

    /** Server to log in to again first (after a network change or for a high ID), once. */
    @Volatile private var resumeEntry: ServerEntry? = null

    /** When the last reconnection for a high ID was made (CX-8): never two within [RETRY_DELAY]. */
    @Volatile private var lastRelog = Long.MIN_VALUE / 2

    /** When the router's ports last opened (CX-8); 0 = not on this network. */
    @Volatile private var portsOpenedAt = 0L

    /** Reconnections made for a high ID since the last start or network change (one at most). */
    @Volatile var relogsForHighId = 0
        private set

    val primary: ServerSlot? get() = slots.values.firstOrNull { it.primary }
    /** IPv6 sources from servers' UDP answers (eMule Qt's extension), dialled directly. */
    @Volatile var ipv6Sources: ((hash: ByteArray, sources: List<InetSocketAddress>) -> Unit)? = null

    /** TM-1: a server's status answer gave its key for our address, or low ID sources only it can introduce. */
    @Volatile var onAccess: (ServerUdpAccess) -> Unit = {}
    @Volatile var lowIdSources: ((server: InetSocketAddress, hash: ByteArray, lowIds: List<Int>) -> Unit)? = null

    /** TM-1: servers whose key a NAT callback waits for (asked at the next tick, obfuscated then plain). */
    private val keysWanted = java.util.concurrent.ConcurrentLinkedQueue<InetSocketAddress>()

    fun wantKey(server: InetSocketAddress) { if (keysWanted.size < 64) keysWanted.add(server) }

    /** "ip:port" of a server listed by its name, once it was written to. */
    private fun addressId(id: String): String? =
        if (id.first().isDigit()) null else udp?.addressOf(id)?.let { "${it.address.hostAddress}:${it.port}" }

    private fun saveAsks(t: Long) {
        if (t - lastAsksSave <= if (roundUnsaved) ASKS_SAVE_SOON else ASKS_SAVE_EVERY) return
        lastAsksSave = t
        roundUnsaved = false
        asks.save(t)
    }

    private fun askKeys(u: ServerUdp) {
        while (true) {
            val at = keysWanted.poll() ?: return
            keyServer(u, at)?.let {
                u.cryptPing(it)
                askStatus(it.id)
            }
        }
    }

    /**
     * Only a server of our own list, never an address learnt from a peer; and as the peer named it,
     * not one our rules leave alone (fake, filtered, in quarantine) unless we are logged in there.
     */
    private fun keyServer(u: ServerUdp, at: InetSocketAddress): ServerEntry? {
        val e = u.idAt(at)?.let(list::get) ?: list.get("${at.address?.hostAddress}:${at.port}")
            ?: slots.values.firstOrNull { it.entry.port == at.port && resolved(it.entry) == at.address }?.entry
        return e?.takeIf { usable(it.id) }
    }

    /** Logged in there, or a server our rules let us use. */
    private fun usable(id: String) = id in slots.keys || candidates().any { it.id == id }

    private fun resolved(e: ServerEntry) = runCatching { java.net.InetAddress.getByName(e.host) }.getOrNull()

    val secondaries: List<ServerSlot> get() = slots.values.filter { !it.primary }.sortedBy { it.entry.name.lowercase() }
    /** Last messages of the servers (MOTD, warnings), newest last. */
    val serverMessages: List<String> get() = messages.toList()

    @Synchronized
    fun start(s: Session, udpPort: Int) {
        session = s
        slots.clear(); lastPing.clear(); described.clear(); messages.clear(); closing.clear()
        portsOpenedAt = 0L; relogsForHighId = 0
        networkDropped.clear(); resumeEntry = null; lastCut = null; firstConnectionDone = false
        pingQueue = ArrayDeque(); udpSourcesQueue = ArrayDeque()
        udp = runCatching { ServerUdp(udpPort, listener, bind = s.bindAddress) }
            .onFailure { Journal.w(TAG, "Canal UDP des serveurs indisponible : ${it.message}") }
            .getOrNull()
        connectNext()
    }

    /** VP-4: the UDP channel closed at once, a search under way included; never waits for the lock. */
    fun cutUdp() { udp?.close() }

    @Synchronized
    fun stop() {
        udp?.close(); udp = null
        session = null
        asks.save(now())
        slots.clear()
        rests.save()
        list.save()
    }

    // ---- TCP logins ----

    /** The user picked a server: it becomes the primary one. */
    @Synchronized
    fun connect(e: ServerEntry) {
        // SV-32, SV-37: « Connect » is the user's word, above « Never » and above a rest
        val at = endpoint(e.id)
        list.servers.value.filter { it.link == ServerLinkChoice.NEVER && (it.id == e.id || endpoint(it.id) == at) }.forEach { list.setLink(it.id, ServerLinkChoice.AUTO) }
        forgive(e.id)
        preferred = e
        resumeEntry = null
        lastCut = null
        userStopped = false
        // a secondary link of that server closes; the primary one is closed by openPrimary (ticket #202)
        slots[e.id]?.takeIf { !it.primary }?.let {
            slots.remove(e.id)
            closing += it.entry.id
            session?.disconnectSecondary(it.entry.id)
        }
        openPrimary(e)
    }

    /** The user wants no server at all (Kad only). */
    @Synchronized
    fun disconnect() {
        userStopped = true
        resumeEntry = null
        lastCut = null
        val s = session ?: return
        // Their close alerts come later: without this mark, the one of the old primary link
        // would be taken for a failure of the next link to the same server (the « Reconnecter »
        // button right after « Déconnecter »), which then stays unused for 2 minutes.
        closing += slots.keys
        s.disconnectFrom()
        slots.values.filter { !it.primary }.forEach { s.disconnectSecondary(it.entry.id) }
        slots.clear()
    }

    private fun openPrimary(e: ServerEntry) {
        val s = session ?: return
        // jed2k closes the primary link still open before dialling (ticket #202): that close
        // belongs to the old link, never to the new one, even when both are the same server.
        slots.values.filter { it.primary }.forEach { slots.remove(it.entry.id); closing += it.entry.id }
        slots[e.id] = ServerSlot(e, primary = true, since = now())
        Journal.i(TAG, "Connexion au serveur ${e.name} (${e.id})")
        // SV-17: a less safe server is always written down, with its reason.
        list.get(e.id)?.let { list.safety(it) }?.takeIf { it.level == ServerSafety.RISKY }
            ?.let { Journal.w(TAG, "Serveur ${e.name} (${e.id}) moins sûr, connexion choisie par l'utilisateur : ${it.reason}") }
        Journal.reconnect("serveur eD2k", e.id)
        s.connectoTo(e.id, e.host, e.port)
    }

    private val autoConnect: Boolean get() = !userStopped && policy().let { it.connect && it.autoConnect }

    /** Servers allowed for TCP logins, best first; the network's favourites lead. */
    private fun tcpCandidates(): List<ServerEntry> {
        val p = policy()
        val all = unwanted().let { never -> candidates().filter { (!p.favoritesOnly || it.static) && (never.isEmpty() || endpoint(it.id) !in never) } }
        if (p.preferred.isEmpty()) return all
        val (fav, rest) = all.partition { it.id in p.preferred }
        return fav + rest
    }

    private fun connectNext() {
        if (!autoConnect || session == null) return
        if (!online() || waitPorts()) return // offline (DG-51): the next tick with a network dials
        val busy = slots.keys
        resumeEntry?.let { r ->
            resumeEntry = null
            if (r.id !in busy && welcome(r.id)) { openPrimary(r); return }
        }
        val next = nextServer(busy) ?: return
        firstConnectionDone = true
        openPrimary(next)
    }

    /** The server [connectNext] dials: the preferred one, else the first candidate free of recent failures. */
    private fun nextServer(busy: Set<String>): ServerEntry? {
        val all = tcpCandidates()
        // SV-37: a server that refused us waits; one that was only silent is better than none at all
        val c = all.filterNot { rests.resting(it.id, now()) }.ifEmpty { all.filter { rests[it.id]?.sure == 0 } }
        // SV-13: a less safe server the user picked served for that link only (drop, restart).
        if (preferred?.let { list.isRiskyForAuto(it.id) } == true) preferred = null
        val usual = c.firstOrNull { usable(it, busy) }
        return preferred?.takeIf { it.id !in busy && (list.get(it.id)?.fails ?: 0) < 2 && welcome(it.id) }
            ?: lastHighCandidate(c, usual, busy) // CX-14
            ?: usual
            ?: c.firstOrNull { it.id !in busy && !recentlyFailed(it.id) }
    }

    /** "Smart reconnect": a server that just dropped us is not tried again for 2 minutes. */
    private val failedAt = ConcurrentHashMap<String, Long>()

    /** SV-37: closes in a row that could not be blamed on the server for sure: each makes the next try wait longer. */
    private val doubtful = ConcurrentHashMap<String, Int>()
    private fun recentlyFailed(id: String) = (failedAt[id] ?: 0) > now() - RETRY_DELAY * (1 + (doubtful[id] ?: 0).coerceAtMost(4))

    /** Servers that cut a link shortly after the login, and when: not called back at once, even picked by the user. */
    private val cutShort = ConcurrentHashMap<String, Long>()

    /** SV-32, SV-37: this server may be dialled first: not « Never », not at rest, not cut a moment ago. */
    private fun welcome(id: String): Boolean {
        val cut = cutShort[id]?.let { now() - it < RETRY_DELAY && recentlyFailed(id) } == true
        return !cut && !rests.resting(id, now()) && endpoint(id) !in unwanted()
    }

    /** The servers the app may use, best first: sorted again only when the list changed (the tick asks every second). */
    private fun candidates(): List<ServerEntry> {
        val all = list.servers.value
        val (from, at, kept) = sortedOnce ?: Triple(null, 0L, emptyList())
        val t = now()
        if (from === all && t - at in 0 until CANDIDATES_KEEP) return kept
        return list.candidates().also { sortedOnce = Triple(all, t, it) }
    }

    @Volatile private var sortedOnce: Triple<List<ServerEntry>, Long, List<ServerEntry>>? = null

    fun onAlert(a: Alert): Boolean = synchronized(this) {
        when (a) {
            is ServerIdAlert -> onServerId(a)
            is ServerStatusAlert -> slots[a.identifier]?.let {
                lastHeard[a.identifier] = now()
                slots[a.identifier] = it.copy(users = a.usersCount.toLong() and 0xFFFFFFFFL, files = a.filesCount.toLong() and 0xFFFFFFFFL)
                list.onConnected(it.entry.id, it.users, it.files)
            }
            is ServerInfoAlert -> Unit
            is ServerMessageAlert -> slots[a.identifier]?.let { slot ->
                val text = a.msg.trim().take(500)
                if (text.isNotEmpty()) {
                    heard(slot, text)
                    messages += "${slot.entry.name} : $text"
                    while (messages.size > 50) messages.removeAt(0)
                }
            }
            is ServerListAlert -> if (list.rules.addFromServers) {
                val found = a.servers.mapNotNull { ep ->
                    runCatching { ep.toInetSocketAddress() }.getOrNull()?.let { ServerEntry(it.address.hostAddress, it.address.hostAddress, it.port) }
                }
                // and the optional IPv6 block of eMule Qt's extension (IPv6-only entries, dialled last)
                val found6 = a.serversV6.mapNotNull { v ->
                    val ip = runCatching { java.net.InetAddress.getByAddress(v.address) as? java.net.Inet6Address }.getOrNull()
                    ip?.takeIf { v.port in 1..65535 && Ipv6Rules.isGlobalUnicast(it) }?.hostAddress?.substringBefore('%')
                        ?.let { h -> ServerEntry(h, h, v.port) }
                }
                list.merge(found + found6, ServerOrigin.SERVER)
                // New servers get a status request soon, which fills their name and figures.
            }
            is ServerConectionClosed -> onServerClosed(a)
            else -> return false
        }
        return true
    }

    /** A server gave us our ID: the link is logged in (part of [onAlert]). */
    private fun onServerId(a: ServerIdAlert) {
        val slot = slots[a.identifier] ?: return
        // this link is the new one: a mark left for an older link of the same server is stale
        closing.forget(a.identifier); networkDropped.remove(a.identifier)
        slots[a.identifier] = slot.copy(clientId = a.userId, loggedIn = true)
        lastHeard[a.identifier] = now()
        list.onConnected(slot.entry.id)
        runCatching { onLogin(slot.entry.id) }
        // the ports may have opened while this login was on its way (CX-8)
        if (slot.primary && !Ed2kState.isHighId(a.userId)) relogIfLowId()
        if (slot.primary && Ed2kState.isHighId(a.userId)) rememberHigh(slot.entry.id)
        val kind = if (slot.primary) "principal" else "secondaire"
        Journal.i(TAG, "Serveur $kind ${slot.entry.name} · ID ${a.userId.toLong() and 0xFFFFFFFFL} (" +
            (if (Ed2kState.isHighId(a.userId)) "ID haute" else "ID basse") + ")")
    }

    /** A server link closed: network change, our own close, or a real drop (part of [onAlert]). */
    private fun onServerClosed(a: ServerConectionClosed) {
        if (closing.remove(a.identifier)) { networkDropped.remove(a.identifier); return }
        if (networkDropped.remove(a.identifier)) { onNetworkLinkClosed(a.identifier); return }
        val slot = slots.remove(a.identifier) ?: return
        if (!online()) { // DG-51: cut with the network, no failure of the server: the same one first when it is back
            Journal.i(TAG, "Serveur ${slot.entry.name} fermé : le téléphone n'a plus de réseau")
            if (slot.primary) resumeOnline(slot.entry)
            return
        }
        failedAt[slot.entry.id] = now()
        noteClose(slot, a.code)
        if (slot.primary && slot.loggedIn) lastCut = slot.entry to now()
        if (!slot.loggedIn) list.onFailure(slot.entry.id)
        Journal.w(TAG, "Serveur ${slot.entry.name} fermé : ${a.code}" + if (slot.loggedIn) "" else " (échec de connexion)")
        if (slot.primary) {
            if (preferred?.id == slot.entry.id && !slot.loggedIn) preferred = null
            promoteOrReconnect()
        }
    }

    /** The last primary link that closed while the network still seemed there, and when. */
    private var lastCut: Pair<ServerEntry, Long>? = null

    /** DG-51: [e] is the server to log in to when the network is back, at the pace of [onNetworkLinkClosed]. */
    private fun resumeOnline(e: ServerEntry) {
        if (resumeEntry != null) return // the one really in use when the network went, not one dialled since
        val t = now()
        if (t - (networkResumedAt[e.id] ?: Long.MIN_VALUE / 2) < NETWORK_RESUME_GAP) { failedAt[e.id] = t; return }
        networkResumedAt[e.id] = t
        resumeEntry = e
    }

    /**
     * DG-51: no network. The answers still awaited will not come, through no fault of the servers, and
     * a link cut just before Android said the network was lost was cut by that loss.
     */
    private fun offlineTick(t: Long) {
        lastPing.entries.removeIf { it.value > 0 }
        val (e, at) = lastCut ?: return
        lastCut = null
        if (t - at > CUT_BEFORE_LOSS || userStopped) return
        failedAt.remove(e.id)
        resumeEntry = null
        resumeOnline(e)
    }

    /** Cut because the phone changed network, not by the server: no failure, same server again. */
    private fun onNetworkLinkClosed(id: String) {
        val slot = slots.remove(id) ?: return
        val t = now()
        // A network that flaps (weak Wi-Fi): the same server at most once per minute, else the
        // usual 2-minute rest and the next server, as after any drop.
        if (t - (networkResumedAt[slot.entry.id] ?: Long.MIN_VALUE / 2) < NETWORK_RESUME_GAP) {
            Journal.i(TAG, "Serveur ${slot.entry.name} : réseau instable, pas de nouvelle connexion avant 2 min")
            failedAt[slot.entry.id] = t
            if (slot.primary) connectNext()
            return
        }
        networkResumedAt[slot.entry.id] = t
        Journal.i(TAG, "Serveur ${slot.entry.name} : lien sur l'ancien réseau fermé, reconnexion sur le nouveau")
        if (slot.primary) { resumeEntry = slot.entry; connectNext() }
    }

    /**
     * The phone changed network (CX-1): [ids] are the server links jed2k is closing because they
     * leave from an address the phone no longer has. Called before their close alerts are read.
     */
    // No lock here (review of ticket #202): jed2k calls this from its own thread while it holds
    // the session lock, and tick() holds this lock while it reads the session's transfers.
    fun onNetworkDropped(ids: List<String>) {
        if (ids.isEmpty()) return // nothing cut (a new IPv6 privacy address): nothing to forget
        networkDropped += ids
        relogsForHighId = 0
        portsOpenedAt = 0L
        // the old network's failures of these servers say nothing about them
        ids.forEach { failedAt.remove(it) }
    }

    /** When each server was last logged in to again after a network change (anti-ban, review of lot 1). */
    private val networkResumedAt = ConcurrentHashMap<String, Long>()

    /**
     * The router's ports just opened (CX-8). A primary login made before that got a low ID:
     * one reconnection to the same server gives the high ID, as soon as the server sees the port
     * open. Never more than one per start or network, never two within [RETRY_DELAY]. Only the
     * first opening counts (coupures du 26 déc.): the same ports opened again (the automatic port
     * test, a retry, a box restart) say nothing new about a low ID, and a reconnection for them
     * cut the server link for nothing.
     */
    @Synchronized
    fun portsOpened() {
        if (portsOpenedAt != 0L) return
        portsOpenedAt = now()
        relogIfLowId()
    }

    /**
     * TM-8, every second: a low ID while our port is open after all. [portOpen]: Kad's word (null:
     * unknown), [checkPort] asks Kad again. At most one login in [RETRY_DELAY], as everywhere.
     */
    @Synchronized
    fun retryHighId(portOpen: Boolean?, checkPort: (() -> Unit)?) {
        val p = primary?.takeIf { it.loggedIn }
        val t = now()
        val step = synchronized(highIdRetry) { highIdRetry.step(t, p?.entry?.id, p != null && Ed2kState.isHighId(p.clientId), portOpen, checkPort != null && autoConnect && online()) }
        when (step) {
            HighIdRetry.Step.NONE -> return
            HighIdRetry.Step.CHECK_PORT -> checkPort?.invoke()
            HighIdRetry.Step.RECONNECT -> {
                if (p == null || t - maxOf(lastRelog, p.since) < RETRY_DELAY) return
                lastRelog = t
                highIdRelogs++
                relogin(p, "ID basse de ${p.entry.name} alors que Kad atteint notre port : nouvelle connexion pour l'ID haute (essai ${highIdRetry.tried}/${HighIdRetry.MAX_TRIES})")
            }
        }
    }

    private val highIdRetry = HighIdRetry()

    /** TM-8: logins made again because Kad had reached our port. */
    @Volatile var highIdRelogs = 0
        private set

    private fun relogin(p: ServerSlot, why: String) {
        Journal.i(TAG, why)
        closing += p.entry.id
        slots.remove(p.entry.id)
        session?.disconnectFrom()
        resumeEntry = p.entry
        connectNext()
    }

    fun networkChanged() {
        synchronized(highIdRetry) { highIdRetry.reset() }
        // what failed on the old network may have been its fault (a Wi-Fi that blocks eD2k)
        rests.networkChanged()
        doubtful.clear()
    }

    /** The user asked to open the ports again (« Réessayer »): their next opening counts again. */
    @Synchronized
    fun portsReopenedByUser() { portsOpenedAt = 0L }

    /**
     * The ports are asked of another box, or again after a box restart, a method change or the
     * setting turned on (review of the 26 Dec.): their next opening may give a high ID again.
     * No lock, as [onNetworkDropped]: called from the engine under its own lock.
     */
    fun portsTargetChanged() {
        portsOpenedAt = 0L
        relogsForHighId = 0
    }

    /**
     * A low ID from a login that began before the ports opened: one reconnection (CX-8). A login
     * made after they opened is left alone: its low ID has another cause (double NAT, operator NAT).
     */
    private fun relogIfLowId() {
        val p = primary ?: return
        val t = now()
        val opened = portsOpenedAt
        val loggedBeforePorts = opened != 0L && p.since < opened
        val lowId = autoConnect && p.loggedIn && !Ed2kState.isHighId(p.clientId)
        val allowed = relogsForHighId < 1 && t - lastRelog >= RETRY_DELAY
        if (!loggedBeforePorts || !lowId || !allowed) return
        relogsForHighId++
        lastRelog = t
        relogin(p, "Ports ouverts après la connexion à ${p.entry.name} (ID basse) : une reconnexion pour l'ID haute")
    }

    /**
     * The user asks to reconnect (a « Reconnecter » button): the same server is logged in to again,
     * never twice in [RETRY_DELAY] (anti-ban, same rule as every automatic reconnection). Returns 0
     * when the reconnection started, else the ms left before it is allowed; with no server open, the
     * usual choice of server runs.
     */
    @Synchronized
    fun reconnectPrimary(byUser: Boolean = true): Long {
        val s = session ?: return 0
        val p = primary
        if (p == null) { userStopped = false; connectNext(); return 0 }
        val t = now()
        val last = maxOf(lastRelog, p.since)
        if (t - last < RETRY_DELAY) return RETRY_DELAY - (t - last)
        lastRelog = t
        Journal.i(TAG, "Reconnexion demandée à ${p.entry.name}")
        if (byUser) forgive(p.entry.id)
        closing += p.entry.id
        slots.remove(p.entry.id)
        s.disconnectFrom()
        resumeEntry = p.entry
        connectNext()
        return 0
    }

    /** Logs in now when no primary link is open or being opened (the ports just opened). */
    @Synchronized
    fun connectIfIdle() { if (primary == null) connectNext() }

    private var lastPromotion = Long.MIN_VALUE / 2

    /** The primary link closed: a logged-in secondary takes its place at once, as eMule would reconnect. */
    private fun promoteOrReconnect() {
        if (!autoConnect || !online()) return
        val t = now()
        // one at a time: if that login is refused, the other links are not burnt one after the other
        val sec = if (t - lastPromotion < PROMOTION_GAP) null
        else slots.values.filter { !it.primary && it.loggedIn && welcome(it.entry.id) }.maxByOrNull { it.users }
        if (sec != null) {
            lastPromotion = t
            // The primary gives the session its ID: reconnect that server as primary.
            // Its secondary link closes first (the session runs commands in order): that
            // close must not be taken for the new primary link of the same server.
            closing += sec.entry.id
            session?.disconnectSecondary(sec.entry.id)
            slots.remove(sec.entry.id)
            openPrimary(sec.entry)
        } else {
            connectNext()
        }
    }

    /** SV-16: asks [id] for its status (users, files) at the next tick, whatever its level. */
    fun askStatus(id: String) { pingAsked.add(id) }

    // ---- periodic work, about once a second ----

    @Synchronized
    fun tick() {
        val s = session ?: return
        val t = now()
        val p = policy()
        if (!p.connect && slots.isNotEmpty()) {
            // Servers switched off in the settings: leave them all, Kad goes on.
            s.disconnectFrom()
            slots.values.filter { !it.primary }.forEach { s.disconnectSecondary(it.entry.id) }
            slots.clear()
        }
        leaveUnwanted(s)
        primary?.let { dropHungPrimary(s, it, t) } ?: if (resumeEntry == null && !waitPorts()) promoteOrReconnect() else connectNext()
        judgeRefusals(t)
        manageSecondaries(s, t)
        if (!online()) {
            offlineTick(t)
        } else if (p.udpSources) {
            pingServers(t)
            udpSources(s, t)
            saveAsks(t)
            udp?.let(::askKeys)
        }
        if (t - lastPrune > PRUNE_EVERY) {
            lastPrune = t
            // Only when the network itself works: otherwise every server would look dead.
            if (t - lastAnswer < 10 * 60_000L || primary?.loggedIn == true) list.pruneDead()
        }
        if (t - lastSave > 60_000) { lastSave = t; list.save(); rests.save() }
    }

    private fun manageSecondaries(s: Session, t: Long) {
        val primaryUp = primary?.loggedIn == true
        val wanted = if (primaryUp && autoConnect) policy().secondary.coerceAtLeast(0) else 0
        dropHungSecondaries(s, t)
        val live = slots.values.filter { !it.primary }
        // SV-31: those the user always wants come on top of the number of the settings
        val chosen = alwaysWanted()
        val (always, auto) = live.partition { l -> autoConnect && chosen.any { it.id == l.entry.id } }
        // the primary (re)connecting: the secondaries stay, none is added (coupures du 26 déc.)
        val reconnecting = !primaryUp && autoConnect && primary != null
        if (reconnecting) return
        auto.sortedBy { it.users }.take((auto.size - wanted).coerceAtLeast(0)).forEach { leave(s, it) }
        if (!primaryUp || !autoConnect || !online() || !paceAllows(live, t)) return
        if (auto.size >= wanted && always.size >= chosen.size) return
        val next = nextSecondary(chosen, auto.size < wanted, extra = live.size >= FREE_SECONDARY, t) ?: return
        slots[next.id] = ServerSlot(next, primary = false, since = t)
        lastSecondary = t
        Journal.i(TAG, "Connexion secondaire à ${next.name} (${next.id})")
        Journal.reconnect("serveur eD2k", next.id)
        s.connectSecondary(next.id, next.host, next.port)
    }

    /** SV-31: the servers the user always wants, those that became less safe since left out (SV-34). */
    private fun alwaysWanted(): List<ServerEntry> = candidates().filter { it.link == ServerLinkChoice.ALWAYS }

    private fun leave(s: Session, slot: ServerSlot) {
        slots.remove(slot.entry.id)
        leftAt[slot.entry.id] = now()
        closing += slot.entry.id
        s.disconnectSecondary(slot.entry.id)
    }

    /** SV-36: the first ones as before (one a second); past them one login at a time, well apart. */
    private fun paceAllows(live: List<ServerSlot>, t: Long): Boolean =
        live.size < FREE_SECONDARY || live.all { it.loggedIn } && t - lastSecondary >= SECONDARY_GAP

    /**
     * The next secondary server: one the user always wants first, else, when [auto], one of the usual
     * order. Past the first ones ([extra], SV-36), only servers that answered lately, and never one
     * left a few minutes ago.
     */
    private fun nextSecondary(always: List<ServerEntry>, auto: Boolean, extra: Boolean, t: Long): ServerEntry? {
        val mine = slots.keys.mapNotNullTo(HashSet()) { endpoint(it) }
        fun free(e: ServerEntry) = e.id !in slots.keys && !recentlyFailed(e.id) && !rests.resting(e.id, t) &&
            (!extra || t - (leftAt[e.id] ?: Long.MIN_VALUE / 2) >= LEFT_GAP) && endpoint(e.id) !in mine
        val never = unwanted()
        always.firstOrNull { free(it) && endpoint(it.id) !in never }?.let { return it }
        if (!auto) return null
        val c = tcpCandidates().filter(::free)
        return c.firstOrNull { it.fails == 0 && it.lastSeen > 0 } ?: if (extra) null else c.firstOrNull { it.fails < BACKOFF_FAILS }
    }

    /** "ip:port" of a server of the list, whether it is listed by its address or by its name (once resolved). */
    private fun endpoint(id: String): String = addressId(id) ?: id

    /** SV-32: a server set to « Never » is not reached under its other name either (listed by name and by address). */
    private fun unwanted(): Set<String> = list.servers.value.filter { it.link == ServerLinkChoice.NEVER }.mapTo(HashSet()) { endpoint(it.id) }

    /** SV-32: the user set a server in use to « Never »: left at once. */
    private fun leaveUnwanted(s: Session) {
        val never = unwanted().ifEmpty { return }
        for (slot in slots.values) {
            if (endpoint(slot.entry.id) !in never) continue
            Journal.i(TAG, "Serveur ${slot.entry.name} quitté : « Jamais » choisi par l'utilisateur")
            if (preferred?.id == slot.entry.id) preferred = null
            if (slot.primary) {
                slots.remove(slot.entry.id)
                closing += slot.entry.id
                s.disconnectFrom()
                promoteOrReconnect()
            } else {
                leave(s, slot)
            }
        }
    }

    // ---- SV-37: servers that refuse us are left alone ----

    private val rests = ServerRests(restsFile)

    /** SV-38: the servers left alone now, and why. */
    val resting: List<ServerRest> get() = rests.all().let { all ->
        if (all.isEmpty()) return all
        val t = now()
        val known = list.servers.value.mapTo(HashSet()) { it.id }
        all.filter { it.resting(t) && it.id in known }.sortedBy { it.id }
    }

    /** Closes that may be refusals, judged a little later: a network going down closes every link too. */
    private class Refusal(val slot: ServerSlot, val kind: RefusalKind, val at: Long, val said: String)
    private val refusals = ArrayList<Refusal>()

    /** What each server said that explains a refusal, during the link in progress. */
    private val said = HashMap<String, String>()
    private val leftAt = ConcurrentHashMap<String, Long>()
    private var lastSecondary = 0L
    private var lastCutAt = Long.MIN_VALUE / 2

    /** When each server last sent something by TCP. */
    private val lastHeard = ConcurrentHashMap<String, Long>()

    /** SV-37: the user wants [id] tried again. */
    @Synchronized
    fun retry(id: String) {
        forgive(id)
        list.forgive(id)
        rests.save()
    }

    private fun forgive(id: String) {
        rests.clear(id)
        failedAt.remove(id)
        leftAt.remove(id)
        doubtful.remove(id)
        cutShort.remove(id)
        refusals.removeAll { it.slot.entry.id == id }
    }

    /** A message of a server: kept when it explains a refusal; told that we are banned, we never come back alone. */
    private fun heard(slot: ServerSlot, text: String) {
        if (!ServerRests.explains(text)) return
        said[slot.entry.id] = text
        if (!ServerRests.saysBanned(text)) return
        rests.refused(slot.entry.id, RefusalKind.BANNED, now(), text)
        rests.save()
        Journal.w(TAG, "Serveur ${slot.entry.name} : il annonce un bannissement, plus aucun essai automatique : $text")
    }

    /** The server closed the link, or it could not be opened. */
    private fun noteClose(slot: ServerSlot, code: BaseErrorCode) {
        val t = now()
        leftAt[slot.entry.id] = t
        val why = said.remove(slot.entry.id).orEmpty()
        val short = t - slot.since < SHORT_LINK
        if (slot.loggedIn) {
            if (short) cutShort[slot.entry.id] = t
            // several links closed together: the network, not the servers
            val together = t - lastCutAt < CUTS_TOGETHER
            lastCutAt = t
            if (together) { refusals.removeAll { it.kind == RefusalKind.CUT && t - it.at < CUTS_TOGETHER }; return }
        }
        val kind = when {
            // a reset or a timeout may come from the network; a clean end comes from the server
            slot.loggedIn -> if (short && code == ErrorCode.END_OF_STREAM) RefusalKind.CUT else return
            code == ErrorCode.END_OF_STREAM -> RefusalKind.REFUSED
            else -> RefusalKind.SILENT
        }
        refusals += Refusal(slot, kind, t, why)
    }

    /**
     * A refusal is held against the server only when the network is proven to work after it: another
     * server was heard since, by TCP or UDP. Otherwise a tunnel or a weak Wi-Fi would put every server at
     * rest. A server that took the connection and closed it rests anyway, without ever being given up for it.
     */
    private fun judgeRefusals(t: Long) {
        for (l in slots.values) if (l.loggedIn && t - l.since > SHORT_LINK) welcomed(l.entry.id)
        val due = refusals.filter { r -> t - r.at >= JUDGE_AFTER || proven(r) }.ifEmpty { return }
        refusals.removeAll(due)
        for (r in due) {
            val id = r.slot.entry.id
            val sure = proven(r)
            if (!sure) doubtful.merge(id, 1, Int::plus)
            if (!online() || slots[id]?.loggedIn == true || !sure && r.kind != RefusalKind.REFUSED) continue
            val rest = rests.refused(id, r.kind, r.at, r.said, sure && r.kind != RefusalKind.SILENT)
            Journal.i(TAG, "Serveur ${r.slot.entry.name} laissé au repos (${rest.refusals} refus de suite, ${r.kind.name})" + if (rest.stopped) " : plus d'essai automatique" else "")
        }
        rests.save()
    }

    private fun proven(r: Refusal): Boolean = lastAnswer > r.at || lastHeard.any { (id, at) -> id != r.slot.entry.id && at > r.at }

    /** Kept logged in long enough: whatever it refused before is over, except a ban it announced. */
    private fun welcomed(id: String) {
        if (rests[id]?.kind != RefusalKind.BANNED) rests.clear(id)
        doubtful.remove(id)
        cutShort.remove(id)
        said.remove(id)
    }

    /** Primary login that hangs: next server. */
    private fun dropHungPrimary(s: Session, p: ServerSlot, t: Long) {
        if (p.loggedIn || t - p.since <= LOGIN_TIMEOUT) return
        Journal.w(TAG, "Pas de réponse de ${p.entry.name} en ${LOGIN_TIMEOUT / 1000} s, serveur suivant")
        slots.remove(p.entry.id)
        if (online()) {
            failedAt[p.entry.id] = t
            list.onFailure(p.entry.id)
            noteClose(p, ErrorCode.CONNECTION_TIMEOUT)
        } else {
            resumeOnline(p.entry)
        }
        // the hanging link still closes with an alert: it must not end the next one (ticket #202)
        closing.forget(p.entry.id)
        closing += p.entry.id
        s.disconnectFrom()
        // a secondary already logged in takes over at once (kept during the reconnection)
        if (autoConnect) promoteOrReconnect() else connectNext()
    }

    /** Secondary logins that hang. */
    private fun dropHungSecondaries(s: Session, t: Long) {
        slots.values.filter { !it.primary && !it.loggedIn && t - it.since > LOGIN_TIMEOUT }.forEach {
            slots.remove(it.entry.id)
            if (online()) {
                failedAt[it.entry.id] = t
                list.onFailure(it.entry.id)
                noteClose(it, ErrorCode.CONNECTION_TIMEOUT)
            }
            closing.forget(it.entry.id)
            closing += it.entry.id
            s.disconnectSecondary(it.entry.id)
        }
    }

    /** Status of every server about every 30 min, a few per second; unanswered pings count as failures. */
    private fun pingServers(t: Long) {
        val u = udp ?: return
        // Pings left unanswered for a minute.
        val overdue = lastPing.filterValues { it in 1 until t - 60_000 }.keys
        for (id in overdue) {
            lastPing[id] = -t // marks "failed at t", so it is not counted twice
            if (t - lastAnswer < 5 * 60_000L && id !in slots.keys) list.onFailure(id)
        }
        if (pingQueue.isEmpty()) {
            // Servers in quarantine are asked every few minutes so that a real one is used soon;
            // excluded ones (usurpers, dead addresses kept by the user) are not asked at all.
            pingQueue = ArrayDeque(
                list.servers.value.filter {
                    if (it.link == ServerLinkChoice.NEVER) return@filter false // SV-32
                    val last = lastPing[it.id] ?: 0
                    val why = if (it.origin in ServerTrust.QUARANTINED && !it.forced) list.quarantine(it) else null
                    val every = if (why != null && it.answers < ServerTrust.ANSWERS_NEEDED) QUARANTINE_PING_EVERY else PING_EVERY
                    // SV-16: less safe ones (excluded, IP filter) only when the user wants their figures.
                    ((ServerTrust.excluded(it) == null && !list.ipFiltered(it)) || it.origin == ServerOrigin.USER || it.static || it.forced || list.rules.statusOfRisky) &&
                        kotlin.math.abs(last) < t - every
                },
            )
        }
        // SV-16: the servers the user asked about go first (asked from the interface thread).
        val asked = ArrayList<ServerEntry>()
        while (true) { val id = pingAsked.poll() ?: break; list.get(id)?.let { asked += it } }
        val byHand = asked.mapTo(HashSet()) { it.id }
        val never = list.servers.value.filter { it.link == ServerLinkChoice.NEVER }.mapTo(HashSet()) { it.id }
        repeat(maxOf(PINGS_PER_TICK, asked.size)) {
            // SV-32: « Never » may have been chosen since the queue was made
            val e = asked.removeFirstOrNull() ?: pingQueue.removeFirstOrNull() ?: return
            if (e.id in never && e.id !in byHand) return@repeat
            lastPing[e.id] = t
            u.ping(e)
            if (e.id !in described && (e.description.isEmpty() || e.name == e.host)) { described += e.id; u.describe(e) }
        }
    }

    /**
     * Sources asked of every server by UDP, not only the ones we are logged on to;
     * each server is asked again after 20 min at the earliest (eMule's pace). A file just added or
     * resumed is asked of all of them at once (TM-7, [FirstRound]).
     */
    private fun udpSources(s: Session, t: Long) {
        val u = udp ?: return
        slots.values.forEach { if (it.loggedIn) asks.loggedIn(it.entry.id, t) }
        val files = runCatching {
            s.transfers.filter { it.isValid && !it.isPaused && !it.isFinished }.map { FirstRound.File(it.hash.toString(), hashBytes(it.hash), it.size) }
        }.getOrDefault(emptyList())
        for ((e, some) in firstRound.step(t, files, ::askable, u::filesPerPacket)) {
            u.getSources(e, some.map { it.hash to it.size })
            roundUnsaved = true
        }
        val spacing = (UDP_SOURCES_EVERY / maxOf(1, list.servers.value.size)).coerceAtLeast(5_000L)
        if (t - lastUdpSources < spacing) return
        if (udpSourcesQueue.isEmpty()) {
            udpSourcesQueue = ArrayDeque(askable().map { it.id })
        }
        val id = udpSourcesQueue.removeFirstOrNull() ?: return
        val e = list.get(id)?.takeIf { it.link != ServerLinkChoice.NEVER } ?: return
        lastUdpSources = t
        val due = files.filter { asks.due(e.id, it.hash, t) }
        asks.mark(e.id, due.map { it.hash }, t)
        u.getSources(e, due.map { it.hash to it.size })
    }

    /** The servers asked for sources by UDP: those that answer, and that we are not logged in to. */
    private fun askable(): List<ServerEntry> {
        val mine = slots.keys.mapNotNullTo(HashSet()) { udp?.addressOf(it) }
        // one server may be listed by its name and by its address: asked once
        return candidates().filter { it.id !in slots.keys && it.fails == 0 && it.lastSeen > 0 }
            .distinctBy { udp?.addressOf(it.id) ?: it.id }.filter { udp?.addressOf(it.id)?.let(mine::contains) != true }
    }

    /**
     * Global search: the request goes to every server of the list; results arrive as they come.
     * RS-7 ([resend]): [RESEND_AFTER_MS] after the last send, the servers that did not answer get it
     * once more (a lost UDP packet), never more than 2 sends per server and search; [onLateServer]
     * is told of each server that answered only then.
     */
    fun globalSearch(
        request: SearchRequest,
        resend: Boolean = false,
        onLateServer: () -> Unit = {},
        onResults: (String, List<SearchEntry>) -> Unit,
    ): AutoCloseable {
        if (!policy().globalSearch) error(Texts.get("ed2k.ed2kServers.rechercheGlobaleDesactivee"))
        val u = udp ?: error(Texts.get("ed2k.ed2kServers.canalUdpServeurs"))
        val answered = ConcurrentHashMap.newKeySet<String>()
        val resent = ConcurrentHashMap.newKeySet<String>()
        val listener: (String, List<SearchEntry>) -> Unit = { id, entries ->
            if (answered.add(id) && id in resent) onLateServer()
            onResults(id, entries)
        }
        searchListeners += listener
        val targets = list.candidates().filter { it.fails < BACKOFF_FAILS }
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val since = now() - UDP_ANSWERER_KEEP
        // RS-7: a second send only to the servers seen answering UDP searches lately (silence from the
        // others may just mean « no file »: they are never asked twice)
        val answerer = { e: ServerEntry -> (udpSearchAnswerers[e.id] ?: 0L) >= since }
        Thread({
            globalSends(targets, { udp != null && open.get() }, { e -> u.search(e, request) }, answered, resent, resend, Thread::sleep, answerer)
        }, "ed2k-global-search").apply { isDaemon = true; start() }
        return AutoCloseable {
            open.set(false)
            searchListeners -= listener
        }
    }

    /** RS-7: when each server last answered a UDP search (any search, harvest included). */
    private val udpSearchAnswerers = ConcurrentHashMap<String, Long>()

    val globalSearchTargets: Int get() = list.candidates().count { it.fails < BACKOFF_FAILS }

    private val listener = object : ServerUdpListener {
        override fun onStatus(serverId: String, status: ServerUdpStatus) {
            lastAnswer = now()
            // DG-65: answered. Left as awaited, it was counted as a failure a minute later, and a server
            // that answers was then never asked for sources by UDP
            lastPing.computeIfPresent(serverId) { _, at -> -kotlin.math.abs(at) }
            list.onStatus(serverId, status)
            if (status.udpKey != 0L) {
                udp?.addressOf(serverId)?.takeIf { usable(serverId) }?.let { onAccess(ServerUdpAccess(it, status.udpKey.toInt(), status.udpObfuscationPort, status.udpFlags)) }
            }
        }

        override fun onDescription(serverId: String, name: String?, description: String?, version: String?) {
            list.onDescription(serverId, name, description, version)
        }

        override fun onSearchResults(serverId: String, entries: List<SearchEntry>) {
            udpSearchAnswerers[serverId] = now()
            searchListeners.forEach { it(serverId, entries) }
        }

        override fun onLowIdSources(serverId: String, hash: ByteArray, lowIds: List<Int>) {
            val at = udp?.addressOf(serverId) ?: return
            lowIdSources?.invoke(at, hash, lowIds)
        }

        override fun onSourcesV6(serverId: String, hash: ByteArray, sources: List<InetSocketAddress>) {
            ipv6Sources?.invoke(hash, sources)
        }

        override fun onSources(serverId: String, hash: ByteArray, sources: List<InetSocketAddress>) {
            if (sources.isEmpty()) return
            val h = Hash.fromBytes(hash)
            session?.addPeers(h, sources.map { Endpoint(it) }, PeerInfo.SERVER)
            Journal.debug(TAG) { "${sources.size} source(s) UDP de $serverId pour $h" }
        }
    }

    companion object {
        private const val TAG = "eMule serveur"

        /** SV-36: this many secondary servers are logged in to at once; the next ones one at a time. */
        const val FREE_SECONDARY = 3

        /** SV-36: between two logins past the first ones. */
        const val SECONDARY_GAP = 15_000L

        /** SV-36: past the first ones, a server just left is not called back before this. */
        const val LEFT_GAP = 5 * 60_000L

        /** SV-37: a link closed by the server before this is a refusal; kept longer, we are welcome. */
        const val SHORT_LINK = 10 * 60_000L

        /** SV-37: a close is judged after this at the latest: servers logged in answer every minute, if the network works. */
        const val JUDGE_AFTER = 90_000L
        /** SV-37: links closed within this time of each other were closed by the network. */
        const val CUTS_TOGETHER = 5_000L

        /** Between two secondary servers made the main one. */
        const val PROMOTION_GAP = 60_000L

        /** The sorted servers are kept this long while the list does not change (the IP filter may). */
        const val CANDIDATES_KEEP = 10_000L
        const val LOGIN_TIMEOUT = 20_000L
        /** A link that closed this long before the network was said lost was cut by that loss. */
        const val CUT_BEFORE_LOSS = 10_000L
        /** Servers that failed this often are tried last. */
        const val BACKOFF_FAILS = 2

        /** RS-7: the servers silent this long after the last send of a global search get it once more. */
        const val RESEND_AFTER_MS = 8_000L
        const val PING_EVERY = 30 * 60_000L
        /** Status requests to a server in quarantine, until it answered [ServerTrust.ANSWERS_NEEDED] times. */
        const val QUARANTINE_PING_EVERY = 3 * 60_000L
        const val PINGS_PER_TICK = 3
        const val UDP_SOURCES_EVERY = 20 * 60_000L
        const val ASKS_SAVE_EVERY = 2 * 60_000L
        const val ASKS_SAVE_SOON = 10_000L
        const val PRUNE_EVERY = 60 * 60_000L
        const val RETRY_DELAY = 2 * 60_000L
        /** A server is logged in to again after a network change at most once in this time. */
        const val NETWORK_RESUME_GAP = 60_000L
        /** The last high-ID server goes first only if it gave that ID within this time (CX-14). */
        const val LAST_HIGH_MAX_AGE = 7 * 24 * 3_600_000L

        /** Between two UDP sends of a global search: about 25 servers a second, no burst on the phone's link. */
        const val GLOBAL_SEND_GAP_MS = 40L

        /** RS-7: a server that answered a UDP search within this time may get a second send. */
        const val UDP_ANSWERER_KEEP = 60 * 60_000L

        /** RS-7: how long the sends of a global search to [targets] servers last, the second ones included. */
        fun globalSendSpan(targets: Int, resend: Boolean): Long =
            if (resend) 2 * targets * GLOBAL_SEND_GAP_MS + RESEND_AFTER_MS else 0L

        /**
         * The sends of one global search: every server of [targets]; RS-7 ([resend]): after
         * [RESEND_AFTER_MS], those not in [answered] that [eligible] keeps once more (put in [resent]),
         * 2 sends per server at most.
         */
        fun globalSends(
            targets: List<ServerEntry>,
            open: () -> Boolean,
            send: (ServerEntry) -> Unit,
            answered: Set<String>,
            resent: MutableSet<String>,
            resend: Boolean,
            sleep: (Long) -> Unit,
            eligible: (ServerEntry) -> Boolean = { true },
        ) {
            for (e in targets) {
                if (!open()) return
                send(e)
                sleep(GLOBAL_SEND_GAP_MS)
            }
            if (!resend || !open()) return
            sleep(RESEND_AFTER_MS)
            for (e in targets) {
                if (!open()) return
                if (e.id in answered || !eligible(e) || !resent.add(e.id)) continue
                send(e)
                sleep(GLOBAL_SEND_GAP_MS)
            }
        }

        fun hashBytes(h: Hash): ByteArray {
            val hex = h.toString()
            return ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
    }
}

/** Expected closes of server links, counted by server id (ticket #202). */
internal class ClosingLinks {
    private val count = ConcurrentHashMap<String, Int>()

    operator fun plusAssign(id: String) { count.merge(id, 1, Int::plus) }

    operator fun plusAssign(ids: Collection<String>) { ids.toList().forEach { plusAssign(it) } }

    /** One expected close of [id] came: true when it was expected. */
    fun remove(id: String): Boolean {
        var had = false
        count.computeIfPresent(id) { _, n ->
            had = true
            (n - 1).takeIf { it > 0 }
        }
        return had
    }

    /** A new link of [id] logged in: every older link of it is closed, the marks left are stale. */
    fun forget(id: String) { count.remove(id) }

    fun clear() = count.clear()
}
