package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.kad.FirewallCheck
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.Kad2FindBuddyRes
import org.dkf.jed2k.protocol.kad.KadId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files

/** TM-2 (a Kad relay found quickly and kept), AE-1 (asked straight over UDP), TM-8 (a high ID regained alone). */
class RelaisKadTest {
    private val root: File = Files.createTempDirectory("relais").toFile()
    private val closing = mutableListOf<() -> Unit>()

    @After fun tearDown() {
        closing.forEach { runCatching { it() } }
        root.deleteTree()
    }

    private fun engine(host: String): Ed2kEngine {
        val ip = InetAddress.getByName(host)
        val dir = File(root, host)
        val e = Ed2kEngine(
            dataDir = File(dir, "data"), downloadDir = File(dir, "recus").apply { mkdirs() },
            serverList = ServerList(File(dir, "data/server.met"), { emptyList() }), bundledNodes = { null },
            options = Ed2kOptions(
                tcpPort = ServerSocket(0, 1, ip).use { it.localPort }, kadPort = DatagramSocket(0, ip).use { it.localPort },
                kad = true, portMapping = false, kadLan = true,
            ),
            linksConfig = { LinksConfig(ipv6 = false, natTraversal = true, stunServers = emptyList()) },
            bindAddress = { ip }, kadConfig = { KadConfig(nodesUrls = emptyList()) },
        )
        closing += { e.close() }
        e.start()
        waitFor("Kad démarré") { e.kadTracker != null }
        return e
    }

    private fun waitFor(what: String, timeoutMs: Long = 30_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (ok()) return
            Thread.sleep(100)
        }
        throw AssertionError("$what : délai dépassé")
    }

    /** Two nodes offer and never answer: the third is reached all the same, before their minute is over. */
    @Test fun silentRelaysDoNotBlockTheGoodOne() {
        val a = engine("127.0.0.2")
        val b = engine("127.0.0.3")
        a.kadTracker!!.forceFirewalled(true)
        b.kadTracker!!.forceFirewalled(false)
        for (host in listOf("127.0.0.4", "127.0.0.5")) {
            // accepts and says nothing
            val dead = ServerSocket(0, 5, InetAddress.getByName(host)).also { s -> closing += { s.close() } }
            val offer = Kad2FindBuddyRes().apply {
                buddyId = KadId(Hash.random(false))
                userId = KadId(Hash.random(false))
                setTcpPort(dead.localPort)
                options = 0
            }
            a.buddy.onFindBuddyResponse(offer, InetSocketAddress(host, 4672))
        }
        assertEquals(2, a.buddy.state().offers)
        val t0 = System.currentTimeMillis()
        a.kadTracker!!.askBuddy(InetSocketAddress("127.0.0.3", b.kadDetails()!!.udpPort))
        waitFor("relais trouvé", 90_000) { a.buddy.state().ourBuddy != null }
        val took = System.currentTimeMillis() - t0
        println("Mesure TM-2 : relais trouvé en $took ms derrière deux muets (avant : une minute par muet)")
        assertTrue("two silent ones used to take two minutes: $took ms", took < 90_000)
        waitFor("B nous sert") { b.buddy.state().servedClient != null }
        waitFor("temps avec relais compté") { a.buddy.state().withMs > 0 }
        assertNotNull(a.buddy.state().lastHuntMs)
    }

    @Test fun searchesComeCloserAtFirstThenAtEmulesPace() {
        val every = Ed2kBuddy.SEARCH_EVERY
        assertEquals(listOf(0L, 90_000L, 90_000L, 180_000L, every, every), (0..5).map { Ed2kBuddy.searchWait(it, every) })
        assertEquals("tests shorten it", 1_000L, Ed2kBuddy.searchWait(1, 1_000L))
        assertTrue("first hunt", Ed2kBuddy.startsAfresh(0, 1_000 * every))
        assertFalse("a relay that drops us at once: no burst of searches", Ed2kBuddy.startsAfresh(1_000 * every, 1_000 * every + 5_000))
    }

    @Test fun goodRelaysAreRememberedAndSilentOnesLeftAlone() {
        val f = File(root, "relais.txt")
        val m = RelayMemory(f)
        val hour = 3_600_000L
        val now = 1_000 * hour
        fun ip(n: Int) = InetAddress.getByName("198.51.100.$n")
        fun code(n: Int) = Endpoint.fromInet(InetSocketAddress(ip(n), 1)).ip
        for (n in 1..12) m.good(ip(n), 4000 + n, now + n)
        val again = RelayMemory(f)
        assertEquals("ten at most, latest first", (12 downTo 3).map { InetSocketAddress(ip(it), 4000 + it) }, again.toAsk(now + 20))
        again.aside(code(12), now + 20)
        assertTrue(again.isAside(code(12), now + 20 + hour / 2))
        assertEquals(ip(11), again.toAsk(now + 20).first().address)
        assertFalse(again.isAside(code(12), now + 21 + hour))
        assertTrue("forgotten after a week", again.toAsk(now + 8 * 24 * hour).isEmpty())
        again.good(ip(3), 5555, now + 2 * hour)
        assertEquals("one port per address", 5555, again.toAsk(now + 2 * hour).single { it.address == ip(3) }.port)
    }

    // ---- AE-1 ----

    @Test fun directRequestsAreReadAndLimited() {
        var now = 1_000_000L
        val d = DirectCallbacks({ !it.isSiteLocalAddress }, { now })
        val p = byteArrayOf(0x36, 0x12) + ByteArray(16) { 5 } + 0x83.toByte()
        fun from(n: Int) = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(8, 8, (n shr 8).toByte(), n.toByte())), 4672)
        val r = d.read(p, from(1))!!
        assertEquals(0x1236, r.tcpPort)
        assertEquals(0x83, r.options)
        assertEquals(5, r.userHash[0].toInt())
        assertNull("same address within a minute", d.read(p, from(1)))
        assertNull("too short", d.read(p.copyOf(18), from(2)))
        assertNull("home network", d.read(p, InetSocketAddress("192.168.1.9", 4672)))
        assertNull("no port", d.read(ByteArray(19), from(3)))
        assertEquals(DirectCallbacks.PER_MINUTE - 1, (10..200).count { d.read(p, from(it)) != null })
        now += 60_000
        assertNotNull(d.read(p, from(1)))
    }

    @Test fun udpIsAnnouncedOpenOnlyWhenSeveralStrangersWroteLateEnough() {
        val f = FirewallCheck()
        for (ip in 1..10) f.request(ip)
        assertTrue(f.isUdpOpen)
        assertFalse("just started: nodes known before may still pass the box", f.isUdpProven)
        f.portSeen(1, 5000)
        f.portSeen(2, 5000)
        assertEquals("two are not enough", 0, f.externalUdpPort())
        f.portSeen(3, 5000)
        assertEquals(5000, f.externalUdpPort())
        for (n in 4..9) f.portSeen(n, 6000 + n)
        assertEquals("another port for each: symmetric", 0, f.externalUdpPort())
        val clock = org.dkf.jed2k.Time.currentCachedTime
        val real = clock.get()
        try {
            clock.set(real + FirewallCheck.SETTLE_MS)
            f.wrote(20)
            for (ip in 20..23) f.request(ip)
            assertFalse("we wrote to one of the four", f.isUdpProven)
            f.request(24)
            assertTrue(f.isUdpProven)
            clock.set(real + FirewallCheck.SETTLE_MS + FirewallCheck.PROOF_MS + 1)
            assertFalse("two hours old", f.isUdpProven)
        } finally {
            clock.set(real)
        }
        f.networkChanged()
        assertEquals(0, f.externalUdpPort())
    }

    // ---- TM-8 ----

    @Test fun highIdIsAskedAgainOnlyWhenKadReachesThePort() {
        val r = HighIdRetry()
        var now = 1_000_000L
        val checks = ArrayList<Long>()
        val logins = ArrayList<Long>()
        fun run(minutes: Int, open: Boolean?, server: String = "s") {
            repeat(minutes * 60) {
                now += 1_000
                when (r.step(now, server, false, open, true)) {
                    HighIdRetry.Step.CHECK_PORT -> checks += now
                    HighIdRetry.Step.RECONNECT -> logins += now
                    HighIdRetry.Step.NONE -> Unit
                }
            }
        }
        val t0 = now
        run(60, false)
        assertTrue("closed: never a login", logins.isEmpty())
        assertEquals("the port is checked at 2, 12 and 42 min", 3, checks.size)
        run(400, true)
        assertEquals("no more than four in vain", HighIdRetry.MAX_TRIES, logins.size)
        assertTrue(logins.zipWithNext().all { (a, b) -> b - a >= 60 * 60_000L })
        run(3, true, "another")
        assertEquals("another server starts afresh, after 2 min", HighIdRetry.MAX_TRIES + 1, logins.size)
        assertTrue(t0 < now)
        assertEquals(HighIdRetry.Step.NONE, r.step(now, "another", true, true, true))
    }

    @Test fun reachTimesAddUp() {
        val t = ReachTimes()
        t.sample(1_000, false, true, false)
        t.sample(2_000, false, true, true)
        t.sample(3_000, false, false, false)
        t.sample(4_000, true, false, false)
        t.sample(4_000_000, true, true, true) // the phone slept
        assertEquals(ReachStats(3_000, 1_000, 2_000, 1_000, 1_000, 1_000), t.stats)
        assertEquals(100, t.stats.directShare)
    }
}
