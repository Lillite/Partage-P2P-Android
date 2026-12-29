package fr.lillite.partage.ui

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.FeedItem
import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** PF-C16: the lists of the search, the Flux and the live feed, worked out without stalling the screen. */
class FluiditeListesTest {
    private var zone: TimeZone? = null
    private var locale: Locale? = null

    @Before fun paris() {
        zone = TimeZone.getDefault()
        locale = Locale.getDefault()
        // a zone with summer time: the days of the change are 23 and 25 hours long
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))
        Locale.setDefault(Locale.FRANCE)
    }

    @After fun back() {
        TimeZone.setDefault(zone)
        Locale.setDefault(locale)
    }

    /** The label as the Flux worked it out for each item before PF-C16. */
    private fun former(t: Long, now: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        val today = c.timeInMillis
        return when {
            t >= today -> "Aujourd'hui"
            t >= today - 86_400_000L -> "Hier"
            else -> DateFormat.getDateInstance(DateFormat.FULL).format(Date(t)).replaceFirstChar { it.uppercase() }
        }
    }

    private fun labels(now: Long): DayLabels {
        val full = DateFormat.getDateInstance(DateFormat.FULL)
        return DayLabels(now, "Aujourd'hui", "Hier") { full.format(Date(it)).replaceFirstChar { c -> c.uppercase() } }
    }

    @Test fun theDayHeadersAreTheSameAsBefore() {
        // a morning just after the change to summer time, items every 37 minutes over 70 days, newest first
        val now = Calendar.getInstance().apply { set(2026, Calendar.MARCH, 30, 9, 15, 0) }.timeInMillis
        val dates = (0 until 70 * 24 * 60 / 37).map { now - it * 37L * 60_000L }
        val days = labels(now)
        for (t in dates) assertEquals(Date(t).toString(), former(t, now), days.of(t))
        // each day formatted once, however many items it holds
        assertEquals(dates.map { former(it, now) }.filter { it != "Aujourd'hui" && it != "Hier" }.distinct().size, days.formatted)
    }

    @Test fun theDayHeadersAreTheSameInAnyOrder() {
        // sorted by size or name: the days come mixed, each one is still formatted once
        val now = Calendar.getInstance().apply { set(2026, Calendar.OCTOBER, 26, 0, 30, 0) }.timeInMillis
        val dates = (0 until 3_000).map { now - (it * 7_919L % 2_000) * 60L * 60_000L / 7 }
        val days = labels(now)
        for (t in dates) assertEquals(Date(t).toString(), former(t, now), days.of(t))
        assertEquals(dates.map { former(it, now) }.filter { it != "Aujourd'hui" && it != "Hier" }.distinct().size, days.formatted)
    }

    private fun hit(n: Int, origin: String = "site", network: NetworkId = NetworkId.BITTORRENT) =
        SearchHit("Fichier $n", 1_000L + n, "magnet:?xt=urn:btih:%040x".format(n), network, origin, ContentId.BtInfoHash("%040x".format(n)), 1)

    private fun merged(n: Int) = MergedHit(
        key = "k$n", title = "Fichier $n", size = 1_000L + n, links = listOf(hit(n)),
        networks = setOf(NetworkId.BITTORRENT), origins = setOf("site"), sources = 1, completeSources = 0, score = 0.0,
    )

    @Test fun theOpeningBurstIsNotLitAndLaterResultsAre() {
        val seen = ConcurrentHashMap<String, Long>()
        val started = AtomicLong(0)
        noteFirstSeen((0 until 50).map(::merged), seen, started, 10_000)
        noteFirstSeen((0 until 80).map(::merged), seen, started, 10_000 + OPENING_MS - 1)
        assertTrue((0 until 80).all { seen["k$it"] == 0L })
        // after the opening: new results noted at their time, those already there keep theirs
        noteFirstSeen((0 until 100).map(::merged), seen, started, 10_000 + OPENING_MS + 500)
        assertTrue((0 until 80).all { seen["k$it"] == 0L })
        assertTrue((80 until 100).all { seen["k$it"] == 10_000 + OPENING_MS + 500 })
        noteFirstSeen((0 until 100).map(::merged), seen, started, 99_999)
        assertEquals(10_000 + OPENING_MS + 500, seen["k99"])
    }

    @Test fun anEmptyListStartsNothing() {
        val started = AtomicLong(0)
        noteFirstSeen(emptyList(), ConcurrentHashMap(), started, 5_000)
        assertEquals(0L, started.get())
    }

    @Test fun theLiveFeedCountsAreTheSameAsBefore() {
        val origins = FeedOrigin.entries
        val items = (0 until 20_000).map { i ->
            FeedItem(origins[i % origins.size], hit(i, origin = listOf("Zeta", "alpha", "Beta")[i % 3]), i.toLong())
        }
        assertEquals(items.groupingBy { it.origin }.eachCount(), liveCounts(items))
        val former = items.filter { it.origin == FeedOrigin.SITES || it.origin == FeedOrigin.ACCOUNTS }
            .groupingBy { it.hit.origin }.eachCount().toList().sortedBy { it.first.lowercase() }
        assertEquals(former, liveSiteCounts(items))
        assertEquals(listOf("alpha", "Beta", "Zeta"), liveSiteCounts(items).map { it.first })
    }

    private fun src(p: String) = File("src/main/kotlin/fr/lillite/partage/$p").readText()

    @Test fun theSearchScreenReadsTheResultsInTheirOwnScopes() {
        val s = src("ui/SearchScreen.kt")
        val screen = s.substringAfter("fun SearchScreen(").substringBefore("\n@Composable\nprivate fun SearchTabs(")
        // the snapshots are read by the tabs and the list only, never by the whole screen
        assertFalse(screen.contains("val tabs by vm.searchTabs.collectAsState()"))
        assertTrue(screen.contains("val tabsState = vm.searchTabs.collectAsState()"))
        assertTrue(screen.contains("SearchTabsOf(tabsState, currentId, vm)"))
        assertTrue(screen.contains("Isolated {\n                val current = openTab()"))
        // the rows: their own timer, the badge setting given by the list
        assertTrue(screen.contains("val lit = litSince(firstSeen[hit.key] ?: 0L)"))
        assertTrue(screen.contains("i2pBadge = i2pBadge"))
        assertFalse(screen.contains("for (h in hits) firstSeen.getOrPut"))
    }

    @Test fun theFluxListIsWorkedOutOncePerList() {
        val s = src("ui/FeedScreen.kt")
        val list = s.substringAfter("private fun FeedList(").substringBefore("\nprivate fun EmptyFlux(")
        // PF-E7 then PF-C16: the list by pages, its day labels made once per list and day, each day formatted once
        assertTrue(list.contains("val days = remember(list, java.time.LocalDate.now()) { dayLabels() }"))
        assertTrue(list.contains("items(list.size, key = { list.key(it) })"))
        assertEquals(1, Regex("""\bdayLabels\(\)""").findAll(list).count())
        assertFalse(s.contains("private fun dayLabel("))
    }

    @Test fun theLiveFeedCountsAreWorkedOutOffTheMainThread() {
        val s = src("ui/SearchScreen.kt")
        val dialog = s.substringAfter("private fun LiveFeedDialog(").substringBefore("\nprivate fun feedAgo(")
        assertTrue(dialog.contains("val counts = rememberOffMain(items) { liveCounts(items) }"))
        assertTrue(dialog.contains("val siteCounts = rememberOffMain(items) { liveSiteCounts(items) }"))
        assertFalse(dialog.contains("remember(items) { items.groupingBy"))
    }
}
