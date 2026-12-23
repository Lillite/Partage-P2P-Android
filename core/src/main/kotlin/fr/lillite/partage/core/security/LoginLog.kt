package fr.lillite.partage.core.security

import fr.lillite.partage.core.i18n.Texts

/**
 * Connections to the web interface (CF-84): who, when, with what outcome. The last [max] are
 * kept, in memory and in a file the app keeps private.
 */
data class LoginEvent(
    val at: Long,
    val address: String,
    val outcome: Outcome,
    val guest: Boolean = false,
    /** LE-11: how the caller signed in (password, password and code, API key, trusted network); empty in old logs. */
    val method: String = "",
) {
    enum class Outcome(private val labelKey: String) {
        OK("login.outcome.ok"),
        BAD_PASSWORD("login.outcome.bad_password"),
        BAD_CODE("login.outcome.bad_code"),
        LOCKED("login.outcome.locked"),

        /** LE-5: a wrong API key. */
        BAD_KEY("login.outcome.bad_key"),
        ;

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)
    }

    fun line() = listOf(at, address, outcome.name, if (guest) 1 else 0, method).joinToString("\t")

    companion object {
        fun parse(l: String): LoginEvent? {
            val p = l.split('\t')
            if (p.size < 3) return null
            return LoginEvent(
                p[0].toLongOrNull() ?: return null, p[1],
                runCatching { Outcome.valueOf(p[2]) }.getOrNull() ?: return null, p.getOrNull(3) == "1", p.getOrNull(4).orEmpty(),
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
