package fr.lillite.partage.core.net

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

/** Where a declared port stands, for the screens and the diagnostic. */
data class PortState(
    val decl: PortDecl,
    /** The public port it is reached at, null while closed. */
    val publicPort: Int?,
    /** « libtorrent », « eMule », or the method of the registry's own opening. */
    val openedBy: String?,
    val confirmed: Boolean = false,
    val note: String? = null,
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
) {
    private class Owner(
        val decls: List<PortDecl>,
        val opened: (PortDecl) -> Int?,
        val onBoxRestart: () -> Unit,
        val since: Long,
    )

    private val owners = LinkedHashMap<String, Owner>()

    /** The registry's own openings, by declaration key. */
    private val mine = LinkedHashMap<String, PortMapping>()

    /** Why a port of ours is closed, by declaration key. */
    private val notes = HashMap<String, String>()

    /** Public port each of ours got last time (CX-34: a moved port is asked first). */
    private val lastExternal = HashMap<String, Int>()

    private var lastCheck = Long.MIN_VALUE / 2

    @Volatile private var boxRestarted = false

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
        if (decls.isEmpty()) { owners.remove(owner); return }
        // the same ports again keep their start time: the fallback wait is not restarted every minute
        val since = if (old != null && old.decls == decls) old.since else clock()
        owners[owner] = Owner(decls, opened, onBoxRestart, since)
    }

    @Synchronized
    fun declared(): List<PortDecl> = owners.values.flatMap { it.decls }

    /** CX-53: what the box's IPv6 firewall should let in (every declared IPv6 port). */
    @Synchronized
    fun ipv6Ports(): Set<Pair<MapProtocol, Int>> = declared().filter { it.ipv6 }.map { it.protocol to it.port }.toSet()

    /** Every declared port and where it stands. */
    @Synchronized
    fun states(): List<PortState> = owners.values.flatMap { o ->
        o.decls.map { d ->
            val own = runCatching { o.opened(d) }.getOrNull()
            val m = mine[d.key]
            when {
                own != null -> PortState(d, own, d.owner)
                m != null -> PortState(d, m.externalPort, m.method.label, m.confirmed)
                else -> PortState(d, null, null, note = notes[d.key])
            }
        }
    }

    /**
     * Opens, renews, checks and closes (see the class). [boxReachable] is false where no box can
     * be asked (mobile data, local network refused): the registry's openings are then forgotten.
     */
    @Synchronized
    fun tick(boxReachable: Boolean) {
        val now = clock()
        if (!boxReachable) { mine.clear(); notes.clear(); return }
        val wanted = wantedByUs(now)
        // no longer wanted (withdrawn, or the network opened it itself): closed
        for (k in mine.keys - wanted.keys) mine.remove(k)?.let { mapper.unmap(it) }
        notes.keys.retainAll(wanted.keys)
        if (boxRestarted || (now - lastCheck >= checkEveryMs && check(now))) restarted(wanted)
        for ((k, d) in wanted) {
            val have = mine[k]
            if (have != null && System.currentTimeMillis() < have.renewAtMillis()) continue
            open(k, d, have)
        }
    }

    /** The declarations the registry opens itself now. */
    private fun wantedByUs(now: Long): Map<String, PortDecl> = owners.values.flatMap { o ->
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

    private fun open(k: String, d: PortDecl, have: PortMapping?) {
        val ext = have?.externalPort ?: lastExternal[k] ?: d.port
        when (val r = mapper.map(d.protocol, d.port, leaseSeconds, ext)) {
            is MapResult.Mapped -> {
                if (have == null) log("Ports : ${d.owner} ${d.port} ${d.protocol.name} ouvert par l'appli (${r.mapping.method.label})")
                mine[k] = r.mapping
                lastExternal[k] = r.mapping.externalPort
                notes.remove(k)
            }

            is MapResult.Failed -> {
                mine.remove(k)
                notes[k] = r.reasons.joinToString(" · ")
            }
        }
    }

    /** CX-32/33: true when the box restarted (its epoch went back); lost UPnP rules of ours are dropped to be opened again. */
    private fun check(now: Long): Boolean {
        lastCheck = now
        if (owners.isEmpty()) return false
        if (mapper.checkEpoch() == true) return true
        for ((k, m) in mine.entries.toList()) {
            if (mapper.stillMapped(m) == false) {
                log("Ports : ${m.internalPort} ${m.protocol.name} disparu de la box, rouvert")
                mine.remove(k)
            }
        }
        return false
    }

    /** The box forgot every rule: ours are asked again at once, each network is told to open its own again. */
    private fun restarted(wanted: Map<String, PortDecl>) {
        boxRestarted = false
        log("Ports : la box a redémarré, tous les ports sont rouverts")
        mine.clear() // gone from the box: asked again below, nothing to close
        for (o in owners.values) if (o.decls.any { it.ipv4 && it.opener != Opener.REGISTRY }) runCatching { o.onBoxRestart() }
        notes.keys.retainAll(wanted.keys)
    }

    /** The phone left this box (another network): our rules there are forgotten, not closed (out of reach). */
    @Synchronized
    fun networkChanged() {
        mine.clear(); notes.clear()
        mapper.forgetBox()
        // the networks get their fallback wait again on the new box
        for ((name, o) in owners.entries.toList()) owners[name] = Owner(o.decls, o.opened, o.onBoxRestart, clock())
    }

    /** Closes every opening of the registry (networks stopped). */
    @Synchronized
    fun closeAll() {
        for (m in mine.values) mapper.unmap(m)
        mine.clear(); notes.clear()
    }

    /** Openings of the registry itself (tests, diagnostic). */
    val ownOpenings: List<PortMapping> @Synchronized get() = mine.values.toList()
}

private val PortDecl.key: String get() = "${protocol.name}:$port"
