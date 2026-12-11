package fr.lillite.partage.diag

import android.os.Trace

/**
 * Named steps of the app's start, visible in Android's system traces (Perfetto, Macrobenchmark's
 * TraceSectionMetric) so that each one can be measured and compared between two versions (cahier
 * PF-D9, PF-H4). Almost free when no trace is being recorded: Android only checks a flag.
 * The names are read by baselineprofile/Mesures.kt: change both together.
 */
object Sections {
    /** The whole of PartageApp.onCreate. */
    const val LANCEMENT = "Partage.lancement"
    const val JOURNAL = "Partage.journal"
    const val REGLAGES = "Partage.reglages"
    const val MOTEURS = "Partage.moteurs"
    const val ACTIVITE = "Partage.activite"

    /** Every name, for the measures and the tests. */
    val ALL = listOf(LANCEMENT, JOURNAL, REGLAGES, MOTEURS, ACTIVITE)

    inline fun <T> trace(name: String, block: () -> T): T {
        Trace.beginSection(name)
        try {
            return block()
        } finally {
            Trace.endSection()
        }
    }
}
