package fr.lillite.partage.core.trackers

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CatalogTest {
    private val ok = ProbeResult(ProbeResult.Verdict.OK, 80, ipv4 = true)

    private fun build(
        lists: Map<String, List<String>>,
        black: Map<String, List<TrackerLists.Listed>> = emptyMap(),
        probes: Map<String, ProbeResult> = emptyMap(),
        previous: TrackerCatalog? = null,
        now: Long = 1_000,
    ) = CatalogBuilder.build(previous, lists, black, probes, emptyList(), now)

    private fun key(u: String) = TrackerUrl.parse(u)!!.key

    @Test fun mergesEveryListOnceWithAllItsSources() {
        val c = build(mapOf(
            "ngosang-all" to listOf("udp://a.example:1/announce", "udp://b.example:2"),
            "xiu2-all" to listOf("UDP://A.example:1/a", "http://c.example/announce"),
        ))
        assertEquals(3, c.entries.size)
        assertEquals(listOf("ngosang-all", "xiu2-all"), c.entries.first { it.url == "udp://a.example:1/announce" }.sources)
    }

    @Test fun verifiedListsAreUsableBeforeOurTestRawListsAreNot() {
        val c = build(mapOf("ngosang-all" to listOf("udp://a.example:1"), "adysec-all" to listOf("udp://raw.example:1")))
        assertTrue(c.entries.first { it.url.contains("a.example") }.usable)
        assertFalse(c.entries.first { it.url.contains("raw.example") }.usable)
        val tested = build(mapOf("adysec-all" to listOf("udp://raw.example:1")), probes = mapOf(key("udp://raw.example:1") to ok))
        assertTrue(tested.entries.single().usable)
    }

    @Test fun blacklistsWinAndKeepTheirReason() {
        val black = mapOf("ngosang-blacklist" to TrackerLists.parseBlacklist(
            "udp://fake.example:6969/announce # fake seeds\nudp://gone.example:1/announce # requested by sysadmin\nhttp://site.example/announce.php # registered torrents\n", "x",
        ))
        val c = build(mapOf("newtrackon-stable" to listOf("udp://fake.example:6969", "udp://gone.example:1", "http://site.example/announce.php")), black,
            probes = mapOf(key("udp://fake.example:6969") to ok, key("udp://gone.example:1") to ok))
        val by = c.entries.associateBy { TrackerUrl.parse(it.url)!!.host }
        assertEquals(TrackerState.HARMFUL, by["fake.example"]!!.state)
        assertEquals(TrackerState.OPT_OUT, by["gone.example"]!!.state)
        assertEquals(TrackerState.REGISTERED_ONLY, by["site.example"]!!.state)
        assertTrue(by["fake.example"]!!.reason!!.contains("fake seeds"))
        assertTrue(c.usable.isEmpty())
    }

    @Test fun ourTestCatchesTrackersThatInventPeers() {
        val c = build(mapOf("newtrackon-stable" to listOf("udp://liar.example:1")),
            probes = mapOf(key("udp://liar.example:1") to TrackerProbe.verdictForRandomTorrent(seeders = 12, leechers = 40, peers = 50, latencyMs = 30)))
        assertEquals(TrackerState.FAKE_PEERS, c.entries.single().state)
        assertFalse(c.entries.single().usable)
    }

    @Test fun aliasesAndSameServerCountOnce() {
        val black = mapOf("ngosang-blacklist" to TrackerLists.parseBlacklist(
            "udp://tracker.dler.com:6969/announce # duplicate of udp://tracker.dler.org:6969/announce\n", "x",
        ))
        val ip = listOf("203.0.113.9")
        val c = build(
            mapOf("ngosang-all" to listOf("udp://tracker.dler.org:6969", "udp://tracker.dler.com:6969", "udp://one.example:1", "udp://two.example:1")),
            black,
            probes = mapOf(
                key("udp://one.example:1") to ok.copy(ips = ip), key("udp://two.example:1") to ok.copy(ips = ip),
                key("udp://tracker.dler.org:6969") to ok, key("udp://tracker.dler.com:6969") to ok,
            ),
        )
        assertEquals(TrackerState.ALIAS, c.entries.first { it.url.contains("dler.com") }.state)
        assertEquals(1, c.usable.count { it.url.contains("one.example") || it.url.contains("two.example") })
    }

    @Test fun cloudflareAddressesAreNeverMerged() {
        val cf = listOf("104.21.3.4")
        val c = build(mapOf("ngosang-all" to listOf("https://a.example/announce", "https://b.example/announce")),
            probes = mapOf(key("https://a.example/announce") to ok.copy(ips = cf), key("https://b.example/announce") to ok.copy(ips = cf)))
        assertEquals(2, c.usable.size)
        assertTrue(CatalogBuilder.isCloudflare("104.21.3.4"))
        assertTrue(CatalogBuilder.isCloudflare("2606:4700::1"))
        assertFalse(CatalogBuilder.isCloudflare("93.158.213.92"))
    }

    @Test fun nothingIsEverForgottenAndHistoryRolls() {
        var c = build(mapOf("ngosang-all" to listOf("udp://a.example:1")), probes = mapOf(key("udp://a.example:1") to ok))
        repeat(40) { c = build(emptyMap(), probes = mapOf(key("udp://a.example:1") to ProbeResult(ProbeResult.Verdict.NO_ANSWER)), previous = c, now = 2_000L + it) }
        val e = c.entries.single()
        assertEquals(TrackerState.DEAD, e.state)
        assertEquals(30, e.history.length)
        assertFalse(e.usable)
        c = build(emptyMap(), probes = mapOf(key("udp://a.example:1") to ok), previous = c, now = 9_000)
        assertTrue(c.entries.single().usable)
        assertEquals(1_000, c.entries.single().firstSeen)
    }

    @Test fun jsonRoundTripAndText() {
        val c = build(mapOf("ngosang-all" to listOf("udp://a.example:1", "http://b.example/announce")))
        val back = TrackerCatalog.fromJson(c.toJson())
        assertEquals(c, back)
        assertEquals(2, c.toText().trim().lines().size)
    }

    @Test fun selectionFollowsTheNetwork() {
        val lists = mapOf("ngosang-all" to listOf(
            "udp://v4.example:1", "udp://[2a04:ac00:1:3dd8::1:2710]:2710", "wss://tracker.openwebtorrent.com",
            "http://opentracker.dg2.i2p/a", "http://[21b:32e5:aa21:22b9:5ac0:58ef:ef75:3f0e]:80/announce",
            "udp://both.example:6969", "http://both.example:6969/announce",
        ))
        val c = build(lists)
        val plain = TrackerSelection.select(c, NetworkContext(ipv4 = true, ipv6 = false, i2p = false, webTorrent = false, yggdrasil = false))
        assertEquals(setOf("udp://v4.example:1/announce", "udp://both.example:6969/announce"), plain.toSet())
        val everything = TrackerSelection.select(c, NetworkContext(ipv4 = true, ipv6 = true, i2p = true, webTorrent = true, yggdrasil = true))
        assertEquals(6, everything.size)
        assertFalse("même serveur en UDP : pas de doublon HTTP", everything.contains("http://both.example:6969/announce"))
    }

    @Test fun healthPausesAndBringsBack() {
        val h = TrackerHealth()
        val u = "udp://a.example:1/announce"
        repeat(TrackerHealth.FAILS_BEFORE_PAUSE) { h.failure(u, 0) }
        assertTrue(h.isPaused(u, 1))
        assertFalse(h.isPaused(u, 6 * 3_600_000L + 1))
        repeat(TrackerHealth.FAILS_BEFORE_PAUSE) { h.failure(u, 7 * 3_600_000L) }
        assertTrue(h.isPaused(u, 7 * 3_600_000L + 23 * 3_600_000L))
        h.success(u)
        assertFalse(h.isPaused(u, 7 * 3_600_000L + 1))
    }

    @Test fun restNeverLosesAUsefulTracker() {
        val r = TrackerRest()
        val t = "torrent"
        assertFalse(r.reply(t, "a", 0, 0, 0, mayRest = true, nowMs = 0))
        assertFalse(r.reply(t, "a", 0, 0, 0, mayRest = true, nowMs = 0))
        assertTrue(r.reply(t, "a", 0, 0, 0, mayRest = true, nowMs = 0))
        assertTrue(r.isResting(t, "a", 1))
        assertEquals(listOf("a"), r.dueBack(t, 24 * 3_600_000L + 1))
        // Knows the torrent once: never rests.
        r.reply(t, "b", 0, 1, 0, mayRest = true, nowMs = 0)
        repeat(10) { assertFalse(r.reply(t, "b", 0, 0, 0, mayRest = true, nowMs = 0)) }
        // A torrent we seed alone: never.
        repeat(10) { assertFalse(r.reply("mine", "c", 0, 0, 0, mayRest = false, nowMs = 0)) }
        // Lacking peers: all back now.
        repeat(3) { r.reply(t, "d", 0, 0, 0, mayRest = true, nowMs = 0) }
        assertEquals(listOf("d"), r.wakeAll(t))
        assertFalse(r.isResting(t, "d", 1))
    }

    @Test fun loaderOrderAndNeverShrinks() {
        val dir = Files.createTempDirectory("cat").toFile()
        val cacheFile = File(dir, "catalogue.json")
        val robot = build(mapOf("ngosang-all" to (1..100).map { "udp://t$it.example:1" }))
        val served = HashMap<String, ByteArray>()
        val l = CatalogLoader(cacheFile, fetch = { served[it] }, builtIn = { null })
        // Nothing reachable, no cache: empty but valid.
        assertTrue(l.load(0).entries.isEmpty())
        // The robot's mirror answers.
        served[TrackerSources.catalogue[1]] = robot.toJson().toByteArray()
        assertEquals(100, l.load(0, force = true).usable.size)
        assertTrue(cacheFile.isFile)
        // A list that collapses is ignored, the cache stays.
        served[TrackerSources.catalogue[1]] = build(mapOf("ngosang-all" to (1..20).map { "udp://t$it.example:1" })).toJson().toByteArray()
        assertEquals(100, l.load(0, force = true).usable.size)
        // Robot gone: the lists themselves, read directly (ngosang « all », first mirror down).
        served.clear()
        served[TrackerSources.byId("ngosang-all")!!.mirrors[1]] = (1..120).joinToString("\n") { "udp://u$it.example:1/announce" }.toByteArray()
        val fromLists = l.load(0, force = true)
        assertEquals("telephone", fromLists.origin)
        assertTrue(fromLists.usable.size >= 120)
        assertNotNull(fromLists.sources.firstOrNull { it.id == "ngosang-all" && it.ok })
        dir.deleteTree()
    }

    @Test fun sourcesAreAllHttpsAndUnique() {
        val ids = TrackerSources.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        TrackerSources.all.flatMap { it.mirrors }.forEach { assertTrue(it, it.startsWith("https://")) }
        assertTrue(TrackerSources.forPhones.none { it.id.startsWith("evilbit") })
        // 31 Dec. 2026: lighting9999's checked list is read by phones too, its big unchecked one only by the robot.
        assertNotNull(TrackerSources.forPhones.firstOrNull { it.id == "lighting9999-best" })
        assertTrue(TrackerSources.forPhones.none { it.id == "lighting9999-all" })
    }
}
