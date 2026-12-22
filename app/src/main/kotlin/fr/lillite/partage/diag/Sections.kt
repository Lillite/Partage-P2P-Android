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

    /** From the touch on a tab to its page drawn (PF-C12), measured by Mesures.changementOnglet. */
    const val ONGLET = "Partage.onglet"
    private var cookie = 0

    /**
     * A tab change in two frames (PF-C11): the bar shows the new tab first, then [showPage] builds
     * the page at the next frame; the whole is one async section [ONGLET] (Android 10 and later).
     */
    suspend fun tabChange(showPage: () -> Unit) {
        val id = ++cookie
        val traced = android.os.Build.VERSION.SDK_INT >= 29
        if (traced) Trace.beginAsyncSection(ONGLET, id)
        try {
            androidx.compose.runtime.withFrameNanos { } // the frame that shows the bar's change
            showPage()
            androidx.compose.runtime.withFrameNanos { } // the frame that builds the page
        } finally {
            if (traced) Trace.endAsyncSection(ONGLET, id)
        }
    }

    inline fun <T> trace(name: String, block: () -> T): T {
        Trace.beginSection(name)
        try {
            return block()
        } finally {
            Trace.endSection()
        }
    }
}
