package fr.lillite.partage.files

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** La corbeille (CF-47), y compris pour un fichier qu'Android refuse de déplacer dans le dossier de l'appli. */
class TrashTest {
    private val dir: File = Files.createTempDirectory("corbeille").toFile()
    private val root = File(dir, "appli").apply { mkdirs() }
    private val shared = File(dir, "Download").apply { mkdirs() }

    @After fun clean() { dir.deleteTree() }

    /** Depuis Android 11, un renommage entre Download et Android/data échoue. */
    private fun twoStorages(from: File, to: File) = from.startsWith(root) == to.startsWith(root) && from.renameTo(to)

    private fun trash() = Trash(root, ::twoStorages) { 7 }

    @Test fun aFileOfTheSharedStorageGoesToTheTrashAndComesBack() {
        val f = File(shared, "film.mkv").apply { writeText("film") }
        val item = trash().put(f)!!
        assertFalse(f.exists())
        // un nouveau lancement la retrouve
        val again = trash()
        assertEquals(listOf(item), again.items.value)
        assertEquals("film", again.restore(item)!!.readText())
        assertEquals(listOf("film.mkv"), shared.list()!!.toList())
        assertTrue(again.items.value.isEmpty())
    }

    @Test fun erasingLeavesNothingBehind() {
        File(shared, "Pack").apply { mkdirs() }.let { File(it, "a.bin").writeText("a") }
        val own = File(root, "b.bin").apply { writeText("b") }
        val t = trash()
        t.put(File(shared, "Pack"))
        t.put(own)
        assertEquals(2, t.items.value.size)
        t.empty()
        assertEquals(emptyList<String>(), shared.list()!!.toList())
        assertEquals(listOf("index.json"), File(root, ".corbeille").list()!!.toList())
    }

    @Test fun aFolderTakesAlongWhatWasTrashedInsideIt() {
        val pack = File(shared, "Pack").apply { mkdirs() }
        val a = File(pack, "a.bin").apply { writeText("a") }
        File(pack, "b.bin").writeText("b")
        val t = trash()
        val inner = t.put(a)!!
        val outer = t.put(pack)!!
        t.restore(outer)
        assertEquals("a", t.restore(t.items.value.single { it.id == inner.id })!!.readText())
        assertEquals(setOf("a.bin", "b.bin"), pack.list()!!.toSet())
    }

    @Test fun anItemOfAStorageThatIsAwayStaysListed() {
        val t = trash()
        t.put(File(shared, "film.mkv").apply { writeText("film") })
        val away = File(dir, "retirée")
        shared.renameTo(away)
        val without = trash()
        without.purge(now = Long.MAX_VALUE / 2)
        without.erase(without.items.value.single())
        without.empty()
        assertEquals(1, without.items.value.size)
        away.renameTo(shared)
        assertEquals("film", trash().run { restore(items.value.single()) }!!.readText())
    }

    @Test fun aFileIsNeverMovedBesideWithoutItsLine() {
        val f = File(shared, "film.mkv").apply { writeText("film") }
        File(root, ".corbeille").writeText("") // no index can be written
        assertNull(trash().put(f))
        assertEquals(listOf("film.mkv"), shared.list()!!.toList())
    }

    @Test fun aFileThatCannotMoveAtAllStaysInPlace() {
        val f = File(shared, "film.mkv").apply { writeText("film") }
        assertNull(Trash(root, { _, _ -> false }) { 7 }.put(f))
        assertEquals(listOf("film.mkv"), shared.list()!!.toList())
    }
}
