package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Lot 3a, the pure side of organising downloads (LC-1 to LC-22). */
class BtOrganizeTest {
    @Test fun lc4PatternsSkipMatchedFilesOnly() {
        val paths = listOf("Film/Film.mkv", "Film/Sample/sample.mkv", "Film/lisez-moi.url", "Film/Extras/making.mkv")
        val all = List(4) { FilePriority.NORMAL }
        val out = ExcludePatterns.apply(paths, all, listOf("*sample*", "*.url", "*/Extras/*"))
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.SKIP, FilePriority.SKIP, FilePriority.SKIP), out)
        // an empty list changes nothing
        assertEquals(all, ExcludePatterns.apply(paths, all, emptyList()))
        assertTrue(ExcludePatterns.matches("a/SETUP.EXE", listOf("*.exe")))
    }

    @Test fun lc12FakesAndTrapsAreSeen() {
        val fake = FakeCheck.check("Film.2024.1080p.BluRay", listOf("Film.2024.1080p.mkv.exe" to 2_000_000L, "Mot de passe.txt" to 10L))
        assertTrue(fake.any { it.danger && "mkv.exe" in it.text })
        assertTrue(fake.any { "mot de passe" in it.text })
        assertTrue(fake.any { "trop petite" in it.text })
        val archive = FakeCheck.check("Série S01 1080p WEB-DL", listOf("serie.rar" to 4_000_000_000L))
        assertTrue(archive.any { "archive" in it.text })
        assertTrue(FakeCheck.check("Album FLAC", listOf("01.flac" to 30_000_000L)).isEmpty())
    }

    @Test fun lc16SfvAndMd5AreChecked() {
        val dir = createTempDirectory()
        File(dir, "a.bin").writeBytes("bonjour".toByteArray())
        val crc = ChecksumFiles.crc32(File(dir, "a.bin"))
        val md5 = ChecksumFiles.md5(File(dir, "a.bin"))
        val sfv = ChecksumFiles.parseSfv(listOf("; commentaire", "a.bin $crc", "absent.bin 00000000", "").joinToString("\n"))
        val r = ChecksumFiles.verify(dir, sfv)
        assertEquals(listOf(true, null), r.map { it.ok })
        val bad = ChecksumFiles.verify(dir, ChecksumFiles.parseMd5("${"0".repeat(32)} *a.bin\n$md5  a.bin"))
        assertEquals(listOf(false, true), bad.map { it.ok })
        // a .nfo drawing in code page 437
        assertEquals("█", ChecksumFiles.nfoText(byteArrayOf(0xDB.toByte())))
    }

    @Test fun lc17ZipContentsFromItsEndOnly() {
        val bytes = ByteArrayOutputStream().also { b ->
            ZipOutputStream(b).use { z ->
                listOf("Dossier/a.txt" to 3000, "b.mkv" to 50_000).forEach { (n, size) ->
                    z.putNextEntry(ZipEntry(n)); z.write(ByteArray(size) { (it % 7).toByte() }); z.closeEntry()
                }
            }
        }.toByteArray()
        val tail = bytes.copyOfRange(maxOf(0, bytes.size - 160), bytes.size)
        val list = PartialZip.list(tail, bytes.size.toLong())
        assertNotNull(list)
        assertEquals(listOf("Dossier/a.txt", "b.mkv"), list!!.map { it.name })
        assertEquals(50_000L, list[1].size)
        // too short a tail: no guess
        assertNull(PartialZip.list(bytes.copyOfRange(bytes.size - 30, bytes.size), bytes.size.toLong()))
    }

    @Test fun lc14Lc22MagnetSources() {
        val m = "magnet:?xt=urn:btih:${"a".repeat(40)}&xs=https%3A%2F%2Fsite.example%2Ft.torrent&xs=http%3A%2F%2Fplain.example%2Fx&as=https%3A%2F%2Fcdn.example%2Ff.iso"
        val s = MagnetSources.of(m)
        assertEquals(listOf("https://site.example/t.torrent"), s.exact)
        assertEquals(listOf("https://cdn.example/f.iso"), s.acceptable)
        assertTrue(MagnetSources.allowed("https://site.example/t.torrent", false, emptyList()))
        // private: only its own tracker's host
        assertFalse(MagnetSources.allowed("https://site.example/t.torrent", true, listOf("https://tracker.example/announce")))
        assertTrue(MagnetSources.allowed("https://tracker.example/dl/1.torrent", true, listOf("https://tracker.example/announce")))
    }

    @Test fun lc19FilesOneAfterTheOther() {
        val cur = listOf(FilePriority.NORMAL, FilePriority.SKIP, FilePriority.NORMAL, FilePriority.NORMAL, FilePriority.NORMAL, FilePriority.NORMAL)
        val out = FileOrder.priorities(cur, listOf(5, 1, 0, 2, 3))
        assertEquals(FilePriority.MAX, out[5])
        assertEquals(FilePriority.SKIP, out[1])
        assertEquals(FilePriority.HIGH, out[0])
        assertEquals(FilePriority.NORMAL, out[2])
        assertEquals(FilePriority.LOW, out[3])
        assertEquals(FilePriority.NORMAL, out[4]) // not in the order: unchanged
    }

    @Test fun lc20ShareLimitsWithInactivity() {
        val l = ShareLimits.Limits(ratio = 2f, inactiveMinutes = 30)
        assertNull(ShareLimits.reached(l, 1f, 100, 60))
        assertEquals("ratio de 2.0 atteint", ShareLimits.reached(l, 2.5f, 100, 60))
        assertEquals("aucun envoi depuis 30 min", ShareLimits.reached(l, 1f, 100, 1800))
    }

    @Test fun lc10AllDoneOnlyWhenNothingDownloads() {
        assertFalse(AllDone.done(emptyList(), false))
        assertFalse(AllDone.done(listOf(TransferState.DOWNLOADING, TransferState.FINISHED), false))
        assertTrue(AllDone.done(listOf(TransferState.SEEDING, TransferState.FINISHED), false))
        assertFalse(AllDone.done(listOf(TransferState.SEEDING, TransferState.FINISHED), true))
    }

    @Test fun lc9RulesByTrackerTagAndNameNeverAddSources() {
        val rules = listOf(
            BtRule("Linux", nameContains = "ubuntu", setCategory = "Linux", addTags = setOf("iso")),
            BtRule("Lent", trackerContains = "tracker.example", uploadLimitKib = 100, endAction = EndAction.PAUSE),
            BtRule("Vide"),
        )
        val (o, end) = BtRule.apply(rules, AddOptions(), listOf("udp://tracker.example:80/announce"), "ubuntu-24.04.iso")
        assertEquals("Linux", o.category)
        assertEquals(setOf("iso"), o.tags)
        assertEquals(100 * 1024, o.uploadLimit)
        assertEquals(EndAction.PAUSE, end)
        // a rule without condition never applies
        assertFalse(BtRule("Vide").matches(emptyList(), "x", emptySet(), ""))
        // nothing in AddOptions adds a tracker or a web seed: the rule cannot touch the sources
        assertEquals(AddOptions().renames, o.renames)
    }

    @Test fun lc1WatchedFileTakenOnceStable() {
        val a = mapOf("a.torrent" to (100L to 1L), "b.torrent" to (50L to 1L), "c.txt" to (5L to 1L))
        val b = mapOf("a.torrent" to (100L to 1L), "b.torrent" to (80L to 2L), "c.txt" to (5L to 1L))
        assertEquals(listOf("a.torrent"), WatchFolder.stable(a, b))
        assertEquals(listOf("magnet:?xt=urn:btih:x"), WatchFolder.magnets(listOf("# lien", "magnet:?xt=urn:btih:x", "", "").joinToString("\n")))
    }

    @Test fun lc3SubCategoryFolders() {
        val folders = mapOf("Films" to "/sd/Films")
        assertEquals("/sd/Films", CategoryFolders.folderFor("Films", folders))
        assertEquals("/sd/Films/4K", CategoryFolders.folderFor("Films/4K", folders))
        assertNull(CategoryFolders.folderFor("Musique", folders))
    }

    @Test fun lc5PartSuffixRoundTrip() {
        assertEquals("a/b.mkv.!pp", PartSuffix.add("a/b.mkv"))
        assertEquals("a/b.mkv.!pp", PartSuffix.add("a/b.mkv.!pp"))
        assertEquals("a/b.mkv", PartSuffix.remove("a/b.mkv.!pp"))
    }

    @Test fun lc13PresetFillsTheAddOptions() {
        val p = BtAddPreset("Films", folder = "/x/Films", category = "Films", tags = setOf("hd"), startPaused = true, downloadLimitKib = 100, ratioTarget = 2f, stopCondition = StopCondition.CHECKED, endAction = EndAction.PAUSE)
        val o = p.applyTo(AddOptions(tags = setOf("a")))
        assertEquals("/x/Films", o.savePath)
        assertEquals("Films", o.category)
        assertEquals(setOf("a", "hd"), o.tags)
        assertTrue(o.startPaused)
        assertEquals(100 * 1024, o.downloadLimit)
        assertEquals(2f, o.ratioTarget)
        assertEquals(StopCondition.CHECKED, o.stopCondition)
        assertEquals(EndAction.PAUSE, o.endAction)
        // an empty preset changes nothing
        assertEquals(AddOptions(category = "c"), BtAddPreset("vide").applyTo(AddOptions(category = "c")))
    }

    @Test fun lc8RuleEndActionReachesTheTorrent() {
        val (o, end) = BtRule.apply(listOf(BtRule("fin", nameContains = "Linux", endAction = EndAction.SUPER_SEED)), AddOptions(), emptyList(), "Linux ISO")
        assertEquals(EndAction.SUPER_SEED, end)
        assertEquals(EndAction.SUPER_SEED, o.endAction)
    }

    @Test fun lc20OnlyAnotherActionThanPauseTakesOverTheGeneralLimits() {
        assertFalse(BtOrganizeSettings().customLimitAction)
        assertFalse(BtOrganizeSettings(limitAction = EndAction.NOTHING).customLimitAction)
        assertTrue(BtOrganizeSettings(limitAction = EndAction.REMOVE).customLimitAction)
    }

    @Test fun lc23SettingsAreKeptAndOldOnesStillRead() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val org = BtOrganizeSettings(
            incompleteFolder = "/inc", excludePatterns = listOf("*.exe"), partSuffix = true, finishAction = EndAction.REMOVE,
            allDone = AllDone.Mode.QUIT, watchFolders = listOf("/w"), categoryFolders = mapOf("Films" to "/f"),
            rules = listOf(BtRule("r", tag = "t", endAction = EndAction.PAUSE)), presets = listOf(BtAddPreset("p", stopCondition = StopCondition.METADATA)),
        )
        val bt = BtSettings(organize = org)
        assertEquals(org, json.decodeFromString(BtSettings.serializer(), json.encodeToString(BtSettings.serializer(), bt)).organize)
        // settings saved before the lot 3a: the defaults (folders, rules and actions off)
        assertEquals(BtOrganizeSettings(), json.decodeFromString(BtSettings.serializer(), "{}").organize)
    }

    @Test fun lc4FolderPatternMatchesAtAnyDepth() {
        assertTrue(ExcludePatterns.matches("Film/Extras/making.mkv", listOf("Extras/")))
        assertTrue(ExcludePatterns.matches("Film/Sample/x.mkv", listOf("sample/")))
        assertFalse(ExcludePatterns.matches("Film/Extras.mkv", listOf("Extras/")))
    }

    @Test fun lc19SevenLevelsOneFileAfterTheOther() {
        assertEquals(listOf(6, 7, 0, 5, 4), FileOrder.levels(listOf(4, 4, 0, 4, 4), listOf(1, 0, 2, 3, 4)))
        assertEquals(List(9) { maxOf(1, 7 - it) }, FileOrder.levels(List(9) { 4 }, (0 until 9).toList()))
    }

    private fun createTempDirectory(): File = kotlin.io.path.createTempDirectory("lc").toFile().apply { deleteOnExit() }
}
