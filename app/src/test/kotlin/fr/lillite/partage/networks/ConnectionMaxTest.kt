package fr.lillite.partage.networks

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.IpVersion
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** CX-43: « Remettre au maximum » puts every connection setting back, and only those, never lowering a raised limit. */
class ConnectionMaxTest {

    /** The `val` names of a settings class between two markers of its source file. */
    private fun fields(path: String, from: String, to: String): List<String> {
        val block = File(path).readText().substringAfter(from).substringBefore(to)
        return Regex("""^\s+val (\w+):""", RegexOption.MULTILINE).findAll(block).map { it.groupValues[1] }.toList()
    }

    @Test
    fun everyEmuleConnectionSettingIsResetOrKept() {
        val all = fields("src/main/kotlin/fr/lillite/partage/Prefs.kt", "// ---- Connection (step 10) ----", "/** Servers at all")
        assertEquals(all.sorted(), (ConnectionMax.EMULE_RESET + ConnectionMax.EMULE_KEPT).sorted())
    }

    @Test
    fun everyBitTorrentConnectionSettingIsResetOrKept() {
        val all = fields("../net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSettings.kt", "    // Connection\n", "    // Peer discovery")
        assertEquals(all.sorted(), (ConnectionMax.BT_RESET + ConnectionMax.BT_KEPT).sorted())
    }

    @Test
    fun emuleBackToTheMaximumOwnChoicesKept() {
        val low = EmuleSettings(
            tcpPort = 4662, udpPort = 4672, networkMode = 1, portMapping = false, mapPcp = false, mapNatPmp = false, mapUpnp = false,
            portLeaseMinutes = 10, portCheck = false, portConflictMove = false, portBusyNext = false, serverKeepAlive = false,
            socketBufferKb = 64, maxConnections = 50, newConnectionsPer5s = 5, halfOpen = 5, connectTimeout = 5, idleTimeout = 5,
        )
        val r = ConnectionMax.emule(low)
        val max = EmuleSettings()
        // the socket buffer the user set stays (0 = the system's)
        assertEquals(max.copy(tcpPort = 4662, udpPort = 4672, networkMode = 1, socketBufferKb = 64), r)
        assertEquals(max.socketBufferKb, ConnectionMax.emule(low.copy(socketBufferKb = 0)).socketBufferKb)
        // nothing raised above the maximum is lowered: a limit, a delay, a lease
        val high = ConnectionMax.emule(low.copy(maxConnections = 5_000, connectTimeout = 90, idleTimeout = 300, portLeaseMinutes = 600))
        assertEquals(listOf(5_000, 90, 300, 600), listOf(high.maxConnections, high.connectTimeout, high.idleTimeout, high.portLeaseMinutes))
    }

    @Test
    fun bittorrentBackToVitesseMaximaleOwnChoicesKept() {
        val max = BtSettings.preset(BtProfile.MAX_SPEED)
        val low = BtSettings(
            listenPort = 51413, ipVersion = IpVersion.IPV4, networkInterface = "tun0", pausedPeerlistSize = 900,
            upnp = false, natpmp = false, utpIncoming = false, connectionsLimit = 20, connectionsPerTorrent = 5, uploadSlots = 1,
            connectionsPerSecond = 2, torrentConnectBoost = 1, maxFailcount = 1, handshakeTimeout = 1, closeRedundantConnections = false,
            upnpLeaseSeconds = 0, profile = BtProfile.BATTERY,
        )
        val r = ConnectionMax.bittorrent(low)
        assertEquals(listOf(true, true, true), listOf(r.upnp, r.natpmp, r.utpIncoming))
        assertEquals(
            listOf(max.connectionsLimit, max.connectionsPerTorrent, max.uploadSlots, max.connectionsPerSecond, max.torrentConnectBoost),
            listOf(r.connectionsLimit, r.connectionsPerTorrent, r.uploadSlots, r.connectionsPerSecond, r.torrentConnectBoost),
        )
        assertEquals(max.maxFailcount, r.maxFailcount)
        assertEquals(max.handshakeTimeout, r.handshakeTimeout)
        assertEquals(true, r.closeRedundantConnections)
        // the user's own: port, IP version, interface, paused peer list, the permanent UPnP lease of a box refusing a duration
        assertEquals(listOf<Any>(51413, IpVersion.IPV4, "tun0", 900, 0), listOf<Any>(r.listenPort, r.ipVersion, r.networkInterface, r.pausedPeerlistSize, r.upnpLeaseSeconds))
        // the profile becomes « Vitesse maximale »: on mobile data the carrier's limit still applies (Engines.torrentSettings)
        assertEquals(BtProfile.MAX_SPEED, r.profile)
        // nothing else outside the connection settings moves (DHT, discs…)
        assertEquals(low.dht, r.dht)
        assertEquals(low.maxPeerlistSize, r.maxPeerlistSize)
        // nothing raised is lowered: a limit, a delay, a count of tries, a lease, a socket buffer
        val high = ConnectionMax.bittorrent(
            low.copy(connectionsLimit = 9_000, peerConnectTimeout = 120, utpConnectTimeoutMs = 9_000, handshakeTimeout = 120, utpSynResends = 9, natpmpLeaseSeconds = 86_400, socketSendBufferKiB = 4_096),
        )
        assertEquals(
            // OPT-13: only the time a peer has to answer comes back to the best: longer is slower
            listOf(9_000, max.peerConnectTimeout, max.utpConnectTimeoutMs, 120, 9, 86_400, 4_096),
            listOf(high.connectionsLimit, high.peerConnectTimeout, high.utpConnectTimeoutMs, high.handshakeTimeout, high.utpSynResends, high.natpmpLeaseSeconds, high.socketSendBufferKiB),
        )
    }
}
