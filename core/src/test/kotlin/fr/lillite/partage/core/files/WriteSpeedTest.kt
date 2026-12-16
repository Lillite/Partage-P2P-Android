package fr.lillite.partage.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** LC-18 (BU-176): the write test of a download folder. */
class WriteSpeedTest {
    @Test fun lc18MeasuresAndCleansUp() {
        val dir = kotlin.io.path.createTempDirectory("ws").toFile()
        val r = WriteSpeed.measure(dir, megabytes = 2)
        assertNull(r.error)
        assertEquals(2L shl 20, r.bytes)
        assertTrue(r.bytesPerSecond > 0)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun lc18AdviceForASlowOrClosedFolder() {
        assertNotNull(WriteSpeed.advice(WriteSpeed.Result(10, 1, 1), WriteSpeed.Result(100, 1, 1)))
        assertNull(WriteSpeed.advice(WriteSpeed.Result(80, 1, 1), WriteSpeed.Result(100, 1, 1)))
        val closed = WriteSpeed.measure(File("/proc/non-existent-dir"), 1)
        assertNotNull(closed.error)
        assertNotNull(WriteSpeed.advice(closed, null))
    }
}
