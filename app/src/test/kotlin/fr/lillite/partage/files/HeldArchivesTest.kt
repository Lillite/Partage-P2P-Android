package fr.lillite.partage.files

import fr.lillite.partage.ArchiveAfter
import fr.lillite.partage.FilesSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** « Supprimer l'archive après extraction » ne casse pas le partage du torrent qui l'utilise. */
class HeldArchivesTest {
    private val dir: File = Files.createTempDirectory("archives").toFile()
    private val list = File(dir, "attente.txt")
    private val archive = File(dir, "pack.zip").apply { writeText("zip") }
    private var now = 1_000L
    private var used: Map<String, Boolean>? = mapOf(archive.absolutePath to false)
    private var settings = FilesSettings(deleteArchive = true)

    @After fun clean() { dir.deleteRecursively() }

    /** Un nouvel objet à chaque appel : comme après un redémarrage. */
    private fun held(trash: (File) -> Boolean = File::delete) = HeldArchives(list, { used }, { settings.archiveAfter(it) }, { now }, trash)

    @Test fun anArchiveOfATorrentWaitsUntilTheTorrentLeavesTheList() {
        held().unpacked(archive)
        held().sweep()
        assertTrue("toujours partagée", archive.exists())
        used = emptyMap()
        held().sweep()
        assertFalse(archive.exists())
        assertEquals("[]", list.readText())
    }

    @Test fun anArchiveNoTorrentUsesGoesAtOnce() {
        used = emptyMap()
        held().unpacked(archive)
        assertFalse(archive.exists())
    }

    @Test fun whenTheTorrentsCannotBeReadTheArchiveWaits() {
        used = null
        held().unpacked(archive)
        held().sweep()
        assertTrue("on ne sait pas encore si un torrent l'utilise", archive.exists())
        used = emptyMap()
        held().sweep()
        assertFalse(archive.exists())
    }

    @Test fun turningTheSettingOffKeepsTheArchivesForGood() {
        held().unpacked(archive)
        settings = settings.copy(archivePublic = ArchiveAfter.KEEP)
        held().sweep()
        used = emptyMap()
        held().sweep()
        assertTrue(archive.exists())
    }

    @Test fun anArchiveTheTrashRefusedIsTriedAgain() {
        held().unpacked(archive)
        used = emptyMap()
        held { false }.sweep()
        assertTrue(archive.exists())
        held().sweep()
        assertFalse(archive.exists())
    }

    @Test fun anArchiveWhoseTorrentIsMovedOrRenamedIsFollowed() {
        held().unpacked(archive)
        val moved = File(File(dir, "Films").apply { mkdirs() }, "pack propre.zip")
        assertTrue(archive.renameTo(moved))
        // pendant le déplacement, le fichier n'est nulle part
        held().sweep()
        used = mapOf(moved.absolutePath to false)
        held().sweep()
        assertTrue(moved.exists())
        used = emptyMap()
        held().sweep()
        assertFalse(moved.exists())
    }

    @Test fun anotherFileWithTheSameNameIsNeverTouched() {
        held().unpacked(archive)
        used = emptyMap()
        archive.writeText("un autre fichier, téléchargé ailleurs")
        held().sweep()
        assertTrue(archive.exists())
        // oublié au bout d'une semaine
        now += 8 * 24 * 3_600_000L
        held().sweep()
        assertEquals("[]", list.readText())
    }

    @Test fun anArchiveTakenBackFromTheTrashIsKept() {
        held().unpacked(archive)
        used = emptyMap()
        held().forget(archive.absolutePath)
        held().sweep()
        assertTrue(archive.exists())
    }

    @Test fun publicAndPrivateTorrentsFollowTheirOwnChoice() {
        // réglages d'origine : l'archive d'un torrent public reste, celle d'un privé attend le retrait du torrent
        settings = FilesSettings()
        val private = File(dir, "prive.zip").apply { writeText("zip privé") }
        used = mapOf(archive.absolutePath to false, private.absolutePath to true)
        held().unpacked(archive)
        held().unpacked(private)
        used = emptyMap()
        held().sweep()
        assertTrue(archive.exists())
        assertFalse(private.exists())
    }

    @Test fun deletedAtOnceOnlyForTheKindChosen() {
        settings = FilesSettings(archivePublic = ArchiveAfter.DELETE)
        val private = File(dir, "prive.zip").apply { writeText("zip privé") }
        used = mapOf(archive.absolutePath to false, private.absolutePath to true)
        held().unpacked(archive)
        held().unpacked(private)
        assertFalse(archive.exists())
        assertTrue(private.exists())
    }

    @Test fun anArchiveUnpackedWhileTheTorrentsCannotBeReadFollowsTheChoiceLater() {
        settings = FilesSettings(archivePublic = ArchiveAfter.DELETE)
        val mine = File(dir, "emule.zip").apply { writeText("zip eMule") }
        used = null
        held().unpacked(archive)
        held().unpacked(mine)
        used = mapOf(archive.absolutePath to false)
        held().sweep()
        assertFalse(archive.exists())
        assertTrue("eMule : gardée, réglage d'origine", mine.exists())
        assertEquals("[]", list.readText())
    }

    @Test fun aLaterChoiceNeverCutsASharingInProgress() {
        held().unpacked(archive)
        settings = settings.copy(archivePublic = ArchiveAfter.DELETE)
        held().sweep()
        assertTrue(archive.exists())
    }

    @Test fun theOldSettingStillDecidesForPublicTorrentsAndEmule() {
        assertEquals(listOf(ArchiveAfter.KEEP, ArchiveAfter.KEEP), listOf(false, null).map { FilesSettings().archiveAfter(it) })
        assertEquals(listOf(ArchiveAfter.WITH_TORRENT, ArchiveAfter.DELETE), listOf(false, null).map { FilesSettings(deleteArchive = true).archiveAfter(it) })
    }
}
