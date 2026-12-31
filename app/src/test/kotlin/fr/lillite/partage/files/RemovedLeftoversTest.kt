package fr.lillite.partage.files

import fr.lillite.partage.bittorrent.BtHistoryEntry
import fr.lillite.partage.bittorrent.BtLeftFile
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** « Restes inutilisés » (CF-53) : le dossier BitTorrent est par défaut le dossier Download du téléphone. */
class RemovedLeftoversTest {
    private val dir: File = Files.createTempDirectory("restes").toFile()
    private val now = System.currentTimeMillis()

    @After fun clean() { dir.deleteTree() }

    private fun file(name: String) = File(dir, name).apply { parentFile?.mkdirs() }.apply { writeBytes(ByteArray(10)) }

    /** Un torrent retiré de la liste, qui a laissé [left]. */
    private fun removed(vararg left: String, at: Long = now) =
        BtHistoryEntry(id = left.first(), name = left.first(), removedAt = at, left = left.map { BtLeftFile(File(dir, it).path, File(dir, it).lastModified()) })

    private fun leftovers(used: Set<String>, vararg history: BtHistoryEntry) =
        RemovedLeftovers.find(dir, used.mapTo(HashSet()) { File(dir, it).path }, history.toList()).flatMap { it.files }.map { it.relativeTo(dir).path }.sorted()

    @Test fun theUsersOwnFilesAreNeverLeftovers() {
        file("facture.pdf")
        file("eMule/film.avi")
        // le nom d'un ancien torrent ne suffit pas : l'historique n'a rien noté de laissé
        file("ancien.iso")
        assertEquals(emptyList<String>(), leftovers(emptySet(), BtHistoryEntry(id = "a", name = "ancien.iso", savePath = dir.path, removedAt = now)))
        // un fichier d'une autre date, plus récente ou plus ancienne, est un autre fichier sous le même nom
        val notes = file("notes.iso")
        val history = removed("notes.iso", at = now - 3_600_000)
        notes.setLastModified(now - 7_200_000)
        assertEquals(emptyList<String>(), leftovers(emptySet(), history))
        notes.setLastModified(now + 10_000)
        assertEquals(emptyList<String>(), leftovers(emptySet(), history))
    }

    @Test fun whatARemovedTorrentLeftIsListedWhereverItWasSorted() {
        file("Films/Un film.mkv")
        file("Films/autre film.mkv")
        file("Pack/a.bin")
        file("Pack/sous/b.bin")
        file("encore.iso")
        val history = arrayOf(removed("Films/Un film.mkv"), removed("Pack/a.bin", "Pack/sous/b.bin", "Pack/deja-efface.bin"), removed("encore.iso", at = 0))
        assertEquals(listOf("Films/Un film.mkv", "Pack"), leftovers(emptySet(), *history))
    }

    @Test fun aFolderWithSomethingElseInsideIsNotTakenWhole() {
        file("Pack/a.bin")
        file("Pack/b.bin")
        file("Pack/mes notes.txt")
        val history = removed("Pack/a.bin", "Pack/b.bin")
        assertEquals(listOf("Pack/a.bin", "Pack/b.bin"), leftovers(emptySet(), history))
        // une seule ligne à l'écran pour le torrent
        assertEquals(listOf(File(dir, "Pack")), RemovedLeftovers.find(dir, emptySet(), listOf(history)).map { it.shown })
    }

    @Test fun twoTorrentsInOneFolderAreListedOnce() {
        listOf("Pack/a.bin", "Pack/b.bin", "Pack/c.bin").forEach(::file)
        assertEquals(listOf("Pack"), leftovers(emptySet(), removed("Pack/c.bin"), removed("Pack/a.bin", "Pack/b.bin"), removed("Pack/a.bin", "Pack/b.bin")))
    }

    @Test fun aFileStillUsedIsKept() {
        file("repris.iso")
        file("Pack/a.bin")
        file("Pack/b.bin")
        val history = arrayOf(removed("repris.iso"), removed("Pack/a.bin", "Pack/b.bin"))
        // la mémoire du téléphone ne distingue pas les majuscules
        assertEquals(listOf("Pack/b.bin"), leftovers(setOf("Repris.ISO", "pack/A.bin"), *history))
        // un torrent qui n'a encore rien écrit dans ce dossier
        assertEquals(listOf("Pack/a.bin", "Pack/b.bin", "repris.iso"), leftovers(setOf("Pack/c.bin"), *history))
    }
}
