package fr.lillite.partage.core.security

/**
 * The app lock (CF-78): fingerprint, face or the phone's code, asked when the app comes back
 * after [delayS] seconds away. Off by default.
 */
enum class LockMode(val label: String) {
    OFF("Jamais"),
    APP("À l'ouverture de l'appli"),
    MESSAGES("Seulement pour les messages"),
    ;

    companion object { fun of(name: String?) = entries.firstOrNull { it.name == name } ?: OFF }
}

object AppLock {
    /**
     * Must the lock be asked again? [awaySince]: when the app went to the background (0: never
     * unlocked since it started). [unlockedAt]: last unlock (0: never).
     */
    fun mustAsk(mode: LockMode, unlockedAt: Long, awaySince: Long, delayS: Int, now: Long): Boolean {
        if (mode == LockMode.OFF) return false
        if (unlockedAt <= 0L) return true
        // Still in front since the last unlock: no new question.
        if (awaySince <= unlockedAt) return false
        val away = now - awaySince
        // A clock set back (negative time away) never skips the question.
        return away < 0 || away >= delayS.coerceAtLeast(0) * 1000L
    }

    /** Does this screen need the lock? Everything in mode APP, the messages only in mode MESSAGES. */
    fun covers(mode: LockMode, messagesScreen: Boolean): Boolean = when (mode) {
        LockMode.OFF -> false
        LockMode.APP -> true
        LockMode.MESSAGES -> messagesScreen
    }
}
