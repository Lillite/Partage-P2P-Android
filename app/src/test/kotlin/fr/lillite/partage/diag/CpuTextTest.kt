package fr.lillite.partage.diag

import fr.lillite.partage.core.cpu.CpuLimitMode
import fr.lillite.partage.core.cpu.CpuState
import fr.lillite.partage.core.cpu.CpuStep
import fr.lillite.partage.core.cpu.Heat
import org.junit.Assert.assertEquals
import org.junit.Test

/** PF-I9: the diagnostic line of the processor limit. */
class CpuTextTest {
    @Test fun everyMeasureIsWritten() {
        val st = CpuState(CpuLimitMode.AUTO, CpuStep.HASHING, Heat(status = 3, headroom = 0.97f), load = 41.6, becauseHot = true, limitedMs = 125_000)
        assertEquals(
            "palier 3/5 · état thermique 3 · marge thermique 0.97 · charge de l'appli 42 % · bridé depuis le lancement : 2 min 5 s",
            CpuText.line(st),
        )
    }

    @Test fun android9GivesTheBatteryTemperature() {
        val st = CpuState(step = CpuStep.NONE, heat = Heat(batteryCelsius = 38.5f))
        assertEquals("palier 0/5 · batterie 38.5 °C", CpuText.line(st))
    }
}
