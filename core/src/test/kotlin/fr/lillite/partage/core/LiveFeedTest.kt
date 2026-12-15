package fr.lillite.partage.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFeedTest {
    private fun hit(n: Int, title: String = "fichier $n") =
        SearchHit(title, 1000, "magnet:?xt=urn:btih:%040x".format(n), NetworkId.BITTORRENT, "t", ContentId.BtInfoHash("%040x".format(n)))

    @Test fun newestFirstOnceEachAndBounded() {
        val feed = LiveFeed(max = 3)
        feed.offer(FeedOrigin.DHT, hit(1))
        feed.offer(FeedOrigin.KAD, hit(1)) // same file: shown once
        feed.offer(FeedOrigin.DHT, hit(2))
        assertEquals(2, feed.flush())
        assertEquals(listOf("fichier 2", "fichier 1"), feed.items.value.map { it.hit.title })
        feed.addAll(FeedOrigin.SITES, listOf(hit(3), hit(4)))
        assertEquals(3, feed.items.value.size)
        assertTrue(feed.items.value.none { it.hit.title == "fichier 1" })
        // a dropped file can come back later as new
        assertEquals(1, feed.addAll(FeedOrigin.SITES, listOf(hit(1))))
    }

    @Test fun pollsOnlyWhileOnScreen() = runBlocking {
        var calls = 0
        val src = object : RecentSource {
            override val name = "S"
            override val feedOrigin = FeedOrigin.SITES
            override val recentEveryMillis = 50L
            override suspend fun recent(): List<SearchHit> { calls++; return listOf(hit(calls)) }
        }
        val feed = LiveFeed()
        val active = MutableStateFlow(0)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { feed.poll(listOf(src), active) }
        delay(200)
        assertEquals("rien tant que le flux n'est pas affiché", 0, calls)
        active.value = 1
        withTimeout(5_000) { while (feed.items.value.size < 3) delay(10) }
        active.value = 0
        delay(150)
        val n = calls
        delay(300)
        assertEquals(n, calls)
        job.cancel()
    }

    @Test fun rs79NameOnlyIsCompletedInPlace() {
        val feed = LiveFeed()
        feed.addAll(FeedOrigin.DHT, listOf(hit(1, "film$NAME_ONLY_MARK"), hit(2)))
        assertEquals(listOf("fichier 2", "film$NAME_ONLY_MARK"), feed.items.value.map { it.hit.title })
        // the file list came: same place, complete title, not counted as a new file
        assertEquals(0, feed.addAll(FeedOrigin.DHT, listOf(hit(1, "film"))))
        assertEquals(listOf("fichier 2", "film"), feed.items.value.map { it.hit.title })
        // a complete item is never turned back into « name only », nor replaced by another complete one
        feed.addAll(FeedOrigin.DHT, listOf(hit(1, "film$NAME_ONLY_MARK"), hit(2, "autre")))
        assertEquals(listOf("fichier 2", "film"), feed.items.value.map { it.hit.title })
    }

    @Test fun rs79APrivateOneIsTakenOut() {
        val feed = LiveFeed()
        feed.addAll(FeedOrigin.DHT, listOf(hit(1, "fuite$NAME_ONLY_MARK"), hit(2)))
        assertTrue(feed.remove(hit(1).id!!.key))
        assertEquals(listOf("fichier 2"), feed.items.value.map { it.hit.title })
        assertFalse(feed.remove(hit(1).id!!.key))
        // gone from the keys too: it could come back later, complete, as a new file
        assertEquals(1, feed.addAll(FeedOrigin.DHT, listOf(hit(1))))
    }

    @Test fun rs82KeepsTwentyThousand() {
        val feed = LiveFeed()
        feed.addAll(FeedOrigin.DHT, (1..20_500).map { hit(it) })
        assertEquals(20_000, feed.items.value.size)
        assertEquals("fichier 20500", feed.items.value.first().hit.title)
        // repeats of complete files cost no scan and change nothing
        val before = feed.items.value
        assertEquals(0, feed.addAll(FeedOrigin.DHT, (20_001..20_500).map { hit(it) }))
        assertTrue(before === feed.items.value)
    }
}
