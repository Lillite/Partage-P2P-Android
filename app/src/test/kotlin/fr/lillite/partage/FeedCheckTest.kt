package fr.lillite.partage

import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.FeedSourceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FX-28, FX-30: which sites are to be opened for the feeds that wait for a check. */
class FeedCheckTest {
    private fun source(id: String, verify: String?, enabled: Boolean = true) =
        FeedSourceInfo(id, "Flux $id", FeedNetwork.TORRENT, enabled = enabled, error = "x", verifyUrl = verify)

    @Test fun onePagePerSiteForAllItsFeeds() {
        val got = FeedCheck.of(
            listOf(
                source("a", "https://www.un.example/latest"),
                source("b", "https://deux.example/"),
                source("c", "https://un.example/rss"),
                source("d", null),
            ),
        )
        assertEquals(listOf("un.example", "deux.example"), got.map { it.host })
        assertEquals("https://www.un.example/latest", got.first().url)
        assertEquals(setOf("a", "c"), got.first().feeds)
        assertEquals("Flux a, Flux c", got.first().name)
    }

    @Test fun aPausedFeedAnI2pSiteAndABadAddressOpenNothing() {
        assertTrue(FeedCheck.of(listOf(source("a", "https://un.example/", enabled = false), source("b", "http://site.i2p/"), source("c", "pas une adresse"))).isEmpty())
    }
}
