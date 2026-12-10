package fr.lillite.partage.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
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
}
