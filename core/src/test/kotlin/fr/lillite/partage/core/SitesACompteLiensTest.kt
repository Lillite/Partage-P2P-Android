package fr.lillite.partage.core

import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.mergeFeedItems
import fr.lillite.partage.core.feed.torrentLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A torrent that a site with an account has is taken from that site, in the search as in the Flux. */
class SitesACompteLiensTest {
    private val hash = "00000000000000000000000000000000c0ffee01"
    private val public = "magnet:?xt=urn:btih:$hash&tr=udp%3A%2F%2Fpublic.example%3A1%2Fannounce"
    private val own = "magnet:?xt=urn:btih:$hash&tr=https%3A%2F%2Fannonce.site.example%2Fannounce"
    private val file = "https://site.example/1.torrent"

    private fun hit(link: String, sources: Int, closed: Boolean) =
        SearchHit("T", 1, link, NetworkId.BITTORRENT, if (closed) "Compte" else "Public", ContentId.BtInfoHash(hash), sources = sources, closed = closed)

    private fun best(vararg hits: SearchHit) = MergedHit("k", "T", 1, hits.toList(), emptySet(), emptySet(), 0, 0, 0.0).best.link

    @Test fun aResultFoundOnBothIsTakenFromTheSiteWithAnAccount() {
        assertEquals(file, best(hit(public, 900, false), hit(file, 2, true)))
        assertEquals(own, best(hit(public, 900, false), hit(own, 2, true)))
        // a bare hash leads nowhere by itself: the public copy, as before
        assertEquals(public, best(hit(public, 900, false), hit("magnet:?xt=urn:btih:$hash", 2, true)))
        assertEquals(public, best(hit(public, 900, false), hit(file, 2, false)))
    }

    private fun item(magnet: String?, torrent: String?, private: Boolean) =
        FeedItem("k", FeedNetwork.TORRENT, "T", 1, 0, magnet = magnet, torrentUrl = torrent, infoHash = hash, noCount = private, closed = private)

    @Test fun theFluxTakesWhatThePrivatePlaceGave() {
        assertEquals(file, item(own, file, true).torrentLink())
        assertNull(item(null, null, true).torrentLink())
        // a magnet an earlier version made from the hash
        assertNull(item("magnet:?xt=urn:btih:$hash" + PrivateTrackers.MADE_WITH.joinToString("") { "&tr=" + java.net.URLEncoder.encode(it, "UTF-8") }, null, true).torrentLink())
        assertEquals(public, item(public, file, false).torrentLink())
        assertTrue(item(null, null, false).torrentLink()!!.startsWith("magnet:"))
    }

    @Test fun aPublicCopyNeverGivesItsLinkToAPrivateRelease() {
        for (m in listOf(mergeFeedItems(item(public, null, false), item(null, file, true)), mergeFeedItems(item(null, file, true), item(public, null, false)))) {
            assertNull(m.magnet)
            assertEquals(file, m.torrentLink())
        }
        assertEquals(own, mergeFeedItems(item(public, null, false), item(own, null, true)).torrentLink())
    }

    @Test fun onlyAMagnetWithTrackersOfItsOwnIsKeptClosed() {
        fun closed(n: Int, end: String): Boolean {
            val h = "%040x".format(0xBEEF00L + n)
            PrivateTrackers.keepClosed("magnet:?xt=urn:btih:$h$end")
            return PrivateTrackers.isClosed("magnet:?xt=urn:btih:$h$end")
        }
        assertTrue(closed(1, "&tr=https%3A%2F%2Fannonce.site.example%2Fannounce"))
        assertFalse(closed(2, ""))
        assertFalse(closed(3, "&tr=http%3A%2F%2Fabcd.i2p%2Fannounce"))
    }

    /** A public indexer's item: its hash is only never counted. */
    private fun indexer(magnet: String?, torrent: String?) = item(magnet, torrent, true).copy(closed = false)

    private fun bothWays(a: FeedItem, b: FeedItem) = listOf(mergeFeedItems(a, b), mergeFeedItems(b, a))

    @Test fun anItemThatIsOnlyNotCountedIsNotKeptClosed() {
        val m = "magnet:?xt=urn:btih:00000000000000000000000000000000c0ffee02&tr=udp%3A%2F%2Fpublic.example%3A1%2Fannounce"
        assertEquals(m, indexer(m, file).torrentLink())
        assertFalse(PrivateTrackers.isClosed(m))
        assertEquals(m, item(m, null, true).torrentLink())
        assertTrue(PrivateTrackers.isClosed(m))
    }

    @Test fun aPublicIndexersCopyKeepsThePublicMagnet() {
        for (m in bothWays(item(public, null, false), indexer(null, "http://192.0.2.1:9117/dl/1"))) {
            assertEquals(public, m.torrentLink())
            assertFalse(m.closed)
        }
    }

    @Test fun aMagnetThatWasGivenIsKeptRatherThanOneMadeHere() {
        val made = "magnet:?xt=urn:btih:$hash" + PrivateTrackers.MADE_WITH.joinToString("") { "&tr=" + java.net.URLEncoder.encode(it, "UTF-8") }
        for (m in bothWays(item(made, null, false), indexer(public, null))) assertEquals(public, m.torrentLink())
    }

    @Test fun thePrivatePlaceWinsOverAPublicIndexerInBothOrders() {
        val other = "http://192.0.2.1:9117/dl/1"
        for (m in bothWays(indexer(public, other), item(null, file, true))) assertEquals(file, m.torrentLink())
        for (m in bothWays(indexer(null, other), item(own, null, true))) {
            assertEquals(own, m.torrentLink())
            assertTrue(m.closed)
        }
    }

    /** The private place gave no link: the public copy's is used, and stays public. */
    @Test fun thePublicLinkOfAReleaseWithoutAPrivateOneStaysPublic() {
        val m = "magnet:?xt=urn:btih:00000000000000000000000000000000c0ffee03&tr=udp%3A%2F%2Fpublic.example%3A1%2Fannounce"
        for (merged in bothWays(item(m, null, false), item(null, null, true))) {
            assertEquals(m, merged.torrentLink())
            assertFalse(PrivateTrackers.isClosed(m))
            assertTrue(merged.noCount)
            // the site gives its link later: it takes over
            assertEquals(file, mergeFeedItems(merged, item(null, file, true)).torrentLink())
        }
    }
}
