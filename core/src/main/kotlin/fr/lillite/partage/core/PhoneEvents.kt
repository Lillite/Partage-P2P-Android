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
        val counted = when {
            activityMs == null || startedForScreen == true -> processMs
            startedForScreen == false -> activityMs
            processMs - activityMs <= gapMs -> processMs
            else -> activityMs
        }
        // DG-64: opened long after the app started in the background, the launch says nothing of the wait
        val text = when {
            activityMs == null -> "Premier écran affiché $processMs ms après le lancement"

            startedForScreen == false && processMs - activityMs > gapMs ->
                "Premier écran affiché $activityMs ms après son ouverture (appli en arrière-plan depuis ${(processMs - activityMs) / 1000} s)"

            else -> "Premier écran affiché $processMs ms après le lancement, $activityMs ms après l'ouverture de l'écran"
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

    /**
     * PF-B14: the start as Android measured it on the phone (ApplicationStartInfo, Android 15+),
     * in nanoseconds; each step in milliseconds from the launch, null when Android has none.
     */
    fun startTimes(launch: Long?, bind: Long?, onCreate: Long?, firstFrame: Long?, fullyDrawn: Long?): String? {
        if (launch == null) return null
        fun ms(t: Long?) = t?.takeIf { it >= launch }?.let { (it - launch) / 1_000_000 }
        val parts = listOfNotNull(
            ms(bind)?.let { "appli liée $it ms" },
            ms(onCreate)?.let { "Application.onCreate $it ms" },
            ms(firstFrame)?.let { "premier affichage $it ms" },
            ms(fullyDrawn)?.let { "affichage complet $it ms" },
        )
        return if (parts.isEmpty()) null else "Démarrage mesuré par Android : " + parts.joinToString(", ")
    }

    /**
     * PF-B13: whether Android compiled the app with its startup profile (ProfileVerifier): without
     * it, the first starts after an install or update are slower, and the log says why.
     */
    fun profileState(compiled: Boolean, enqueued: Boolean, code: Int): String = when {
        compiled -> "Profil de démarrage : appli compilée avec le profil"
        enqueued -> "Profil de démarrage : installé, compilation par Android en attente (téléphone au repos et en charge)"
        else -> "Profil de démarrage : non appliqué (code $code), démarrages plus lents tant qu'Android ne l'a pas compilé"
    }
}
