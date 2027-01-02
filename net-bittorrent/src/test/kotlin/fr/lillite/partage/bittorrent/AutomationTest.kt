package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.concurrent.thread

/** Lot 3b, pure pieces: one test per line of the cahier (LD-1 to LD-31). */
class AutomationTest {
    private fun t(
        id: String, state: TransferState = TransferState.DOWNLOADING, progress: Float = 0.5f, peers: Int = 1,
        seedsSwarm: Int = 5, peersSwarm: Int = 5, hosts: List<String> = emptyList(), category: String = "",
        completedAt: Long = 0, up: Long = 0, down: Long = 100, size: Long = 100, upRate: Long = 0, downRate: Long = 0,
    ) = BtTorrent(
        id, id, state, progress, size, (size * progress).toLong(), size, downRate, upRate, peers, 0, peersSwarm, seedsSwarm,
        up, down, null, 0, "/x", false, true, false, hosts, category, emptySet(), 0, completedAt, 0, 0, null,
    )

    private fun row(working: Boolean, fails: Int = 0, message: String = "", updating: Boolean = false) =
        TrackerRow("udp://a", 0, working, updating, message, fails, null)

    @Test fun ld1TrackerHealthAndFilters() {
        assertEquals(TrackerHealth.NONE, TrackerHealth.of(emptyList()))
        assertEquals(TrackerHealth.OK, TrackerHealth.of(listOf(row(true))))
        assertEquals(TrackerHealth.WARNING, TrackerHealth.of(listOf(row(true, message = "lent"))))
        assertEquals(TrackerHealth.ERROR, TrackerHealth.of(listOf(row(true), row(false, fails = 2))))
        assertEquals(TrackerHealth.NONE_WORKING, TrackerHealth.of(listOf(row(false, fails = 1), row(false, fails = 3))))
        val a = t("a", hosts = listOf("tracker.example.org"))
        val b = t("b", hosts = listOf("other.example.net"))
        val health = mapOf("a" to TrackerHealth.ERROR, "b" to TrackerHealth.OK)
        assertTrue(TrackerFilter(TrackerFilter.Kind.ERROR).matches(a, health["a"]))
        assertFalse(TrackerFilter(TrackerFilter.Kind.ERROR).matches(b, health["b"]))
        assertTrue(TrackerFilter(TrackerFilter.Kind.HOST, "TRACKER.example.org").matches(a, null))
        val counts = TrackerFilter.counts(listOf(a, b), health)
        assertEquals(2, counts[TrackerFilter()])
        assertEquals(1, counts[TrackerFilter(TrackerFilter.Kind.ERROR)])
        assertEquals(1, counts[TrackerFilter(TrackerFilter.Kind.HOST, "other.example.net")])
    }

    @Test fun ld2TrackerCountsBestKnown() {
        assertNull(TrackerCounts.of(listOf(TrackerCounts(-1, -1, -1))))
        assertEquals(TrackerCounts(12, 4, 300), TrackerCounts.of(listOf(TrackerCounts(10, 4, -1), TrackerCounts(12, -1, 300))))
    }

    @Test fun ld3ReplaceTrackerEverywhere() {
        val urls = listOf("https://old.example.org/abc/announce", "udp://keep.example.net:80")
        assertEquals(listOf("https://new.example.org/abc/announce", "udp://keep.example.net:80"), TrackerReplace.apply(urls, "old.example.org", "new.example.org"))
        assertEquals(listOf("https://x/y", "udp://keep.example.net:80"), TrackerReplace.apply(urls, "https://old.example.org/abc/announce", "https://x/y"))
        assertNull(TrackerReplace.apply(urls, "absent.example", "b"))
        // a private torrent only when the old address is its own (passkey change)
        assertFalse(TrackerReplace.mayTouch(true, listOf("https://p.example/k1/announce"), "other.example"))
        assertTrue(TrackerReplace.mayTouch(true, listOf("https://p.example/k1/announce"), "p.example"))
        assertTrue(TrackerReplace.mayTouch(false, emptyList(), "anything"))
    }

    @Test fun ld4UserTrackersAreASetting() {
        val s = BtAutomationSettings(userTrackers = listOf("udp://mine.example:6969/announce"))
        assertTrue(Trackers.valid(s.userTrackers.single()))
        assertTrue(BtSettings().automation.userTrackers.isEmpty())
    }

    @Test fun ld5PruneOnlyDeadTrackersTheAppAdded() {
        val dead = TrackerPrune.dead(listOf("udp://dead", "udp://alive", "udp://own"), listOf("udp://own")) { it != "udp://alive" }
        assertEquals(listOf("udp://dead"), dead)
        assertFalse("coupé par défaut (retire)", BtAutomationSettings().pruneDeadTrackers)
    }

    @Test fun ld6RulesPerTrackerFillOnlyWhatIsEmpty() {
        val r = TrackerRule("example.org", downloadLimit = 1000, ratio = 2f, category = "Séries", tags = setOf("t"), endAction = EndAction.PAUSE)
        assertTrue(r.matches(listOf("tracker.example.org")))
        assertFalse(r.matches(listOf("example.org.evil")))
        assertEquals("tracker.example.org", TrackerRule.hostOf("https://user@tracker.example.org:443/a"))
        val o = r.applyTo(AddOptions(category = "Mien", uploadLimit = 5))
        assertEquals("Mien", o.category)
        assertEquals(1000, o.downloadLimit)
        assertEquals(5, o.uploadLimit)
        assertEquals(2f, o.ratioTarget)
        assertEquals(EndAction.PAUSE, o.endAction)
        assertEquals(r, TrackerRule.first(listOf(TrackerRule("none.example"), r), listOf("a.example.org")))
    }

    @Test fun ld7Superseded() {
        assertTrue(Superseded.byTracker("Unregistered torrent"))
        assertTrue(Superseded.byTracker("Torrent has been trumped"))
        assertFalse(Superseded.byTracker("Timed out"))
        assertTrue(Superseded.byFeed("Show.S01E02.1080p.WEB", "Show.S01E02.1080p.WEB.REPACK"))
        assertTrue(Superseded.byFeed("Album v1 [FLAC]", "Album v2 [FLAC]"))
        assertFalse(Superseded.byFeed("Show.S01E02", "Show.S01E03"))
        assertFalse(Superseded.byFeed("Same", "same"))
    }

    @Test fun ld8PriorityWeights() {
        val s = RateShare.share(100_000, listOf(RateShare.Demand("h", 4, 1_000_000), RateShare.Demand("l", 1, 1_000_000)))
        assertTrue(s.getValue("h") > s.getValue("l") * 3)
        assertTrue(kotlin.math.abs(s.values.sum() - 100_000L) <= 10)
    }

    @Test fun ld9Ld10GroupsShareALimit() {
        val g = RateGroup("Films", category = "Films", downloadLimit = 50_000)
        assertTrue(g.contains("x", "Films/HD", emptySet()))
        assertFalse(g.contains("x", "Filmsx", emptySet()))
        assertTrue(RateGroup("main", members = setOf("x")).contains("x", "", emptySet()))
        assertTrue(RateGroup("tag", tag = "4k").contains("y", "", setOf("4k")))
        // a torrent that uses little gives the rest to the others
        val s = RateShare.share(50_000, listOf(RateShare.Demand("a", 2, 5_000), RateShare.Demand("b", 2, 200_000)))
        assertTrue(s.getValue("b") > s.getValue("a"))
        assertTrue(s.values.sum() <= 50_000 + RateShare.FLOOR)
        assertEquals(0L, RateShare.share(0, listOf(RateShare.Demand("a", 2, 1))).getValue("a"))
        assertEquals(3L, RateShare.combine(0, 5, 3))
        assertEquals(0L, RateShare.combine(0, 0))
    }

    @Test fun ld11UtpLimitsAreSettings() {
        val a = BtAutomationSettings(utpDownloadLimit = 1, utpUploadLimit = 2)
        assertEquals(1, a.utpDownloadLimit)
        assertEquals(0, BtAutomationSettings().utpUploadLimit)
    }

    @Test fun ld12LatencyLimitBounds() {
        val b = AutoUploadBounds(floorKiB = 16, ceilingKiB = 100)
        assertEquals(100 * 1024, b.bound(500 * 1024))
        assertEquals(100 * 1024, b.bound(0))
        assertEquals(20 * 1024, b.bound(20 * 1024))
        assertEquals(0, AutoUploadBounds().bound(0))
    }

    @Test fun ld13SpeedAdvice() {
        val a = SpeedAdvice.of(10_000_000, 1_000_000)
        assertEquals(0, a.downloadLimit)
        assertEquals(800_000, a.uploadLimit)
        assertEquals(1000L, SpeedAdvice.rate(2000, 2000))
        assertEquals(0L, SpeedAdvice.rate(5, 0))
    }

    private val wifi = NetworkLimits.Now(wifi = true, mobile = false, roaming = false, charging = true, inCall = false)
    private val mobile = NetworkLimits.Now(wifi = false, mobile = true, roaming = false, charging = false, inCall = false)

    @Test fun ld14MobileLimits() {
        val n = NetworkLimits(mobileDownload = 100, mobileUpload = 10)
        assertEquals(NetworkLimits.Decision(0, 0, false, false, ""), n.decide(wifi, 0, 0))
        val d = n.decide(mobile, 0, 500)
        assertEquals(100, d.download)
        assertEquals(10, d.upload)
    }

    @Test fun ld15UploadOnlyOnWifiOrCharger() {
        assertTrue(NetworkLimits(uploadOnlyOnWifi = true).decide(mobile, 0, 0).noUpload)
        assertFalse(NetworkLimits(uploadOnlyOnWifi = true).decide(wifi, 0, 0).noUpload)
        assertTrue(NetworkLimits(uploadOnlyCharging = true).decide(mobile, 0, 0).noUpload)
    }

    @Test fun ld16MonthlyQuota() {
        val q = MobileQuota(bytes = 1000, startDay = 15)
        assertEquals(LocalDate.of(2026, 11, 15), q.periodStart(LocalDate.of(2026, 12, 14)))
        assertEquals(LocalDate.of(2026, 12, 15), q.periodStart(LocalDate.of(2026, 12, 15)))
        assertEquals(MobileQuota.Level.WARN, q.level(800))
        assertEquals(MobileQuota.Level.REACHED, q.level(1000))
        var c = QuotaCount().add(q, LocalDate.of(2026, 12, 14), 600)
        c = c.add(q, LocalDate.of(2026, 12, 14), 100)
        assertEquals(700L, c.used)
        assertEquals(50L, c.add(q, LocalDate.of(2026, 12, 15), 50).used)
        assertTrue(NetworkLimits().decide(mobile.copy(quotaPaused = true), 0, 0).pause)
    }

    @Test fun ld17Roaming() {
        val roam = mobile.copy(roaming = true)
        assertTrue(NetworkLimits(roaming = NetworkLimits.Roaming.PAUSE).decide(roam, 0, 0).pause)
        assertEquals(64 * 1024, NetworkLimits().decide(roam, 0, 0).download)
        assertEquals(0, NetworkLimits(roaming = NetworkLimits.Roaming.NOTHING).decide(roam, 0, 0).download)
    }

    @Test fun ld18DuringACall() {
        val call = wifi.copy(inCall = true)
        assertFalse(NetworkLimits().decide(call, 0, 0).pause)
        assertTrue(NetworkLimits(duringCall = NetworkLimits.CallMode.PAUSE).decide(call, 0, 0).pause)
        assertEquals(16 * 1024, NetworkLimits(duringCall = NetworkLimits.CallMode.LIMIT).decide(call, 0, 0).upload)
    }

    @Test fun ld19WeekGrid() {
        val g = WeekGrid(enabled = true).with(listOf(1, 2), (9..17).toList(), GridAction.PAUSE).with(listOf(7), listOf(3), GridAction.UPLOAD_ONLY)
        assertEquals(GridAction.PAUSE, g.at(1, 9))
        assertEquals(GridAction.FULL, g.at(1, 18))
        assertEquals(GridAction.UPLOAD_ONLY, g.at(7, 3))
        assertEquals(GridAction.PAUSE, g.now(LocalDateTime.of(2026, 12, 14, 10, 0))) // a Monday
        assertEquals(GridAction.FULL, g.copy(enabled = false).now(LocalDateTime.of(2026, 12, 14, 10, 0)))
        assertEquals(WeekGrid.HOURS, g.cells.length)
    }

    @Test fun ld20AutoRemove() {
        val now = 100L * AutoRemove.DAY_MS
        val old = t("old", TransferState.SEEDING, 1f, completedAt = now - 40 * AutoRemove.DAY_MS)
        val ratio = t("ratio", TransferState.SEEDING, 1f, completedAt = now - AutoRemove.DAY_MS, up = 300, down = 100)
        val kept = t("kept", TransferState.SEEDING, 1f, category = "Garder/x", completedAt = 1, up = 1000)
        val r = AutoRemove(enabled = true, ratio = 2f, ageDays = 30, keepCategories = setOf("Garder"))
        assertEquals(setOf("old", "ratio"), r.pick(listOf(old, ratio, kept, t("dl")), now, Long.MAX_VALUE).map { it.first.id }.toSet())
        assertTrue(AutoRemove().pick(listOf(old), now, 0).isEmpty())
        val space = AutoRemove(enabled = true, minFreeMiB = 1, withFiles = true)
        assertEquals(listOf("old"), space.pick(listOf(ratio, old), now, 0).map { it.first.id }.take(1))
        // never a private torrent unless chosen; never the files of a torrent downloaded from nobody (own files)
        val priv = old.copy(id = "prive", isPrivate = true)
        assertTrue(r.pick(listOf(priv), now, Long.MAX_VALUE).isEmpty())
        assertEquals(1, r.copy(includePrivate = true).pick(listOf(priv), now, Long.MAX_VALUE).size)
        val own = old.copy(id = "mien", downloadedTotal = 0)
        assertTrue(AutoRemove(enabled = true, ageDays = 30, withFiles = true).pick(listOf(own), now, Long.MAX_VALUE).isEmpty())
        assertEquals(1, AutoRemove(enabled = true, ageDays = 30).pick(listOf(own), now, Long.MAX_VALUE).size)
        // with the files, a torrent that found some of them there is left alone, and another one makes the room
        val whole: (BtTorrent) -> Boolean = { it.id != "old" }
        assertEquals(listOf("ratio"), space.pick(listOf(ratio, old), now, 0, whole).map { it.first.id })
        assertEquals(listOf("ratio"), r.copy(withFiles = true).pick(listOf(old, ratio), now, Long.MAX_VALUE, whole).map { it.first.id })
        assertEquals(2, r.pick(listOf(old, ratio), now, Long.MAX_VALUE, whole).size)
    }

    @Test fun ld7NewerOfManyNames() {
        val got = Superseded.newerOf(listOf("Show.S01E01.1080p", "Other.2024"), listOf("Show.S01E01.1080p.REPACK", "Show.S01E01.1080p", "Unrelated"))
        assertEquals(mapOf("Show.S01E01.1080p" to "Show.S01E01.1080p.REPACK"), got)
    }

    @Test fun ld21RarestSeedsFirst() {
        val order = SmartSeeding.order(listOf(
            t("many", progress = 1f, seedsSwarm = 50), t("alone", progress = 1f, seedsSwarm = 0, peersSwarm = 9),
            t("few", progress = 1f, seedsSwarm = 2), t("dl", progress = 0.5f, seedsSwarm = 0),
        ))
        assertEquals(listOf("alone", "few", "many"), order)
    }

    @Test fun ld22StalledDownloadReannouncedThenRestarted() {
        val w = StallWatch(10)
        val s = t("s", peers = 0)
        assertEquals(StallWatch.Act.NOTHING, w.look(s, 0))
        assertEquals(StallWatch.Act.NOTHING, w.look(s, 9 * 60_000L))
        assertEquals(StallWatch.Act.REANNOUNCE, w.look(s, 10 * 60_000L))
        assertEquals(StallWatch.Act.RESTART, w.look(s, 20 * 60_000L))
        assertEquals(StallWatch.Act.NOTHING, w.look(s.copy(peers = 3), 21 * 60_000L))
        assertEquals(StallWatch.Act.NOTHING, StallWatch(0).look(s, Long.MAX_VALUE))
    }

    @Test fun ld23PeriodicRecheckOneAtATimeOnCharger() {
        val now = 10 * AutoRemove.DAY_MS
        val last = mapOf("a" to now - AutoRemove.DAY_MS, "b" to 0L)
        assertEquals("b", RecheckPlan.next(listOf("a", "b"), last, 7, now, charging = true, checking = false))
        assertNull(RecheckPlan.next(listOf("a", "b"), last, 7, now, charging = false, checking = false))
        assertNull(RecheckPlan.next(listOf("a", "b"), last, 7, now, charging = true, checking = true))
        assertNull(RecheckPlan.next(listOf("a"), last, 7, now, charging = true, checking = false))
        assertNull(RecheckPlan.next(listOf("b"), last, 0, now, charging = true, checking = false))
    }

    @Test fun ld24HistoryFiltersTimeAndRatio() {
        val fin = BtHistoryEntry("f", size = 100, addedAt = 1000, lastAddedAt = 1000, finishedAt = 61_000, removedAt = 70_000, uploadedAtRemoval = 250, downloadedAtRemoval = 100)
        val here = BtHistoryEntry("h", addedAt = 5)
        assertEquals(listOf(fin), HistoryFilter.apply(listOf(fin, here), HistoryFilter.Kind.FINISHED))
        assertEquals(listOf(fin), HistoryFilter.apply(listOf(fin, here), HistoryFilter.Kind.REMOVED))
        assertEquals(listOf(here), HistoryFilter.apply(listOf(fin, here), HistoryFilter.Kind.PRESENT))
        assertEquals(60_000L, HistoryFilter.downloadTime(fin))
        assertNull(HistoryFilter.downloadTime(here))
        assertEquals(2.5f, fin.finalRatio!!, 0.001f)
        assertNull(here.finalRatio)
    }

    @Test fun ld25ExtractionOfBitTorrentAndByCategory() {
        assertTrue(BtAutomationSettings().extractChoice(true, "x"))
        assertFalse(BtAutomationSettings().extractChoice(false, "x"))
        assertTrue(BtAutomationSettings(extract = true).extractChoice(false, "x"))
        assertFalse(BtAutomationSettings(extract = false).extractChoice(true, "x"))
        val films = BtAutomationSettings(extractCategories = setOf("Films"))
        assertTrue(films.extractChoice(true, "Films/HD"))
        assertFalse(films.extractChoice(true, "Musique"))
    }

    @Test fun ld26LeechersButNeverASource() {
        val x = LeechRule.Seen("Xunlei 0.0.1", 0f, 0, 10)
        assertEquals(LeechRule.Why.KNOWN_CLIENT, LeechRule.judge(x, null, 100))
        assertNull("une source n'est jamais bannie", LeechRule.judge(x.copy(gaveUs = 1), null, 100))
        assertEquals(LeechRule.Why.PROGRESS_BACKWARDS, LeechRule.judge(LeechRule.Seen("qB", 0.2f, 0, 0), LeechRule.Seen("qB", 0.5f, 0, 0), 100))
        assertEquals(
            LeechRule.Why.IMPOSSIBLE_PROGRESS,
            LeechRule.judge(LeechRule.Seen("qB", 1f, 0, 50), LeechRule.Seen("qB", 1f, 0, 20), 100),
        )
        assertNull(LeechRule.judge(LeechRule.Seen("qBittorrent", 0.5f, 0, 10), LeechRule.Seen("qBittorrent", 0.4f, 0, 5), 100))
        assertFalse(BtAutomationSettings().leechBan)
    }

    @Test fun ld27ClientBansByRegex() {
        val rules = ClientBans.compile(listOf("^Bad ?Client", "[", ""))
        assertEquals(1, rules.size)
        assertEquals(listOf("["), ClientBans.invalid(listOf("^Bad", "[")))
        assertTrue(ClientBans.banned("badclient 1.0", rules))
        assertFalse(ClientBans.banned("qBittorrent 5", rules))
    }

    @Test fun ld28CountryFilter() {
        val known = setOf("FR", "US", "DE")
        assertEquals(setOf("US"), CountryFilter(CountryFilter.Mode.BLOCK, setOf("us", "ZZ")).blocked(known))
        assertEquals(setOf("US", "DE"), CountryFilter(CountryFilter.Mode.ONLY, setOf("FR")).blocked(known))
        assertTrue(CountryFilter(CountryFilter.Mode.ONLY, emptySet()).blocked(known).isEmpty())
        assertTrue(CountryFilter(CountryFilter.Mode.BLOCK, setOf("US")).allows(null))
        assertFalse(CountryFilter(CountryFilter.Mode.BLOCK, setOf("US")).allows("us"))
        assertFalse(CountryFilter(CountryFilter.Mode.ONLY, setOf("FR")).allows("DE"))
    }

    @Test fun aBlocklistThatDidNotComeKeepsBlocking() {
        val known = IpFilterParser.parse("1.0.0.0 - 1.0.0.9\n5.0.0.0 - 5.0.0.9")
        val fresh = IpFilterParser.parse("1.0.0.0 - 1.0.0.19")
        assertEquals(30L, Blocklists.ipv4Count(Blocklists.refreshed(known, listOf(fresh), complete = false)))
        assertEquals(20L, Blocklists.ipv4Count(Blocklists.refreshed(known, listOf(fresh), complete = true)))
    }

    @Test fun aSiteThatGivesNoListIsLeftAloneForAnHour() {
        val network = java.net.UnknownHostException("listes.example")
        val day = 24 * 3_600_000L
        fun pause(vararg failures: Throwable, some: Boolean = false) = Blocklists.pauseAfter(failures.toList(), some, day)
        assertEquals(0L, pause())
        assertEquals(0L, pause(network))
        assertEquals(3_600_000L, pause(network, IllegalArgumentException("aucune adresse")))
        assertEquals(3_600_000L, pause(java.util.zip.ZipException("page web")))
        assertEquals("celles qui sont venues ne sont pas reprises aussitôt", day / 4, pause(network, some = true))
        assertEquals(3_600_000L, Blocklists.pauseAfter(listOf(network), some = true, every = 3_600_000L))
    }

    @Test fun ld29BlocklistsMergedWithoutDuplicates() {
        val a = IpFilterParser.parse("1.0.0.0 - 1.0.0.10\n2.0.0.0 - 2.0.0.5")
        val b = IpFilterParser.parse("1.0.0.5 - 1.0.0.20\n1.0.0.21 - 1.0.0.30\n::1 - ::5")
        val m = Blocklists.merge(listOf(a, b))
        assertEquals(3, m.size)
        assertEquals("1.0.0.0", m[0].first.hostAddress)
        assertEquals("1.0.0.30", m[0].last.hostAddress)
        assertEquals(31L + 6L, Blocklists.ipv4Count(m))
    }

    @Test fun ld30VpnGuard() {
        assertEquals(VpnGuard.State.OFF, VpnGuard.state(true, "", setOf("wlan0")))
        assertEquals(VpnGuard.State.UP, VpnGuard.state(true, "tun0", setOf("wlan0", "tun0")))
        // the entry may carry a port or brackets
        assertEquals(VpnGuard.State.UP, VpnGuard.state(true, "tun0:6881", setOf("tun0")))
        assertEquals(VpnGuard.State.UP, VpnGuard.state(true, "[fd00::2]", setOf("fd00::2")))
        assertEquals(VpnGuard.State.DOWN, VpnGuard.state(true, "10.2.0.2:6881", setOf("wlan0")))
        assertEquals(VpnGuard.State.DOWN, VpnGuard.state(true, "tun0", setOf("wlan0")))
        assertEquals(VpnGuard.State.OFF, VpnGuard.state(false, "tun0", setOf("wlan0")))
        assertEquals(VpnGuard.State.UP, VpnGuard.state(true, "10.2.0.2", setOf("tun0", "10.2.0.2")))
    }

    @Test fun ld31NatPmpAgainstAFakeGateway() {
        val req = NatPmp.request(udp = false, internal = 1, external = 0, lifetime = 60)
        assertEquals(12, req.size)
        assertEquals(2, req[1].toInt())
        val gw = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val server = thread {
            val buf = ByteArray(12)
            val p = DatagramPacket(buf, buf.size)
            gw.receive(p)
            val ans = java.nio.ByteBuffer.allocate(16).put(0).put((128 + buf[1]).toByte()).putShort(0).putInt(7)
                .putShort(1).putShort(51413.toShort()).putInt(60).array()
            gw.send(DatagramPacket(ans, ans.size, p.socketAddress))
        }
        val m = NatPmp.map("127.0.0.1", udp = false, internal = 1, external = 0, lifetime = 60, port = gw.localPort).getOrThrow()
        server.join(2000)
        gw.close()
        assertEquals(51413, m.external)
        assertEquals(60, m.lifetime)
        assertEquals(30, NatPmp.renewIn(60))
        val refused = java.nio.ByteBuffer.allocate(16).put(0).put(130.toByte()).putShort(3).array()
        assertTrue(NatPmp.parse(refused).isFailure)
    }

    /** AL-9: a range set without the small cells, over midnight too, and the day written out. */
    @Test fun gridRangesAndRuns() {
        val g = WeekGrid().range(listOf(1, 2), 8, 18, GridAction.PAUSE)
        assertEquals(listOf(WeekGrid.Run(0, 8, GridAction.FULL), WeekGrid.Run(8, 18, GridAction.PAUSE), WeekGrid.Run(18, 24, GridAction.FULL)), g.runs(1))
        assertEquals(g.runs(1), g.runs(2))
        assertEquals(listOf(WeekGrid.Run(0, 24, GridAction.FULL)), g.runs(3))
        // Sunday 22 h to 6 h ends on Monday
        val night = WeekGrid().range(listOf(7), 22, 6, GridAction.REDUCED)
        assertEquals(listOf(WeekGrid.Run(0, 22, GridAction.FULL), WeekGrid.Run(22, 24, GridAction.REDUCED)), night.runs(7))
        assertEquals(listOf(WeekGrid.Run(0, 6, GridAction.REDUCED), WeekGrid.Run(6, 24, GridAction.FULL)), night.runs(1))
        // to 24 h: the whole evening, nothing on the next day
        assertEquals(listOf(WeekGrid.Run(0, 24, GridAction.FULL)), WeekGrid().range(listOf(1), 20, 24, GridAction.PAUSE).runs(2))
    }
}
