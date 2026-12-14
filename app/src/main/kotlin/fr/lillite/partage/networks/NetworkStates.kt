package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.EngineStatus

/** RX-6: what an item really does right now, always said in words (never a colour alone). */
enum class StateKind(val label: String) {
    RUNNING("En marche"),
    ON("Activé"),
    WAITING("Activé, en attente"),
    NO_EFFECT("Activé mais sans effet"),
    OFF("Coupé"),
    ERROR("Erreur"),
}

data class ItemState(val kind: StateKind, val reason: String? = null) {
    val text: String get() = if (reason == null) kind.label else kind.label + " : " + reason
}

/** State of the built-in I2P router, read from its own process (see I2pService). */
data class I2pRouterState(
    /** The router process answers. */
    val bound: Boolean,
    val error: String? = null,
    val status: fr.lillite.partage.i2p.I2pStatus? = null,
)

/**
 * A snapshot of everything outside the settings that the states depend on, taken by the screen
 * every 2 s (RX-8). Plain values only, so the rules below are tested without Android.
 */
data class NetContext(
    /** The networks were started in this run of the app (false after « Tout arrêter »). */
    val started: Boolean = false,
    val mobile: Boolean = false,
    val offline: Boolean = false,
    val localNetwork: Boolean = true,
    val vpn: Boolean = false,
    val bt: EngineStatus = EngineStatus(false, ""),
    val emule: EngineStatus = EngineStatus(false, ""),
    val i2p: I2pRouterState? = null,
    val samAnswers: Boolean? = null,
    val ircConnected: Boolean = false,
    val ircError: String? = null,
    val webUiListening: Boolean = false,
    val webUiError: String? = null,
)

object NetworkStates {
    /** Items whose parts run inside the BitTorrent engine, and those inside eMule's. */
    private val BT_FAMILIES = setOf(Family.BITTORRENT, Family.I2P)
    private val EMULE_FAMILIES = setOf(Family.EMULE, Family.LINKS, Family.COMMUNITY)

    fun all(s: UserSettings, c: NetContext): Map<String, ItemState> {
        val out = LinkedHashMap<String, ItemState>()
        NetworkCatalog.items.forEach { stateOf(it, s, c, out) }
        return out
    }

    private fun stateOf(item: NetItem, s: UserSettings, c: NetContext, memo: MutableMap<String, ItemState>): ItemState {
        memo[item.id]?.let { return it }
        val st = compute(item, s, c, memo)
        memo[item.id] = st
        return st
    }

    private fun compute(item: NetItem, s: UserSettings, c: NetContext, memo: MutableMap<String, ItemState>): ItemState {
        if (!item.isOn(s)) {
            // BitTorrent turned off while it runs: it stops at the next start only (RX-10)
            return if (item.id == "bt" && c.bt.running) ItemState(StateKind.OFF, "BitTorrent tourne encore jusqu'au redémarrage des réseaux") else ItemState(StateKind.OFF)
        }
        val blocked = parentBlock(item, s, c, memo) ?: holdBack(item, s, c)
        if (blocked != null) return ItemState(StateKind.NO_EFFECT, blocked)
        own[item.id]?.let { return it(s, c) }
        return when (item.family) {
            in BT_FAMILIES -> follow(stateOf(NetworkCatalog.item("bt")!!, s, c, memo))
            in EMULE_FAMILIES -> follow(stateOf(NetworkCatalog.item("emule")!!, s, c, memo))
            else -> ItemState(StateKind.ON)
        }
    }

    /** Run by the networks' start, without pausing on mobile data: IRC and the web interface. */
    private val STARTED_ONLY = setOf("community.irc", "services.webui")

    /**
     * What keeps an item on from acting, besides its parents: Wi-Fi only, the local network,
     * Wi-Fi-only parts on mobile data, eMule's own network mode, stopped networks.
     */
    private fun holdBack(item: NetItem, s: UserSettings, c: NetContext): String? {
        val network = item.family in BT_FAMILIES || (item.family in EMULE_FAMILIES && item.id !in STARTED_ONLY)
        return when {
            network && s.wifiOnly && c.mobile -> "en pause, « Wi-Fi uniquement » est activé et le téléphone est en données mobiles"
            Need.LOCAL_NETWORK in item.needs && !c.localNetwork -> "Android refuse l'accès au réseau local à l'appli"
            Need.WIFI in item.needs && c.mobile -> "seulement en Wi-Fi : en données mobiles, il n'y a ni box ni réseau local"
            (network || item.id in STARTED_ONLY) && !c.started -> "les réseaux sont arrêtés"
            else -> modeBlock(item, s)
        }
    }

    /** « eMule en données mobiles » only counts when eMule's network mode leaves the choice to it (Engines.ed2kAllowed). */
    private fun modeBlock(item: NetItem, s: UserSettings): String? = when {
        item.id != "emule.mobile" -> null
        s.emule.networkMode == 1 -> "eMule est réglé sur « Wi-Fi seulement » (Réglages › eMule › Connexion)"
        s.emule.networkMode == 2 -> "eMule est réglé sur « données mobiles seulement » : il y tourne de toute façon"
        else -> null
    }

    /**
     * RX-10: BitTorrent was switched on or off after the networks started; libtorrent follows at
     * the next start only. Not shown while it fails, pauses, waits for the VPN or starts: then
     * the engine's own headline says something else than « arrêté ».
     */
    fun needsRestart(s: UserSettings, c: NetContext): Boolean = c.started && when {
        !s.bittorrent -> c.bt.running
        else -> neverStarted(s, c)
    }

    /**
     * On, but not started in this run: stopped with no reason, or still with the « désactivé »
     * headline of a start made while it was off (Engines.withStartError does not follow the
     * settings). A VPN cut stops it too, without a reason: not counted.
     */
    private fun neverStarted(s: UserSettings, c: NetContext) =
        !c.bt.running && (c.bt.headline == BT_STOPPED || c.bt.headline.startsWith(BT_DISABLED)) && !(s.vpnKillSwitch && !c.vpn)

    /** TorrentEngine's own headline before its first start. */
    private const val BT_STOPPED = "BitTorrent arrêté"

    /** Engines.withStartError's headline when the networks started with BitTorrent off. */
    private const val BT_DISABLED = "BitTorrent est désactivé"

    /** Items with a state of their own, read from the context. */
    private val own: Map<String, (UserSettings, NetContext) -> ItemState> = mapOf(
        "bt" to { s, c -> if (neverStarted(s, c)) ItemState(StateKind.WAITING, "démarrera au prochain démarrage des réseaux") else OwnStates.engine(c.bt, "BitTorrent") },
        "emule" to { _, c -> OwnStates.engine(c.emule, "eMule") },
        "i2p.router" to { _, c -> OwnStates.router(c.i2p) },
        "i2p.sam" to { _, c -> if (c.samAnswers == true) ItemState(StateKind.RUNNING) else ItemState(StateKind.WAITING, if (c.samAnswers == false) "le pont SAM ne répond pas encore" else null) },
        "community.irc" to { _, c -> OwnStates.irc(c) },
        "services.webui" to { _, c -> OwnStates.webUi(c) },
        "emule.vpnOnly" to { _, c -> OwnStates.vpn(c) },
        "link.killSwitch" to { _, c -> OwnStates.vpn(c) },
        "link.local" to { _, c -> if (c.localNetwork) ItemState(StateKind.ON, "accordé") else ItemState(StateKind.ERROR, "refusé : à autoriser") },
    )

    /** The first parent that keeps the item from acting, in words; null when every parent is fine. */
    private fun parentBlock(item: NetItem, s: UserSettings, c: NetContext, memo: MutableMap<String, ItemState>): String? {
        val all = item.parents.mapNotNull { NetworkCatalog.item(it) }.firstNotNullOfOrNull { p ->
            val ps = stateOf(p, s, c, memo)
            when (ps.kind) {
                StateKind.OFF -> "« ${p.title} » est coupé"
                StateKind.NO_EFFECT -> ps.reason
                else -> null
            }
        }
        return all ?: anyParentBlock(item, s, c, memo)
    }

    private fun anyParentBlock(item: NetItem, s: UserSettings, c: NetContext, memo: MutableMap<String, ItemState>): String? {
        if (item.anyParent.isEmpty()) return null
        val ps = item.anyParent.mapNotNull { NetworkCatalog.item(it) }
        if (ps.none { it.isOn(s) }) return ps.joinToString(" et ") { "« ${it.title} »" } + if (ps.size > 1) " sont coupés" else " est coupé"
        val live = ps.filter { it.isOn(s) }.map { stateOf(it, s, c, memo) }
        return if (live.all { it.kind == StateKind.NO_EFFECT }) live.first().reason else null
    }

    /** A part of an engine runs when the engine does; while it starts, it waits with it. */
    private fun follow(root: ItemState): ItemState = when (root.kind) {
        StateKind.RUNNING -> ItemState(StateKind.RUNNING)
        StateKind.ERROR -> ItemState(StateKind.NO_EFFECT, "le moteur est en erreur")
        StateKind.NO_EFFECT -> root
        StateKind.OFF -> ItemState(StateKind.NO_EFFECT, "le moteur est coupé")
        else -> ItemState(StateKind.WAITING, root.reason)
    }
}

private object OwnStates {
    fun engine(e: EngineStatus, name: String): ItemState = when {
        e.running -> ItemState(StateKind.RUNNING)
        e.headline.contains("pas pu démarrer") -> ItemState(StateKind.ERROR, e.details.firstOrNull() ?: e.headline)
        e.headline.contains("en pause") || e.headline.contains("En attente") -> ItemState(StateKind.NO_EFFECT, e.details.firstOrNull() ?: e.headline.removePrefix("$name : "))
        else -> ItemState(StateKind.WAITING, e.headline.removePrefix("$name : ").takeIf { it.isNotBlank() && it != name })
    }

    fun router(r: I2pRouterState?): ItemState = when {
        r?.error != null -> ItemState(StateKind.ERROR, r.error)
        r == null || !r.bound -> ItemState(StateKind.WAITING, "le routeur démarre")
        r.status == null -> ItemState(StateKind.WAITING, "le routeur démarre")
        r.status.ready -> ItemState(StateKind.RUNNING)
        else -> ItemState(StateKind.WAITING, "le routeur rejoint le réseau I2P (${r.status.knownRouters} routeurs connus)")
    }

    fun irc(c: NetContext) = when {
        c.ircConnected -> ItemState(StateKind.RUNNING)
        c.ircError != null -> ItemState(StateKind.ERROR, c.ircError)
        else -> ItemState(StateKind.WAITING, "pas connecté")
    }

    fun webUi(c: NetContext) = when {
        c.webUiError != null -> ItemState(StateKind.ERROR, c.webUiError)
        c.webUiListening -> ItemState(StateKind.RUNNING)
        else -> ItemState(StateKind.WAITING)
    }

    fun vpn(c: NetContext) = if (c.vpn) ItemState(StateKind.RUNNING) else ItemState(StateKind.WAITING, "aucun VPN en marche")
}
