package fr.lillite.partage

import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.diag.thermalStatus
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
}
