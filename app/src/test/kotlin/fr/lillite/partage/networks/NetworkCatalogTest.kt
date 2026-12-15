package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.Encryption
import fr.lillite.partage.bittorrent.ProxyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RX-2, RX-4, RX-5, RX-9, RX-21, RX-22: the catalogue of Réglages › Tous les réseaux. */
class NetworkCatalogTest {
    private val s = UserSettings(bt = BtSettings.preset(BtProfile.BALANCED))

    @Test fun idsAreUniqueAndEveryFamilyButNoneIsEmpty() {
        val ids = NetworkCatalog.items.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        Family.entries.forEach { f -> assertTrue("famille vide : $f", NetworkCatalog.of(f).isNotEmpty()) }
        // every parent named exists (RX-21: a new network is one more entry, its links checked here)
        NetworkCatalog.items.forEach { i -> (i.parents + i.anyParent).forEach { p -> assertTrue("${i.id} → $p", NetworkCatalog.item(p) != null) } }
    }

    @Test fun theNetworksAskedForAreAllThere() {
        listOf(
            "bt", "bt.dht", "bt.tcp.in", "bt.tcp.out", "bt.utp.in", "bt.utp.out", "bt.pex", "bt.lsd", "bt.webtorrent",
            "i2p.router", "i2p.sam", "i2p.dht", "i2p.transit", "emule", "ed2k", "kad",
            "community.irc", "community.directory", "links.natt", "services.webui",
        ).forEach { assertTrue("manque $it", NetworkCatalog.item(it) != null) }
    }

    /** RX-9: each switch writes the very setting it reads, and nothing else changes. */
    @Test fun everySwitchWritesItsOwnSetting() {
        NetworkCatalog.items.forEach { item ->
            val c = item.control as? Control.Switch ?: return@forEach
            listOf(true, false).forEach { v ->
                val after = c.set(s, v)
                assertEquals("${item.id} = $v", v, c.get(after))
                assertEquals("${item.id} relu", v, item.isOn(after))
            }
            // off then back on (or the reverse) gives the very same settings, whole object
            // compared, from varied starting points: a switch never overwrites a neighbour
            varied.forEach { x -> assertEquals("${item.id} écrase un voisin", x, c.set(c.set(x, !c.get(x)), c.get(x))) }
        }
    }

    /** Starting points where pairs of settings differ (in/out, mobile/everywhere, eMule modes). */
    private val varied = listOf(
        s,
        s.copy(bt = s.bt!!.copy(tcpIncoming = false, tcpOutgoing = true, utpIncoming = true, utpOutgoing = false, dhtReadOnly = true, dhtReadOnlyOnMobile = false)),
        s.copy(bt = s.bt!!.copy(dhtReadOnly = false, dhtReadOnlyOnMobile = true, i2pBuiltIn = true, proxyType = ProxyType.I2P), ed2k = false, kad = true),
        s.copy(emule = s.emule.copy(servers = false, onMobile = false, networkMode = 1, uploadOnMobile = false), wifiOnly = true),
    )

    @Test fun picksWriteTheirChoice() {
        NetworkCatalog.items.forEach { item ->
            val p = item.control as? Control.Pick ?: return@forEach
            p.choices.forEach { ch -> assertEquals(item.id, ch.value, p.get(p.set(s, ch.value))) }
        }
        val enc = NetworkCatalog.item("bt.encryption")!!.control as Control.Pick
        assertEquals(Encryption.REQUIRED, enc.set(s, Encryption.REQUIRED.name).bt!!.encryption)
        assertFalse(NetworkCatalog.item("bt.encryption")!!.isOn(enc.set(s, Encryption.DISABLED.name)))
    }

    /** The real keys of the code: the page writes in UserSettings, BtSettings and EmuleSettings as the other screens do. */
    @Test fun switchesTouchTheExistingKeys() {
        fun on(id: String, v: Boolean) = (NetworkCatalog.item(id)!!.control as Control.Switch).set(s, v)
        assertFalse(on("bt", false).bittorrent)
        assertFalse(on("emule", false).ed2k)
        assertFalse(on("kad", false).kad)
        assertFalse(on("ed2k", false).emule.servers)
        assertTrue(on("i2p.router", true).bt!!.i2pBuiltIn)
        assertFalse(on("bt.dht", false).bt!!.dht)
        assertTrue(on("community.irc", true).emule.ircEnabled)
        assertTrue(on("services.webui", true).webUi)
        val tcp = on("bt.tcp.in", false).bt!!
        assertFalse(tcp.tcpIncoming)
        assertEquals(s.bt!!.tcpOutgoing, tcp.tcpOutgoing)
        // « en données mobiles » never touches « partout »
        val ro = s.copy(bt = s.bt!!.copy(dhtReadOnly = true, dhtReadOnlyOnMobile = true))
        assertTrue((NetworkCatalog.item("bt.dht.ro")!!.control as Control.Switch).set(ro, false).bt!!.dhtReadOnly)
    }

    /** RX-22: the page changes no default; the defaults it shows are the code's, profile included. */
    @Test fun defaultsAreTheCodesOwn() {
        val d = NetworkCatalog.defaults(s)
        assertEquals(UserSettings().bittorrent, d.bittorrent)
        assertEquals(BtSettings.preset(BtProfile.BALANCED), d.bt)
        NetworkCatalog.items.forEach { assertFalse("${it.id} marqué modifié", NetworkCatalog.changed(it, d)) }
        val mine = (NetworkCatalog.item("bt.dht")!!.control as Control.Switch).set(d, false)
        assertTrue(NetworkCatalog.changed(NetworkCatalog.item("bt.dht")!!, mine))
        // with the max profile the DHT index is on by default: not « modifié »
        val max = UserSettings(bt = BtSettings.preset(BtProfile.MAX_SPEED))
        assertFalse(NetworkCatalog.changed(NetworkCatalog.item("bt.index")!!, max))
        assertEquals("activé", NetworkCatalog.item("bt.index")!!.valueText(NetworkCatalog.defaults(max)))
    }

    @Test fun countsAndFilter() {
        val (on, all) = NetworkCatalog.countOn(s)
        assertEquals(NetworkCatalog.items.size, all)
        assertEquals(NetworkCatalog.items.count { it.isOn(s) }, on)
        val fewer = NetworkCatalog.countOn((NetworkCatalog.item("bt.dht")!!.control as Control.Switch).set(s, false)).first
        assertEquals(on - 1, fewer)
        assertTrue(NetworkCatalog.filter("i2pd").any { it.id == "i2p.router" })
        assertTrue(NetworkCatalog.filter("reseau local").isNotEmpty()) // no accents needed
        assertTrue(NetworkCatalog.filter("i2pBuiltIn").any { it.id == "i2p.router" }) // by setting key
        assertTrue(NetworkCatalog.filter("zzz introuvable").isEmpty())
        assertEquals(NetworkCatalog.items, NetworkCatalog.filter(""))
    }

    /** RX-1: the Réglages search leads to the page. */
    @Test fun settingsSearchFindsThePage() {
        listOf("i2p", "I2PD", "réseaux", "dht", "kad", "irc", "WebTorrent", "vérifier").forEach { assertTrue(it, NetworkCatalog.pageMatches(it)) }
        listOf("police", "x", "thème").forEach { assertFalse(it, NetworkCatalog.pageMatches(it)) }
    }

    @Test fun i2pIsOnThroughTheRouterOrAnotherApp() {
        assertFalse(s.i2pOn())
        assertTrue(s.copy(bt = s.bt!!.copy(i2pBuiltIn = true)).i2pOn())
        assertTrue(s.copy(bt = s.bt!!.copy(proxyType = ProxyType.I2P)).i2pOn())
        assertNotEquals("coupé", NetworkCatalog.item("i2p.sam")!!.valueText(s.copy(bt = s.bt!!.copy(proxyType = ProxyType.I2P))))
        // both set: BitTorrent takes the proxy (TorrentEngine.samBridge), the page says so
        assertEquals("autre appli I2P (proxy)", NetworkCatalog.item("i2p.sam")!!.valueText(s.copy(bt = s.bt!!.copy(proxyType = ProxyType.I2P, i2pBuiltIn = true))))
    }
}
