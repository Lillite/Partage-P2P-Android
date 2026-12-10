package fr.lillite.partage.core

/** First screen timing (DG-16): the line written, and whether it is a slow start. */
data class FirstScreen(val text: String, val slow: Boolean)

/** Wording of the phone's own events in the log (DG-12). Text only, no Android type. */
object PhoneEvents {
    /**
     * « Storage almost full »: with the real free space of the download folder, and whether it is
     * the state Android kept from before (a sticky broadcast handed over when the app starts) or
     * the moment storage ran low.
     */
    /**
     * DG-16: the first screen, timed from the process start and from the opening of the screen.
     * When Android started the process for something else (the transfer service restarted after a
     * crash, the phone booting), the screen may open long after: only the time since it was
     * opened says whether the app was slow ([activityMs] null: unknown, the process time counts).
     */
    fun firstScreen(processMs: Long, activityMs: Long?, slowMs: Long = 5_000): FirstScreen {
        val text = "Premier écran affiché $processMs ms après le lancement" + (activityMs?.let { ", $it ms après l'ouverture de l'écran" } ?: "")
        return FirstScreen(text, (activityMs ?: processMs) > slowMs)
    }

    fun storageLow(freeMio: Long?, atLaunch: Boolean, allocatableMio: Long? = null): String =
        "Stockage presque plein" + (freeMio?.let { " : $it Mio libres dans le dossier de téléchargement" } ?: "") +
            (allocatableMio?.takeIf { freeMio != null && it > freeMio }?.let { ", $it Mio en vidant les caches" } ?: "") +
            if (atLaunch) " (état signalé par Android au lancement)" else ""
}
