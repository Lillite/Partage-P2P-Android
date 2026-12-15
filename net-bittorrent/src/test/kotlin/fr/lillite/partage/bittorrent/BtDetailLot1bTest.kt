package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lot 1b, the engine side of the torrent detail and the add window (LB-1 to LB-29). */
class BtDetailLot1bTest {
    private val leaves = listOf(
        BtFileTree.Leaf(0, "Série/Saison 1/E01.mkv", 700, 700, FilePriority.NORMAL),
        BtFileTree.Leaf(1, "Série/Saison 1/E01.srt", 10, 10, FilePriority.NORMAL),
        BtFileTree.Leaf(2, "Série/Saison 2/E01.mkv", 900, 0, FilePriority.SKIP),
        BtFileTree.Leaf(3, "Série/lisez-moi.nfo", 1, 1, FilePriority.HIGH),
    )

    @Test fun lb1TreeHasFoldersSizesAndChecks() {
        val root = BtFileTree.build(leaves)
        val serie = root.folders.single()
        assertEquals("Série", serie.path)
        assertEquals(1611L, serie.size)
        assertEquals(711L, serie.wantedSize)
        assertEquals(BtFileTree.Check.SOME, serie.check)
        val s1 = serie.folders.first { it.name == "Saison 1" }
        assertEquals(BtFileTree.Check.ALL, s1.check)
        assertEquals(BtFileTree.Check.NONE, serie.folders.first { it.name == "Saison 2" }.check)
        // closed folders hide their files; opening shows them, folders first
        assertEquals(listOf("d:Série"), BtFileTree.rows(root, emptySet()).map { it.key })
        val open = BtFileTree.rows(root, setOf("Série", "Série/Saison 1"))
        assertEquals(listOf("d:Série", "d:Série/Saison 1", "f:0", "f:1", "d:Série/Saison 2", "f:3"), open.map { it.key })
        assertEquals(listOf(0, 1, 2, 2, 1, 1), open.map { it.depth })
    }

    @Test fun lb1FilterByNameAndKindOpensWhatMatches() {
        val root = BtFileTree.build(leaves)
        val subs = BtFileTree.rows(root, emptySet(), query = "srt")
        assertEquals(listOf("d:Série", "d:Série/Saison 1", "f:1"), subs.map { it.key })
        val videos = BtFileTree.rows(root, emptySet(), kinds = setOf(BtFileTree.Kind.VIDEO)).mapNotNull { it.file?.index }
        assertEquals(listOf(0, 2), videos)
        assertEquals(BtFileTree.Kind.ARCHIVE, BtFileTree.Kind.of("a/film.r01"))
        assertEquals(BtFileTree.Kind.TEXT, BtFileTree.Kind.of("x.NFO"))
    }

    @Test fun lb1FolderBoxTicksEveryFileAndKeepsPriorities() {
        val root = BtFileTree.build(leaves)
        val prios = leaves.map { it.priority }
        val none = BtFileTree.withFolderChecked(prios, root.folders.single(), false)
        assertTrue(none.all { it == FilePriority.SKIP })
        val all = BtFileTree.withFolderChecked(prios, root.folders.single(), true)
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.NORMAL, FilePriority.NORMAL, FilePriority.HIGH), all)
    }

    @Test fun lb15FolderPriorityAppliesBelowOnly() {
        val root = BtFileTree.build(leaves)
        val s1 = root.folders.single().folders.first { it.name == "Saison 1" }
        val out = BtFileTree.withFolderPriority(leaves.map { it.priority }, s1, FilePriority.MAX)
        assertEquals(listOf(FilePriority.MAX, FilePriority.MAX, FilePriority.SKIP, FilePriority.HIGH), out)
    }

    @Test fun lb20SortsFilesAndFolders() {
        assertEquals(listOf(2, 0, 1, 3), BtFileTree.flat(leaves, BtFileTree.Sort.SIZE).map { it.index })
        assertEquals(listOf(3, 0, 1, 2), BtFileTree.flat(leaves, BtFileTree.Sort.PRIORITY).map { it.index })
        val byName = BtFileTree.flat(leaves, BtFileTree.Sort.NAME).map { it.name }
        assertEquals(byName.sortedWith(String.CASE_INSENSITIVE_ORDER), byName)
        val root = BtFileTree.build(leaves)
        val bySize = BtFileTree.rows(root, setOf("Série"), BtFileTree.Sort.SIZE).mapNotNull { it.folder?.name }
        assertEquals(listOf("Série", "Saison 2", "Saison 1"), bySize)
    }

    @Test fun lb2Lb3LayoutAndNameAsQbittorrent() {
        val multi = listOf("Album/01.flac", "Album/02.flac")
        val pad = listOf(false, false)
        // original, renamed: the top folder takes the new name
        assertEquals(mapOf(0 to "Mon album/01.flac", 1 to "Mon album/02.flac"), BtLayout.renames(multi, pad, "Album", "Mon album", BtLayout.Mode.ORIGINAL))
        assertTrue(BtLayout.renames(multi, pad, "Album", "", BtLayout.Mode.ORIGINAL).isEmpty())
        // no subfolder: the files leave their folder
        assertEquals(mapOf(0 to "01.flac", 1 to "02.flac"), BtLayout.renames(multi, pad, "Album", "", BtLayout.Mode.NO_SUBFOLDER))
        // single file: subfolder named after the torrent, the file renamed if asked
        val single = listOf("film.mkv")
        assertEquals(mapOf(0 to "film/film.mkv"), BtLayout.renames(single, listOf(false), "film.mkv", "", BtLayout.Mode.SUBFOLDER))
        assertEquals(mapOf(0 to "Le film.mkv"), BtLayout.renames(single, listOf(false), "film.mkv", "Le film.mkv", BtLayout.Mode.ORIGINAL))
        // files not under one folder: subfolder groups them
        assertEquals(mapOf(0 to "Lot/a.txt", 1 to "Lot/b.txt"), BtLayout.renames(listOf("a.txt", "b.txt"), pad, "Lot", "", BtLayout.Mode.SUBFOLDER))
        assertEquals("/sd/Download/Mon album/", BtLayout.preview("/sd/Download", multi, pad, "Album", "Mon album", BtLayout.Mode.ORIGINAL))
        // a name cannot climb out of the folder
        assertEquals(mapOf(0 to "x/01.flac", 1 to "x/02.flac"), BtLayout.renames(multi, pad, "Album", "x", BtLayout.Mode.ORIGINAL))
        // a typed « ../x » cannot climb out: the slash goes, the name stays inside the torrent
        assertEquals(mapOf(0 to "..x/01.flac", 1 to "..x/02.flac"), BtLayout.renames(multi, pad, "Album", "../x", BtLayout.Mode.ORIGINAL))
        // without a sub-folder the files land straight in the folder chosen
        assertEquals("/sd/", BtLayout.preview("/sd", multi, pad, "Album", "", BtLayout.Mode.NO_SUBFOLDER))
        assertEquals("", BtRename.clean(".."))
    }

    @Test fun lb16FolderRenameMovesEveryFileBelow() {
        val paths = mapOf(0 to "Série/Saison 1/E01.mkv", 1 to "Série/Saison 1/E01.srt", 2 to "Série/Saison 2/E01.mkv")
        assertEquals(mapOf(0 to "Série/S1/E01.mkv", 1 to "Série/S1/E01.srt"), BtRename.folder(paths, "Série/Saison 1", "S1"))
        assertTrue(BtRename.folder(paths, "Série/Saison 1", "  ").isEmpty())
        assertTrue(BtRename.folder(paths, "Série/Saison 1", "..").isEmpty())
        assertEquals("a/b", BtRename.safePath("a/b"))
        assertNull(BtRename.safePath("a/../.."))
        assertNull(BtRename.safePath("/a"))
    }

    @Test fun lb23BatchRenameWithPreviewNumberingAndConflicts() {
        val paths = mapOf(0 to "S/ep.1.mkv", 1 to "S/ep.2.mkv")
        val plan = BtRename.batch(paths, "ep.", "Episode ", regex = false)
        assertNull(plan.problem)
        assertEquals(listOf("S/Episode 1.mkv", "S/Episode 2.mkv"), plan.changes.map { it.after })
        val regex = BtRename.batch(paths, "ep\\.(\\d)", "E0$1", regex = true)
        assertEquals(listOf("S/E01.mkv", "S/E02.mkv"), regex.changes.map { it.after })
        val numbered = BtRename.batch(paths, "", "", regex = false, numbering = "Partie #")
        assertEquals(listOf("S/Partie 1.mkv", "S/Partie 2.mkv"), numbered.changes.map { it.after })
        assertNotNull(BtRename.batch(paths, "ep\\.\\d", "x", regex = true).problem) // both become x.mkv
        assertNotNull(BtRename.batch(paths, "(", "x", regex = true).problem)
        assertNotNull(BtRename.batch(mapOf(0 to "a.mkv"), "a.mkv", "", regex = false).problem)
    }

    @Test fun lb23OnlyMatchedFilesChangeAndChainsAreRefused() {
        val paths = mapOf(0 to "S/ep.1.mkv", 1 to "S/ep.1.srt", 2 to "S/info.nfo")
        // numbering follows the matched files only, the .nfo is left alone
        val plan = BtRename.batch(paths, ".mkv", ".mkv", regex = false, numbering = "Épisode #")
        assertEquals(listOf(0), plan.changes.map { it.index })
        // numbering alone, without « Chercher »
        assertEquals(3, BtRename.batch(paths, "", "", regex = false, numbering = "F#").changes.size)
        // a file given the present name of another one is refused (libtorrent renames one at a time)
        val chain = mapOf(0 to "a/1.mkv", 1 to "a/2.mkv")
        assertNotNull(BtRename.batch(chain, "1", "2", regex = false).problem)
        // characters a FAT or exFAT card refuses, and a final dot, are taken out
        assertEquals("ab c", BtRename.clean("a:b* c?."))
    }

    @Test fun lb24ReportNeverShowsAPasskey() {
        assertEquals("udp://t.example", TorrentReport.trackerShown("udp://t.example:80/announce", false, false))
        assertEquals("https://t.example", TorrentReport.trackerShown("https://t.example/announce?passkey=abc123", false, false))
        assertEquals("tracker privé", TorrentReport.trackerShown("https://t.example/abc123/announce", true, false))
        assertTrue("abc123" in TorrentReport.trackerShown("https://t.example/announce?passkey=abc123", false, true))
    }

    @Test fun lb13LogLinesHaveUniqueKeys() {
        val log = TorrentLog()
        repeat(3) { log.add("a", "Tracker t : 5 pair(s)", time = 7) }
        assertEquals(3, log.of("a").map { it.seq }.toSet().size)
    }

    @Test fun lb18OriginalOrderIsKept() {
        val peers = listOf(peer("b:1", "x", 0, 0, 0f, ""), peer("a:1", "y", 9, 9, 0f, ""))
        assertEquals(listOf("b:1", "a:1"), PeerSort.apply(peers, PeerSort.By.ORIGINAL).map { it.address })
    }

    @Test fun lb22AverageUploadOverTheLastSamples() {
        val r = TorrentRates()
        r.sample("a", 0, 100, 0); r.sample("a", 0, 300, 1000)
        assertEquals(200L, r.averageUp("a"))
        assertEquals(0L, r.averageUp("absent"))
    }

    @Test fun lb28FileAvailabilityIsTheLowestOverItsPieces() {
        val spans = listOf(FileSpan(0, 150), FileSpan(150, 50), FileSpan(200, 0))
        val avail = intArrayOf(3, 1, 5)
        val out = BtFileTree.fileAvailability(spans, 100, avail) { it == 1 }
        assertEquals(2f, out[0]) // pieces 0 and 1: min(3, 1 + ours)
        assertEquals(2f, out[1])
        assertEquals(0f, out[2])
        assertEquals(-1f, BtFileTree.fileAvailability(spans, 100, IntArray(0)) { false }[0])
    }

    @Test fun lb13TorrentLogKeepsItsOwnLinesNewestFirst() {
        val log = TorrentLog(max = 3)
        log.add("a", "un", time = 1); log.add("a", "deux", error = true, time = 2); log.add("b", "autre", time = 3)
        log.add("a", "trois", time = 4); log.add("a", "quatre", time = 5)
        assertEquals(listOf("quatre", "trois", "deux"), log.of("a").map { it.text })
        assertEquals(listOf("deux"), log.of("a", errorsOnly = true).map { it.text })
        assertEquals(listOf("autre"), log.of("b").map { it.text })
        log.forget("a")
        assertTrue(log.of("a").isEmpty())
    }

    @Test fun lb12TorrentRatesBySecondThenByMinute() {
        val r = TorrentRates()
        var t = 0L
        repeat(130) { r.sample("a", 1000, 10, t); t += 1000 }
        assertEquals(TorrentRates.SECONDS, r.seconds("a").size)
        assertEquals(2, r.minutes("a").size)
        assertEquals(1000L, r.minutes("a").first().down)
        // an idle torrent keeps only its minutes
        repeat(TorrentRates.SECONDS) { r.sample("a", 0, 0, t); t += 1000 }
        assertTrue(r.seconds("a").isEmpty())
        assertTrue(r.minutes("a").isNotEmpty())
        r.keepOnly(emptySet())
        assertTrue(r.minutes("a").isEmpty())
    }

    private fun peer(addr: String, client: String, down: Int, up: Int, progress: Float, source: String, connection: String = "TCP", flags: String = "D U") =
        PeerRow(addr, client, flags, source, connection, "", progress, down, up, 0, 0)

    @Test fun lb18PeersSortFilterAndCard() {
        val peers = listOf(peer("1.1.1.1:1", "qBittorrent", 10, 0, 0.5f, "DHT"), peer("2.2.2.2:2", "Transmission", 0, 50, 1f, "tracker", "µTP"))
        assertEquals("2.2.2.2:2", PeerSort.apply(peers, PeerSort.By.RATE).first().address)
        assertEquals("1.1.1.1:1", PeerSort.apply(peers, PeerSort.By.DOWN).first().address)
        assertEquals("qBittorrent", PeerSort.apply(peers, PeerSort.By.CLIENT).first().client)
        assertEquals(1, PeerSort.apply(peers, PeerSort.By.RATE, "µtp").size)
        assertEquals(1, PeerSort.apply(peers, PeerSort.By.RATE, "FR") { if (it.address.startsWith("1.")) "France FR" else "" }.size)
        assertTrue(PeerSort.explain("D U E").all { ':' in it })
        assertEquals(3, PeerSort.explain("D U E").size)
    }

    @Test fun lb29SourcesCountedAndPrivateLocked() {
        val peers = listOf(peer("a", "x", 0, 0, 0f, "tracker, DHT"), peer("b", "x", 0, 0, 0f, "PEX"), peer("c", "x", 0, 0, 0f, "LSD, entrant"))
        assertEquals(PeerSources(tracker = 1, dht = 1, pex = 1, lsd = 1, incoming = 1), PeerSources.of(peers))
        assertFalse(TorrentSourceFlags(false, false, false, false, isPrivate = true).canChange)
        assertTrue(TorrentSourceFlags(true, true, true, false, isPrivate = false).canChange)
    }

    @Test fun lb22TimeLeftToTheRatio() {
        assertEquals(0L, secondsToRatio(uploaded = 200, downloaded = 100, size = 100, targetRatio = 2f, averageUpRate = 10))
        assertEquals(10L, secondsToRatio(uploaded = 100, downloaded = 100, size = 100, targetRatio = 2f, averageUpRate = 10))
        assertNull(secondsToRatio(100, 100, 100, 2f, 0))
        assertNull(secondsToRatio(100, 100, 100, 0f, 10))
        // added complete: the ratio counts against its size
        assertEquals(5L, secondsToRatio(0, 0, 50, 1f, 10))
    }

    @Test fun lb26SwarmViewOneLinePerPeer() {
        val have = BooleanArray(10) { it < 5 }
        val lines = SwarmView.of(listOf(peer("a", "x", 0, 0, 0.5f, "") to have, peer("b", "y", 0, 0, 1f, "") to BooleanArray(10) { true }), cells = 2)
        assertEquals(listOf("b", "a"), lines.map { it.address })
        assertEquals(listOf(1f, 0f), lines[1].cells.toList())
        assertEquals(1, SwarmView.of(List(50) { peer("p$it", "x", 0, 0, 0f, "") to have }, maxPeers = 1).size)
    }

    @Test fun lb24ReportHasEverythingAndMasksAddresses() {
        val t = BtTorrent(
            "ab", "Nom", fr.lillite.partage.core.TransferState.DOWNLOADING, 0.5f, 100, 50, 100, 1, 1, 1, 0, 3, 1, 10, 50, null, 0,
            "/sd", false, true, false, emptyList(), "", emptySet(), 0, 0, 0, 0, null,
        )
        val d = BtDetail(
            "ab", "ab", null, 16384, 10, 5, FloatArray(0), IntArray(0), 1f, 0, 0,
            listOf(FileRow(0, "Nom/a.mkv", 100, 50, FilePriority.NORMAL)), listOf(peer("203.0.113.45:6881", "qB", 0, 0, 0f, "DHT")),
            listOf(TrackerRow("udp://t.example:80/announce", 0, true, false, "", 0, null)), emptyList(), null,
        )
        val text = TorrentReport.text(t, d, null)
        listOf("Nom", "Nom/a.mkv", "t.example", "203.0.x.x", "Empreinte v1 : ab").forEach { assertTrue(it, it in text) }
        assertFalse("203.0.113.45" in text)
        assertTrue("203.0.113.45" in TorrentReport.text(t, d, null, withAddresses = true))
        assertEquals("2001:db8:…", TorrentReport.maskAddress("[2001:db8::1]:6881"))
    }

    @Test fun lb11TorrentFieldsReadFromTheFile() {
        val torrent = fr.lillite.partage.bittorrent.i2p.Bencode.encode(
            mapOf(
                "comment" to "Vu sur https://example.org", "created by" to "Partage P2P", "creation date" to 1_700_000_000L,
                "info" to mapOf("name" to "x", "piece length" to 16384, "pieces" to ByteArray(20), "length" to 1, "source" to "SRC"),
            ),
        )
        assertEquals(TorrentFields("Vu sur https://example.org", "Partage P2P", 1_700_000_000L, "SRC"), TorrentFields.of(torrent))
        assertEquals(TorrentFields(), TorrentFields.of(byteArrayOf(1, 2, 3)))
    }
}
