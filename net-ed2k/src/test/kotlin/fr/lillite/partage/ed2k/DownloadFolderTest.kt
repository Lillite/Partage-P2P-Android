package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The user changes the eMule folder: files of the earlier one keep being shared. */
class DownloadFolderTest {
    @Test fun earlierFoldersStayShared() {
        val root = Files.createTempDirectory("dossiers").toFile()
        val old = File(root, "ancien").apply { mkdirs() }
        File(old, "film.bin").writeBytes(ByteArray(200_000) { it.toByte() })
        val e = Ed2kEngine(
            File(root, "data"), old, ServerList(File(root, "data/server.met"), { emptyList() }), { null },
            Ed2kOptions(tcpPort = 47_311, kad = false, portMapping = false),
        )
        try {
            e.start()
            val neu = File(root, "Download/eMule")
            e.downloadDir = neu
            assertTrue(neu.isDirectory)
            assertEquals(listOf(neu, old).map { it.absolutePath }, e.downloadFolders().map { it.absolutePath })
            File(neu, "musique.bin").writeBytes(ByteArray(100_000) { (it * 7).toByte() })
            e.shared.rescan()
            val end = System.currentTimeMillis() + 60_000
            while (e.shared.files.value.size < 2 && System.currentTimeMillis() < end) Thread.sleep(100)
            assertEquals(setOf("film.bin", "musique.bin"), e.shared.files.value.map { it.known.name }.toSet())
            // remembered across restarts, once
            e.rememberFolder(old)
            assertEquals("${old.absolutePath}\n${neu.absolutePath}\n", File(root, "data/dossiers-precedents.txt").readText())
        } finally {
            e.close()
            root.deleteTree()
        }
    }
}
