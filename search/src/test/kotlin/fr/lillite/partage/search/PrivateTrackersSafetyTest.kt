package fr.lillite.partage.search

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Private trackers: nothing is downloaded by itself from them (RSS rules stay off unless the user
 * turns them on, feed by feed), their feeds are read with care and their keys never written in clear.
 */
class PrivateTrackersSafetyTest {
    private fun item(t: String) = RssItem(t, t, null, "https://tracker.example/download/${t.hashCode()}", null, 0, 0, 0, null, null)
    private val everything = RssRule("tout", mustContain = "")
    private val passkeyUrl = "https://tracker.example/rss.php?feed=dl&passkey=0123456789abcdef0123456789abcdef"

    private fun store(): Pair<RssAutomation, File> {
        val dir = Files.createTempDirectory("rss").toFile()
        val a = RssAutomation(File(dir, "rss.json"))
        // A reversible stand-in for the Keystore.
        a.initSecrets({ b -> b.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() }, { b -> b.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() })
        return a to dir
    }

    @Test fun privateFeedNeverDownloadsByDefault() {
        val (a, _) = store()
        a.setRules(listOf(everything))
        val priv = a.addFeed(passkeyUrl, "Mon tracker")
        val pub = a.addFeed("https://public.example/rss", "Public")
        assertTrue(a.isPrivate(priv))
        assertFalse(a.isPrivate(pub))
        // First reading: remembered only; second: the rules apply, but not to the private feed.
        a.process(priv, listOf(item("A"))); a.process(pub, listOf(item("A")))
        assertTrue(a.process(priv, listOf(item("B"), item("A"))).isEmpty())
        assertEquals(1, a.process(pub, listOf(item("B"), item("A"))).size)
        // The user's own choice, feed by feed.
        a.setFeeds(a.feeds.map { if (it.url == priv.url) it.copy(autoDownload = true) else it })
        assertEquals(1, a.process(a.feeds.first { it.url == priv.url }, listOf(item("C"), item("B"), item("A"))).size)
    }

    @Test fun siteFeedOfAnAccountIsReadOnly() {
        val (a, _) = store()
        a.setRules(listOf(everything))
        val f = a.addFeed(RssAutomation.SITE + "monsite", "Nouveautés", account = true)
        a.process(f, listOf(item("A")))
        assertTrue(a.process(f, listOf(item("B"), item("A"))).isEmpty())
    }

    @Test fun passkeyIsSealedAndNeverInClear() {
        val (a, dir) = store()
        val f = a.addFeed(passkeyUrl, "")
        assertTrue(f.url.startsWith(RssAutomation.SEALED))
        assertEquals("tracker.example", f.name)
        assertEquals(passkeyUrl, a.realUrl(f))
        dir.listFiles()!!.forEach { file -> assertFalse(file.name, String(file.readBytes(), Charsets.ISO_8859_1).contains("0123456789abcdef")) }
        // Read again from disk: the address comes back from the sealed file.
        val b = RssAutomation(File(dir, "rss.json"))
        b.initSecrets({ x -> x.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() }, { x -> x.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() })
        assertEquals(passkeyUrl, b.realUrl(b.feeds.single()))
        // Removing the feed removes its address.
        b.setFeeds(emptyList())
        assertFalse(String(File(dir, "rss-cles.bin").readBytes().map { (it.toInt() xor 0x5a).toByte() }.toByteArray()).contains("passkey"))
    }

    @Test fun keysAreRecognised() {
        assertTrue(RssAutomation.looksPrivate(passkeyUrl))
        assertTrue(RssAutomation.looksPrivate("https://unit3d.example/rss/12.0123456789abcdef0123456789abcdef"))
        assertTrue(RssAutomation.looksPrivate("https://gazelle.example/feeds.php?feed=torrents_all&user=1&auth=abcdef123456&passkey=abcdef123456&authkey=abcdef123456"))
        assertFalse(RssAutomation.looksPrivate("https://nyaa.si/?page=rss&q=one+piece"))
        assertFalse(RssAutomation.looksPrivate("https://showrss.info/show/123.rss"))
    }

    @Test fun privateFeedsAreReadWithCare() = runBlocking {
        val (a, _) = store()
        val f = a.addFeed(RssAutomation.SITE + "monsite", "Nouveautés", refreshMinutes = 1, account = true)
        assertEquals(RssAutomation.PRIVATE_MIN_MINUTES, a.intervalMinutes(f))
        val reads = AtomicInteger()
        val recent: suspend (String) -> List<RssItem>? = { reads.incrementAndGet(); listOf(item("A")) }
        // App closed: a private feed is not read unless the user chose it.
        a.refresh(now = 1_000_000, foreground = false, siteRecent = recent)
        assertEquals(0, reads.get())
        a.refresh(now = 1_000_000, siteRecent = recent)
        assertEquals(1, reads.get())
        // « Actualiser » does not skip the care floor of a private feed.
        a.refresh(now = 1_000_000 + 60_000, force = true, siteRecent = recent)
        assertEquals(1, reads.get())
        a.refresh(now = 1_000_000 + RssAutomation.PRIVATE_MIN_MINUTES * 60_000L, siteRecent = recent)
        assertEquals(2, reads.get())
        // Chosen by the user: read in the background too.
        a.setFeeds(a.feeds.map { it.copy(background = true) })
        a.refresh(now = 1_000_000 + 2 * RssAutomation.PRIVATE_MIN_MINUTES * 60_000L, foreground = false, siteRecent = recent)
        assertEquals(3, reads.get())
    }

    @Test fun feedTtlIsHonoured() {
        assertEquals(60, RssParser.ttlMinutes("<rss><channel><title>x</title><ttl> 60 </ttl></channel></rss>"))
        assertEquals(null, RssParser.ttlMinutes("<rss><channel><title>x</title></channel></rss>"))
    }

    @Test fun slowDownPausesDoubleThenReset() {
        val site = "test-" + System.nanoTime()
        val now = 10_000_000L
        SitePolicy.failed(site, careful = true, e = java.io.IOException("HTTP 429"), now = now)
        assertEquals(30, SitePolicy.pausedMinutes(site, now))
        SitePolicy.failed(site, careful = true, e = java.io.IOException("HTTP 503"), now = now)
        assertEquals(60, SitePolicy.pausedMinutes(site, now))
        SitePolicy.failed(site, careful = true, e = java.io.IOException("HTTP 429"), now = now)
        assertEquals(120, SitePolicy.pausedMinutes(site, now))
        SitePolicy.succeeded(site)
        SitePolicy.failed(site, careful = true, e = java.io.IOException("HTTP 429"), now = now)
        assertEquals(30, SitePolicy.pausedMinutes(site, now))
        // Never more than a day.
        repeat(20) { SitePolicy.failed(site, careful = true, e = java.io.IOException("HTTP 429"), now = now) }
        assertEquals(24 * 60L, SitePolicy.pausedMinutes(site, now))
        // Public sites are not paused by this rule.
        val pub = "pub-" + System.nanoTime()
        SitePolicy.failed(pub, careful = false, e = java.io.IOException("HTTP 429"), now = now)
        assertEquals(0, SitePolicy.pausedMinutes(pub, now))
    }

    @Test fun oneRequestAtATimePerAccountSite() = runBlocking {
        val site = "excl-" + System.nanoTime()
        val inFlight = AtomicInteger()
        var most = 0
        (1..6).map {
            async(kotlinx.coroutines.Dispatchers.Default) {
                SitePolicy.exclusive(site, careful = true) {
                    val n = inFlight.incrementAndGet()
                    synchronized(this@PrivateTrackersSafetyTest) { most = maxOf(most, n) }
                    delay(20)
                    inFlight.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(1, most)
    }

    @Test fun keysMaskedInTheLog() {
        val line = fr.lillite.partage.core.Journal.redact("GET https://unit3d.example/rss/12.0123456789abcdef0123456789abcdef → 200")
        assertFalse(line, line.contains("0123456789abcdef0123456789abcdef"))
        assertFalse(fr.lillite.partage.core.Journal.redact(passkeyUrl).contains("0123456789abcdef0123456789abcdef"))
        val path = Http.maskPath("/rss/12.0123456789abcdef0123456789abcdef")
        assertEquals("/rss/12.***", path)
        assertNotNull(path)
    }
}
