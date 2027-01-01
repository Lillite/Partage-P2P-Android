package fr.lillite.partage.search

import fr.lillite.partage.core.Elapsed
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** FX-13 (adding a feed with its type and a preview) and FX-15 (health of each feed). */
class FeedHealthTest {
    private val rss = """<?xml version="1.0"?><rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel><title>Mon &amp; tracker</title><ttl>60</ttl>""" +
        (1..15).joinToString("") { "<item><title>Show S01E$it 1080p</title><guid>g$it</guid><link>magnet:?xt=urn:btih:${"%040x".format(it)}</link><torznab:attr name=\"seeders\" value=\"3\"/></item>" } +
        "</channel></rss>"

    @Test fun fx13KindsOfFeeds() {
        assertEquals(FeedProbe.Kind.TORZNAB, FeedProbe.kind(rss))
        assertEquals(FeedProbe.Kind.RSS, FeedProbe.kind("<rss version=\"2.0\"><channel><title>A</title></channel></rss>"))
        assertEquals(FeedProbe.Kind.ATOM, FeedProbe.kind("<feed xmlns=\"http://www.w3.org/2005/Atom\"><title>B</title></feed>"))
        assertEquals(FeedProbe.Kind.NEWZNAB, FeedProbe.kind("<rss xmlns:newznab=\"http://www.newznab.com/DTD/2010/feeds/attributes/\"><channel/></rss>"))
        assertEquals(FeedProbe.Kind.NOT_A_FEED, FeedProbe.kind("<html><body>Connexion</body></html>"))
        assertEquals("Mon & tracker", FeedProbe.title(rss))
        assertEquals("Titre", FeedProbe.title("<feed xmlns=\"http://www.w3.org/2005/Atom\"><title><![CDATA[Titre]]></title><entry><title>x</title></entry></feed>"))
    }

    @Test fun fx13PreviewShowsTenItemsAndAddsNothing() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body(rss).build())
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("apercu").toFile(), "rss.json"), OkHttpClient())
            val p = a.preview(server.url("/rss?passkey=0123456789abcdef0123456789abcdef").toString())
            assertEquals(FeedProbe.Kind.TORZNAB, p.kind)
            assertEquals(10, p.items.size)
            assertTrue("une adresse à clé est privée", p.private)
            assertEquals(60, p.ttlMinutes)
            assertTrue("l'aperçu n'ajoute aucun flux", a.feeds.isEmpty())
        }
    }

    @Test fun fx15HealthKeepsLastReadErrorsWithoutTheAddress() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body(rss).build())
            server.enqueue(MockResponse.Builder().code(500).body("panne").build())
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("sante").toFile(), "rss.json"), OkHttpClient())
            val f = a.addFeed(server.url("/public.xml").toString(), "Public", refreshMinutes = 5)
            a.refresh(force = true)
            val ok = a.health(f)
            assertTrue(ok.lastOk > 0)
            assertEquals(15, ok.items)
            assertNull(ok.error)
            a.refresh(force = true)
            val bad = a.health(f)
            assertNotNull(bad.error)
            assertEquals(1, bad.failures)
            assertEquals(ok.lastOk, bad.lastOk)
            assertFalse("jamais l'adresse dans l'erreur affichée", bad.error!!.contains(server.url("/public.xml").toString()))
            val info = RssFeedConnector(a).sources().single()
            assertEquals(bad.error, info.error)
            assertEquals(15, info.itemCount)
            assertTrue(info.nextRead > 0)
        }
    }

    /** DG-52 : un échec sans réseau n'est pas celui du flux ; le réseau revenu ou le flux rajouté effacent l'attente. */
    @Test fun failuresWithoutANetworkDoNotCount() = runBlocking {
        MockWebServer().use { server ->
            repeat(4) { server.enqueue(MockResponse.Builder().code(500).build()) }
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("hors-ligne").toFile(), "rss.json"), OkHttpClient())
            val url = server.url("/public.xml").toString()
            a.addFeed(url, "Public", refreshMinutes = 5)
            val t = System.currentTimeMillis()
            a.online = { false }
            a.refresh(now = t, force = true)
            a.online = { true }
            a.refresh(now = t + 1)
            assertEquals("l'échec hors réseau n'a rien repoussé", 2, server.requestCount)
            a.refresh(now = t + 2)
            assertEquals(2, server.requestCount)
            a.networkBack()
            a.refresh(now = t + 3)
            assertEquals("réseau revenu", 3, server.requestCount)
            a.setFeeds(emptyList())
            val again = a.addFeed(url, "Public", refreshMinutes = 5)
            assertNull(a.health(again).error)
            a.refresh(now = t + 4)
            assertEquals("flux rajouté", 4, server.requestCount)
        }
    }

    /** DG-52 : un flux public en panne n'est plus relu chaque minute ; « Actualiser » passe outre. */
    @Test fun aFailingFeedIsLeftAloneLongerEachTime() = runBlocking {
        MockWebServer().use { server ->
            repeat(4) { server.enqueue(MockResponse.Builder().code(500).build()) }
            server.enqueue(MockResponse.Builder().body(rss).build())
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("recul").toFile(), "rss.json"), OkHttpClient())
            val f = a.addFeed(server.url("/public.xml").toString(), "Public", refreshMinutes = 5)
            val min = 60_000L
            val t = System.currentTimeMillis()
            for (m in 0L..4L) a.refresh(now = t + m * min)
            assertEquals("un seul essai en 5 min", 1, server.requestCount)
            assertEquals(1L, a.waitMinutes(f, t + 4 * min))
            for (m in 5L..14L) a.refresh(now = t + m * min)
            assertEquals("puis 10 min", 2, server.requestCount)
            a.refresh(now = t + 15 * min)
            assertEquals(3, server.requestCount)
            a.refresh(now = t + 16 * min, force = true)
            assertEquals("« Actualiser » passe outre", 4, server.requestCount)
            a.refresh(now = t + 17 * min, force = true)
            assertEquals(0, a.health(f).failures)
            assertEquals("lu : son rythme normal", a.intervalMinutes(f).toLong(), a.waitMinutes(f, t + 17 * min))
        }
    }

    /**
     * PN-10 : l'heure du téléphone a reculé : un flux public est relu tout de suite, au lieu d'attendre
     * l'ancienne date ; un flux privé attend son délai entier, compté de maintenant, jamais moins.
     */
    @Test fun aClockSetBackDoesNotStopTheFeeds() = runBlocking {
        MockWebServer().use { server ->
            repeat(6) { server.enqueue(MockResponse.Builder().body(rss).build()) }
            server.start()
            val a = RssAutomation(File(Files.createTempDirectory("heure").toFile(), "rss.json"), OkHttpClient())
            val min = 60_000L
            val later = System.currentTimeMillis()
            val year = 365L * 24 * 60 * min
            val public = a.addFeed(server.url("/public.xml").toString(), "Public", refreshMinutes = 5)
            a.refresh(now = later)
            assertEquals(0, a.waitMinutes(public, later - year))
            a.refresh(now = later - year)
            assertEquals("relu tout de suite", 2, server.requestCount)
        }
    }

    /** PN-10 : l'heure qui change, dans un sens puis dans l'autre, ne fait jamais relire un flux privé avant son délai. */
    @Test fun aChangeOfDateNeverAsksAPrivateFeedSooner() = runBlocking {
        MockWebServer().use { server ->
            repeat(4) { server.enqueue(MockResponse.Builder().body(rss).build()) }
            server.start()
            val file = File(Files.createTempDirectory("heure").toFile(), "rss.json")
            val a = RssAutomation(file, OkHttpClient()).apply { initSecrets({ it }, { it }) }
            val min = 60_000L
            val now = System.currentTimeMillis()
            val year = 365L * 24 * 60 * min
            val f = a.addFeed(server.url("/prive.xml").toString(), "Privé", refreshMinutes = 60, account = true)
            val wait = a.intervalMinutes(f) * min
            a.refresh(now = now, elapsed = 0)
            assertEquals(1, server.requestCount)
            a.refresh(now = now - year, elapsed = min)
            a.refresh(now = now + year, elapsed = 2 * min)
            a.refresh(now = now + wait, elapsed = wait - min)
            assertEquals("la date ne compte pas", 1, server.requestCount)
            // the delay counts from the reading itself, a little after the pass began: up to half a minute later on a slow machine
            assertEquals(1L, a.waitMinutes(f, now + year, wait - min / 2))
            a.refresh(now = now - year, elapsed = wait + min)
            assertEquals(2, server.requestCount)

            // l'appli redémarre, l'heure recule, puis elle est corrigée
            a.refresh(now = now, elapsed = 2 * (wait + min))
            assertEquals(3, server.requestCount)
            val b = RssAutomation(file, OkHttpClient()).apply { initSecrets({ it }, { it }) }
            b.refresh(now = now - year, elapsed = 0)
            b.refresh(now = now + wait, elapsed = wait - min)
            assertEquals("un délai entier, compté de maintenant", 3, server.requestCount)
            b.refresh(now = now - year, elapsed = wait + min)
            assertEquals(4, server.requestCount)
        }
    }

    /** PN-10 : la pause demandée par un site dure ce qu'elle doit, quoi que fasse l'heure du téléphone. */
    @Test fun aSitePauseIgnoresAChangeOfDate() {
        val site = "essai-heure"
        val now = System.currentTimeMillis()
        val year = 365L * 24 * 3_600_000
        SitePolicy.failed(site, careful = true, IOException("HTTP 429"), now, elapsed = 0)
        for (date in listOf(now, now - year, now + year)) {
            assertEquals(30, SitePolicy.pausedMinutes(site, date, elapsed = 0))
            assertEquals(1, SitePolicy.pausedMinutes(site, date, elapsed = 29 * 60_000L))
            assertEquals(0, SitePolicy.pausedMinutes(site, date, elapsed = 30 * 60_000L))
        }
    }

    /** PN-10 : une pause écrite par une horloge fausse ne dure pas un an après un redémarrage. */
    @Test fun aSavedPauseNeverLastsMoreThanTheLongest() {
        val site = "essai-an-" + System.nanoTime()
        val f = File(Files.createTempDirectory("pauses").toFile(), "pauses.tsv")
        f.writeText(listOf(site, System.currentTimeMillis() + 365L * 24 * 3_600_000, 1).joinToString("\t", postfix = "\n"))
        SitePolicy.persistTo(f)
        assertEquals(24 * 60, SitePolicy.pausedMinutes(site))
        val saved = f.readLines().single { it.startsWith(site) }.split('\t')
        assertTrue("la fin corrigée est écrite : pas 24 h de plus à chaque démarrage", saved[1].toLong() <= System.currentTimeMillis() + SitePolicy.MAX_COOLDOWN_MS)
    }

    /** PN-10 : l'appli redémarre après un changement de date : la pause et le délai restent ceux du temps écoulé. */
    @Test fun aChangeOfDateThenARestartNeverAsksSooner() = runBlocking {
        val dir = Files.createTempDirectory("redemarrage").toFile()
        val site = "essai-redemarrage-" + System.nanoTime()
        val end = Elapsed.source() + 20 * 60_000L
        // l'heure dit que la pause est finie depuis longtemps, le temps écoulé dit qu'il reste 20 min
        File(dir, "p.tsv").writeText(listOf(site, 1_000, 1, end, Elapsed.boot).joinToString("\t", postfix = "\n"))
        SitePolicy.persistTo(File(dir, "p.tsv"))
        assertEquals(20, SitePolicy.pausedMinutes(site))
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body(rss).build()) }
            server.start()
            val min = 60_000L
            val now = System.currentTimeMillis()
            val a = RssAutomation(File(dir, "rss.json"), OkHttpClient()).apply { initSecrets({ it }, { it }) }
            val f = a.addFeed(server.url("/prive.xml").toString(), "Privé", refreshMinutes = 60, account = true)
            val wait = a.intervalMinutes(f) * min
            a.refresh(now = now, elapsed = min)
            val b = RssAutomation(File(dir, "rss.json"), OkHttpClient()).apply { initSecrets({ it }, { it }) }
            b.refresh(now = now + 24 * 60 * min, elapsed = 5 * min)
            assertEquals("5 min après, quelle que soit la date", 1, server.requestCount)
            b.refresh(now = now - 24 * 60 * min, elapsed = 2 * min + wait)
            assertEquals(2, server.requestCount)
        }
    }
}
