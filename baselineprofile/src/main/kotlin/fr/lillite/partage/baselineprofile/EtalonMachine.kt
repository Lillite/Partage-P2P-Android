package fr.lillite.partage.baselineprofile

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMacrobenchmarkApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Appli système de l'étalon (PF-H7) : présente sur toutes les images d'émulateur. */
const val ETALON = "com.android.settings"

@OptIn(ExperimentalMacrobenchmarkApi::class)
@RunWith(AndroidJUnit4::class)
class EtalonMachine {
    @get:Rule
    val rule = MacrobenchmarkRule()

    /**
     * Étalon de la machine (cahier PF-H7) : le démarrage à froid des Réglages d'Android, que le
     * code de l'appli ne touche pas. Les machines de la CI n'ont pas toutes la même vitesse (ticket
     * #172 : toutes les mesures +33 à +112 % entre deux passages de main qui ne différaient que par
     * une bibliothèque d'archives) ; comparer-mesures.py ramène les temps à la vitesse de la machine
     * de référence avant de juger une dégradation.
     */
    @Test
    fun etalonMachine() = rule.measureRepeated(
        packageName = ETALON,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Ignore(),
        startupMode = StartupMode.COLD,
        iterations = Mesures.ITERATIONS,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
    }
}
