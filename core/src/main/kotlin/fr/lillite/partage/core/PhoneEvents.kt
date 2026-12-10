package fr.lillite.partage.core

/** First screen timing (DG-16): the line written, the time that counts, and whether it is a slow start. */
data class FirstScreen(val text: String, val slow: Boolean, val ms: Long = 0)

/** Wording of the phone's own events in the log (DG-12). Text only, no Android type. */
object PhoneEvents {
    /**
     * DG-16: the first screen, timed from the process start and from the opening of the screen.
     * When Android started the process for something else (the transfer service restarted after a
     * crash, the phone booting), the screen may open long after: then only the time since it was
     * opened says whether the app was slow. When the process was started for the screen (Android
     * says so from version 15: [startedForScreen]; before, the screen opened within [gapMs] of the
     * process), the whole time counts, the app's own start included.
     */
    fun firstScreen(processMs: Long, activityMs: Long?, startedForScreen: Boolean? = null, slowMs: Long = 5_000, gapMs: Long = 2_000): FirstScreen {
        val text = "Premier écran affiché $processMs ms après le lancement" + (activityMs?.let { ", $it ms après l'ouverture de l'écran" } ?: "")
        val counted = when {
            activityMs == null || startedForScreen == true -> processMs
            startedForScreen == false -> activityMs
            processMs - activityMs <= gapMs -> processMs
            else -> activityMs
        }
        return FirstScreen(text, counted > slowMs, counted)
    }

    /**
     * « Storage almost full »: with the real free space of the download folder, and whether it is
     * the state Android kept from before (a sticky broadcast handed over when the app starts) or
     * the moment storage ran low.
     */
    fun storageLow(freeMio: Long?, atLaunch: Boolean, allocatableMio: Long? = null): String =
        "Stockage presque plein" + (freeMio?.let { " : $it Mio libres dans le dossier de téléchargement" } ?: "") +
            (allocatableMio?.takeIf { freeMio != null && it > freeMio }?.let { ", $it Mio en vidant les caches" } ?: "") +
            if (atLaunch) " (état signalé par Android au lancement)" else ""
}
