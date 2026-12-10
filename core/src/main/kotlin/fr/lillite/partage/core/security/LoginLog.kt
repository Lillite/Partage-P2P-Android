package fr.lillite.partage.core.security

/**
 * Connections to the web interface (CF-84): who, when, with what outcome. The last [max] are
 * kept, in memory and in a file the app keeps private.
 */
data class LoginEvent(val at: Long, val address: String, val outcome: Outcome, val guest: Boolean = false) {
    enum class Outcome(val label: String) {
        OK("Connexion réussie"),
        BAD_PASSWORD("Mauvais mot de passe"),
        BAD_CODE("Mauvais code à usage unique"),
        LOCKED("Refusée : trop d'essais, attente"),
    }

    fun line() = "$at\t$address\t${outcome.name}\t${if (guest) 1 else 0}"

    companion object {
        fun parse(l: String): LoginEvent? {
            val p = l.split('\t')
            if (p.size < 3) return null
            return LoginEvent(
                p[0].toLongOrNull() ?: return null, p[1],
                runCatching { Outcome.valueOf(p[2]) }.getOrNull() ?: return null, p.getOrNull(3) == "1",
            )
        }
    }
}

class LoginLog(private val max: Int = 200) {
    private val events = ArrayDeque<LoginEvent>()

    @Synchronized fun add(e: LoginEvent) {
        events.addFirst(e)
        while (events.size > max) events.removeLast()
    }

    @Synchronized fun all(): List<LoginEvent> = events.toList()

    @Synchronized fun load(lines: List<String>) {
        events.clear(); lines.mapNotNull(LoginEvent::parse).sortedByDescending { it.at }.take(max).forEach { events.addLast(it) }
    }

    @Synchronized fun lines(): List<String> = events.map { it.line() }

    @Synchronized fun clear() = events.clear()
}
