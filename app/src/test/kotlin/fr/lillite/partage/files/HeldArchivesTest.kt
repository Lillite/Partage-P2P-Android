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
    private val emule = File(dir, "eMule").apply { mkdirs() }
    private val list = File(dir, "attente.txt")
    private val archive = File(dir, "pack.zip").apply { writeText("zip") }
    private var used: Set<String>? = setOf(archive.absolutePath)

    @After fun clean() { dir.deleteRecursively() }

    /** Un nouvel objet à chaque appel : comme après un redémarrage. */
    private fun held(trash: (File) -> Boolean = File::delete) = HeldArchives(list, { used }, { emule }, trash)

    @Test fun anArchiveOfATorrentWaitsUntilTheTorrentLeavesTheList() {
        held().unpacked(archive)
        held().sweep(wanted = true)
        assertTrue("toujours partagée", archive.exists())
        used = emptySet()
        held().sweep(wanted = true)
        assertFalse(archive.exists())
        assertEquals("", list.readText())
    }

    @Test fun anArchiveNoTorrentUsesGoesAtOnce() {
        used = emptySet()
        held().unpacked(archive)
        assertFalse(archive.exists())
    }

    @Test fun withBitTorrentStoppedOnlyTheArchivesOfEmuleGoAtOnce() {
        used = null
        val own = File(emule, "jeu.zip").apply { writeText("zip") }
        held().unpacked(own)
        held().unpacked(archive)
        held().sweep(wanted = true)
        assertFalse(own.exists())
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
}
