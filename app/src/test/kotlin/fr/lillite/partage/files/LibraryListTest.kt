package fr.lillite.partage.files

import fr.lillite.partage.bittorrent.BtHistoryEntry
import fr.lillite.partage.bittorrent.BtLeftFile
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** « Mes fichiers » : les téléchargements de l'appli, où qu'ils soient, et jamais les fichiers de l'utilisateur. */
class LibraryListTest {
    private val dir: File = Files.createTempDirectory("mesfichiers").toFile()
    private val own = File(dir, "prive").apply { mkdirs() }
    private val download = File(dir, "Download").apply { mkdirs() }

    @After fun clean() { dir.deleteTree() }

    private fun file(at: File, name: String) = File(at, name).apply { parentFile?.mkdirs() }.apply { writeBytes(ByteArray(10)) }

    private fun shown(busy: Set<String> = emptySet(), known: Map<NetworkId, List<File>> = emptyMap(), extracted: List<File> = emptyList()) =
        Library.list(own, busy, known, extracted).associate { it.file.relativeTo(dir).path to it.network }

    @Test fun downloadsInTheSharedFolderAreListedAndTheUsersFilesAreNot() {
        file(download, "facture.pdf")
        file(download, "eMule/note perso.txt")
        val film = file(download, "film.mkv")
        val song = file(download, "eMule/chanson.mp3")
        val known = mapOf(NetworkId.BITTORRENT to listOf(film), NetworkId.ED2K to listOf(song))
        assertEquals(mapOf("Download/film.mkv" to NetworkId.BITTORRENT, "Download/eMule/chanson.mp3" to NetworkId.ED2K), shown(known = known))
    }

    @Test fun theAppsOwnFolderIsListedWholeOnceEach() {
        val film = file(own, "BitTorrent/film.mkv")
        file(own, "eMule/chanson.mp3")
        file(own, ".corbeille/jete.bin")
        val part = file(own, "BitTorrent/encours.iso")
        assertEquals(
            mapOf("prive/BitTorrent/film.mkv" to NetworkId.BITTORRENT, "prive/eMule/chanson.mp3" to NetworkId.ED2K),
            shown(busy = setOf(part.absolutePath), known = mapOf(NetworkId.BITTORRENT to listOf(film, part))),
        )
    }

    @Test fun whatIsGoneIsLeftOutAndOnlyTheFilesUnpackedAreIn() {
        val gone = File(download, "efface.iso")
        val a = file(download, "archive/a.txt")
        val b = file(download, "archive/b.txt")
        val list = ExtractedFiles(File(dir, "extraits.txt"))
        list.add(listOf(a, b))
        file(download, "archive/note perso.txt")
        b.appendText("refait par l'utilisateur")
        assertEquals(
            mapOf<String, NetworkId?>("Download/archive/a.txt" to null),
            shown(known = mapOf(NetworkId.BITTORRENT to listOf(gone)), extracted = ExtractedFiles(File(dir, "extraits.txt")).present()),
        )
    }

    @Test fun aRemovedTorrentsFilesStayListedUnlessReplaced() {
        val kept = file(download, "garde.iso")
        val other = file(download, "remplace.iso")
        val now = System.currentTimeMillis()
        val e = BtHistoryEntry(id = "a", removedAt = now - 3_600_000, left = listOf(BtLeftFile(kept.path, kept.lastModified()), BtLeftFile(other.path, now - 7_200_000)))
        assertEquals(listOf(kept), RemovedLeftovers.stillThere(e))
        assertEquals("toujours dans la liste", emptyList<File>(), RemovedLeftovers.stillThere(e.copy(removedAt = 0)))
    }

    @Test fun aKnownFileInsideAFolderStillDownloadingIsLeftOut() {
        val f = file(download, "pack/a.bin")
        assertEquals(emptyMap<String, NetworkId?>(), shown(busy = setOf(File(download, "pack").path), known = mapOf(NetworkId.BITTORRENT to listOf(f))))
    }

    @Test fun erasingTakesAFolderWholeOnlyWhenTheUserPutNothingInIt() {
        val a = file(download, "pack/a.bin")
        val b = file(download, "pack/sous/b.bin")
        val mixed = file(download, "mixte/c.bin")
        file(download, "mixte/note perso.txt")
        val song = file(download, "eMule/chanson.mp3")
        val alone = file(download, "seul.iso")
        val roots = listOf(own, download, File(download, "eMule"))
        assertEquals(listOf(File(download, "pack"), mixed, song, alone), Library.groups(listOf(a, b, mixed, song, alone), roots))
    }

    @Test fun foldersAreNamedFromTheirDownloadsFolder() {
        val folders = listOf(download, File(download, "eMule"))
        fun label(f: File) = Library.folderLabel(f, own, folders)
        assertEquals("", label(File(own, "a.bin")))
        assertEquals("BitTorrent/Films", label(File(own, "BitTorrent/Films/a.mkv")))
        assertEquals("Download", label(File(download, "a.bin")))
        assertEquals("Download/Films", label(File(download, "Films/a.mkv")))
        assertEquals("eMule", label(File(download, "eMule/a.mp3")))
        assertEquals(File(dir, "Autre").path, label(File(dir, "Autre/a.bin")))
    }
}
