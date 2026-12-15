package fr.lillite.partage.ed2k

import kotlinx.coroutines.delay
import org.dkf.jed2k.exception.ErrorCode
import org.dkf.jed2k.exception.JED2KException

/**
 * Cahier DG-23 : le lancement d'une recherche Kad.
 *
 * jed2k refuse une deuxième recherche du même mot-clé (ou du même fichier) tant que la première
 * tourne (DHT_REQUEST_ALREADY_RUNNING) : relancer la même recherche donnait 0 résultat Kad et
 * « Recherche Kad impossible : null ». Désormais on attend que la recherche en cours se termine,
 * dans la limite du délai de la recherche, puis on repart ; et l'erreur est nommée par son code.
 */
internal object KadAsk {
    /** Intervalle entre deux essais quand la même recherche tourne encore. */
    const val RETRY_MS = 1_000L

    fun busy(t: Throwable): Boolean = (t as? JED2KException)?.errorCode == ErrorCode.DHT_REQUEST_ALREADY_RUNNING

    /** Le texte d'une erreur de lancement : jamais « null ». */
    fun describe(t: Throwable): String =
        (t as? JED2KException)?.errorCode?.let { ec -> (ec as? ErrorCode)?.let { "${it.name} (${it.description})" } ?: ec.toString() }
            ?: t.message?.takeIf { it.isNotBlank() }
            ?: t.javaClass.simpleName

    /**
     * Lance [start] ; tant que la même recherche tourne encore, réessaie toutes les [retryMs] jusqu'à
     * [waitMs]. Renvoie null quand c'est lancé, sinon l'erreur (la dernière).
     */
    suspend fun launch(waitMs: Long, retryMs: Long = RETRY_MS, now: () -> Long = System::currentTimeMillis, start: () -> Unit): Throwable? {
        val until = now() + waitMs
        while (true) {
            val e = runCatching { start() }.exceptionOrNull() ?: return null
            if (!busy(e) || now() + retryMs > until) return e
            delay(retryMs)
        }
    }
}
