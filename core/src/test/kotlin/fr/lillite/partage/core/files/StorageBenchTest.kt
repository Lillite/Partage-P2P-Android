package fr.lillite.partage.core.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** OPT-19: the measure of a folder, and nothing left of it. */
class StorageBenchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val gib = 1L shl 30

    @Test fun neverMoreThanAQuarterOfTheRoomLeft() {
        assertEquals(StorageBench.WANTED, StorageBench.size(100 * gib, gib / 2))
        assertEquals(StorageBench.STEP * 4, StorageBench.size(gib + gib / 2 + 5, gib / 2))
        assertNull("place insuffisante", StorageBench.size(gib / 2 + 10, gib / 2))
        assertNull(StorageBench.size(10, gib))
    }

    @Test fun measuresThenLeavesNothing() {
        File(tmp.root, "film.mkv").writeText("intact")
        val seen = ArrayList<StorageBench.Step>()
        val r = StorageBench.measure(tmp.root, StorageBench.STEP * 2) { s, _ -> seen += s }!!
        assertTrue("$r", r.writeRate > 0 && r.checkRate > 0 && r.slowestRate in 1..r.writeRate + 1)
        assertFalse("aucun gros fichier ancien : lu depuis la mémoire", r.checkedFromStorage)
        assertEquals(StorageBench.Step.entries, seen.distinct())
        assertArrayEquals(arrayOf("film.mkv"), tmp.root.list())
    }

    @Test fun readsAnOldFileOfTheFolderWithoutTouchingIt() {
        val old = File(tmp.newFolder("sous"), "ancien.iso")
        val some = kotlin.random.Random(1).nextBytes(1 shl 20)
        old.outputStream().use { out -> repeat(80) { out.write(some) } }
        old.setLastModified(System.currentTimeMillis() - 3_600_000)
        val date = old.lastModified()
        assertTrue(StorageBench.measure(tmp.root, StorageBench.STEP)!!.checkedFromStorage)
        assertEquals(80L shl 20, old.length())
        assertEquals(date, old.lastModified())
        old.setLastModified(System.currentTimeMillis())
        assertFalse("tout juste écrit", StorageBench.measure(tmp.root, StorageBench.STEP)!!.checkedFromStorage)
    }

    /** A paused download is a large old file too, but nothing of it is on the storage. */
    @Test fun aFileFullOfHolesIsNotTakenForTheStorage() {
        val hole = File(tmp.root, "en-pause.iso")
        RandomAccessFile(hole, "rw").use { it.setLength(80L shl 20) }
        hole.setLastModified(System.currentTimeMillis() - 3_600_000)
        val r = StorageBench.measure(tmp.root, StorageBench.STEP)!!
        assertFalse(r.checkedFromStorage)
        assertTrue("$r", r.checkRate > 0)
        assertEquals(80L shl 20, hole.length())
    }

    @Test fun stoppedOnDemandInEitherStep() {
        assertNull(StorageBench.measure(tmp.root, StorageBench.STEP, goOn = { false }))
        var checking = false
        assertNull(StorageBench.measure(tmp.root, StorageBench.STEP, goOn = { !checking }) { s, _ -> checking = s == StorageBench.Step.CHECKING })
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test fun theSlowestStepIsTheOneThatLasts() {
        var calls = 0
        // 2 clock reads a step: the first step lasts 1 s, the second 4 s, then the check 1 s
        val lasts = listOf(0L, 1L, 0L, 4L, 0L, 1L)
        val r = StorageBench.measure(tmp.root, StorageBench.STEP * 2, now = { lasts.take(++calls).sum() * 1_000_000_000L })!!
        assertEquals(StorageBench.STEP * 2 / 5, r.writeRate)
        assertEquals(StorageBench.STEP / 4, r.slowestRate)
    }

    @Test fun whatARunCutShortLeftIsCleanedAndOnlyThat() {
        val left = File(tmp.root, ".partage-mesure-12.tmp").apply { writeText("reste") }
        val folder = File(tmp.root, ".partage-mesure-13.tmp").apply { mkdirs() }
        val user = File(tmp.root, "partage-mesure-12.tmp").apply { writeText("à garder") }
        StorageBench.clean(tmp.root)
        assertFalse(left.exists())
        assertTrue(folder.exists() && user.exists())
    }

    @Test fun aFolderThatRefusesSaysWhy() {
        assertNotNull(assertThrows(IOException::class.java) { StorageBench.measure(File("/proc/absent"), StorageBench.STEP) }.message)
    }
}
