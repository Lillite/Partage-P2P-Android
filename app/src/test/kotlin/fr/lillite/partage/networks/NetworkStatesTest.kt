package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.i2p.I2pStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** RX-6, RX-7, RX-10: the exact state of each item, with its reason in words. */
class NetworkStatesTest {
    // lot L3: the sentences are read from the strings files; the test checks the French ones
    @Before fun french() = fr.lillite.partage.i18n.SourceTexts.useFrench()

    @After fun done() {
        fr.lillite.partage.i18n.AppText.forTests = null
    }

    private val s = UserSettings(bt = BtSettings.preset(BtProfile.BALANCED))
    private val up = NetContext(started = true, bt = EngineStatus(true, "BitTorrent actif"), emule = EngineStatus(true, "eMule actif"))

    private fun st(id: String, settings: UserSettings = s, c: NetContext = up) = NetworkStates.all(settings, c).getValue(id)

    @Test fun everyItemHasAState() {
        assertEquals(NetworkCatalog.items.map { it.id }.toSet(), NetworkStates.all(s, up).keys)
        NetworkStates.all(s, NetContext()).values.forEach { assertTrue(it.text.isNotBlank()) }
    }

    @Test fun runningEnginesRunTheirParts() {
        assertEquals(StateKind.RUNNING, st("bt").kind)
        assertEquals(StateKind.RUNNING, st("bt.dht").kind)
        assertEquals(StateKind.RUNNING, st("kad").kind)
        assertEquals(StateKind.ON, st("link.poor", s.copy(poorLink = true)).kind)
        assertEquals(StateKind.OFF, st("link.poor").kind)
    }

    /** RX-7: BitTorrent off greys I2P and every BitTorrent part, saying why; their own choice is kept. */
    @Test fun aParentOffLeavesItsChildrenWithoutEffect() {
        val off = s.copy(bittorrent = false, bt = s.bt!!.copy(i2pBuiltIn = true))
        val c = up.copy(bt = EngineStatus(false, "BitTorrent arrêté"))
        listOf("bt.dht", "bt.pex", "i2p.router", "i2p.dht").forEach {
            val x = st(it, off, c)
            assertEquals(it, StateKind.NO_EFFECT, x.kind)
            assertTrue(it + " : " + x.reason, x.reason!!.contains("BitTorrent"))
        }
        // grand-children too: the DHT index needs the DHT, the DHT needs BitTorrent
        val noDht = s.copy(bt = s.bt!!.copy(dht = false, dhtIndexer = true))
        assertTrue(st("bt.index", noDht).reason!!.contains("DHT"))
        // I2P parts need I2P itself
        assertEquals(StateKind.NO_EFFECT, st("i2p.dht").kind)
    }

    @Test fun emulePartsNeedServersOrKad() {
        val none = s.copy(kad = false, emule = s.emule.copy(servers = false))
        val x = st("emule.ports", none)
        assertEquals(StateKind.NO_EFFECT, x.kind)
        assertTrue(x.reason!!.contains("Kad"))
        assertEquals(StateKind.RUNNING, st("emule.ports", s.copy(kad = false)).kind)
        assertEquals(StateKind.NO_EFFECT, st("kad", s.copy(ed2k = false)).kind)
    }

    @Test fun wifiOnlyOnMobileData() {
        val x = st("bt.dht", s.copy(wifiOnly = true), up.copy(mobile = true))
        assertEquals(StateKind.NO_EFFECT, x.kind)
        assertTrue(x.reason!!.contains("Wi-Fi uniquement"))
        assertEquals(StateKind.RUNNING, st("bt.dht", s.copy(wifiOnly = true), up).kind)
    }

    @Test fun localNetworkRefused() {
        val c = up.copy(localNetwork = false)
        assertTrue(st("bt.upnp", s, c).reason!!.contains("réseau local"))
        assertEquals(StateKind.ERROR, st("link.local", s, c).kind)
        assertEquals(StateKind.RUNNING, st("bt.dht", s, c).kind) // what needs no local network goes on
    }

    @Test fun stoppedNetworks() {
        assertTrue(st("bt", s, NetContext()).reason!!.contains("arrêtés"))
        assertEquals(StateKind.ON, st("link.wifiOnly", s.copy(wifiOnly = true), NetContext()).kind)
    }

    @Test fun engineErrorsAndPauses() {
        val err = up.copy(bt = EngineStatus(false, "BitTorrent n'a pas pu démarrer (nouvel essai chaque minute)", listOf("socket refusée")))
        assertEquals(ItemState(StateKind.ERROR, "socket refusée"), st("bt", s, err))
        assertEquals(StateKind.NO_EFFECT, st("bt.dht", s, err).kind)
        val pause = up.copy(emule = EngineStatus(false, "eMule en pause", listOf("eMule est coupé en données mobiles.")))
        assertEquals(StateKind.NO_EFFECT, st("emule", s, pause).kind)
        assertTrue(st("kad", s, pause).reason!!.contains("données mobiles"))
        assertEquals(StateKind.WAITING, st("bt", s, up.copy(bt = EngineStatus(false, "BitTorrent : démarrage en cours…"))).kind)
    }

    /** RX-10: BitTorrent turned off still runs until the networks start again; the page says so. */
    @Test fun bittorrentOffWhileRunning() {
        val x = st("bt", s.copy(bittorrent = false))
        assertEquals(StateKind.OFF, x.kind)
        assertTrue(x.reason!!.contains("redémarrage"))
        assertEquals(ItemState(StateKind.OFF), st("bt", s.copy(bittorrent = false), up.copy(bt = EngineStatus(false, ""))))
    }

    @Test fun i2pRouter() {
        val on = s.copy(bt = s.bt!!.copy(i2pBuiltIn = true))
        fun router(r: I2pRouterState?) = st("i2p.router", on, up.copy(i2p = r))
        assertEquals(StateKind.WAITING, router(null).kind)
        assertEquals(StateKind.WAITING, router(I2pRouterState(bound = true)).kind)
        assertEquals(StateKind.ERROR, router(I2pRouterState(bound = true, error = "port SAM pris")).kind)
        val joining = I2pStatus(true, 60, 0, 0, 0, 0, 0, 0, 12, false, 0, 0)
        assertTrue(router(I2pRouterState(true, status = joining)).reason!!.contains("12 routeurs"))
        assertEquals(StateKind.RUNNING, router(I2pRouterState(true, status = joining.copy(inboundTunnels = 3, outboundTunnels = 3, samReady = true))).kind)
        assertEquals(StateKind.RUNNING, st("i2p.sam", on, up.copy(samAnswers = true)).kind)
        assertEquals(StateKind.WAITING, st("i2p.sam", on, up.copy(samAnswers = false)).kind)
        assertEquals(StateKind.RUNNING, st("i2p.dht", on, up.copy(samAnswers = true)).kind)
    }

    /** A slow router says where it stands; offline or a refused clock is never « ready », even with tunnels left. */
    @Test fun i2pRouterSaysWhereItStands() {
        val on = s.copy(bt = s.bt!!.copy(i2pBuiltIn = true))
        fun router(st: I2pStatus) = st("i2p.router", on, up.copy(i2p = I2pRouterState(true, status = st)))
        val ready = I2pStatus(true, 600, 0, 0, 3, 3, 0, 40, 1800, true, 0, 0)
        val building = router(ready.copy(inboundTunnels = 1, outboundTunnels = 0))
        assertEquals(StateKind.WAITING, building.kind)
        assertTrue(building.reason, building.reason!!.contains("entrants : 1, sortants : 0, routeurs connus : 1800"))
        val offline = router(ready.copy(offline = true, error = I2pStatus.ERROR_OFFLINE))
        assertEquals(StateKind.WAITING, offline.kind)
        assertTrue(offline.reason!!.contains("pas de réseau"))
        val skew = router(ready.copy(error = I2pStatus.ERROR_CLOCK_SKEW))
        assertEquals(StateKind.WAITING, skew.kind)
        assertTrue(skew.reason!!.contains("horloge"))
        // tunnels both ways, the torrents' SAM bridge not yet: said as such
        assertTrue(router(ready.copy(samReady = false)).reason!!.contains("pont SAM"))
        assertEquals(StateKind.RUNNING, router(ready).kind)
        // the same sentence for the search and BitTorrent › Sécurité; nothing once ready or not wanted
        assertEquals(building.reason, I2pProgress.text(I2pRouterState(true, status = ready.copy(inboundTunnels = 1, outboundTunnels = 0))))
        assertNull(I2pProgress.text(I2pRouterState(true, status = ready)))
        assertNull(I2pProgress.text(null))
        assertEquals("refusé", I2pProgress.text(I2pRouterState(false, error = "refusé")))
        // stopped by the VPN kill switch: a wait with its reason, never a failure
        val held = st("i2p.router", on, up.copy(i2p = I2pRouterState(false, held = "VPN coupé")))
        assertEquals(StateKind.WAITING, held.kind)
        assertTrue(held.reason!!.contains("VPN coupé"))
        assertEquals("VPN coupé", I2pProgress.text(I2pRouterState(false, held = "VPN coupé")))
    }

    /** The built-in router stops with the VPN kill switch, like BitTorrent, and comes back with the VPN. */
    @Test fun i2pRouterStopsWithTheKillSwitch() {
        assertTrue(I2pRules.routerWanted(started = true, bittorrent = true, builtIn = true, killSwitch = null))
        assertFalse(I2pRules.routerWanted(started = true, bittorrent = true, builtIn = true, killSwitch = "VPN coupé"))
        // no network at all: nothing can leak, the router stays (offline) and keeps its tunnels
        assertTrue(I2pRules.routerWanted(started = true, bittorrent = true, builtIn = true, killSwitch = "VPN coupé", network = false))
        assertFalse(I2pRules.routerWanted(started = true, bittorrent = false, builtIn = true, killSwitch = null))
        assertFalse(I2pRules.routerWanted(started = true, bittorrent = true, builtIn = false, killSwitch = null))
        assertFalse(I2pRules.routerWanted(started = false, bittorrent = true, builtIn = true, killSwitch = null))
    }

    @Test fun ircVpnAndWebUi() {
        val irc = s.copy(emule = s.emule.copy(ircEnabled = true))
        assertEquals(StateKind.RUNNING, st("community.irc", irc, up.copy(ircConnected = true)).kind)
        assertEquals(StateKind.ERROR, st("community.irc", irc, up.copy(ircError = "refusé")).kind)
        val kill = s.copy(vpnKillSwitch = true)
        assertTrue(st("link.killSwitch", kill).reason!!.contains("VPN"))
        assertEquals(StateKind.RUNNING, st("link.killSwitch", kill, up.copy(vpn = true)).kind)
        val web = s.copy(webUi = true)
        assertEquals(StateKind.ERROR, st("services.webui", web, up.copy(webUiError = "port pris")).kind)
        assertEquals(StateKind.RUNNING, st("services.webui", web, up.copy(webUiListening = true)).kind)
    }

    /** What the engines only do on Wi-Fi is « sans effet » on mobile data; BitTorrent's UPnP is not among them. */
    @Test fun wifiOnlyParts() {
        val mobile = up.copy(mobile = true)
        val lan = s.copy(emule = s.emule.copy(lanCast = true), ipv6Firewall = true)
        listOf("emule.ports", "emule.lan", "link.ipv6Firewall").forEach {
            val x = st(it, lan, mobile)
            assertEquals(it, StateKind.NO_EFFECT, x.kind)
            assertTrue(it, x.reason!!.contains("seulement en Wi-Fi"))
            assertTrue(it, st(it, lan, up).kind != StateKind.NO_EFFECT)
        }
        assertEquals(StateKind.RUNNING, st("bt.upnp", s, mobile).kind)
    }

    /** « eMule en données mobiles » counts only in eMule's network mode 0 (Engines.runsOnMobile). */
    @Test fun emuleNetworkMode() {
        assertEquals(StateKind.RUNNING, st("emule.mobile").kind)
        listOf(1, 2).forEach { mode ->
            val x = st("emule.mobile", s.copy(emule = s.emule.copy(networkMode = mode)))
            assertEquals(StateKind.NO_EFFECT, x.kind)
            assertTrue(x.reason!!.contains("eMule est réglé"))
        }
    }

    /** IRC and the web interface start with the networks too. */
    @Test fun ircAndWebUiNeedTheNetworks() {
        val on = s.copy(emule = s.emule.copy(ircEnabled = true), webUi = true)
        listOf("community.irc", "services.webui").forEach { assertTrue(it, st(it, on, NetContext()).reason!!.contains("arrêtés")) }
        // but they do not pause with « Wi-Fi uniquement »
        assertEquals(StateKind.RUNNING, st("community.irc", on.copy(wifiOnly = true), up.copy(mobile = true, ircConnected = true)).kind)
    }

    /** RX-10: the card shows only when BitTorrent's switch changed since the networks started. */
    @Test fun restartNeededOnlyWhenBittorrentChanged() {
        val never = up.copy(bt = EngineStatus(false, "BitTorrent arrêté"))
        assertTrue(NetworkStates.needsRestart(s.copy(bittorrent = false), up))
        assertTrue(NetworkStates.needsRestart(s, never))
        assertTrue(st("bt", s, never).reason!!.contains("prochain démarrage"))
        // the real headline when the networks started with BitTorrent off, then it was turned on
        val startedOff = up.copy(bt = EngineStatus(false, "BitTorrent est désactivé dans la section Réseaux ci-dessous"))
        assertTrue(NetworkStates.needsRestart(s, startedOff))
        assertTrue(st("bt", s, startedOff).reason!!.contains("prochain démarrage"))
        assertEquals(false, NetworkStates.needsRestart(s, up))
        assertEquals(false, NetworkStates.needsRestart(s, NetContext()))
        listOf(
            EngineStatus(false, "BitTorrent n'a pas pu démarrer (nouvel essai chaque minute)"),
            EngineStatus(false, "BitTorrent en pause"),
            EngineStatus(false, "BitTorrent : En attente du VPN"),
            EngineStatus(false, "BitTorrent : démarrage en cours…"),
        ).forEach { assertEquals(it.headline, false, NetworkStates.needsRestart(s, up.copy(bt = it))) }
        // stopped by the VPN cut: not a restart to ask for
        assertEquals(false, NetworkStates.needsRestart(s.copy(vpnKillSwitch = true), never))
    }

    @Test fun routerThatCannotStartIsAnError() {
        val on = s.copy(bt = s.bt!!.copy(i2pBuiltIn = true))
        assertEquals(StateKind.ERROR, st("i2p.router", on, up.copy(i2p = I2pRouterState(bound = false, error = "refusé"))).kind)
    }
}
