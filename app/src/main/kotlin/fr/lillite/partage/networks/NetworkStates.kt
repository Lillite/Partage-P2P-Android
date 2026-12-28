package fr.lillite.partage.networks

import fr.lillite.partage.R
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.i18n.appText

/** RX-6: what an item really does right now, always said in words (never a colour alone). */
enum class StateKind(@androidx.annotation.StringRes private val labelRes: Int) {
    RUNNING(R.string.rx_networkstates_marche),
    ON(R.string.rx_networkstates_active),
    WAITING(R.string.rx_networkstates_active_attente),
    NO_EFFECT(R.string.rx_networkstates_active_mais_sans),
    OFF(R.string.rx_networkstates_coupe),
    ERROR(R.string.rx_networkstates_erreur),
    ;

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
}

data class ItemState(val kind: StateKind, val reason: String? = null) {
    val text: String get() = if (reason == null) kind.label else kind.label + appText(R.string.rx_deux_points) + reason
}

/** State of the built-in I2P router, read from its own process (see I2pService). */
data class I2pRouterState(
    /** The router process answers. */
    val bound: Boolean,
    val error: String? = null,
    val status: fr.lillite.partage.i2p.I2pStatus? = null,
    /** Stopped on purpose for this reason (the VPN kill switch): a wait, not a failure. */
    val held: String? = null,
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
            return if (item.id == "bt" && c.bt.running) ItemState(StateKind.OFF, appText(R.string.rx_networkstates_bittorrent_tourne_encore)) else ItemState(StateKind.OFF)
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
            network && s.wifiOnly && c.mobile -> appText(R.string.rx_networkstates_pause_uniquement_active)
            Need.LOCAL_NETWORK in item.needs && !c.localNetwork -> appText(R.string.rx_networkstates_android_refuse_acces)
            Need.WIFI in item.needs && c.mobile -> appText(R.string.rx_networkstates_seulement_donnees_mobiles)
            (network || item.id in STARTED_ONLY) && !c.started -> appText(R.string.rx_networkstates_reseaux_sont_arretes)
            else -> modeBlock(item, s)
        }
    }

    /** « eMule en données mobiles » only counts when eMule's network mode leaves the choice to it (Engines.ed2kAllowed). */
    private fun modeBlock(item: NetItem, s: UserSettings): String? = when {
        item.id != "emule.mobile" -> null
        s.emule.networkMode == 1 -> appText(R.string.rx_networkstates_emule_regle_seulement)
        s.emule.networkMode == 2 -> appText(R.string.rx_networkstates_emule_regle_donnees)
        else -> null
    }

    /**
     * RX-10: BitTorrent was switched off after the networks started: libtorrent stops with them only.
     * Switched on, it starts at once (DG-42), so this shows then only if that start did not happen. Not shown while it fails, pauses, waits for the VPN or starts: then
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
        "bt" to { s, c -> if (neverStarted(s, c)) ItemState(StateKind.WAITING, appText(R.string.rx_networkstates_demarrera_prochain_demarrage)) else OwnStates.engine(c.bt, "BitTorrent") },
        "emule" to { _, c -> OwnStates.engine(c.emule, "eMule") },
        "i2p.router" to { _, c -> OwnStates.router(c.i2p) },
        "i2p.sam" to { _, c -> if (c.samAnswers == true) ItemState(StateKind.RUNNING) else ItemState(StateKind.WAITING, if (c.samAnswers == false) appText(R.string.rx_networkstates_pont_sam_repond) else null) },
        "community.irc" to { _, c -> OwnStates.irc(c) },
        "services.webui" to { _, c -> OwnStates.webUi(c) },
        "emule.vpnOnly" to { _, c -> OwnStates.vpn(c) },
        "link.killSwitch" to { _, c -> OwnStates.vpn(c) },
        "link.local" to { _, c -> if (c.localNetwork) ItemState(StateKind.ON, appText(R.string.rx_networkstates_accorde)) else ItemState(StateKind.ERROR, appText(R.string.rx_networkstates_refuse_autoriser)) },
    )

    /** The first parent that keeps the item from acting, in words; null when every parent is fine. */
    private fun parentBlock(item: NetItem, s: UserSettings, c: NetContext, memo: MutableMap<String, ItemState>): String? {
        val all = item.parents.mapNotNull { NetworkCatalog.item(it) }.firstNotNullOfOrNull { p ->
            val ps = stateOf(p, s, c, memo)
            when (ps.kind) {
                StateKind.OFF -> appText(R.string.rx_networkstates_coupe2, p.shownTitle)
                StateKind.NO_EFFECT -> ps.reason
                else -> null
            }
        }
        return all ?: anyParentBlock(item, s, c, memo)
    }

    private fun anyParentBlock(item: NetItem, s: UserSettings, c: NetContext, memo: MutableMap<String, ItemState>): String? {
        if (item.anyParent.isEmpty()) return null
        val ps = item.anyParent.mapNotNull { NetworkCatalog.item(it) }
        if (ps.none { it.isOn(s) }) {
            val names = ps.joinToString(appText(R.string.rx_networkstates_et)) { appText(R.string.rx_networkstates_citation, it.shownTitle) }
            return names + if (ps.size > 1) appText(R.string.rx_networkstates_sont_coupes) else appText(R.string.rx_networkstates_coupe3)
        }
        val live = ps.filter { it.isOn(s) }.map { stateOf(it, s, c, memo) }
        return if (live.all { it.kind == StateKind.NO_EFFECT }) live.first().reason else null
    }

    /** A part of an engine runs when the engine does; while it starts, it waits with it. */
    private fun follow(root: ItemState): ItemState = when (root.kind) {
        StateKind.RUNNING -> ItemState(StateKind.RUNNING)
        StateKind.ERROR -> ItemState(StateKind.NO_EFFECT, appText(R.string.rx_networkstates_moteur_erreur))
        StateKind.NO_EFFECT -> root
        StateKind.OFF -> ItemState(StateKind.NO_EFFECT, appText(R.string.rx_networkstates_moteur_coupe))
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

    // offline or a refused clock first: tunnels left from before do not make it ready
    fun router(r: I2pRouterState?): ItemState = when {
        r?.held != null -> ItemState(StateKind.WAITING, r.held)
        r?.error != null -> ItemState(StateKind.ERROR, r.error)
        r == null || !r.bound -> ItemState(StateKind.WAITING, appText(R.string.rx_networkstates_routeur_demarre))
        r.status == null -> ItemState(StateKind.WAITING, appText(R.string.rx_networkstates_routeur_demarre))
        else -> I2pProgress.text(r)?.let { ItemState(StateKind.WAITING, it) } ?: ItemState(StateKind.RUNNING)
    }

    fun irc(c: NetContext) = when {
        c.ircConnected -> ItemState(StateKind.RUNNING)
        c.ircError != null -> ItemState(StateKind.ERROR, c.ircError)
        else -> ItemState(StateKind.WAITING, appText(R.string.rx_networkstates_connecte))
    }

    fun webUi(c: NetContext) = when {
        c.webUiError != null -> ItemState(StateKind.ERROR, c.webUiError)
        c.webUiListening -> ItemState(StateKind.RUNNING)
        else -> ItemState(StateKind.WAITING)
    }

    fun vpn(c: NetContext) = if (c.vpn) ItemState(StateKind.RUNNING) else ItemState(StateKind.WAITING, appText(R.string.rx_networkstates_aucun_vpn_marche))
}
