package fr.lillite.partage.core

/** Wording of the phone's own events in the log (DG-12). Text only, no Android type. */
object PhoneEvents {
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
