package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Cahier CT (« Créer un torrent » depuis l'onglet Torrents), the parts that run without Android. */
class CreateTorrentWindowTest {
    @Test fun ct2OneWindowOpenedFromAnywhereAndClosed() {
        val w = CreateTorrentWindow()
        assertNull(w.open.value)
        w.open()
        assertNotNull(w.open.value)
        assertNull(w.open.value!!.source)
        w.close()
        assertNull(w.open.value)
        w.open("/s/Films", setOf("/s/Films/a.mkv"))
        assertEquals("/s/Films", w.open.value!!.source)
        assertEquals(setOf("/s/Films/a.mkv"), w.open.value!!.keep)
    }

    @Test fun ct7TheBannerReopensTheWindowAsItWas() {
        val w = CreateTorrentWindow()
        w.open("/s/Films")
        val first = w.open.value
        w.open() // banner touched while the window is open: nothing is lost
        assertEquals(first, w.open.value)
        w.open("/s/Music") // a new file chosen elsewhere: a new launch
        assertTrue(w.open.value!!.serial > first!!.serial)
    }

    @Test fun ct7TheBannerBringsBackTheLastFileAfterTheWindowWasClosed() {
        val w = CreateTorrentWindow()
        w.open("/s/Films", setOf("/s/Films/a.mkv"))
        w.close()
        w.open(resume = true)
        assertEquals("/s/Films", w.open.value!!.source)
        assertEquals(setOf("/s/Films/a.mkv"), w.open.value!!.keep)
        w.close()
        w.open() // the Torrents menu: a blank form
        assertNull(w.open.value!!.source)
    }

    @Test fun ct6AFileOfTheAppItselfIsNeverShared() {
        val own = listOf("/data/user/0/fr.lillite.partage", "/storage/emulated/0/Android/data/fr.lillite.partage")
        assertTrue(SharedPaths.isPrivateToApp("/data/user/0/fr.lillite.partage/shared_prefs/x.xml", own))
        assertTrue(SharedPaths.isPrivateToApp("/data/user/0/fr.lillite.partage", own))
        assertTrue(SharedPaths.isPrivateToApp("/storage/emulated/0/Android/data/fr.lillite.partage/files/a", own))
        assertFalse(SharedPaths.isPrivateToApp("/data/user/0/fr.lillite.partagex/a", own))
        assertFalse(SharedPaths.isPrivateToApp("/storage/emulated/0/Download/a.mkv", own))
    }

    @Test fun ct9AHugeFolderIsCutAndSaidSo() {
        val root = kotlin.io.path.createTempDirectory("ctbig").toFile()
        repeat(12) { File(root, "f$it.txt").writeText("x") }
        val l = listForCreationEx(root, skipHidden = true, limit = 10)
        assertEquals(10, l.files.size)
        assertTrue(l.truncated)
        assertTrue(l.isFolder)
        assertTrue(l.readable)
        assertFalse(listForCreationEx(root, skipHidden = true, limit = 12).truncated)
        assertFalse(listForCreationEx(File(root, "absent"), skipHidden = true).readable)
    }

    @Test fun ct21LastChoicesComeBackButNotTheFileNorTheComment() {
        val m = CreateTorrentMemory(trackers = "udp://t.example:1/announce", version = "V2", pieceSize = 1 shl 20, isPrivate = true, sourceTag = "S", superSeeding = true, tags = "a, b")
        assertEquals(m, CreateTorrentMemory.fromJson(m.toJson()))
        val names = CreateTorrentMemory::class.java.declaredFields.map { it.name }
        assertFalse(names.any { it.contains("comment", ignoreCase = true) })
        assertFalse(names.any { it == "path" || it == "file" })
        assertEquals(CreateTorrentMemory(), CreateTorrentMemory.fromJson(null))
        assertEquals(CreateTorrentMemory(), CreateTorrentMemory.fromJson("{pas du json"))
        assertEquals("x", CreateTorrentMemory.fromJson("""{"trackers":"x","inconnu":1}""").trackers)
    }

    @Test fun ct21DefaultsMatchTheScreenBeforeThisChange() {
        val d = CreateTorrentMemory()
        assertEquals("HYBRID", d.version)
        assertEquals(0, d.pieceSize)
        assertTrue(d.seed)
        assertTrue(d.publicTrackers)
        assertTrue(d.skipHidden)
        assertFalse(d.isPrivate)
        assertEquals("Partage P2P", d.creator)
        assertTrue(d.creationDate)
    }

    @Test fun ct8AndCt6RealPathsOfAndroidStorageDocuments() {
        val primary = "/storage/emulated/0"
        assertEquals("/storage/emulated/0/Download/a.mkv", SharedPaths.fromDocumentId("primary:Download/a.mkv", primary))
        assertEquals("/storage/emulated/0", SharedPaths.fromDocumentId("primary:", primary))
        assertEquals("/storage/1234-ABCD/Films", SharedPaths.fromDocumentId("1234-ABCD:Films", primary))
        assertEquals("/storage/emulated/0/Download/x.iso", SharedPaths.fromDocumentId("raw:/storage/emulated/0/Download/x.iso", primary))
        // providers without real files: no path, the screen says so
        assertNull(SharedPaths.fromDocumentId("msf:42", primary))
        assertNull(SharedPaths.fromDocumentId("document/123", primary))
        assertNull(SharedPaths.fromDocumentId("raw:relative", primary))
    }

    @Test fun entriesAreLabelledAsTheCahierSays() {
        assertEquals("Créer un torrent", CreateTorrentWindow.Entry.TORRENTS_MENU.label)
        assertEquals("Créer un torrent", CreateTorrentWindow.Entry.HOME.label)
        assertEquals("Créer un torrent", CreateTorrentWindow.Entry.ICON_SHORTCUT.label)
        assertEquals("Créer un torrent avec ces fichiers", CreateTorrentWindow.Entry.SHARE_SHEET.label)
    }

    @Test fun listingForCreationSkipsHiddenOnlyWhenAsked() {
        val root = kotlin.io.path.createTempDirectory("ct").toFile()
        File(root, "a.txt").writeText("aa")
        File(root, ".h").writeText("h")
        File(root, ".dir").mkdirs(); File(root, ".dir/b.txt").writeText("b")
        File(root, "sub").mkdirs(); File(root, "sub/c.txt").writeText("ccc")
        val shown = listForCreation(root, skipHidden = true).map { it.first.removePrefix(root.absolutePath + "/") }
        assertEquals(listOf("a.txt", "sub/c.txt"), shown)
        assertEquals(4, listForCreation(root, skipHidden = false).size)
        val single = listForCreation(File(root, "a.txt"), skipHidden = true)
        assertEquals(listOf(File(root, "a.txt").absolutePath to 2L), single)
    }

    /** CF-26: Android gives an app's private folder several names; none of them is a file to send. */
    @Test
    fun placesOfAndroidAreNeverFilesToShare() {
        listOf(
            "/data/data/fr.lillite.partage/files/x", "/data/user/0/fr.lillite.partage/files/x", "/data/user_de/0/fr.lillite.partage/x",
            "/data_mirror/data_ce/null/0/fr.lillite.partage/x", "/mnt/expand/0f-1a/user/0/fr.lillite.partage/x", "/proc/self/maps",
        ).forEach { assertTrue(it, SharedPaths.isSystemPlace(it)) }
        listOf("/storage/emulated/0/Download/a.mkv", "/storage/1234-ABCD/data/a", "/mnt/expand/0f-1a/media/0/a.mkv", "/database/a")
            .forEach { assertFalse(it, SharedPaths.isSystemPlace(it)) }
    }
}
