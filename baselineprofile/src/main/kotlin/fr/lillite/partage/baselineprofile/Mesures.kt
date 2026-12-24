package fr.lillite.partage.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Mesures de performances de la version optimisée de l'appli (cahier PF-B1, PF-H1, PF-H4) :
 * - démarrage à froid, sans profil puis avec le profil de démarrage (le gain doit se voir) ;
 * - démarrage tiède (processus vivant, écran recréé) et chaud (écran gardé, ramené devant) ;
 * - durée de chaque étape du lancement (sections nommées dans PartageApp et MainActivity) ;
 * - fluidité (images trop lentes) et mémoire en passant d'un onglet à l'autre ;
 * - changement d'onglet, du toucher à la page affichée (PF-C12) ;
 * - fluidité de la recherche : saisie, arrivée des résultats, défilement (PF-C14).
 * La CI compare les résultats à ceux de la dernière version de main (performances.yml).
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class Mesures {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private val avecProfil = CompilationMode.Partial(BaselineProfileMode.UseIfAvailable)

    @Test
    fun demarrageSansProfil() = demarrage(CompilationMode.None(), StartupMode.COLD)

    @Test
    fun demarrageAvecProfil() = demarrage(avecProfil, StartupMode.COLD)

    @Test
    fun demarrageTiede() = demarrage(avecProfil, StartupMode.WARM)

    @Test
    fun demarrageChaud() = demarrage(avecProfil, StartupMode.HOT)

    private fun demarrage(mode: CompilationMode, startup: StartupMode) = rule.measureRepeated(
        packageName = PAQUET,
        metrics = buildList<Metric> {
            add(StartupTimingMetric())
            add(MemoryUsageMetric(MemoryUsageMetric.Mode.Last))
            // Les étapes du lancement du processus n'existent qu'au démarrage à froid.
            if (startup == StartupMode.COLD) SECTIONS_PROCESSUS.forEach { add(TraceSectionMetric(it, TraceSectionMetric.Mode.First)) }
            // Au démarrage chaud, l'écran n'est pas recréé : son étape n'a pas lieu.
            if (startup != StartupMode.HOT) add(TraceSectionMetric(SECTION_ACTIVITE, TraceSectionMetric.Mode.First))
        },
        compilationMode = mode,
        startupMode = startup,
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
        compilationMode = avecProfil,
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

    /**
     * Images du changement d'onglet (PF-C12). Les trois mesures du parcours sont dans trois tests :
     * une mesure qui échoue est ainsi nommée seule par le résumé des échecs, sans faire perdre
     * les deux autres (un échec sans pile, « Index -1 out of bounds for length 10 », sur 13ed7e1).
     */
    @Test
    fun changementOnglet() = mesurerOnglet(FrameTimingMetric())

    /** Le changement d'onglet le plus lent, du toucher à la page dessinée (section [SECTION_ONGLET]). */
    @Test
    fun ongletLePlusLent() = mesurerOnglet(TraceSectionMetric(SECTION_ONGLET, TraceSectionMetric.Mode.Max))

    /** Le changement d'onglet moyen (section [SECTION_ONGLET]). */
    @Test
    fun ongletMoyen() = mesurerOnglet(TraceSectionMetric(SECTION_ONGLET, TraceSectionMetric.Mode.Average))

    private fun mesurerOnglet(metrique: Metric) = rule.measureRepeated(
        packageName = PAQUET,
        metrics = listOf(metrique),
        compilationMode = avecProfil,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            accorderAutorisations()
            pressHome()
            startActivityAndWait()
        },
    ) {
        changerDOnglet()
    }

    /** Images de la recherche (PF-C14) et mémoire au plus haut pendant le défilement des résultats (PF-E1). */
    @Test
    fun fluiditeRecherche() = rule.measureRepeated(
        packageName = PAQUET,
        metrics = listOf(FrameTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
        compilationMode = avecProfil,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            accorderAutorisations()
            pressHome()
            startActivityAndWait()
        },
    ) {
        chercher()
    }

    companion object {
        /** Médiane de 10 passages : l'émulateur de la CI est bruyant (cahier PF-H2). */
        const val ITERATIONS = 10

        /** Mêmes noms que fr.lillite.partage.diag.Sections dans l'appli (vérifié par VersionOptimiseeTest.etapesMesurees). */
        val SECTIONS_PROCESSUS = listOf("Partage.lancement", "Partage.journal", "Partage.reglages", "Partage.moteurs")
        const val SECTION_ACTIVITE = "Partage.activite"
        const val SECTION_ONGLET = "Partage.onglet"
    }
}
