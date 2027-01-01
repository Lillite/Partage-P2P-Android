package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StoppedRemovalTest {
    @Test fun onlyTheFilesGivenAndTheFoldersLeftEmptyGo() {
        val root = Files.createTempDirectory("vide").toFile()
        try {
            val save = File(root, "dl").apply { mkdirs() }
            fun file(path: String) = File(save, path).apply {
                parentFile!!.mkdirs()
                writeText("x")
            }
            val mine = listOf(file("a/b/un"), file("a/c/deux"), file("seul"), File(save, "absent/rien"))
            val other = file("a/c/a-moi")
            val outside = File(root, "ailleurs/renomme").apply {
                parentFile!!.mkdirs()
                writeText("x")
            }
            StoppedRemoval.delete(save, mine + outside)
            assertFalse(File(save, "a/b").exists())
            assertTrue(other.isFile)
            assertFalse(File(save, "seul").exists())
            assertFalse(outside.exists())
            assertTrue("un dossier hors du téléchargement ne part jamais", outside.parentFile!!.isDirectory)
            StoppedRemoval.delete(save, listOf(other))
            assertTrue(save.isDirectory)
            assertFalse(File(save, "a").exists())
        } finally { root.deleteTree() }
    }
}
