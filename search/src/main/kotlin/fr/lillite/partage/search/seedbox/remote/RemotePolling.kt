package fr.lillite.partage.search.seedbox.remote

import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxRefused
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * The clients that refused this phone (password, key, address not allowed). Nothing asks them again
 * by itself: each new try counts for the client, which ends up blocking the phone's address. An entry
 * changed (password, address) is another one, asked at once; « Réessayer » asks the same one again.
 */
class RemoteRefusals {
    private val refused = ConcurrentHashMap<SeedboxConfig, String>()

    /** What [c] said when it refused, or null: it may be asked. */
    fun of(c: SeedboxConfig): String? = refused[identity(c)]

    /** Keeps how a call to [c] ended ([error] null: it answered). True: refused, do not ask again by yourself. */
    fun note(c: SeedboxConfig, error: Throwable?): Boolean {
        if (error is SeedboxRefused) refused[identity(c)] = error.message.orEmpty() else if (error == null) refused.remove(identity(c))
        return error is SeedboxRefused
    }

    fun forget(c: SeedboxConfig) {
        refused.remove(identity(c))
    }

    /** What decides the answer: another name or another option is still the same sign-in. */
    private fun identity(c: SeedboxConfig) = SeedboxConfig(c.id, "", c.kind, c.url, c.username, c.secret, certPin = c.certPin)

    companion object {
        /** Shared by the page and the watch of finished downloads: one refusal stops both. */
        val shared = RemoteRefusals()
    }
}

/** LE-38: one client read again and again: every 2 s, less and less often while it does not answer, never after a refusal. */
class RemotePolling(private val refusals: RemoteRefusals, private val pause: suspend (Long) -> Unit = { delay(it) }) {
    /** [read] reads [c] once and gives its error, or null. Ends when [c] refuses, or when [more] is false. */
    suspend fun run(c: SeedboxConfig, read: suspend () -> Throwable?, more: () -> Boolean = { true }) {
        var wait = EVERY_MS
        while (refusals.of(c) == null) {
            val error = read()
            if (refusals.note(c, error) || !more()) return
            wait = if (error == null) EVERY_MS else (wait * 2).coerceAtMost(LONGEST_MS)
            pause(wait)
        }
    }

    companion object {
        const val EVERY_MS = 2_000L

        /** A client that stays unreachable is asked once a minute. */
        const val LONGEST_MS = 60_000L
    }
}
