package fr.lillite.partage.core.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Flux engine (cahier FX): one test per line it covers. */
class FeedEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000_000L

    private fun item(title: String, source: String = "a", hash: String? = null, size: Long = 1_000, at: Long = now, category: String = "") =
        FeedItem(
            key = FeedItem.keyOf(title, size, infoHash = hash),
            network = FeedNetwork.TORRENT, title = title, size = size, published = at, category = category,
            infoHash = hash, seen = listOf(FeedSeen(source, "Flux $source", at)),
        )

    private fun store() = FeedStore(tmp.root.resolve("flux.jsonl")) { now }

    @Test fun fx1SameReleaseFromThreeFeedsIsOneItemWithThreeOrigins() {
        val s = store()
        val fresh = s.add(listOf(item("Show S01E01 1080p", "a", "ABCD"), item("Show.S01E01.1080p", "b", "abcd"), item("other", "c")))
        assertEquals(2, fresh.size)
        s.add(listOf(item("Show S01E01 1080p", "c", "abcd")))
        val one = s.get("btih:abcd")!!
        assertEquals(listOf("a", "b", "c"), one.seen.map { it.sourceId })
        // without a hash, same normalized title and size is the same release
        assertEquals(FeedItem.keyOf("Show.S01E01", 5), FeedItem.keyOf("show s01e01", 5))
    }

    @Test fun fx2SearchInReceivedItemsWithPhrasesExclusionsAndJokers() {
        val s = store()
        s.add(listOf(item("Dune Part Two 2024 2160p WEB-DL"), item("Dune 2021 CAM"), item("Spider-Man Across 1080p"), item("Évasion française", category = "Films")))
        fun titles(q: String) = s.query(FeedFilter(text = q), FeedSort.NAME).map { it.title }
        assertEquals(listOf("Dune 2021 CAM", "Dune Part Two 2024 2160p WEB-DL"), titles("dune"))
        assertEquals(listOf("Dune Part Two 2024 2160p WEB-DL"), titles("dune -cam"))
        assertEquals(listOf("Dune Part Two 2024 2160p WEB-DL"), titles("\"part two\""))
        assertEquals(listOf("Spider-Man Across 1080p"), titles("spid*"))
        assertEquals(listOf("Spider-Man Across 1080p"), titles("spid?r"))
        // accents and case ignored, category searched too
        assertEquals(listOf("Évasion française"), titles("evasion FRANCAISE"))
        assertEquals(listOf("Évasion française"), titles("films"))
        assertEquals(4, titles("").size)
    }

    @Test fun fx3AlertNotifiesOnlyOnNewMatchingItems() {
        val book = FeedBook(tmp.root.resolve("flux.json")) { now }
        val a = book.addAlert("dune 2160p")
        val hits = book.checkAlerts(listOf(item("Dune Part Three 2160p", hash = "1"), item("Dune 1080p", hash = "2")))
        assertEquals(listOf("Dune Part Three 2160p"), hits[hits.keys.single()]!!.map { it.title })
        assertEquals(listOf("btih:1"), book.settings.alerts.single { it.id == a.id }.fresh)
        book.alertOpened(a.id)
        assertTrue(book.settings.alerts.single().fresh.isEmpty())
        book.setAlert(a.id, false)
        assertTrue(book.checkAlerts(listOf(item("Dune 2160p again", hash = "3"))).isEmpty())
    }

    @Test fun fx3NoAlertForAReleaseFromBeforeTheAlertOrBackAfterAClear() {
        val book = FeedBook(tmp.root.resolve("flux.json")) { now }
        book.addAlert("dune")
        // published a week before the alert: not « just out »
        assertTrue(book.checkAlerts(listOf(item("Dune old", hash = "9", at = now - 7 * FeedStore.DAY_MS))).isEmpty())
        val s = store()
        assertEquals(1, s.add(listOf(item("Dune 2160p", hash = "1"))).size)
        s.clear()
        // the feed still lists it: back in the list, but not news for the alerts
        assertTrue(s.add(listOf(item("Dune 2160p", hash = "1"))).isEmpty())
        assertEquals(1, s.size)
        assertTrue(store().add(listOf(item("Dune 2160p", hash = "1"))).isEmpty())
    }

    @Test fun fx12MutedSourcesLeaveTheBadgeAndMarkAllRead() {
        val s = store()
        s.add(listOf(item("x", "noisy", hash = "1"), item("y", "calm", hash = "2")))
        assertEquals(1, s.unread(muted = setOf("noisy")))
        s.markAllRead(muted = setOf("noisy"))
        assertFalse(s.get("btih:1")!!.read)
        assertTrue(s.get("btih:2")!!.read)
    }

    @Test fun fx3HubAlertsOnlyOnceForAnItemAlreadyReceived() {
        val book = FeedBook(tmp.root.resolve("flux.json")) { now }
        book.addAlert("dune")
        var held = listOf(item("Dune 2160p", "a", "1"))
        val hub = FeedHub(store(), book) {
            listOf(object : FeedConnector {
                override val network = FeedNetwork.TORRENT
                override fun sources() = listOf(FeedSourceInfo("a", "Flux a", FeedNetwork.TORRENT))
                override fun latest() = held
            })
        }
        assertEquals(1, hub.collect().size)
        held = listOf(item("Dune 2160p", "b", "1"))
        assertTrue(hub.collect().isEmpty())
    }

    @Test fun fx4FiltersCombine() {
        val s = store()
        s.add(listOf(item("small", "a", size = 10), item("big", "b", size = 5_000), item("mid", "a", size = 900, category = "TV")))
        assertEquals(listOf("big"), s.query(FeedFilter(minSize = 1_000)).map { it.title })
        assertEquals(listOf("small"), s.query(FeedFilter(maxSize = 100)).map { it.title })
        assertEquals(setOf("small", "mid"), s.query(FeedFilter(sources = setOf("a"))).map { it.title }.toSet())
        assertEquals(listOf("mid"), s.query(FeedFilter(sources = setOf("a"), categories = setOf("TV"))).map { it.title })
        assertTrue(s.query(FeedFilter(networks = setOf(FeedNetwork.USENET))).isEmpty())
    }

    @Test fun fx5Sorts() {
        val s = store()
        s.add(listOf(item("b", size = 2, at = 3), item("a", size = 3, at = 1), item("c", size = 1, at = 2)))
        assertEquals(listOf("b", "c", "a"), s.query(sort = FeedSort.DATE).map { it.title })
        assertEquals(listOf("a", "b", "c"), s.query(sort = FeedSort.NAME).map { it.title })
        assertEquals(listOf("a", "b", "c"), s.query(sort = FeedSort.SIZE).map { it.title })
    }

    @Test fun fx6ReadStatesCountersAndMarkAllRead() {
        val s = store()
        s.add(listOf(item("x", "a", at = 1), item("y", "a", at = 2), item("z", "b", at = 3)))
        assertEquals(3, s.unread())
        assertEquals(mapOf("a" to 2, "b" to 1), s.unreadBySource())
        s.markRead(listOf(FeedItem.keyOf("x", 1_000)))
        assertEquals(2, s.unread())
        assertEquals(listOf("y", "z"), s.query(FeedFilter(unreadOnly = true), FeedSort.NAME).map { it.title })
        s.markAllRead(FeedFilter(sources = setOf("b")))
        assertEquals(listOf("y"), s.query(FeedFilter(unreadOnly = true)).map { it.title })
    }

    @Test fun fx7FavouritesAndLaterSurviveAPurge() {
        val s = store()
        s.add(listOf(item("keep", hash = "1"), item("later", hash = "2"), item("old", hash = "3")))
        s.setFavorite("btih:1", true)
        s.setLater("btih:2", true)
        now += 40 * FeedStore.DAY_MS
        assertEquals(1, s.purge(30))
        assertEquals(setOf("keep", "later"), s.all().map { it.title }.toSet())
        assertEquals(listOf("keep"), s.query(FeedFilter(favoritesOnly = true)).map { it.title })
        assertEquals(listOf("later"), s.query(FeedFilter(laterOnly = true)).map { it.title })
    }

    @Test fun fx8HighlightsIgnoreCaseAndAccents() {
        val title = "Série.FRENCH.2160p"
        val r = FeedSearch.highlights(title, listOf("serie", "2160P"))
        assertEquals(listOf("Série", "2160p"), r.map { title.substring(it) })
        assertTrue(FeedSearch.highlights(title, emptyList()).isEmpty())
    }

    @Test fun fx9ReleaseInfoReadsTheSceneName() {
        val r = ReleaseInfo.parse("The.Show.S02E05.MULTi.1080p.WEB-DL.DDP5.1.H.265-GROUP")
        assertEquals("1080p", r.resolution)
        assertEquals("WEB-DL", r.source)
        assertEquals("x265", r.codec)
        assertEquals("S02E05", r.episodeTag)
        assertEquals(listOf("MULTi"), r.languages)
        assertEquals("GROUP", r.group)
        val f = ReleaseInfo.parse("Film 2023 2160p UHD BluRay REMUX HDR10 DV TrueHD-FraMeSToR")
        assertEquals("2160p", f.resolution)
        assertEquals("Remux", f.source)
        assertEquals(2023, f.year)
        assertEquals("Dolby Vision + HDR10", f.hdr)
        assertNull(f.episodeTag)
        assertTrue(ReleaseInfo.parse("Show 1x05 PROPER 720p HDTV x264").let { it.proper && it.episode == 5 && it.season == 1 })
    }

    @Test fun fx10HiddenItemsLeaveTheList() {
        val s = store()
        s.add(listOf(item("x", hash = "1"), item("y", hash = "2")))
        s.setHidden(listOf("btih:1"), true)
        assertEquals(listOf("y"), s.query().map { it.title })
        assertEquals(2, s.query(FeedFilter(withHidden = true)).size)
    }

    @Test fun fx14OpmlRoundTripKeepsFolders() {
        val feeds = listOf(Opml.Feed("Séries & films", "https://a.example/rss?x=1&y=2", "Vidéo"), Opml.Feed("Libre", "https://b.example/rss"))
        assertEquals(feeds.toSet(), Opml.parse(Opml.write(feeds)).toSet())
        val evil = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><opml><body><outline xmlUrl=\"&e;\"/></body></opml>"
        assertTrue(runCatching { Opml.parse(evil) }.getOrDefault(emptyList()).none { it.url.contains("root") })
    }

    @Test fun fx16HistoryKeptForeverByDefaultAndReloaded() {
        val book = FeedBook(tmp.root.resolve("flux.json"))
        assertEquals(0, book.settings.retentionDays)
        val s = store()
        s.add(listOf(item("x", hash = "1"), item("y", hash = "2")))
        s.markRead(listOf("btih:1"))
        now += 3_650 * FeedStore.DAY_MS
        assertEquals(0, s.purge(book.settings.retentionDays))
        val again = store()
        assertEquals(2, again.size)
        assertTrue(again.get("btih:1")!!.read)
        assertFalse(again.get("btih:2")!!.read)
        assertTrue(again.diskBytes > 0)
    }

    @Test fun fx16LogIsCompactedWhenItGrows() {
        // the log kept where SQLite cannot open (PF-E7)
        val log = tmp.root.resolve("journal.jsonl")
        val s = FeedLog(log) { now }
        s.add(listOf(item("x", hash = "1")))
        repeat(3_000) { i -> s.markRead(listOf("btih:1"), read = i % 2 == 0) }
        val lines = log.readLines().count { it.isNotBlank() }
        assertTrue("log de $lines lignes", lines < 1_100)
        assertEquals(1, FeedLog(log) { now }.size)
    }

    @Test fun fx16TheBaseDoesNotGrowWithTheChanges() {
        // PF-E7: in SQLite, a change rewrites its row: 3 000 changes of one item take no more room
        val s = store()
        assertTrue(s.onDisk)
        s.add(listOf(item("x", hash = "1")))
        repeat(3_000) { i -> s.markRead(listOf("btih:1"), read = i % 2 == 0) }
        // the base and its journal of writes (WAL, folded into the base every 1 000 pages)
        assertTrue("${s.diskBytes} octets", s.diskBytes < 8L * 1024 * 1024)
        assertEquals(1, store().size)
        assertEquals("le dernier état gardé (non lu)", false, store().get("btih:1")!!.read)
    }

    @Test fun fx26LiveOriginsEnterTheFluxOnlyWhenTurnedOn() {
        val live = fr.lillite.partage.core.LiveFeed()
        val hash = "0123456789abcdef0123456789abcdef01234567"
        live.addAll(fr.lillite.partage.core.FeedOrigin.DHT, listOf(
            fr.lillite.partage.core.SearchHit("Film 2026 1080p", 5_000, "magnet:?xt=urn:btih:$hash", fr.lillite.partage.core.NetworkId.BITTORRENT, "DHT",
                id = fr.lillite.partage.core.ContentId.BtInfoHash(hash)),
        ), at = now)
        live.addAll(fr.lillite.partage.core.FeedOrigin.KAD, listOf(
            fr.lillite.partage.core.SearchHit("Album.flac", 9_000, "ed2k://|file|Album.flac|9000|0123456789abcdef0123456789abcdef|/", fr.lillite.partage.core.NetworkId.KAD, "Kad",
                id = fr.lillite.partage.core.ContentId.Ed2kHash("0123456789abcdef0123456789abcdef")),
        ), at = now)
        var on = emptySet<String>()
        val hub = FeedHub(store(), FeedBook(tmp.root.resolve("flux.json"))) { listOf(LiveFeedConnector(live, { on })) }
        hub.collect()
        assertEquals("rien sans choix de l'utilisateur", 0, hub.store.size)
        on = setOf("DHT")
        hub.collect()
        assertEquals(1, hub.store.size)
        val it = hub.store.query(FeedFilter(), FeedSort.DATE).single()
        assertEquals("btih:$hash", it.key)
        assertEquals("direct:DHT", it.seen.single().sourceId)
        on = setOf("DHT", "KAD")
        hub.collect()
        assertEquals(2, hub.store.size)
        assertEquals(FeedNetwork.ED2K, hub.store.query(FeedFilter(networks = setOf(FeedNetwork.ED2K)), FeedSort.DATE).single().network)
        assertEquals(2, hub.sources().size)
        assertEquals("sources inconnues, pas zéro", -1, hub.store.query(FeedFilter(), FeedSort.DATE).first().seeders)
    }

    @Test fun fx26WhatTheLiveFeedSawBeforeTheSwitchStaysOut() {
        val live = fr.lillite.partage.core.LiveFeed()
        live.addAll(fr.lillite.partage.core.FeedOrigin.DHT, listOf(
            fr.lillite.partage.core.SearchHit("Ancien", 1, "magnet:?xt=urn:btih:" + "1".repeat(40), fr.lillite.partage.core.NetworkId.BITTORRENT, "DHT"),
        ), at = now - 60_000)
        live.addAll(fr.lillite.partage.core.FeedOrigin.DHT, listOf(
            fr.lillite.partage.core.SearchHit("Nouveau", 1, "magnet:?xt=urn:btih:" + "2".repeat(40), fr.lillite.partage.core.NetworkId.BITTORRENT, "DHT"),
        ), at = now)
        val hub = FeedHub(store(), FeedBook(tmp.root.resolve("flux.json"))) {
            listOf(LiveFeedConnector(live, { setOf("DHT") }, { mapOf("DHT" to now - 1_000) }))
        }
        hub.collect()
        assertEquals(listOf("Nouveau"), hub.store.query(FeedFilter(), FeedSort.DATE).map { it.title })
    }

    /** RS-79: a torrent first stored by its name alone takes its full title and size when they come; a removed one is gone for good. */
    @Test fun rs79NameOnlyIsCompletedThenAPrivateOneIsForgotten() {
        val s = store()
        val mark = fr.lillite.partage.core.NAME_ONLY_MARK
        s.add(listOf(item("Film$mark", hash = "ab01", size = 0)))
        s.add(listOf(item("Film 1080p", "b", hash = "ab01", size = 4_000)))
        val got = s.get("btih:ab01")!!
        assertEquals("Film 1080p", got.title)
        assertEquals(4_000L, got.size)
        // a complete title is never replaced by a later one
        s.add(listOf(item("Autre titre", "c", hash = "ab01", size = 5)))
        assertEquals("Film 1080p", s.get("btih:ab01")!!.title)
        s.setFavorite("btih:ab01", true)
        assertTrue(s.remove("btih:ab01"))
        assertNull("même en favori", s.get("btih:ab01"))
        assertNull("oublié aussi sur le disque", store().get("btih:ab01"))
        assertFalse(s.remove("btih:ab01"))
    }
}
