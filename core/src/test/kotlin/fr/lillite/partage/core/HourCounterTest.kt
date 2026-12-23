package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** RS-81: the hourly counts of the live feed. */
class HourCounterTest {
    private val minute = 60_000L
    private val start = 1_000_000L * minute

    @Test fun countsWhatHappenedWithinTheHourOnly() {
        val c = HourCounter()
        c.add(3, start)
        c.add(2, start + 30 * minute)
        assertEquals(5L, c.count(start + 30 * minute))
        assertEquals(2L, c.count(start + 60 * minute))
        assertEquals(0L, c.count(start + 91 * minute))
    }

    @Test fun aSlotReusedAnHourLaterStartsFromZero() {
        val c = HourCounter()
        c.add(7, start)
        c.add(1, start + 60 * minute)
        assertEquals(1L, c.count(start + 60 * minute))
    }

    @Test fun liveFeedCountsEachOriginWithinTheHour() {
        val feed = LiveFeed()
        val hits = (1..4).map { n ->
            SearchHit("fichier $n", 1000, "ed2k://|file|f$n|1000|%032x|/".format(n), NetworkId.ED2K, "eD2k", ContentId.Ed2kHash("%032x".format(n)))
        }
        feed.addAll(FeedOrigin.ED2K, hits, start)
        // the same files again are not new
        feed.addAll(FeedOrigin.ED2K, hits, start + minute)
        assertEquals(4L, feed.receivedLastHour(FeedOrigin.ED2K, start + minute))
        assertEquals(0L, feed.receivedLastHour(FeedOrigin.KAD, start + minute))
        assertEquals(0L, feed.receivedLastHour(FeedOrigin.ED2K, start + 61 * minute))
    }
}
