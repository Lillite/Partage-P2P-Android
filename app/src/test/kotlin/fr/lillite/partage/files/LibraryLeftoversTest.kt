package fr.lillite.partage.files

import fr.lillite.partage.bittorrent.BtHistoryEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** « Restes inutilisés » (CF-53) : le dossier BitTorrent est par défaut le dossier Download du téléphone. */
class LibraryLeftoversTest {
    private val dir: File = Files.createTempDirectory("restes").toFile()

    @After fun clean() { dir.deleteRecursively() }

    private fun file(name: String, size: Int = 10) = File(dir, name).apply { parentFile?.mkdirs() }.apply { writeBytes(ByteArray(size)) }

    private fun removed(name: String, size: Long = 10, files: Int = 1, at: Long = 5, savePath: String = dir.path) =
        BtHistoryEntry(id = name, name = name, size = size, files = files, savePath = savePath, removedAt = at)

    private fun leftovers(used: Set<String>, vararg history: BtHistoryEntry) =
        Library.unusedEntries(dir, used, history.toList()).map { it.name }.sorted()

    @Test fun theUsersOwnFilesAreNeverLeftovers() {
        file("facture.pdf")
        file("Vacances/photo.jpg")
        file("eMule/film.avi")
        assertEquals(emptyList<String>(), leftovers(emptySet()))
        // même nom qu'un ancien torrent, mais un autre fichier : plus gros, ou un dossier à la place d'un fichier
        file("notes.iso", 5_000)
        assertEquals(emptyList<String>(), leftovers(emptySet(), removed("notes.iso", size = 100), removed("Vacances", files = 1)))
    }

    @Test fun onlyWhatARemovedTorrentLeftIsListed() {
        file("ancien.iso")
        file("Pack/a.bin")
        file("encore.iso")
        file("ailleurs.iso")
        val history = arrayOf(
            removed("ancien.iso"), removed("Pack", files = 2), removed("encore.iso", at = 0), removed("ailleurs.iso", savePath = dir.path + "/autre"),
        )
        assertEquals(listOf("Pack", "ancien.iso"), leftovers(emptySet(), *history))
    }

    @Test fun aFileStillUsedIsKeptEvenAfterARemoval() {
        file("repris.iso")
        file("Pack/a.bin")
        val used = setOf(File(dir, "repris.iso").absolutePath, File(dir, "Pack/sous/renomme.bin").absolutePath)
        assertEquals(emptyList<String>(), leftovers(used, removed("repris.iso"), removed("Pack", files = 2)))
    }
}
