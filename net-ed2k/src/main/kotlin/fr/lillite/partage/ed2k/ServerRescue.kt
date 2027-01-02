package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal

/**
 * AE-9: no server left to dial and none connected. The app's own servers come back, and the
 * directories are read again at once; at most every [EVERY]. Not when the user keeps to
 * favourites only ([favouritesOnly]): that list is theirs.
 */
internal class ServerRescue(
    private val list: ServerList,
    private val favouritesOnly: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** When it last ran (ms). */
    @Volatile private var doneAt = 0L

    /** Runs the rescue if it is allowed now; true when it ran. */
    fun run(): Boolean {
        val t = now()
        if (favouritesOnly() || (doneAt != 0L && t - doneAt < EVERY)) return false
        doneAt = t
        val back = list.restoreBundled()
        val reread = list.rereadDirectories?.invoke() == true
        Journal.i(TAG, "Aucun serveur à joindre : $back serveur(s) de l'appli remis" + if (reread) ", annuaires relus" else "")
        return true
    }

    companion object {
        private const val TAG = "eMule serveur"

        /** The rescue runs at most this often (ms). */
        const val EVERY = 30 * 60_000L
    }
}
