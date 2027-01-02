package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files

/** ED-97: whether a download can be finished, now or the last time it could. */
class SeenCompleteTest {
    private val root = Files.createTempDirectory("vu-complet").toFile()
    private val open = mutableListOf<AutoCloseable>()

    @After fun tearDown() {
        open.asReversed().forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private fun engine(): Ed2kEngine {
        val port = ServerSocket(0, 1, InetAddress.getByName(US)).use { it.localPort }
        return Ed2kEngine(
            dataDir = File(root, "data").apply { mkdirs() },
            downloadDir = File(root, "recus").apply { mkdirs() },
            serverList = ServerList(File(root, "data/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kadPort = DatagramSocket(InetSocketAddress(US, 0)).use { it.localPort }, kad = false, portMapping = false),
            bindAddress = { InetAddress.getByName(US) },
        ).also {
            open.add(AutoCloseable { it.close() })
            it.start()
        }
    }

    private fun waitFor(what: String, timeoutMs: Long = 30_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what : délai dépassé")
            Thread.sleep(100)
        }
    }

    @Test fun twoHalvesMakeAWholeAndTheDateOutlivesThem() {
        assumeTrue("adresses 10.77.0.x absentes : test ignoré", listOf(US, SOURCE).all { a -> runCatching { ServerSocket(0, 1, InetAddress.getByName(a)).close() }.isSuccess })
        val f = ContenuFactice(Ed2kHasher.PART_SIZE.toInt() * 3)

        // neither sends anything: only the parts they announce matter
        fun source(id: Int, has: Set<Int>) = FausseSource(SOURCE, f, id, Envoi(blocks = 0, has = has)).also { open.add(it) }
        val some = source(1, setOf(0, 1))
        val e = engine()
        val t = { e.downloads.value.single { it.id == f.hex } }
        val listed = { x: Ed2kEngine -> x.downloads.value.any { it.id == f.hex } }
        kotlinx.coroutines.runBlocking { e.add(fr.lillite.partage.core.Links.parse(f.link(listOf(some)))!!) }
        waitFor("première source vue") { listed(e) && t().availability.sum() == 2 }
        assertFalse("la partie 3 manque partout", t().wholeNow)
        assertEquals(0, t().lastSeenComplete)
        val before = System.currentTimeMillis()
        val rest = source(2, setOf(2))
        e.addSources(f.hex, listOf("$SOURCE:${rest.port}"))
        waitFor("vu complet", 90_000) { t().wholeNow }
        assertTrue(t().lastSeenComplete >= before)
        // a new start with nobody left: the date stays
        val date = t().lastSeenComplete
        open.asReversed().forEach { it.close() }
        open.clear()
        val again = engine()
        waitFor("téléchargement repris") { listed(again) }
        val d = again.downloads.value.single { it.id == f.hex }
        assertFalse(d.wholeNow)
        assertEquals(date, d.lastSeenComplete)
    }

    @Test fun eachFileIsLookedAtOnceAMinute() {
        var t = 10_000_000_000L
        val s = SeenComplete { t }
        var looks = 0
        var since = 0L
        val look = { from: Long ->
            looks++
            since = from
            true
        }
        assertTrue(s.now("a", look))
        assertEquals("une réponse de moins d'une heure compte", t - 3_600_000, since)
        t += 59_000
        assertTrue(s.now("a") { false })
        assertEquals(1, looks)
        t += 1_000
        assertFalse(s.now("a") { false })
        s.keep(emptySet())
        assertTrue("fichier retiré puis remis : regardé de nouveau", s.now("a", look))
    }

    @Test fun theDateIsWrittenOnceAnHour() {
        var t = 10_000_000_000L
        val s = SeenComplete { t }
        assertTrue(s.toSave("a"))
        t += 3_599_999
        assertFalse(s.toSave("a"))
        assertTrue("chaque fichier à part", s.toSave("b"))
        t += 1
        assertTrue(s.toSave("a"))
        t -= 5_000
        assertTrue("horloge reculée", s.toSave("a"))
    }

    private companion object {
        val SOURCE: String = System.getProperty("vf.a", "10.77.0.1")
        val US: String = System.getProperty("vf.c", "10.77.0.4")
    }
}
