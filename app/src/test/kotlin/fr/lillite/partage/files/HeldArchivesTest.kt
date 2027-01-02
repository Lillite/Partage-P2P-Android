package fr.lillite.partage.files

import fr.lillite.partage.ArchiveAfter
import fr.lillite.partage.FilesSettings
import fr.lillite.partage.core.files.deleteTree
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
    private val gone = ArrayList<String>()
    private var reachable = true
    private fun letGo(paths: Set<String>): Boolean = reachable.also { if (it) gone += paths }
    private var used: Map<String, Boolean>? = mapOf(archive.absolutePath to false)
    private var settings = FilesSettings(deleteArchive = true)
    private var mine: Boolean? = true

    @After fun clean() { dir.deleteTree() }

    /** Un nouvel objet à chaque appel : comme après un redémarrage. */
    private fun held(trash: (File) -> Boolean = File::delete) = HeldArchives(list, { used }, { settings.archiveAfter(it) }, { letGo(it) }, { now }, { mine }, trash)

    @Test fun anArchiveOfATorrentWaitsUntilTheTorrentLeavesTheList() {
        held().unpacked(listOf(archive))
        held().sweep()
        assertTrue("toujours partagée", archive.exists())
        used = emptyMap()
        held().sweep()
        assertFalse(archive.exists())
        assertEquals("[]", list.readText())
    }

    /** PN-36 : celle que l'utilisateur avait avant d'ajouter le torrent reste, quel que soit le réglage. */
    @Test fun anArchiveTheUserHadBeforeStays() {
        mine = false
        for (choice in listOf(ArchiveAfter.WITH_TORRENT, ArchiveAfter.DELETE)) {
            settings = settings.copy(archivePublic = choice)
            used = mapOf(archive.absolutePath to false)
            held().unpacked(listOf(archive))
            // torrents illisibles à cet instant : décidé au passage suivant
            used = null
            held().unpacked(listOf(archive))
            used = mapOf(archive.absolutePath to false)
            held().sweep()
            used = emptyMap()
            held().sweep()
            assertTrue("$choice", archive.exists())
        }
    }

    /** PN-36 : le torrent est parti pendant l'extraction ; la réponse d'avant compte, et sans réponse l'archive reste. */
    @Test fun aTorrentGoneDuringTheUnpackingIsNotADoubt() {
        used = emptyMap()
        settings = settings.copy(archivePrivate = ArchiveAfter.WITH_TORRENT)
        mine = null
        for (before in listOf(false, null)) {
            held().unpacked(listOf(archive), private = true, brought = before)
            held().sweep()
            assertTrue("$before", archive.exists())
        }
        held().unpacked(listOf(archive), private = true, brought = true)
        assertFalse(archive.exists())
    }

    /** PN-36 : BitTorrent arrêté, on attend de savoir ; une archive notée par une ancienne version est vérifiée aussi. */
    @Test fun whoseAnArchiveIsIsAskedAgainUntilKnown() {
        mine = null
        held().unpacked(listOf(archive))
        held().sweep()
        mine = true
        held().sweep()
        used = emptyMap()
        mine = null
        held().sweep()
        assertFalse("apportée par son torrent, parti depuis", archive.exists())

        archive.writeText("zip")
        used = mapOf(archive.absolutePath to true)
        list.writeText("""[{"path":"${archive.absolutePath}","size":${archive.length()},"date":${archive.lastModified()},"private":true}]""")
        mine = false
        held().sweep()
        used = emptyMap()
        held().sweep()
        assertTrue("à l'utilisateur", archive.exists())
    }

    /** PN-36 : le torrent est dirigé vers une copie de l'utilisateur, du même nom et de la même taille. */
    @Test fun aCopyFoundElsewhereMayBeTheUsers() {
        held().unpacked(listOf(archive))
        val copy = File(dir, "ailleurs/pack.zip").apply { parentFile!!.mkdirs() }.apply { writeText("zip") }
        archive.delete()
        used = mapOf(copy.absolutePath to false)
        mine = false
        held().sweep()
        used = emptyMap()
        held().sweep()
        assertTrue(copy.exists())
    }

    @Test fun anArchiveNoTorrentUsesGoesAtOnce() {
        used = emptyMap()
        held().unpacked(listOf(archive))
        assertFalse(archive.exists())
    }

    @Test fun whenTheTorrentsCannotBeReadTheArchiveWaits() {
        used = null
        held().unpacked(listOf(archive))
        held().sweep()
        assertTrue("on ne sait pas encore si un torrent l'utilise", archive.exists())
        used = emptyMap()
        held().sweep()
        assertFalse(archive.exists())
    }

    @Test fun turningTheSettingOffKeepsTheArchivesForGood() {
        held().unpacked(listOf(archive))
        settings = settings.copy(archivePublic = ArchiveAfter.KEEP)
        held().sweep()
        used = emptyMap()
        held().sweep()
        assertTrue(archive.exists())
    }

    @Test fun anArchiveTheTrashRefusedIsTriedAgain() {
        held().unpacked(listOf(archive))
        used = emptyMap()
        held { false }.sweep()
        assertTrue(archive.exists())
        held().sweep()
        assertFalse(archive.exists())
    }

    @Test fun anArchiveWhoseTorrentIsMovedOrRenamedIsFollowed() {
        held().unpacked(listOf(archive))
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
        held().unpacked(listOf(archive))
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
        held().unpacked(listOf(archive))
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
        held().unpacked(listOf(archive))
        held().unpacked(listOf(private))
        used = emptyMap()
        held().sweep()
        assertTrue(archive.exists())
        assertFalse(private.exists())
    }

    @Test fun deletedAtOnceOnlyForTheKindChosen() {
        settings = FilesSettings(archivePublic = ArchiveAfter.DELETE)
        val private = File(dir, "prive.zip").apply { writeText("zip privé") }
        used = mapOf(archive.absolutePath to false, private.absolutePath to true)
        held().unpacked(listOf(archive))
        held().unpacked(listOf(private))
        assertFalse(archive.exists())
        assertEquals("son torrent a cessé de l'utiliser d'abord", listOf(archive.absolutePath), gone)
        assertTrue(private.exists())
    }

    @Test fun aDeletionThatCannotBeDoneNowIsTriedAgain() {
        settings = FilesSettings(archivePublic = ArchiveAfter.DELETE)
        reachable = false
        held().unpacked(listOf(archive))
        assertTrue("jamais supprimée sous un torrent qui s'en sert", archive.exists())
        reachable = true
        held { false }.sweep()
        assertTrue(archive.exists())
        held().sweep()
        assertFalse(archive.exists())
    }

    @Test fun everyVolumeFollowsTheChoice() {
        val volumes = (1..3).map { File(dir, "film.part$it.rar").apply { writeText("volume $it") } }
        used = volumes.associate { it.absolutePath to true }
        held().unpacked(volumes)
        held().sweep()
        assertTrue(volumes.all { it.exists() })
        used = emptyMap()
        held().sweep()
        assertTrue(volumes.none { it.exists() })
    }

    @Test fun aTorrentRemovedDuringTheExtractionStillGivesItsChoice() {
        // réglage eMule allumé, mais les privés ne se suppriment jamais
        settings = FilesSettings(deleteArchive = true, archivePrivate = ArchiveAfter.KEEP)
        used = emptyMap()
        held().unpacked(listOf(archive), private = true)
        assertTrue(archive.exists())
        settings = FilesSettings()
        held().unpacked(listOf(archive), private = true)
        assertFalse(archive.exists())
    }

    @Test fun anArchiveUnpackedWhileTheTorrentsCannotBeReadFollowsTheChoiceLater() {
        settings = FilesSettings(archivePublic = ArchiveAfter.DELETE)
        val mine = File(dir, "emule.zip").apply { writeText("zip eMule") }
        used = null
        held().unpacked(listOf(archive))
        held().unpacked(listOf(mine))
        used = mapOf(archive.absolutePath to false)
        held().sweep()
        assertFalse(archive.exists())
        assertTrue("eMule : gardée, réglage d'origine", mine.exists())
        assertEquals("[]", list.readText())
    }

    @Test fun aLaterChoiceNeverCutsASharingInProgress() {
        held().unpacked(listOf(archive))
        settings = settings.copy(archivePublic = ArchiveAfter.DELETE)
        held().sweep()
        assertTrue(archive.exists())
    }

    @Test fun theOldSettingStillDecidesForPublicTorrentsAndEmule() {
        assertEquals(listOf(ArchiveAfter.KEEP, ArchiveAfter.KEEP), listOf(false, null).map { FilesSettings().archiveAfter(it) })
        assertEquals(listOf(ArchiveAfter.WITH_TORRENT, ArchiveAfter.DELETE), listOf(false, null).map { FilesSettings(deleteArchive = true).archiveAfter(it) })
    }
}
