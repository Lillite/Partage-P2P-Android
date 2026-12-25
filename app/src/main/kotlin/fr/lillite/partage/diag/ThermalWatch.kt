package fr.lillite.partage.diag

import android.content.Context
import android.os.PowerManager
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import fr.lillite.partage.core.Journal

/**
 * The phone's temperature in the log (Android 10 and later), kept apart from [AppWatch.install].
 *
 * The listener implements an interface Android 9 does not have. Written inside install, R8 inlined
 * it into PartageApp, and Android 9 then failed to verify PartageApp at every start (ticket #331):
 * nothing ran, but the class was refused and logged. Here it lives in its own class, loaded only
 * from API 29, and @Keep pins [install] so that R8 does not inline it back into its caller.
 */
@RequiresApi(29)
internal object ThermalWatch {
    @Keep
    @JvmStatic
    fun install(app: Context, pm: PowerManager) {
        pm.addThermalStatusListener(app.mainExecutor) { s ->
            Journal.event(if (s >= PowerManager.THERMAL_STATUS_SEVERE) Journal.Level.WARN else Journal.Level.INFO, "Batterie", "Température du téléphone : niveau $s", "thermique" to s)
            if (s >= PowerManager.THERMAL_STATUS_SEVERE) Journal.anomaly("téléphone chaud", "thermique", "Le téléphone chauffe (niveau $s) : Android peut ralentir l'appli")
        }
    }
}
