package fr.lillite.partage

import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.diag.thermalStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** PN-33: reading the temperature never throws, also on Android 9 where the system call does not exist. */
@RunWith(AndroidJUnit4::class)
class EtatThermiqueTest {
    @Test
    fun theTemperatureIsReadOnEveryAndroid() {
        val level = thermalStatus(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue("niveau $level", level in PowerManager.THERMAL_STATUS_NONE..PowerManager.THERMAL_STATUS_SHUTDOWN)
    }

    /** The pass is called as is: anything missing on this Android would throw here, before what follows it. */
    @Test
    fun theRegularChecksRunToTheirEnd() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
        val stats = app.engines.ed2k.stats
        val before = stats.measureLine
        try {
            runBlocking {
                app.engines.checkQuotaAndHeat()
                // set near the end of the pass, from the network in use: turned over, it must come back
                val expected = stats.measureLine
                stats.measureLine = !expected
                app.engines.checkQuotaAndHeat()
                assertEquals(expected, stats.measureLine)
            }
        } finally {
            stats.measureLine = before
        }
    }
}
