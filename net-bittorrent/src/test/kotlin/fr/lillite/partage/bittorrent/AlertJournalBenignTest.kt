package fr.lillite.partage.bittorrent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-10 : l'échec de lecture des routes (interdite par Android) n'est plus un avertissement réseau. */
class AlertJournalBenignTest {
    @Test fun routeListingRefusalIsRecognized() {
        assertTrue(isRouteListingRefused("listening on 0.0.0.0:0 (device: ) failed: [enum_route] [TCP] Operation not supported on transport endpoint"))
        assertFalse(isRouteListingRefused("listening on 0.0.0.0:6881 (device: ) failed: [bind] [TCP] Address already in use"))
        assertFalse(isRouteListingRefused(""))
    }

    /** DG-56 : sans IPv6, l'annonce IPv6 impossible est un détail ; une vraie panne reste un avertissement. */
    @Test fun anAnnounceWithoutARouteIsRecognized() {
        assertTrue(isNoRouteToTracker("0011 (udp://tracker.example.org:80/announce)[[::]:50000-v1] skipping tracker announce (unreachable) \"\" (1)"))
        assertTrue(isNoRouteToTracker("0011 (https://tracker.example.org/announce)[[::]:50000-v1] Network is unreachable \"\" (2)"))
        assertFalse(isNoRouteToTracker("0011 (https://tracker.example.org/announce)[0.0.0.0:50000-v1] Network is unreachable \"\" (2)"))
        assertFalse(isNoRouteToTracker("0011 (udp://tracker.example.org:80/announce)[[::]:50000-v1] timed out \"\" (1)"))
    }

    /** DG-58 : l'erreur d'un torrent retiré pendant la lecture de son alerte est reconnue. */
    @Test fun aTorrentGoneMeanwhileIsRecognized() {
        assertTrue(isGoneTorrent(RuntimeException("invalid torrent handle used [libtorrent:20]")))
        assertFalse(isGoneTorrent(RuntimeException("no space left")))
        assertFalse(isGoneTorrent(RuntimeException()))
    }

    /** DG-67 : un tracker UDP d'I2P, que l'appli annonce elle-même, n'est jamais compté en panne par l'échec de libtorrent. */
    @Test fun anI2pUdpTrackerIsAnnouncedByTheApp() {
        assertTrue(isAppAnnouncedI2pTracker("udp://w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p:6969/a"))
        assertTrue(isAppAnnouncedI2pTracker("UDP://opentracker.dg2.i2p/announce"))
        assertFalse(isAppAnnouncedI2pTracker("http://w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p/a"))
        assertFalse(isAppAnnouncedI2pTracker("udp://tracker.example.org:6969/announce"))
        assertFalse(isAppAnnouncedI2pTracker(""))
    }
}
