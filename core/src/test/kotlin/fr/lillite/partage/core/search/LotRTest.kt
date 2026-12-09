package fr.lillite.partage.core.search

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.ContentKind
import fr.lillite.partage.core.HitCheck
import fr.lillite.partage.core.HitInspector
import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

private const val NOW = 1_796_000_000_000L // December 2026

private fun link(title: String, origin: String = "Nyaa", sources: Int = 10, published: Long? = null, id: ContentId? = null) =
    SearchHit(title, 1_000, "magnet:?xt=urn:btih:" + "a".repeat(40), NetworkId.BITTORRENT, origin, id = id, sources = sources, completeSources = sources, published = published)

private fun hit(
    title: String, size: Long = 1_000, sources: Int = 10, complete: Int = sources, marks: Set<HitMark> = emptySet(),
    links: List<SearchHit> = listOf(link(title, sources = sources)),
) = MergedHit(title, title, size, links, setOf(NetworkId.BITTORRENT), links.map { it.origin }.toSet(), sources, complete, 0.0, HitCheck(marks))

/** Lot R of the « fonctions manquantes » list: one test per line (CF-37, 38, 40, 43, 44). */
class ResultSortTest {
    @Test fun namesWithNumbersByValue() {
        val l = listOf(hit("Show Ep 10"), hit("Show Ep 2"), hit("show ep 1"))
        assertEquals(listOf("show ep 1", "Show Ep 2", "Show Ep 10"), ResultSort.NAME.apply(l).map { it.title })
    }

    private val a = hit("Bravo", size = 300, sources = 5, complete = 1).copy(links = listOf(link("Bravo", published = 2_000_000_000L)))
    private val b = hit("alpha", size = 100, sources = 50, complete = 40)
    private val c = hit("Écho", size = 200, sources = 20, complete = 40).copy(links = listOf(link("Écho", published = 3_000_000_000L)))
    private val list = listOf(a, b, c)

    @Test fun relevanceKeepsTheSearchOrder() = assertEquals(list, ResultSort.RELEVANCE.apply(list))
    @Test fun sourcesCompleteFirst() = assertEquals(listOf(b, c, a), ResultSort.SOURCES.apply(list))
    @Test fun sizeBothWays() {
        assertEquals(listOf(a, c, b), ResultSort.SIZE_DESC.apply(list))
        assertEquals(listOf(b, c, a), ResultSort.SIZE_ASC.apply(list))
    }
    @Test fun dateNewestFirstUndatedLast() = assertEquals(listOf(c, a, b), ResultSort.DATE.apply(list))
    @Test fun nameIgnoresCaseAndAccents() = assertEquals(listOf(b, a, c), ResultSort.NAME.apply(list))
    @Test fun unknownNameIsRelevance() = assertEquals(ResultSort.RELEVANCE, ResultSort.of("x"))
}

class PublishedTest {
    private val utc = ZoneOffset.UTC
    @Test fun rss() = assertEquals(1_765_274_400_000L, Published.parse("Tue, 09 Dec 2025 10:00:00 +0000", NOW, utc))
    @Test fun iso() = assertEquals(1_765_274_400_000L, Published.parse("2025-12-09T10:00:00Z", NOW, utc))
    @Test fun local() = assertEquals(1_765_274_400_000L, Published.parse("2025-12-09 10:00:00", NOW, utc))
    @Test fun day() {
        assertEquals(1_765_238_400_000L, Published.parse("09.12.2025", NOW, utc))
        assertEquals(1_765_238_400_000L + 16 * 86_400_000L, Published.parse("25/12/2025", NOW, utc))
        // 9 December or 12 September: never guessed
        assertNull(Published.parse("09/12/2025", NOW, utc))
        assertEquals(1_765_238_400_000L + 3 * 86_400_000L, Published.parse("12/12/2025", NOW, utc))
    }
    @Test fun unix() {
        assertEquals(1_765_274_400_000L, Published.parse("1765274400", NOW, utc))
        assertEquals(1_765_274_400_000L, Published.parse("1765274400000", NOW, utc))
    }
    @Test fun relative() {
        assertEquals(NOW - 3 * 3_600_000L, Published.parse("3 hours ago", NOW, utc))
        assertEquals(NOW - 2 * 86_400_000L, Published.parse("il y a 2 jours", NOW, utc))
        assertEquals(NOW - 86_400_000L, Published.parse("yesterday", NOW, utc))
    }
    @Test fun neverGuessed() {
        listOf(null, "", "1.2 GB", "12345", "demain peut-être", "1990-01-01").forEach { assertNull(it, Published.parse(it, NOW, utc)) }
    }
}

class ReleaseCriteriaTest {
    @Test fun kindsResolutionLanguage() {
        val c = ReleaseCriteria(kinds = setOf(ContentKind.MOVIE), minRes = 1080, lang = "multi")
        assertTrue(c.keeps("Some.Movie.2024.MULTi.1080p.BluRay.x264-GRP"))
        assertFalse(c.keeps("Some.Movie.2024.MULTi.720p.BluRay.x264-GRP"))
        assertFalse(c.keeps("Some.Movie.2024.1080p.BluRay.x264-GRP"))
        assertTrue(ReleaseCriteria().keeps("anything"))
    }
}

class WishlistTest {
    private val ok = { _: String -> true }

    @Test fun takesTheBestMatchingResult() {
        val small = hit("Some Movie 2024 1080p", sources = 5)
        val big = hit("Some.Movie.2024.1080p.WEB", sources = 50)
        assertEquals(big, Wishlist.pick("some movie", Wishlist.Criteria(), listOf(small, big), ok)?.hit)
    }

    @Test fun everyWordOfTheWish() = assertNull(Wishlist.pick("some movie", Wishlist.Criteria(), listOf(hit("Some Other 2024")), ok))

    @Test fun neverAFakeNorAFileAlreadyHere() {
        listOf(HitMark.FAKE, HitMark.SUSPECT, HitMark.SHARED, HitMark.DOWNLOADING, HitMark.DOWNLOADED, HitMark.DELETED).forEach { m ->
            assertNull(m.name, Wishlist.pick("movie", Wishlist.Criteria(), listOf(hit("Movie", marks = setOf(m))), ok))
        }
    }

    @Test fun neverFromAPrivateTrackerOnly() {
        val priv = hit("Movie", links = listOf(link("Movie", origin = "PrivateHD", sources = 99)))
        assertNull(Wishlist.pick("movie", Wishlist.Criteria(), listOf(priv), { it != "PrivateHD" }))
        // Offered by both: the public link is the one taken.
        val both = hit("Movie", links = listOf(link("Movie", origin = "PrivateHD", sources = 99), link("Movie", origin = "Nyaa", sources = 3)))
        assertEquals("Nyaa", Wishlist.pick("movie", Wishlist.Criteria(), listOf(both), { it != "PrivateHD" })?.link?.origin)
    }

    @Test fun criteriaSizeSourcesRelease() {
        val h = hit("Movie 1080p MULTi", size = 2_000, sources = 3)
        assertNotNull(Wishlist.pick("movie", Wishlist.Criteria(minSize = 1_000, maxSize = 3_000, minSources = 3), listOf(h), ok))
        assertNull(Wishlist.pick("movie", Wishlist.Criteria(maxSize = 1_000), listOf(h), ok))
        assertNull(Wishlist.pick("movie", Wishlist.Criteria(minSources = 4), listOf(h), ok))
        assertNull(Wishlist.pick("movie", Wishlist.Criteria(release = ReleaseCriteria(minRes = 2160)), listOf(h), ok))
        assertNull(Wishlist.pick("movie", Wishlist.Criteria(), listOf(hit("Movie", sources = 0)), ok))
    }

    @Test fun wishWrittenLikeASearch() {
        assertEquals(setOf("dune") to setOf("cam"), Wishlist.required("Dune NOT cam"))
        assertEquals(setOf("film") to emptySet<String>(), Wishlist.required("film (voyage OR trip)"))
        assertEquals(setOf("doctor", "who") to emptySet<String>(), Wishlist.required("Doctor Who (2005)"))
        assertNotNull(Wishlist.pick("Grey's Anatomy", Wishlist.Criteria(), listOf(hit("Greys.Anatomy.S20E01.1080p")), ok))
        assertNotNull(Wishlist.pick("film (voyage OR trip) NOT cam", Wishlist.Criteria(), listOf(hit("Film Trip 2024 1080p")), ok))
        assertNull(Wishlist.pick("film (voyage OR trip) NOT cam", Wishlist.Criteria(), listOf(hit("Film Trip 2024 CAM")), ok))
    }

    @Test fun theLinkTakenHasTheSourcesAskedFor() {
        // 20 sources in all, but only 2 on the link that may be taken
        val h = hit("Movie", sources = 20, links = listOf(link("Movie", origin = "PrivateHD", sources = 18), link("Movie", origin = "Nyaa", sources = 2)))
        assertNull(Wishlist.pick("movie", Wishlist.Criteria(minSources = 3), listOf(h), { it != "PrivateHD" }))
        assertNotNull(Wishlist.pick("movie", Wishlist.Criteria(minSources = 2), listOf(h), { it != "PrivateHD" }))
    }

    @Test fun exactEpisodeOnly() {
        val c = Wishlist.Criteria(season = 1, episode = 5)
        assertNotNull(Wishlist.pick("show", c, listOf(hit("Show.S01E05.1080p.WEB")), ok))
        assertNull(Wishlist.pick("show", c, listOf(hit("Show.S01E06.1080p.WEB")), ok))
        assertNull(Wishlist.pick("show", c, listOf(hit("Show.S02E05.1080p.WEB")), ok))
    }
}

class SeriesTest {
    private val day = 86_400_000L
    private val eps = listOf(
        Series.Episode(1, 1, airedAt = NOW - 30 * day), Series.Episode(1, 2, airedAt = NOW - 2 * day),
        Series.Episode(1, 3, airedAt = NOW + 5 * day), Series.Episode(0, 1, airedAt = NOW - day), Series.Episode(1, 4, airedAt = null),
    )

    @Test fun airedSinceFollowingNotAlreadyGot() {
        assertEquals(listOf(Series.Episode(1, 2, airedAt = NOW - 2 * day)), Series.due(eps, since = NOW - 10 * day, now = NOW, got = emptySet()))
        assertEquals(emptyList<Series.Episode>(), Series.due(eps, NOW - 10 * day, NOW, got = setOf("S01E02")))
        assertEquals(listOf(1, 2), Series.due(eps, NOW, NOW, emptySet(), pastToo = true).map { it.number })
    }

    @Test fun waitsTheDelay() = assertEquals(emptyList<Series.Episode>(), Series.due(eps, NOW - 10 * day, NOW, emptySet(), delayMs = 3 * day))

    @Test fun queryAndNext() {
        assertEquals("Show S01E02", Series.query("Show", eps[1]))
        assertEquals(3, Series.next(eps, NOW)?.number)
    }
}

class DownloadLogTest {
    @Test fun deletedSinceWhenNotHereAnyMore() {
        val f = java.nio.file.Files.createTempFile("log", ".tsv").toFile().apply { delete(); deleteOnExit() }
        val id = ContentId.BtInfoHash("b".repeat(40))
        val log = DownloadLog(f)
        log.record(id, "Film")
        val l = listOf(link("Film", id = id))
        val none = HitInspector { HitCheck() }
        assertTrue(HitMark.DELETED in log.inspector(none).inspect(l).marks)
        // Still here: « déjà téléchargé » only.
        val here = HitInspector { HitCheck(setOf(HitMark.DOWNLOADED)) }
        assertEquals(setOf(HitMark.DOWNLOADED), log.inspector(here).inspect(l).marks)
        // Kept across restarts.
        assertNotNull(DownloadLog(f).get(id))
        assertNull(DownloadLog(f).get(ContentId.BtInfoHash("c".repeat(40))))
    }
}

class WorkMatchTest {
    private val film = fr.lillite.partage.core.Work("Dune", fr.lillite.partage.core.WorkKind.MOVIE, year = 2021, overview = "Désert", rating = 8.0, runtime = 155)
    private val old = fr.lillite.partage.core.Work("Dune", fr.lillite.partage.core.WorkKind.MOVIE, year = 1984)
    private val serie = fr.lillite.partage.core.Work("Dune Prophecy", fr.lillite.partage.core.WorkKind.SERIES, year = 2024)

    @Test fun sameTitleAndYear() {
        val w = WorkMatch.wanted("Dune.2021.MULTi.1080p.BluRay.x264-GRP")!!
        assertEquals(2021, w.year)
        assertEquals(film, WorkMatch.best(w, listOf(old, serie, film)))
    }

    @Test fun noneRatherThanAWrongOne() {
        val w = WorkMatch.wanted("Dune.2021.MULTi.1080p.BluRay.x264-GRP")!!
        assertNull(WorkMatch.best(w, listOf(old, serie)))
        assertNull(WorkMatch.wanted("..."))
    }
}
