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
        assertEquals(max.copy(tcpPort = 4662, udpPort = 4672, networkMode = 1), r)
        // a limit raised above the maximum stays
        assertEquals(5_000, ConnectionMax.emule(low.copy(maxConnections = 5_000)).maxConnections)
    }

    @Test
    fun bittorrentBackToVitesseMaximaleOwnChoicesKept() {
        val max = BtSettings.preset(BtProfile.MAX_SPEED)
        val low = BtSettings(
            listenPort = 51413, ipVersion = IpVersion.IPV4, networkInterface = "tun0", pausedPeerlistSize = 900,
            upnp = false, natpmp = false, utpIncoming = false, connectionsLimit = 20, connectionsPerTorrent = 5, uploadSlots = 1,
            connectionsPerSecond = 2, torrentConnectBoost = 1, maxFailcount = 1, handshakeTimeout = 60, closeRedundantConnections = false,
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
        // the user's own: port, IP version, interface, paused peer list
        assertEquals(listOf<Any>(51413, IpVersion.IPV4, "tun0", 900), listOf<Any>(r.listenPort, r.ipVersion, r.networkInterface, r.pausedPeerlistSize))
        // nothing outside the connection settings moves (the profile, DHT, discs…)
        assertEquals(low.profile, r.profile)
        assertEquals(low.dht, r.dht)
        assertEquals(low.maxPeerlistSize, r.maxPeerlistSize)
        // a raised limit stays
        assertEquals(9_000, ConnectionMax.bittorrent(low.copy(connectionsLimit = 9_000)).connectionsLimit)
    }
}
