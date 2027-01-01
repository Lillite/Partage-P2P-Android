package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-28: where WebTorrent trackers may go, and the share of browser peers. Pure Kotlin. */
class WebTorrentPolicyTest {
    private val on = BtSettings()
    private val public = listOf("udp://tracker.example.org:6969/announce")

    @Test fun aPublicTorrentByDefault() {
        assertTrue("on by default", BtSettings().webtorrent && BtSettings().addWebTorrentTrackers)
        assertTrue(webTorrentAllowed(on, privateTorrent = false, i2pFlag = false, trackerUrls = public))
        assertTrue("a torrent with no tracker at all", webTorrentAllowed(on, privateTorrent = false, i2pFlag = false))
    }

    /** Every combination of the other inputs: a private, I2P-marked or anonymous torrent never gets them. */
    @Test fun neverPrivateNeverI2pNeverAnonymous() {
        val settings = listOf(on, on.copy(i2pMixed = true), on.copy(proxyType = ProxyType.SOCKS5), on.copy(i2pBuiltIn = true))
        val urls = listOf(public, emptyList(), listOf("http://tracker.example.i2p/a"))
        val flags = listOf(false to false, false to true, true to false, true to true)
        val cases = settings.flatMap { s -> urls.flatMap { u -> flags.map { (priv, i2p) -> Case(s, u, priv, i2p) } } }
        cases.forEach { c -> check(c) }
    }

    private data class Case(val s: BtSettings, val urls: List<String>, val priv: Boolean, val i2p: Boolean)

    private fun check(c: Case) {
        val (s, u, priv, i2p) = c
        if (priv) assertFalse("privé $c", webTorrentAllowed(s, true, i2p, u))
        if (i2p) assertFalse("torrent I2P $c", webTorrentAllowed(s, priv, true, u))
        assertFalse("mode anonyme", webTorrentAllowed(s.copy(anonymousMode = true), priv, i2p, u))
        assertFalse("tout par I2P", webTorrentAllowed(s.copy(proxyType = ProxyType.I2P), priv, i2p, u))
        assertFalse("WebTorrent coupé", webTorrentAllowed(s.copy(webtorrent = false), priv, i2p, u))
        assertFalse("trackers WebTorrent coupés", webTorrentAllowed(s.copy(addWebTorrentTrackers = false), priv, i2p, u))
    }

    @Test fun aTorrentOfI2pTrackersOnlyWithMixedTorrents() {
        val i2p = listOf("http://tracker.example.i2p/announce", "udp://tracker.example.org:6969/announce")
        assertFalse(webTorrentAllowed(on.copy(i2pMixed = false), false, false, i2p))
        assertTrue(webTorrentAllowed(on.copy(i2pMixed = true), false, false, i2p))
    }

    /** libtorrent refuses WebRTC behind a proxy that carries the peers or the trackers (aux::webrtc_allowed). */
    @Test fun neverBehindAProxyOfPeersOrTrackers() {
        for (type in ProxyType.entries.filter { it != ProxyType.NONE }) {
            for ((peers, trackers) in listOf(true to true, true to false, false to true)) {
                val s = on.copy(proxyType = type, proxyPeers = peers, proxyTrackers = trackers)
                assertFalse("proxy $type pairs=$peers trackers=$trackers", webTorrentAllowed(s, false, false, public))
            }
        }
        val webOnly = on.copy(proxyType = ProxyType.SOCKS5, proxyPeers = false, proxyTrackers = false)
        assertTrue("a proxy for the web only (searches, lists)", webTorrentAllowed(webOnly, false, false, public))
        assertFalse("still never anonymous", webTorrentAllowed(webOnly.copy(anonymousMode = true), false, false, public))
        assertTrue("no proxy: its switches mean nothing", webTorrentAllowed(on.copy(proxyPeers = true, proxyTrackers = true), false, false, public))
    }

    /** max_webtorrent_offers: none at all in anonymous mode, so no WebRTC connection ever leaves. */
    @Test fun noWebRtcOfferInAnonymousMode() {
        assertEquals(10, webTorrentOffers(on))
        assertEquals(0, webTorrentOffers(on.copy(anonymousMode = true)))
        assertEquals(0, webTorrentOffers(on.copy(anonymousMode = true, webtorrentOffers = 50)))
        assertEquals(0, webTorrentOffers(on.copy(webtorrent = false)))
        assertEquals(1, webTorrentOffers(on.copy(webtorrentOffers = 0)))
        assertEquals(100, webTorrentOffers(on.copy(webtorrentOffers = 500)))
    }

    @Test fun i2pAddresses() {
        assertTrue(isI2pUrl("http://tracker.example.i2p/announce"))
        assertTrue(isI2pUrl("http://TRACKER.EXAMPLE.I2P:80/a"))
        assertFalse(isI2pUrl("udp://tracker.example.org:6969/announce"))
        assertFalse(isI2pUrl("not a url"))
        assertFalse(isI2pUrl("https://geti2p.net/"))
    }

    @Test fun webTorrentTrackerAddresses() {
        assertTrue(isWebTorrentTracker("wss://tracker.openwebtorrent.com"))
        assertTrue(isWebTorrentTracker("ws://tracker.example.org:8000/announce"))
        assertFalse(isWebTorrentTracker("udp://tracker.example.org:6969/announce"))
        assertFalse(isWebTorrentTracker("https://tracker.example.org/announce"))
    }

    @Test fun shareOfBrowserPeers() {
        val conns = listOf("WebTorrent", "TCP", "µTP", "WebTorrent" + " (percé)", PeerFlags.WEB_SEED, "I2P")
        val s = WebTorrentShare.of(conns)
        assertEquals("web seeds are not peers", WebTorrentShare(2, 5), s)
        assertEquals(40, s.percent)
        assertEquals(0, WebTorrentShare.of(emptyList()).percent)
        assertEquals(0, WebTorrentShare.of(listOf(PeerFlags.WEB_SEED)).percent)
        assertEquals("one browser peer is never shown as 0 %", 1, WebTorrentShare(1, 300).percent)
        assertEquals(100, WebTorrentShare(3, 3).percent)
        assertEquals(33, WebTorrentShare(1, 3).percent)
        assertEquals(67, WebTorrentShare(2, 3).percent)
    }

    @Test fun transportOfAWebRtcPeerCountsAsWebTorrent() {
        assertEquals(1, WebTorrentShare.of(listOf(PeerFlags.transport(PeerFlags.RTC))).webTorrent)
        assertEquals(1, WebTorrentShare.of(listOf(PeerFlags.transport(PeerFlags.RTC or PeerFlags.HOLEPUNCHED))).webTorrent)
        assertEquals(0, WebTorrentShare.of(listOf(PeerFlags.transport(PeerFlags.UTP))).webTorrent)
    }

    @Test fun globalTotalsCarryTheShare() {
        fun peer(conn: String) = GlobalPeer("t", "n", false, "1.2.3.4:1", "c", "", "", conn, "", 0f, 0, 0, 0, 0)
        val t = PeerView.totals(listOf(peer("WebTorrent"), peer("TCP"), peer("TCP"), peer("TCP"), peer(PeerFlags.WEB_SEED)))
        assertEquals(WebTorrentShare(1, 4), t.webTorrent)
        assertEquals(25, t.webTorrent.percent)
    }

    /** LH-14: a torrent sent through the Tribler tunnels never gets WebTorrent, whatever else says yes. */
    @Test fun neverForATorrentThroughTheTunnels() {
        val public = listOf("udp://tracker.example:6969/announce")
        assertTrue(webTorrentAllowed(on, false, false, public, anonymousTorrent = false))
        assertFalse(webTorrentAllowed(on, false, false, public, anonymousTorrent = true))
        assertFalse(webTorrentAllowed(on.copy(i2pMixed = true), false, false, emptyList(), anonymousTorrent = true))
    }

    /** BD-7: when the STUN fallback check may run; never where a STUN request would leave beside the user's choice. */
    @Test fun stunFallbackCheckOnlyOnADirectConnection() {
        assertTrue("by default", stunCheckAllowed(BtSettings()))
        val never = listOf(
            "WebTorrent coupé" to BtSettings(webtorrent = false),
            "trackers WebTorrent coupés" to BtSettings(addWebTorrentTrackers = false),
            "mode anonyme" to BtSettings(anonymousMode = true),
            "tout par I2P" to BtSettings(proxyType = ProxyType.I2P),
            "proxy" to BtSettings(proxyType = ProxyType.SOCKS5),
            "interface choisie" to BtSettings(networkInterface = "tun0"),
            "serveur STUN vide : pas de STUN du tout" to BtSettings(webtorrentStunServer = ""),
            "serveur illisible" to BtSettings(webtorrentStunServer = "2001:db8::1"),
            "aucun repli" to BtSettings(webtorrentStunFallbacks = emptyList()),
        )
        never.forEach { (why, s) -> assertFalse(why, stunCheckAllowed(s)) }
        assertEquals(stunInputs(BtSettings()), stunInputs(BtSettings(listenPort = 7000)))
        assertTrue(stunInputs(BtSettings()) != stunInputs(BtSettings(webtorrentStunServer = "stun.example:3478")))
        assertTrue(stunInputs(BtSettings()) != stunInputs(BtSettings(anonymousMode = true)))
    }
}
