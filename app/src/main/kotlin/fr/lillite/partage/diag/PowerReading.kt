package fr.lillite.partage.diag

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import fr.lillite.partage.core.Journal

/** What is left in the battery, finely enough to compare two hours at rest (VE-33); in the detailed log only. */
internal object PowerReading {
    fun note(c: Context) {
        if (!Journal.enabled(Journal.Level.DEBUG, "Batterie")) return
        runCatching {
            val b = c.getSystemService(BatteryManager::class.java)
            // unknown to some phones: 0 or the smallest number
            val charge = b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 }
            Journal.event(
                Journal.Level.DEBUG, "Batterie", "Relevé", "niveau" to AppWatch.battery(c), "chargeMicroAh" to charge,
                "branche" to b.isCharging, "ecran" to c.getSystemService(PowerManager::class.java).isInteractive,
            )
        }
    }
}
