package fr.lillite.partage.diag

import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * The phone's temperature level (PowerManager.THERMAL_STATUS_*), 0 where Android does not tell it.
 * Android 9 has no such call: made there, it stops whatever follows it (PN-33).
 */
internal fun thermalStatus(context: Context): Int {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return PowerManager.THERMAL_STATUS_NONE
    return context.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
}
