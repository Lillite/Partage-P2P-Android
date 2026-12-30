package fr.lillite.partage.core.net

import fr.lillite.partage.core.Journal
import java.io.IOException

/**
 * Waiting on a socket for as long as it is open. A failure that passes (no file descriptor left for a
 * moment, a connection cut before it was accepted, a network change) must not end the listening until
 * the next start: only the socket's own closing does.
 */
object WhileOpen {
    /**
     * What [wait] gives (an accepted connection, a received packet), tried again after a pause while it
     * fails and the socket is open; null once it is [closed]. [name] is what listens, for the log.
     */
    fun <T : Any> next(name: String, closed: () -> Boolean, wait: () -> T): T? {
        var pause = FIRST_PAUSE_MS
        while (!closed()) {
            try {
                return wait()
            } catch (e: IOException) {
                if (closed()) return null
                // said when it lasts, once: a single cut connection is nothing to report
                if (pause == SAID_PAUSE_MS) Journal.w(TAG, "$name : l'écoute échoue, nouvel essai (${e.message})")
                Thread.sleep(pause)
                pause = minOf(pause * 2, LAST_PAUSE_MS)
            }
        }
        return null
    }

    private const val TAG = "Réseau"
    private const val FIRST_PAUSE_MS = 10L
    private const val SAID_PAUSE_MS = 160L
    private const val LAST_PAUSE_MS = 1_280L
}
