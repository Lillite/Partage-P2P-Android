package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** LF-1 to LF-5: the files of qBittorrent, Transmission and µTorrent, read as those clients write them. */
class ImportFormatsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun torrent(name: String, files: List<Pair<String, Long>>? = null, private: Boolean = false): ByteArray {
        val info = linkedMapOf<String, Any>("name" to name, "piece length" to 16384L, "pieces" to ByteArray(20))
        if (files == null) info["length"] = 1000L else info["files"] = files.map { (p, l) -> mapOf("path" to p.split('/'), "length" to l) }
        if (private) info["private"] = 1L
        return Bencoding.encode(mapOf("announce" to "udp://tracker.example:1337/announce", "info" to info))
    }

    private fun id(t: ByteArray) = TorrentFiles.inspect(t).v1Hash!!

    @Test fun qbittorrentBackupIsReadWithItsLabelsLimitsAndQueue() {
        val dir = tmp.newFolder("BT_backup")
        val a = torrent("Alpha", listOf("Alpha/a.mkv" to (5L shl 20), "Alpha/a.nfo" to 100L))
        val b = torrent("Beta")
        File(dir, "${id(a)}.torrent").writeBytes(a)
        File(dir, "${id(b)}.torrent").writeBytes(b)
        File(dir, "${id(a)}.fastresume").writeBytes(Bencoding.encode(mapOf(
            "file-format" to "libtorrent resume file", "info-hash" to ByteArray(20), "save_path" to "/lt/path",
            "paused" to 1L, "auto_managed" to 0L, "file_priority" to listOf(4L, 0L),
            "added_time" to 1_700_000_000L, "completed_time" to 1_700_000_500L, "total_uploaded" to 42L,
            "qBt-savePath" to "C:\\Downloads", "qBt-category" to "Films", "qBt-tags" to listOf("hd", "fr"),
            "qBt-name" to "Mon alpha", "qBt-comment" to "note", "qBt-ratioLimit" to 2500L,
            "qBt-seedingTimeLimit" to 120L, "qBt-inactiveSeedingTimeLimit" to -2L, "qBt-firstLastPiecePriority" to 1L,
        )))
        File(dir, "${id(b)}.fastresume").writeBytes(Bencoding.encode(mapOf(
            "save_path" to "/home/u/dl", "paused" to 0L, "auto_managed" to 1L, "qBt-ratioLimit" to -2000L, "qBt-seedingTimeLimit" to -1L,
        )))
        File(dir, "queue").writeText("${id(b)}\n${id(a)}\n")
        File(dir, "orphan.fastresume").writeBytes(Bencoding.encode(mapOf("save_path" to "/x")))
        val scan = QbtBackup.scan(DiskImportFolder(dir))
        assertEquals(listOf(id(b), id(a)), scan.torrents.map { id(it.torrentBytes) })
        val alpha = scan.torrents[1]
        // libtorrent's « save_path » is where the data is now, not qBittorrent's final folder
        assertEquals("/lt/path", alpha.savePath)
        assertEquals("Films", alpha.category)
        assertEquals(setOf("hd", "fr"), alpha.tags)
        assertEquals("Mon alpha", alpha.name)
        assertEquals("note", alpha.comment)
        assertEquals(2.5f, alpha.ratioLimit!!, 0.001f)
        assertEquals(120, alpha.seedMinutes)
        assertNull(alpha.inactiveSeedMinutes)
        assertEquals(true, alpha.firstLast)
        assertTrue(alpha.paused)
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.SKIP), alpha.filePriorities)
        assertEquals(1_700_000_000L, alpha.addedAt)
        assertEquals(42L, alpha.uploaded)
        assertTrue(alpha.libtorrentResume != null)
        val beta = scan.torrents[0]
        assertEquals("/home/u/dl", beta.savePath)
        assertNull(beta.ratioLimit)
        assertEquals(0, beta.seedMinutes)
        assertFalse(beta.paused)
        assertEquals(1, scan.problems.size)
        assertEquals("orphan.fastresume", scan.problems.single().origin)
    }

    @Test fun anOldQbittorrentKeepsTheMetadataInsideTheResumeDataByteForByte() {
        val dir = tmp.newFolder("old")
        val t = torrent("Gamma")
        val info = Bencoding.decodeSpanned(t).raw("info")!!
        val resume = "d9:save_path4:/old4:info".toByteArray() + info + "e".toByteArray()
        File(dir, "${id(t)}.fastresume").writeBytes(resume)
        val scan = QbtBackup.scan(DiskImportFolder(dir))
        assertEquals(id(t), id(scan.torrents.single().torrentBytes))
    }

    @Test fun anExportedFastresumeReadsBackAsTheSameLabels() {
        val resume = Bencoding.encode(mapOf("save_path" to "/sdcard/Download", "info" to mapOf("x" to 1L), "comment" to "c", "qBt-old" to "gone", "file_priority" to listOf(1L, 4L, 0L)))
        val fast = QbtBackup.fastresume(resume, QbtBackup.Labels(name = "N", category = "Séries", tags = setOf("b", "a"), ratioLimit = 1.5f, seedMinutes = 0, firstLast = true, stopped = true))

        @Suppress("UNCHECKED_CAST")
        val m = Bencoding.decode(fast) as Map<String, Any>
        assertFalse("info" in m)
        assertFalse("comment" in m)
        assertFalse("qBt-old" in m)
        assertEquals("/sdcard/Download", Bencoding.text(m["save_path"]))
        assertEquals(1500L, m["qBt-ratioLimit"])
        assertEquals(-1L, m["qBt-seedingTimeLimit"])
        assertEquals(listOf("a", "b"), (m["qBt-tags"] as List<*>).map { Bencoding.text(it) })
        assertEquals(1L, m["paused"])
        assertEquals(0L, m["auto_managed"])
        // read back by the importer
        val dir = tmp.newFolder("rt")
        val t = torrent("Delta")
        File(dir, "${id(t)}.torrent").writeBytes(t)
        File(dir, "${id(t)}.fastresume").writeBytes(fast)
        val back = QbtBackup.scan(DiskImportFolder(dir)).torrents.single()
        assertEquals("Séries", back.category)
        // « low » is 1 for libtorrent, « normal » for qBittorrent: ours comes back as it was
        assertEquals(listOf(FilePriority.LOW, FilePriority.NORMAL, FilePriority.SKIP), back.filePriorities)
        assertEquals(1.5f, back.ratioLimit!!, 0.001f)
        assertEquals(0, back.seedMinutes)
        assertTrue(back.paused)
        assertEquals("N", back.name)
        assertEquals("a\nb\n", String(QbtBackup.queueFile(listOf("a", "b"))))
    }

    @Test fun transmissionResumeFilesAreReadInBothSpellings() {
        val dir = tmp.newFolder("transmission")
        File(dir, "resume").mkdirs()
        File(dir, "torrents").mkdirs()
        val t4 = torrent("Film", listOf("Film/f.mkv" to (8L shl 20), "Film/f.srt" to 10L, "Film/f.nfo" to 5L))
        val old = torrent("Vieux")
        File(dir, "torrents/${id(t4)}.torrent").writeBytes(t4)
        File(dir, "resume/${id(t4)}.resume").writeBytes(Bencoding.encode(mapOf(
            "destination" to "/var/lib/transmission/Downloads", "name" to "Film", "paused" to 1L,
            "added-date" to 1_600_000_000L, "done-date" to 1_600_000_900L, "uploaded" to 7L, "downloaded" to 9L,
            "labels" to listOf("films", "4k"), "dnd" to listOf(0L, 0L, 1L), "priority" to listOf(1L, -1L, 0L),
            "ratio-limit" to mapOf("ratio-limit" to "3.000000", "ratio-mode" to 1L),
            "idle-limit" to mapOf("idle-limit" to 30L, "idle-mode" to 1L),
            "speed-limit-down" to mapOf("speed-Bps" to 50_000L, "use-speed-limit" to 1L),
            "seeding-time-seconds" to 100L, "downloading-time-seconds" to 50L,
        )))
        File(dir, "torrents/Vieux.0123456789abcdef.torrent").writeBytes(old)
        File(dir, "resume/Vieux.0123456789abcdef.resume").writeBytes(Bencoding.encode(mapOf(
            "destination" to "/old", "added_date" to 1_500_000_000L, "ratio_limit" to mapOf("ratio_limit" to "1.0", "ratio_mode" to 2L),
        )))
        File(dir, "resume/lost.resume").writeBytes(Bencoding.encode(mapOf("destination" to "/x")))
        val scan = TransmissionImport.scan(DiskImportFolder(dir))
        assertEquals(2, scan.torrents.size)
        val v = scan.torrents[0]
        assertEquals("/old", v.savePath)
        assertEquals(1_500_000_000L, v.addedAt)
        assertEquals(0f, v.ratioLimit!!, 0f)
        val f = scan.torrents[1]
        assertEquals("/var/lib/transmission/Downloads", f.savePath)
        assertTrue(f.paused)
        assertEquals("films", f.category)
        assertEquals(setOf("films", "4k"), f.tags)
        assertEquals(listOf(FilePriority.HIGH, FilePriority.LOW, FilePriority.SKIP), f.filePriorities)
        assertEquals(3f, f.ratioLimit!!, 0.001f)
        assertEquals(30, f.inactiveSeedMinutes)
        assertEquals(50_000, f.downloadLimit)
        assertEquals(0, f.uploadLimit)
        assertEquals(150L, f.activeSeconds)
        assertNull(f.libtorrentResume)
        assertEquals("resume/lost.resume", scan.problems.single().origin)
    }

    @Test fun utorrentResumeDatGivesFolderLabelsStateAndRenamedRoot() {
        val dir = tmp.newFolder("utorrent")
        val multi = torrent("Album", listOf("Album/01.flac" to (30L shl 20), "Album/cover.jpg" to 10L))
        val single = torrent("film.mkv")
        File(dir, "Album.torrent").writeBytes(multi)
        File(dir, "film.mkv.torrent").writeBytes(single)
        File(dir, "resume.dat").writeBytes(Bencoding.encode(mapOf(
            ".fileguard" to "ABC", "rec" to mapOf("x" to 1L),
            "Album.torrent" to mapOf("path" to "D:\\Musique\\Album (2020)", "caption" to "Album", "label" to "musique",
                "started" to 0L, "prio" to byteArrayOf(8, 0), "added_on" to 1_400_000_000L, "uploaded" to 5L,
                "trackers" to listOf("udp://tracker.example:1337/announce", "http://autre.example/announce"),
            ),
            """C:\Users\x\AppData\Roaming\uTorrent\film.mkv.torrent""" to mapOf("path" to "D:\\Films\\film.mkv", "started" to 1L),
            "absent.torrent" to mapOf("path" to "D:\\x"),
        )))
        val scan = UTorrentImport.scan(DiskImportFolder(dir))
        val album = scan.torrents.first { it.origin == "Album.torrent" }
        assertEquals("D:/Musique", album.savePath)
        assertEquals("Album (2020)", album.rootName)
        assertEquals("musique", album.category)
        assertTrue(album.paused)
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.SKIP), album.filePriorities)
        assertEquals(listOf("http://autre.example/announce"), album.extraTrackers)
        val film = scan.torrents.first { it.origin == "film.mkv.torrent" }
        assertEquals("D:/Films", film.savePath)
        assertEquals("", film.rootName)
        assertFalse(film.paused)
        assertEquals("absent.torrent", scan.problems.single().origin)
    }

    @Test fun pathsAreMappedAndLayoutsLaidOnLibtorrentFiles() {
        val maps = listOf(PathMapping("C:\\Downloads", "/storage/emulated/0/Download"), PathMapping("/home/u", "/sdcard/u"))
        assertEquals("/storage/emulated/0/Download/Films", PathMapping.apply("c:\\downloads\\Films", maps))
        assertEquals("/sdcard/u/dl", PathMapping.apply("/home/u/dl", maps))
        // « /home/user » is not under « /home/u »
        assertEquals("/home/user", PathMapping.apply("/home/user", maps))
        assertEquals(listOf("/a", "/b"), PathMapping.commonRoots(listOf("/a", "/a/", "/b", "/a")))
        val p = ImportLayout.priorities(listOf(FilePriority.HIGH, FilePriority.SKIP), 3, setOf(1))
        assertEquals(listOf(FilePriority.HIGH, FilePriority.SKIP, FilePriority.SKIP), p)
        // a shorter list leaves the files after it at the normal priority, as libtorrent does
        assertEquals(listOf(FilePriority.HIGH, FilePriority.SKIP, FilePriority.NORMAL), ImportLayout.priorities(listOf(FilePriority.HIGH), 3, setOf(1)))
        assertEquals(mapOf(0 to "Nouveau/a.mkv", 2 to "Nouveau/b/c.srt"), ImportLayout.renames("Nouveau", listOf("Album/a.mkv", ".pad/1", "Album/b/c.srt"), setOf(1)))
        assertEquals(mapOf(0 to "autre.mkv"), ImportLayout.renames("autre.mkv", listOf("film.mkv"), emptySet()))
        assertEquals(emptyMap<Int, String>(), ImportLayout.renames("../x", listOf("a/b"), emptySet()))
        assertNull(DiskImportFolder(tmp.root).read("../outside", 10))
    }
}
