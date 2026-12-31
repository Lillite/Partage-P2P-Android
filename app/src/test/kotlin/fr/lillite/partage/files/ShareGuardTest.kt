package fr.lillite.partage.files

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.core.files.PersonalFiles
import fr.lillite.partage.ed2k.FileShareSource
import fr.lillite.partage.files.ShareGuard.Choice
import fr.lillite.partage.files.ShareQuestions.Ask
import fr.lillite.partage.files.ShareQuestions.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** CM-3: what leaves the phone after each choice, and what the app then says. */
class ShareGuardTest {
    private var settings = EmuleSettings()
    private val guard = ShareGuard { ShareGuard.choiceOf(it, settings.shareHeld, settings.shareWhole) }
    private val folder = listOf("RIB.pdf", "film.mkv", "coffre.kdbx")

    /** Reads one shared folder as SafShares does. */
    private fun read(tree: String) = guard.folders { accept ->
        folder.filter { accept(tree, "Papiers", it) }.map { FileShareSource(File("/$tree/$it")) }
    }.map { it.name }

    @Test fun `personal documents held back never leave, the others do`() {
        settings = ShareQuestions.applied(settings, Ask(Why.NEW_FOLDER, setOf("a"), PersonalFiles.Found(2)), whole = false)
        assertEquals(listOf("a"), settings.shareFolders)
        assertEquals(listOf("film.mkv"), read("a"))
        assertEquals(2, guard.places.value.getValue("a").found.count)
        assertTrue(ShareGuard.exposed(guard.places.value).isEmpty())
    }

    @Test fun `a folder shared before the question goes on, and is said`() {
        settings = settings.copy(shareFolders = listOf("a"))
        assertEquals(folder, read("a"))
        assertEquals(2, ShareGuard.exposed(guard.places.value).values.sumOf { it.found.count })
        settings = ShareQuestions.applied(settings, Ask(Why.REVIEW, setOf("a"), null), whole = true)
        assertEquals(folder, read("a"))
        assertTrue(ShareGuard.exposed(guard.places.value).isEmpty())
        assertEquals(Choice.WHOLE, guard.places.value.getValue("a").choice)
    }

    @Test fun `each answer replaces the other, and a folder removed is forgotten`() {
        val whole = ShareQuestions.applied(settings, Ask(Why.NEW_FOLDER, setOf("a"), null), whole = true)
        val held = ShareQuestions.applied(whole, Ask(Why.REVIEW, setOf("a"), null), whole = false)
        assertEquals(listOf("a"), held.shareHeld)
        assertTrue(held.shareWhole.isEmpty())
        val gone = ShareQuestions.removed(held, "a")
        assertTrue(gone.shareFolders.isEmpty() && gone.shareHeld.isEmpty())
    }

    @Test fun `what a rule of the app moved there leaves, even among papers kept private`() {
        settings = settings.copy(shareFolders = listOf("a"), shareHeld = listOf("a"))
        val out = guard.folders({ it == "RIB.pdf" }) { accept -> folder.filter { accept("a", "Livres", it) }.map { FileShareSource(File("/a/$it")) } }
        assertEquals(listOf("RIB.pdf", "film.mkv"), out.map { it.name })
    }

    @Test fun `the subfolders wait for the answer`() {
        val off = settings.copy(shareSubfolders = false, shareFolders = listOf("a"), shareWhole = listOf("a"))
        val on = ShareQuestions.applied(off, Ask(Why.SUBFOLDERS, setOf("a"), PersonalFiles.Found(9)), whole = false)
        assertTrue(on.shareSubfolders)
        assertEquals(listOf("a"), on.shareHeld)
        // nothing found: the choice made before stays
        assertEquals(off.shareWhole, ShareQuestions.applied(off, Ask(Why.SUBFOLDERS, setOf("a"), PersonalFiles.Found()), false, keepChoices = true).shareWhole)
    }

    @Test fun `in the eMule folder, only what the app did not download is held`() {
        settings = settings.copy(shareHeld = listOf(ShareGuard.DOWNLOADS))
        val files = listOf("revue.pdf", "impots.pdf", "film.mkv").map { FileShareSource(File("/eMule/$it")) }
        val shared = guard.downloads(files) { it.name == "revue.pdf" }.map { it.name }
        assertEquals(listOf("revue.pdf", "film.mkv"), shared)
        // the folders read after it do not make it forgotten
        read("a")
        assertTrue(ShareGuard.DOWNLOADS in guard.places.value)
        assertFalse(guard.downloads(files) { true }.isEmpty())
        assertFalse(ShareGuard.DOWNLOADS in guard.places.value)
    }
}
