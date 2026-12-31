package fr.lillite.partage

import fr.lillite.partage.core.files.StorageBench
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** OPT-19, OPT-20: what is kept of the measures, and the ways to them. */
class SpeedMeasureTest {
    @Test fun aMeasureIsReadBackAsItWasWritten() {
        val r = StorageBench.Result(90_000_000, 12_000_000, 300_000_000, true, 512L shl 20, 1_700_000_000_000)
        assertEquals(r, StorageMeasures.read(StorageMeasures.write(r)))
        assertEquals(r.copy(checkedFromStorage = false), StorageMeasures.read(StorageMeasures.write(r.copy(checkedFromStorage = false))))
        listOf(null, "", "1;2", "a;b;c;d;e;f", 12).forEach { assertNull("$it", StorageMeasures.read(it)) }
    }

    @Test fun aTorrentTakesTheMeasureOfTheClosestFolder() {
        val folders = setOf("/sd", "/sd/Films", "/interne/Download")
        assertEquals("/sd/Films", StorageMeasures.closest(folders, "/sd/Films/Vieux"))
        assertEquals("/sd", StorageMeasures.closest(folders, "/sd/Filmsbis"))
        assertEquals("/interne/Download", StorageMeasures.closest(folders, "/interne/Download"))
        assertNull(StorageMeasures.closest(folders, "/interne"))
    }

    @Test fun theShareOfTheConnection() {
        fun trial(line: Long, best: Long) = SpeedMeasureModel.Trial(line, best, best, null, 3, null).percent
        assertEquals(50, trial(20_000_000, 10_000_000))
        assertEquals(125, trial(8, 10))
        assertEquals(0, trial(0, 10))
    }

    /** Otherwise the end of a trial would stop the app, or run the rules of « tout est terminé ». */
    @Test fun theEndOfATrialIsNotTheEndOfTheDownloads() {
        val center = File("src/main/kotlin/fr/lillite/partage/automation/AutomationCenter.kt").readText()
        listOf("private fun checkStopWhenDone()", "private fun checkAllDone()").forEach {
            assertTrue(it, center.substringAfter(it).substringBefore("\n    }\n").contains("engines.ownTransfers()"))
        }
    }

    @Test fun thePageOfATorrentHeldBackByItsStorageLeadsHere() {
        fun ui(name: String) = File("src/main/kotlin/fr/lillite/partage/ui/$name").readText()
        assertTrue(ui("TorrentDetailScreen.kt").contains("StorageBrakeNote(d.brake, t.savePath, measure)"))
        assertTrue(ui("TorrentDetailScreen.kt").contains("vm.openSettings(\"mesures\")"))
        assertTrue(ui("HealthCenterScreen.kt").contains("{ open(\"mesures\") }"))
        assertTrue(ui("SettingsScreen.kt").contains("\"mesures\" -> SpeedMeasureScreen(vm)"))
    }
}
