package fr.lillite.partage

import android.app.Application
import androidx.test.runner.AndroidJUnitRunner
import leakcanary.AppWatcher

/**
 * Lanceur des tests sur Android. Il démarre aussi la surveillance des fuites de mémoire
 * (LeakCanary) dans le processus de l'appli : un écran ou un objet qui reste en mémoire après
 * avoir été fermé fait échouer le test avec le chemin exact de la fuite.
 */
class PartageTestRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        super.callApplicationOnCreate(app)
        if (!AppWatcher.isInstalled) AppWatcher.manualInstall(app)
    }
}
