package fr.lillite.partage.core.net

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.i18n.Texts

/**
 * CX-45: one port a network listens on, declared once. The [PortRegistry] opens it on the box
 * (IPv4), in the box's IPv6 firewall, checks it, renews it and closes it, for every network alike.
 */
data class PortDecl(
    /** The network it belongs to (« BitTorrent », « eMule »…): one set of declarations per owner. */
    val owner: String,
    val protocol: MapProtocol,
    val port: Int,
    /** What it is for, in plain words (shown on the screens). */
    val usage: String,
    /** Opened on the box for IPv4 (by [opener]). */
    val ipv4: Boolean = true,
    /** Opened in the box's IPv6 firewall, on every public IPv6 address of the phone (CX-53). */
    val ipv6: Boolean = true,
    val opener: Opener = Opener.REGISTRY,
) {
    init { require(port in 1..65535) }
}

/** Who opens a declared port on the box for IPv4. */
enum class Opener {
    /** The registry, with its own verified opening (PCP, NAT-PMP, UPnP checked, CX-37). */
    REGISTRY,

    /** The network itself (eMule's own opening): the registry only lists it and opens its IPv6 hole. */
    OWNER,

    /**
     * CX-47: the network first (libtorrent's UPnP and NAT-PMP/PCP); when it has not opened the port
     * after [PortRegistry.fallbackAfterMs], the registry opens it too, with its verified opening.
     */
    OWNER_THEN_REGISTRY,
}

/**
 * CX-51 and CX-52: ports that are never opened on the box, whatever is declared: the services meant
 * for the phone or the Wi-Fi only (web interface, playback server, I2P's SAM bridge and HTTP proxy,
 * local peer discovery). A declaration on one of them is dropped by [PortRegistry.declare].
 */
class LocalOnlyPorts {
    private val ports = java.util.concurrent.ConcurrentHashMap<Pair<MapProtocol, Int>, String>()

    /** [port] in [protocol] is never opened: [why] says what listens there (shown on the screens). */
    fun add(protocol: MapProtocol, port: Int, why: String) { if (port in 1..65535) ports[protocol to port] = why }

    /** Only what [now] lists stays refused (a service turned off, or moved, frees its number). */
    fun replaceWith(now: Map<Pair<MapProtocol, Int>, String>) {
        ports.keys.retainAll(now.keys)
        for ((k, why) in now) if (k.second in 1..65535) ports[k] = why
    }

    /** Why [port] in [protocol] is never opened, null when it may be. */
    fun why(protocol: MapProtocol, port: Int): String? = ports[protocol to port]

    fun all(): Map<Pair<MapProtocol, Int>, String> = ports.toMap()
}

/** CX-57: the declarations of two networks on the same port and protocol (one of them must move). */
fun List<PortDecl>.conflicts(): List<Pair<PortDecl, PortDecl>> =
    groupBy { it.protocol to it.port }.values.mapNotNull { g ->
        val other = g.firstOrNull { it.owner != g[0].owner }
        if (other == null) null else g[0] to other
    }

/** Where a declared port stands, for the screens and the diagnostic. */
data class PortState(
    val decl: PortDecl,
    /** The public port it is reached at, null while closed. */
    val publicPort: Int?,
    /** « libtorrent », « eMule », or the method of the registry's own opening. */
    val openedBy: String?,
    val confirmed: Boolean = false,
    val note: String? = null,
    /** CX-55: when the registry's own lease ends (wall clock, ms); null when permanent or not opened by the registry. */
    val leaseEndsAtMillis: Long? = null,
    /** CX-55: when the registry last read the box back for this opening (wall clock, ms); null before the first check. */
    val checkedAtMillis: Long? = null,
)

/**
 * CX-45: the ports of every network in one place. Each network declares its ports ([declare]); a
 * tick (every minute, and at each network change) opens what nobody opened, renews at half the
 * lease, checks the box every [checkEveryMs] (a restart shows in its epoch, a lost UPnP rule is
 * read back) and closes what is no longer declared. A future network only needs a declaration.
 *
 * Off the main thread: the box is asked synchronously.
 */
class PortRegistry(
    private val mapper: PortMapper,
    private val log: (String) -> Unit = {},
    /** CX-47: how long a network opening its own ports is given before the registry opens them too. */
    val fallbackAfterMs: Long = 60_000,
    /** CX-33: how often the box is asked whether it still forwards the ports. */
    private val checkEveryMs: Long = 600_000,
    private val leaseSeconds: Long = 7200,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** CX-55: the wall clock shown on screen (the lease end, the last check). */
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** CX-51/52: never opened, whoever declares them. */
    val localOnly: LocalOnlyPorts = LocalOnlyPorts(),
) {
    private class Owner(
        val decls: List<PortDecl>,
        val opened: (PortDecl) -> Int?,
        val onBoxRestart: () -> Unit,
        val since: Long,
        val refused: List<PortDecl> = emptyList(),
    )

    private val owners = LinkedHashMap<String, Owner>()

    /** The registry's own openings, by declaration key. */
    private val mine = LinkedHashMap<String, PortMapping>()

    /** When each of ours was obtained, on [clock] (monotonic: a wall clock set back at boot does not delay a renewal). */
    private val openedAt = HashMap<String, Long>()

    /** Why a port of ours is closed, by declaration key. */
    private val notes = HashMap<String, String>()

    /** Public port each of ours got last time (CX-34: a moved port is asked first). */
    private val lastExternal = HashMap<String, Int>()

    /** A refused port is asked again after a growing wait (CX-35 steps), not at every tick: key to (failures, not before). */
    private val failed = HashMap<String, Pair<Int, Long>>()

    private var lastCheck = Long.MIN_VALUE / 2

    /** CX-55, on the wall clock for the screens: when each opening of ours was obtained (or renewed) and last read back on the box. */
    private val obtainedWall = HashMap<String, Long>()

    private val checkedWall = HashMap<String, Long>()

    @Volatile private var boxRestarted = false

    /** Set by [networkChanged] without waiting for a tick in progress; the next tick starts afresh on the new box. */
    @Volatile private var newNetwork = false

    init { mapper.onBoxRestart = { boxRestarted = true } }

    /**
     * The ports of [owner] now (an empty list withdraws them). [opened] gives the public port the
     * network opened itself, null while it has not ([Opener.OWNER] and [Opener.OWNER_THEN_REGISTRY]);
     * [onBoxRestart] asks it to open its ports again after a restart of the box.
     */
    @Synchronized
    fun declare(owner: String, decls: List<PortDecl>, opened: (PortDecl) -> Int? = { null }, onBoxRestart: () -> Unit = {}) {
        require(decls.all { it.owner == owner })
        val old = owners[owner]
        val (refused, kept) = decls.partition { localOnly.why(it.protocol, it.port) != null }
        // told once per refused port, not at every minute's declaration
        for (d in refused) if (old == null || d !in old.refused) log("Ports : ${d.owner} ${d.port} ${d.protocol.name} jamais ouvert sur la box, même port que ${localOnly.why(d.protocol, d.port)}")
        if (kept.isEmpty()) {
            if (refused.isEmpty()) owners.remove(owner) else owners[owner] = Owner(emptyList(), opened, onBoxRestart, clock(), refused)
            return
        }
        // the same ports again keep their start time: the fallback wait is not restarted every minute
        val since = if (old != null && old.decls == kept) old.since else clock()
        owners[owner] = Owner(kept, opened, onBoxRestart, since, refused)
    }

    @Synchronized
    fun declared(): List<PortDecl> = owners.values.flatMap { it.decls }

    /** CX-53: what the box's IPv6 firewall should let in (every declared IPv6 port). */
    @Synchronized
    fun ipv6Ports(): Set<Pair<MapProtocol, Int>> = declared().filter { it.ipv6 }.map { it.protocol to it.port }.toSet()

    /** Every declared port and where it stands (for the screens of lot 6e and the diagnostic). */
    @Synchronized
    fun states(): List<PortState> {
        val all = declared()
        return owners.values.flatMap { o ->
            o.decls.map { d ->
                val own = runCatching { o.opened(d) }.getOrNull()
                val m = mine[d.key]
                // CX-57: two networks on one port, only one can listen there
                val clash = all.firstOrNull { it.owner != d.owner && it.protocol == d.protocol && it.port == d.port }
                when {
                    clash != null -> PortState(d, own ?: m?.externalPort, if (own != null) d.owner else m?.method?.label, m?.confirmed == true, Texts.get("ports.row.sameAs", clash.owner))

                    own != null -> PortState(d, own, d.owner)

                    m != null -> PortState(
                        d, m.externalPort, m.method.label, m.confirmed,
                        leaseEndsAtMillis = obtainedWall[d.key]?.takeIf { m.lifetimeSeconds > 0 }?.let { it + m.lifetimeSeconds * 1000 },
                        checkedAtMillis = checkedWall[d.key],
                    )

                    else -> PortState(d, null, null, note = notes[d.key])
                }
            } + o.refused.map { PortState(it, null, null, note = Texts.get("ports.row.localOnly", localOnly.why(it.protocol, it.port))) }
        }
    }

    /**
     * Opens, renews, checks and closes (see the class). [boxReachable] is false where no box can
     * be asked (mobile data, local network refused): the registry's openings are then forgotten.
     */
    @Synchronized
    fun tick(boxReachable: Boolean) {
        val now = clock()
        if (newNetwork) freshBox(now)
        if (!boxReachable) { mine.clear(); openedAt.clear(); notes.clear(); obtainedWall.clear(); checkedWall.clear(); return }
        val wanted = wantedByUs(owners.values, mine.keys, now, fallbackAfterMs)
        // no longer wanted (withdrawn, or the setting turned off): closed
        for (k in mine.keys - wanted.keys) { mine.remove(k)?.let { mapper.unmap(it) }; openedAt.remove(k); obtainedWall.remove(k); checkedWall.remove(k) }
        notes.keys.retainAll(wanted.keys)
        failed.keys.retainAll(wanted.keys)
        // the box is watched only when a port of ours, or one a network opens first, may need it
        // (eMule watches its box itself)
        val watch = mine.isNotEmpty() || owners.values.any { o -> o.decls.any { it.ipv4 && it.opener == Opener.OWNER_THEN_REGISTRY } }
        val checkDue = watch && Due.passed(lastCheck, checkEveryMs, now)
        if (boxRestarted || (checkDue && check(now))) restarted(wanted)
        for ((k, d) in wanted) if (due(mine[k], openedAt[k], failed[k]?.second, now)) open(k, d, mine[k], now)
    }

    /** The new box (another network): everything learnt on the old one is dropped. */
    private fun freshBox(now: Long) {
        newNetwork = false
        mine.clear(); openedAt.clear(); notes.clear(); failed.clear(); obtainedWall.clear(); checkedWall.clear()
        mapper.forgetBox()
        lastCheck = Long.MIN_VALUE / 2 // the new box's epoch is learnt at once
        // the networks get their fallback wait again on the new box
        for ((name, o) in owners.entries.toList()) owners[name] = Owner(o.decls, o.opened, o.onBoxRestart, now, o.refused)
    }

    private fun open(k: String, d: PortDecl, have: PortMapping?, now: Long) {
        val ext = have?.externalPort ?: lastExternal[k] ?: d.port
        when (val r = mapper.map(d.protocol, d.port, leaseSeconds, ext)) {
            is MapResult.Mapped -> {
                if (have == null) log("Ports : ${d.owner} ${d.port} ${d.protocol.name} ouvert par l'appli (${r.mapping.method.label})")
                mine[k] = r.mapping
                openedAt[k] = now
                obtainedWall[k] = wallClock()
                if (have == null) checkedWall.remove(k)
                lastExternal[k] = r.mapping.externalPort
                notes.remove(k); failed.remove(k)
            }

            is MapResult.Failed -> {
                mine.remove(k); openedAt.remove(k); obtainedWall.remove(k); checkedWall.remove(k)
                notes[k] = r.reasons.joinToString(" · ")
                val n = (failed[k]?.first ?: 0) + 1
                failed[k] = n to now + RETRY_STEPS_MS[(n - 1).coerceAtMost(RETRY_STEPS_MS.lastIndex)]
            }
        }
    }

    /** CX-32/33: true when the box restarted (its epoch went back); lost UPnP rules of ours are dropped to be opened again. */
    private fun check(now: Long): Boolean {
        lastCheck = now
        val wall = wallClock()
        val epoch = mapper.checkEpoch()
        if (epoch == true) return true
        for ((k, m) in mine.entries.toList()) {
            when (mapper.stillMapped(m)) {
                false -> {
                    log("Ports : ${m.internalPort} ${m.protocol.name} disparu de la box, rouvert")
                    mine.remove(k); openedAt.remove(k); obtainedWall.remove(k); checkedWall.remove(k)
                }

                true -> checkedWall[k] = wall

                // NAT-PMP, PCP: no rule to read back, but a box that did not restart keeps it
                null -> if (epoch == false) checkedWall[k] = wall
            }
        }
        return false
    }

    /** The box forgot every rule: ours are asked again at once, each network is told to open its own again. */
    private fun restarted(wanted: Map<String, PortDecl>) {
        boxRestarted = false
        log("Ports : la box a redémarré, tous les ports sont rouverts")
        mine.clear(); openedAt.clear(); failed.clear(); obtainedWall.clear(); checkedWall.clear() // gone from the box: asked again below, nothing to close
        for (o in owners.values) if (o.decls.any { it.ipv4 && it.opener != Opener.REGISTRY }) runCatching { o.onBoxRestart() }
        notes.keys.retainAll(wanted.keys)
    }

    /**
     * The phone left this box (another network): our rules there are forgotten, not closed (out of
     * reach). Returns at once, even while a tick asks the box: the next tick does the work.
     */
    fun networkChanged() { newNetwork = true }

    /** Closes every opening of the registry and withdraws every declaration (networks stopped). */
    @Synchronized
    fun closeAll() {
        for (m in mine.values) mapper.unmap(m)
        mine.clear(); openedAt.clear(); notes.clear(); failed.clear(); obtainedWall.clear(); checkedWall.clear()
        owners.clear()
    }

    /** Openings of the registry itself (tests, diagnostic). */
    val ownOpenings: List<PortMapping> @Synchronized get() = mine.values.toList()

    private companion object {
        /** The declarations the registry opens itself now. */
        private fun wantedByUs(owners: Collection<Owner>, mine: Set<String>, now: Long, fallbackAfterMs: Long): Map<String, PortDecl> =
            owners.flatMap { o ->
                o.decls.filter { d ->
                    d.ipv4 && when (d.opener) {
                        Opener.REGISTRY -> true

                        Opener.OWNER -> false

                        // once ours, kept while declared: the network opening the same port later must not
                        // see its rule deleted by ours (same port, same phone: the box holds a single rule)
                        Opener.OWNER_THEN_REGISTRY -> d.key in mine ||
                            (now - o.since >= fallbackAfterMs && runCatching { o.opened(d) }.getOrNull() == null)
                    }
                }
            }.associateBy { it.key }

        /**
         * Whether a port of ours is to be asked now: renewed at half the lease (a permanent lease,
         * 0 on some UPnP boxes, is not asked again), a refused one after its wait.
         */
        private fun due(have: PortMapping?, openedAt: Long?, notBefore: Long?, now: Long): Boolean = when {
            have == null -> (notBefore ?: Long.MIN_VALUE) <= now
            openedAt == null -> true
            have.lifetimeSeconds <= 0 -> false
            else -> now >= openedAt + have.lifetimeSeconds * 500
        }

        /** CX-35: waits before a refused port is asked again (the last one repeats). */
        val RETRY_STEPS_MS = longArrayOf(60_000, 120_000, 600_000, 1_800_000)
    }
}

private val PortDecl.key: String get() = "${protocol.name}:$port"
