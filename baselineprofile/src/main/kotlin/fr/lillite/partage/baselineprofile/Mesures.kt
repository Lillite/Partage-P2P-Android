package fr.lillite.partage.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Mesures de performances de la version optimisée de l'appli :
 * - démarrage à froid, sans profil puis avec le profil de démarrage (le gain doit se voir) ;
 * - fluidité (images trop lentes) et mémoire en passant d'un onglet à l'autre.
 * La CI compare les résultats à ceux de la dernière version de main (performances.yml).
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class Mesures {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun demarrageSansProfil() = demarrage(CompilationMode.None())

    @Test
    fun demarrageAvecProfil() = demarrage(CompilationMode.Partial(BaselineProfileMode.UseIfAvailable))

    private fun demarrage(mode: CompilationMode) = rule.measureRepeated(
        packageName = PAQUET,
        metrics = listOf(StartupTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Last)),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = ITERATIONS,
        setupBlock = {
            accorderAutorisations()
            pressHome()
        },
    ) {
        startActivityAndWait()
        // Hors mesure du démarrage (déjà relevée au premier affichage) : ferme l'assistant au premier lancement.
        passerLAssistant()
    }

    @Test
    fun fluiditeDesOnglets() = rule.measureRepeated(
        packageName = PAQUET,
        metrics = listOf(FrameTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.UseIfAvailable),
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            accorderAutorisations()
            pressHome()
            startActivityAndWait()
        },
    ) {
        parcourirLesOnglets()
    }

    private companion object {
        const val ITERATIONS = 5
    }
}
