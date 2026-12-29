package fr.lillite.partage.files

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
    private var used: Set<String>? = setOf(archive.absolutePath)

    @After fun clean() { dir.deleteRecursively() }

    /** Un nouvel objet à chaque appel : comme après un redémarrage. */
    private fun held(trash: (File) -> Boolean = File::delete) = HeldArchives(list, { used }, { now }, trash)

    @Test fun anArchiveOfATorrentWaitsUntilTheTorrentLeavesTheList() {
        held().unpacked(archive)
        held().sweep(wanted = true)
        assertTrue("toujours partagée", archive.exists())
        used = emptySet()
        held().sweep(wanted = true)
        assertFalse(archive.exists())
        assertEquals("[]", list.readText())
    }

    @Test fun anArchiveNoTorrentUsesGoesAtOnce() {
        used = emptySet()
        held().unpacked(archive)
        assertFalse(archive.exists())
    }

    @Test fun whenTheTorrentsCannotBeReadTheArchiveWaits() {
        used = null
        held().unpacked(archive)
        held().sweep(wanted = true)
        assertTrue("on ne sait pas encore si un torrent l'utilise", archive.exists())
        used = emptySet()
        held().sweep(wanted = true)
        assertFalse(archive.exists())
    }

    @Test fun turningTheSettingOffKeepsTheArchivesForGood() {
        held().unpacked(archive)
        held().sweep(wanted = false)
        used = emptySet()
        held().sweep(wanted = true)
        assertTrue(archive.exists())
    }

    @Test fun anArchiveTheTrashRefusedIsTriedAgain() {
        held().unpacked(archive)
        used = emptySet()
        held { false }.sweep(wanted = true)
        assertTrue(archive.exists())
        held().sweep(wanted = true)
        assertFalse(archive.exists())
    }

    @Test fun anArchiveWhoseTorrentIsMovedOrRenamedIsFollowed() {
        held().unpacked(archive)
        val moved = File(File(dir, "Films").apply { mkdirs() }, "pack propre.zip")
        assertTrue(archive.renameTo(moved))
        // pendant le déplacement, le fichier n'est nulle part
        held().sweep(wanted = true)
        used = setOf(moved.absolutePath)
        held().sweep(wanted = true)
        assertTrue(moved.exists())
        used = emptySet()
        held().sweep(wanted = true)
        assertFalse(moved.exists())
    }

    @Test fun anotherFileWithTheSameNameIsNeverTouched() {
        held().unpacked(archive)
        used = emptySet()
        archive.writeText("un autre fichier, téléchargé ailleurs")
        held().sweep(wanted = true)
        assertTrue(archive.exists())
        // oublié au bout d'une semaine
        now += 8 * 24 * 3_600_000L
        held().sweep(wanted = true)
        assertEquals("[]", list.readText())
    }

    @Test fun anArchiveTakenBackFromTheTrashIsKept() {
        held().unpacked(archive)
        used = emptySet()
        held().forget(archive.absolutePath)
        held().sweep(wanted = true)
        assertTrue(archive.exists())
    }
}
