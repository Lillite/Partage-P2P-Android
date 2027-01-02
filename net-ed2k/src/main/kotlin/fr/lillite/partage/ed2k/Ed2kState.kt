package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts

/** Ports eMule listens on; [kad] is null when Kad is off. */
data class Ed2kPorts(val tcp: Int, val udp: Int, val kad: Int?)

/** The server we are logged on to, and what it told us. */
data class ServerLink(
    val server: Ed2kServer,
    /** Client ID given by the server: our IP when we are reachable (high ID), a small number otherwise. */
    val clientId: Int,
    val users: Int,
    val files: Int,
) {
    val highId: Boolean get() = Ed2kState.isHighId(clientId)
}

data class KadInfo(val contacts: Int, val firewalled: Boolean)

/** Snapshot of the eMule engine for the eMule tab's status banner and its screens. */
data class Ed2kState(
    val running: Boolean = false,
    val server: ServerLink? = null,
    /** Server being contacted while [server] is null. */
    val connecting: Ed2kServer? = null,
    /** Null when Kad is off. */
    val kad: KadInfo? = null,
    val downRate: Long = 0,
    val upRate: Long = 0,
    val ports: Ed2kPorts,
    /** Outcome of opening the ports on the router, null before the first attempt. */
    val portMapping: String? = null,
    /** Same outcome as [portMapping], for screens that explain it: never parse the text. */
    val portStatus: PortStatus = PortStatus.UNKNOWN,
    /** Methods that opened the ports (UPnP, NAT-PMP, PCP), when some are open. */
    val portMethods: List<fr.lillite.partage.core.net.MapMethod> = emptyList(),
    /** Public address reported by the router, when it gave one. */
    val externalAddress: String? = null,
    /** CX-37: outside TCP port the router gave (it may differ from [Ed2kPorts.tcp]), null when none. */
    val externalTcpPort: Int? = null,
    /** TM-11: the TCP port opened without the box. */
    val outside: fr.lillite.partage.core.net.OutsideState = fr.lillite.partage.core.net.OutsideState.Idle,
    /** CX-55: outside UDP port the router gave for each UDP port of eMule (queue and sources, Kad), by local port. */
    val externalUdpPorts: Map<Int, Int> = emptyMap(),
    /** CX-37: every open port was read back on the box (UPnP); false when some rest on a NAT-PMP or PCP « yes » alone. */
    val portsConfirmed: Boolean = false,
    val transfers: Int = 0,
    /** Secondary servers logged on to: they give sources and callbacks too. */
    val secondary: List<ServerLink> = emptyList(),
    /** SV-38: servers the app leaves alone because they refused us, and why. */
    val restingServers: List<ServerRest> = emptyList(),
    /** Servers in the list. */
    val knownServers: Int = 0,
    /** Messages of the servers (welcome text, warnings), newest last. */
    val messages: List<String> = emptyList(),
) {
    /** What the user can expect: reachable on both networks, on one, or on none. */
    val reachability: Reachability
        get() = when {
            !running -> Reachability.STOPPED
            server?.highId == true && (kad == null || !kad.firewalled) -> Reachability.OPEN
            server?.highId == true || (kad != null && !kad.firewalled) -> Reachability.PARTIAL
            server == null && kad == null -> Reachability.OFFLINE
            else -> Reachability.FIREWALLED
        }

    fun serverLine(): String = server?.let { s ->
        Texts.get("ed2k.ed2kState.connecte", s.server.name, Texts.get(if (s.highId) "ed2k.ed2kState.idHaute" else "ed2k.ed2kState.idBasse"), s.users) +
            if (secondary.isEmpty()) "" else Texts.get("ed2k.ed2kState.serveur", secondary.size)
    } ?: connecting?.let { Texts.get("ed2k.ed2kState.connexion", it.name) } ?: Texts.get("ed2k.ed2kState.aucunServeur")

    fun kadLine(): String = kad?.let { Texts.get("ed2k.ed2kState.kad", it.contacts, Texts.get(if (it.firewalled) "ed2k.ed2kState.pareFeu" else "ed2k.ed2kState.ouvert")) } ?: Texts.get("ed2k.ed2kState.kadDesactive")

    companion object {
        /** eD2k rule: IDs below 2^24 are low IDs (the client cannot be reached directly). */
        fun isHighId(id: Int): Boolean = (id.toLong() and 0xFFFFFFFFL) >= 16_777_216L
    }
}

enum class Reachability {
    STOPPED,
    /** No server and Kad off or still starting. */
    OFFLINE,
    /** High ID and Kad open: other clients can always reach us. */
    OPEN,
    /** Reachable on one network only. */
    PARTIAL,
    /** Low ID and Kad behind a firewall: only clients we contact ourselves can send. */
    FIREWALLED,
}

/** Where the opening of eMule's ports on the router stands. */
enum class PortStatus {
    /** Not tried yet (eMule stopped or just starting). */
    UNKNOWN,

    /** The setting is off, or the network has no router to ask (mobile data). */
    OFF,

    /** Asking the router right now, nothing open yet. */
    PENDING,

    /** Every port eMule needs is open. */
    OPEN,

    /** Some ports are open, not all. */
    PARTIAL,

    /** The router refused or did not answer: nothing open. */
    CLOSED,
}
