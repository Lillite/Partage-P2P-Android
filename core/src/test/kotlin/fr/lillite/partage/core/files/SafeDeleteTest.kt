package fr.lillite.partage.core.files

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** deleteTree erases a folder without ever following a link out of it. */
class SafeDeleteTest {
    private val top: File = Files.createTempDirectory("suppression-sure").toFile()

    /** The precious folder outside: it must come out of every test whole. */
    private val outside = File(top, "dehors").apply {
        mkdirs()
        File(this, "important.txt").writeText("à garder")
        File(this, "sous-dossier").mkdirs()
        File(this, "sous-dossier/autre.txt").writeText("à garder aussi")
    }

    @After fun clean() {
        top.deleteTree()
    }

    private fun link(at: File, to: File) {
        at.parentFile.mkdirs()
        Files.createSymbolicLink(at.toPath(), to.toPath())
    }

    private fun assertOutsideIntact() {
        assertEquals("à garder", File(outside, "important.txt").readText())
        assertEquals("à garder aussi", File(outside, "sous-dossier/autre.txt").readText())
    }

    @Test fun aLinkToAFolderOutsideIsRemovedButNeverFollowed() {
        val tree = File(top, "arbre").apply { mkdirs() }
        File(tree, "a/b").mkdirs()
        File(tree, "a/b/fichier.txt").writeText("x")
        link(File(tree, "a/vers-dehors"), outside)
        assertTrue(tree.deleteTree())
        assertFalse(Files.exists(tree.toPath(), LinkOption.NOFOLLOW_LINKS))
        assertOutsideIntact()
    }

    @Test fun theWineDriveThatPointsToTheRootOfTheMachineIsNotFollowed() {
        // Same shape as the eMule bench: <prefix>/dosdevices/z: -> "/" (here, the folder outside).
        val prefix = File(top, "wine").apply { mkdirs() }
        File(prefix, "drive_c/windows").mkdirs()
        link(File(prefix, "dosdevices/z:"), outside)
        link(File(prefix, "dosdevices/c:"), File(prefix, "drive_c"))
        assertTrue(prefix.deleteTree())
        assertFalse(prefix.exists())
        assertOutsideIntact()
    }

    @Test fun whenTheFolderItselfIsALinkOnlyTheLinkGoes() {
        val asLink = File(top, "lien")
        link(asLink, outside)
        assertTrue(asLink.deleteTree())
        assertFalse(Files.exists(asLink.toPath(), LinkOption.NOFOLLOW_LINKS))
        assertOutsideIntact()
    }

    @Test fun aLinkToAFileOutsideLeavesTheFile() {
        val tree = File(top, "arbre2").apply { mkdirs() }
        link(File(tree, "fichier-lien"), File(outside, "important.txt"))
        assertTrue(tree.deleteTree())
        assertOutsideIntact()
    }

    @Test fun aBrokenLinkIsRemovedToo() {
        val tree = File(top, "arbre3").apply { mkdirs() }
        link(File(tree, "casse"), File(top, "n-existe-pas"))
        assertTrue(tree.deleteTree())
        assertFalse(Files.exists(tree.toPath(), LinkOption.NOFOLLOW_LINKS))
    }

    @Test fun aPlainTreeAndASingleFileAreErasedLikeBefore() {
        val tree = File(top, "simple").apply { mkdirs() }
        repeat(3) { i -> File(tree, "d$i/e").mkdirs()
            File(tree, "d$i/e/f.txt").writeText("$i") }
        assertTrue(tree.deleteTree())
        assertFalse(tree.exists())
        val single = File(top, "seul.txt").apply { writeText("x") }
        assertTrue(single.deleteTree())
        assertFalse(single.exists())
    }

    @Test fun theRootAFolderRightUnderItAndHomeAreRefused() {
        // Checked on the paths only: nothing is ever erased here. File("", "x") is "/x".
        assertTrue(tooHighToErase(File("/").toPath(), home = null))
        assertTrue(tooHighToErase(File("", "tmp").toPath(), home = null))
        assertTrue(tooHighToErase(File("/home/../tmp").toPath(), home = null))
        val home = File(top, "maison")
        assertTrue(tooHighToErase(home.toPath(), home = home.path))
        assertTrue(tooHighToErase(File(home, "a/..").toPath(), home = home.path))
        assertFalse(tooHighToErase(File(home, "dossier").toPath(), home = home.path))
        assertFalse(tooHighToErase(File(top, "arbre").toPath(), home = null))
    }

    @Test fun nothingThereIsNotAFailure() {
        assertTrue(File(top, "absent").deleteTree())
    }
}
