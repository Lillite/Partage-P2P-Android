package fr.lillite.partage.networks

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings

/**
 * CX-43: « Remettre au maximum » of the « Connexion avancée » page of each network. The network's
 * connection settings go back to their maximum (the defaults, at full by the maintainer's rule of
 * 9 Dec. 2026, and for BitTorrent the profile « Vitesse maximale »); what is the user's own choice
 * stays: the ports, the interface or gateway typed in, the networks used, the IP version, the
 * UPnP lease of a box that refuses a duration. Nothing is lowered: a limit, a count of tries, a
 * delay or a lease the user raised keeps the higher of the two, and a socket buffer the user set
 * stays (0 = the system's). One exception, OPT-13: the time a BitTorrent peer has to answer goes
 * back to the measured best, since a longer one is slower. BitTorrent's profile becomes « Vitesse maximale », so that on mobile
 * data the carrier's limit of connections still applies (Engines.torrentSettings).
 */
object ConnectionMax {

    /** eMule's settings put back, by name (the test checks every connection setting is in one list or the other). */
    val EMULE_RESET = listOf(
        "portMapping", "mapPcp", "mapNatPmp", "mapUpnp", "portLeaseMinutes", "portCheck", "portConflictMove", "portBusyNext",
        "serverKeepAlive", "socketBufferKb", "maxConnections", "newConnectionsPer5s", "halfOpen", "connectTimeout", "idleTimeout",
    )

    /** eMule's connection settings that are the user's own: never touched. */
    val EMULE_KEPT = listOf("tcpPort", "udpPort", "networkMode")

    fun emule(e: EmuleSettings): EmuleSettings {
        val m = EmuleSettings()
        return e.copy(
            portMapping = m.portMapping, mapPcp = m.mapPcp, mapNatPmp = m.mapNatPmp, mapUpnp = m.mapUpnp,
            portLeaseMinutes = maxOf(e.portLeaseMinutes, m.portLeaseMinutes), portCheck = m.portCheck, portConflictMove = m.portConflictMove,
            portBusyNext = m.portBusyNext, serverKeepAlive = m.serverKeepAlive, socketBufferKb = ownBuffer(e.socketBufferKb, m.socketBufferKb),
            maxConnections = maxOf(e.maxConnections, m.maxConnections), newConnectionsPer5s = maxOf(e.newConnectionsPer5s, m.newConnectionsPer5s),
            halfOpen = maxOf(e.halfOpen, m.halfOpen),
            connectTimeout = maxOf(e.connectTimeout, m.connectTimeout), idleTimeout = maxOf(e.idleTimeout, m.idleTimeout),
        )
    }

    /** BitTorrent's settings put back to « Vitesse maximale », by name. */
    val BT_RESET = listOf(
        "upnp", "natpmp", "tcpIncoming", "tcpOutgoing", "utpIncoming", "utpOutgoing", "mixedMode", "seedingOutgoingConnections",
        "connectionsLimit", "connectionsPerTorrent", "uploadSlots", "uploadSlotsPerTorrent", "connectionsPerSecond", "peerConnectTimeout",
        "torrentConnectBoost", "peerTimeout", "requestTimeout", "multipleConnectionsPerIp", "blockPrivilegedPorts",
        "socketSendBufferKiB", "socketRecvBufferKiB", "listenQueueSize", "natpmpLeaseSeconds", "upnpIgnoreNonRouters",
        "maxFailcount", "minReconnectSeconds", "handshakeTimeout", "inactivityTimeout", "closeRedundantConnections", "smoothConnects",
        "utpConnectTimeoutMs", "utpSynResends", "maxRetryPortBind", "listenSystemPortFallback",
        "connectBurstPerSecond", "unansweredPerTorrent", "protectBox",
    )

    /** BitTorrent's connection settings that are the user's own (or only shown): never touched. */
    val BT_KEPT = listOf(
        "listenPort", "randomPortOnStart", "showNatErrors", "ipVersion", "networkInterface", "outgoingPortMin", "outgoingPortCount",
        "peerDscp", "natpmpGateway",
        // 0 = permanent, for the boxes that refuse a duration: the user's box, like the gateway
        "upnpLeaseSeconds",
        // the peer list of a paused torrent is never shortened : rule agreed with the sources thread
        "pausedPeerlistSize",
    )

    fun bittorrent(b: BtSettings): BtSettings {
        val m = BtSettings.preset(BtProfile.MAX_SPEED)
        return b.copy(
            profile = BtProfile.MAX_SPEED,
            upnp = m.upnp, natpmp = m.natpmp, tcpIncoming = m.tcpIncoming, tcpOutgoing = m.tcpOutgoing,
            utpIncoming = m.utpIncoming, utpOutgoing = m.utpOutgoing, mixedMode = m.mixedMode,
            seedingOutgoingConnections = m.seedingOutgoingConnections, connectionsLimit = maxOf(b.connectionsLimit, m.connectionsLimit),
            connectionsPerTorrent = maxOf(b.connectionsPerTorrent, m.connectionsPerTorrent), uploadSlots = maxOf(b.uploadSlots, m.uploadSlots),
            uploadSlotsPerTorrent = maxOf(b.uploadSlotsPerTorrent, m.uploadSlotsPerTorrent),
            connectionsPerSecond = maxOf(b.connectionsPerSecond, m.connectionsPerSecond), peerConnectTimeout = m.peerConnectTimeout,
            torrentConnectBoost = maxOf(b.torrentConnectBoost, m.torrentConnectBoost),
            connectBurstPerSecond = maxOf(b.connectBurstPerSecond, m.connectBurstPerSecond),
            unansweredPerTorrent = maxOf(b.unansweredPerTorrent, m.unansweredPerTorrent), protectBox = m.protectBox,
            peerTimeout = maxOf(b.peerTimeout, m.peerTimeout), requestTimeout = maxOf(b.requestTimeout, m.requestTimeout), multipleConnectionsPerIp = m.multipleConnectionsPerIp,
            blockPrivilegedPorts = m.blockPrivilegedPorts, socketSendBufferKiB = ownBuffer(b.socketSendBufferKiB, m.socketSendBufferKiB),
            socketRecvBufferKiB = ownBuffer(b.socketRecvBufferKiB, m.socketRecvBufferKiB),
            listenQueueSize = maxOf(b.listenQueueSize, m.listenQueueSize), natpmpLeaseSeconds = maxOf(b.natpmpLeaseSeconds, m.natpmpLeaseSeconds),
            upnpIgnoreNonRouters = m.upnpIgnoreNonRouters, maxFailcount = maxOf(b.maxFailcount, m.maxFailcount), minReconnectSeconds = m.minReconnectSeconds,
            handshakeTimeout = maxOf(b.handshakeTimeout, m.handshakeTimeout), inactivityTimeout = maxOf(b.inactivityTimeout, m.inactivityTimeout), closeRedundantConnections = m.closeRedundantConnections,
            smoothConnects = m.smoothConnects, utpConnectTimeoutMs = m.utpConnectTimeoutMs,
            utpSynResends = maxOf(b.utpSynResends, m.utpSynResends),
            maxRetryPortBind = maxOf(b.maxRetryPortBind, m.maxRetryPortBind), listenSystemPortFallback = m.listenSystemPortFallback,
        )
    }

    /** A socket buffer the user set stays (0 = the system chooses, the maximum's own value). */
    private fun ownBuffer(mine: Int, max: Int): Int = if (mine > 0) mine else max
}
