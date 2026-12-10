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
}
