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
        // RS-165: public sites get their own, shorter pauses (60 s, doubled, at most one hour).
        val pub = "pub-" + System.nanoTime()
        SitePolicy.failed(pub, careful = false, e = java.io.IOException("HTTP 429"), now = now)
        assertEquals(1, SitePolicy.pausedMinutes(pub, now))
    }

    @Test fun rs165APublicSiteIsAskedPolitely() = runBlocking {
        val now = 10_000_000L
        val pub = "pub-" + System.nanoTime()
        SitePolicy.failed(pub, careful = false, e = java.io.IOException("HTTP 503"), now = now)
        SitePolicy.failed(pub, careful = false, e = java.io.IOException("HTTP 429"), now = now)
        assertEquals(2, SitePolicy.pausedMinutes(pub, now))
        repeat(20) { SitePolicy.failed(pub, careful = false, e = java.io.IOException("HTTP 429"), now = now) }
        assertEquals(60, SitePolicy.pausedMinutes(pub, now))
        // another failure is not a « slow down »
        val other = "pub-" + System.nanoTime()
        SitePolicy.failed(other, careful = false, e = java.io.IOException("HTTP 500"), now = now)
        assertEquals(0, SitePolicy.pausedMinutes(other, now))
        // a paused public site is not asked
        val paused = "pub-" + System.nanoTime()
        SitePolicy.failed(paused, careful = false, e = java.io.IOException("HTTP 429"))
        assertTrue(runCatching { SitePolicy.pace(paused, "Site", careful = false) }.isFailure)
        // one request at a time, and two seconds between two
        val site = "pace-" + System.nanoTime()
        val inFlight = AtomicInteger()
        var most = 0
        (1..4).map {
            async(kotlinx.coroutines.Dispatchers.Default) {
                SitePolicy.exclusive(site, careful = false) {
                    val n = inFlight.incrementAndGet()
                    synchronized(this@PrivateTrackersSafetyTest) { most = maxOf(most, n) }
                    delay(20)
                    inFlight.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(1, most)
        val start = System.nanoTime()
        SitePolicy.pace(site, "Site", careful = false)
        SitePolicy.pace(site, "Site", careful = false)
        assertTrue((System.nanoTime() - start) / 1_000_000 >= SitePolicy.PUBLIC_GAP_MS - 50)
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

    @Test fun failedPrivateFeedWaitsItsIntervalToo() = runBlocking {
        val (a, _) = store()
        a.addFeed(RssAutomation.SITE + "monsite", "Nouveautés", account = true)
        val reads = AtomicInteger()
        val failing: suspend (String) -> List<RssItem>? = { reads.incrementAndGet(); throw java.io.IOException("HTTP 500") }
        a.refresh(now = 5_000_000, siteRecent = failing)
        a.refresh(now = 5_000_000 + 60_000, siteRecent = failing)
        a.refresh(now = 5_000_000 + 29 * 60_000L, siteRecent = failing)
        assertEquals(1, reads.get())
        a.refresh(now = 5_000_000 + 30 * 60_000L, siteRecent = failing)
        assertEquals(2, reads.get())
    }

    @Test fun privateGuidsAreKeptHashed() {
        val (a, dir) = store()
        val f = a.addFeed(passkeyUrl, "Mon tracker")
        val guid = "https://tracker.example/download.php?id=1&passkey=0123456789abcdef0123456789abcdef"
        a.process(f, listOf(RssItem("A", guid, null, guid, null, 0, 0, 0, null, null)))
        assertFalse(File(dir, "rss.json").readText().contains("0123456789abcdef"))
        // Still recognised as seen.
        a.setRules(listOf(everything))
        a.setFeeds(a.feeds.map { it.copy(autoDownload = true) })
        assertTrue(a.process(a.feeds.single(), listOf(RssItem("A", guid, null, guid, null, 0, 0, 0, null, null))).isEmpty())
    }

    @Test fun clearPrivateFeedsOfBeforeAreSealed() {
        val dir = Files.createTempDirectory("rss").toFile()
        // As saved by the previous version: the address with its passkey in clear.
        val old = RssAutomation(File(dir, "rss.json"))
        old.setFeeds(listOf(RssFeed(passkeyUrl, "Ancien")))
        old.setRules(listOf(RssRule("r", feeds = setOf(passkeyUrl))))
        old.process(old.feeds.single(), listOf(item("A")))
        assertTrue(File(dir, "rss.json").readText().contains("0123456789abcdef"))
        val a = RssAutomation(File(dir, "rss.json"))
        a.initSecrets({ b -> b.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() }, { b -> b.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() })
        val f = a.feeds.single()
        assertTrue(f.url.startsWith(RssAutomation.SEALED))
        assertEquals(passkeyUrl, a.realUrl(f))
        assertEquals(setOf(f.url), a.rules.single().feeds)
        assertFalse(File(dir, "rss.json").readText().contains("0123456789abcdef"))
        // What was seen stays seen.
        a.setRules(listOf(everything)); a.setFeeds(a.feeds.map { it.copy(autoDownload = true) })
        assertTrue(a.process(a.feeds.single(), listOf(item("A"))).isEmpty())
    }

    @Test fun addressAddedBeforeTheKeystoreIsKept() {
        val dir = Files.createTempDirectory("rss").toFile()
        val a = RssAutomation(File(dir, "rss.json"))
        a.addFeed(passkeyUrl, "Tôt") // before initSecrets
        val x: (ByteArray) -> ByteArray = { b -> b.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() }
        a.initSecrets(x, x)
        val b = RssAutomation(File(dir, "rss.json"))
        b.initSecrets(x, x)
        assertEquals(passkeyUrl, b.realUrl(b.feeds.single()))
    }

    @Test fun pausesSurviveARestart() {
        val f = File(Files.createTempDirectory("pauses").toFile(), "pauses-sites.tsv")
        SitePolicy.persistTo(f)
        val site = "persist-" + System.nanoTime()
        SitePolicy.failed(site, careful = true, e = java.io.IOException("HTTP 429"))
        assertTrue(f.readText().contains(site))
        assertTrue(SitePolicy.pausedMinutes(site) in 29..30)
    }
}
