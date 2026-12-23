package fr.lillite.partage.search.notify

import fr.lillite.partage.core.i18n.Texts

/**
 * LE-46: what the app can tell by Telegram or e-mail. Each kind is chosen by the user; nothing is
 * sent before a channel is set up (a bot token or a mail account that belong to the user).
 */
enum class NotifyKind(val key: String) {
    ADDED("added"),
    FINISHED("finished"),
    ERROR("error"),
    TRACKER_DOWN("trackerDown"),
    DISK_LOW("diskLow"),
    WEB_LOGIN("webLogin"),
    VPN_CUT("vpnCut"),
    UPDATE("update"),
    ;

    companion object {
        fun of(key: String): NotifyKind? = entries.firstOrNull { it.key == key }
    }
}

/**
 * One thing that happened. [name] is a torrent's (or file's) name, shown only when the user ticked
 * « names » (LE-51); [detail] is never private: an address for a sign-in, free space, a version.
 * Never a tracker address nor a passkey: the callers give none, and [NotifyText] removes what looks like one.
 */
data class NotifyEvent(val kind: NotifyKind, val name: String? = null, val detail: String? = null, val at: Long = System.currentTimeMillis())

/** LE-46, LE-51: which kinds are sent, and whether names go with them. */
data class NotifyRules(val kinds: Set<NotifyKind> = NotifyKind.entries.toSet(), val names: Boolean = false) {
    fun wants(e: NotifyEvent): Boolean = e.kind in kinds
}

/** LE-51: the words of a message, in the app's language. */
object NotifyText {
    private val url = Regex("""(?i)\b(?:https?|udp|wss?)://\S+""")

    // passkeys and keys: 24+ letters and digits mixed (hexadecimal, base 32/58/62)
    private val secret = Regex("""\b(?=[0-9A-Za-z]*[0-9])(?=[0-9A-Za-z]*[A-Za-z])[0-9A-Za-z]{24,}\b""")

    // base 64 tokens (with « - » and « _ »): 32+ long with 8 digits or more; a name such as
    // « Mon_Film_Version_Longue_2024 » stays as it is
    private val token = Regex("""(?<![0-9A-Za-z_\-])(?=(?:[A-Za-z_\-]*[0-9]){8})[0-9A-Za-z_\-]{32,}(?![0-9A-Za-z_\-])""")

    /** Anything that could be a tracker address or a passkey, out. */
    fun scrub(text: String): String = secret.replace(token.replace(url.replace(text, "…"), "…"), "…")

    fun line(e: NotifyEvent, rules: NotifyRules): String {
        val name = if (rules.names) e.name?.let(::scrub)?.take(MAX_NAME) else null
        val detail = e.detail?.let(::scrub)?.take(MAX_NAME)
        val base = Texts.get("search.notify.${e.kind.key}")
        return buildString {
            append(base)
            if (!name.isNullOrBlank()) append(" : ").append(name)
            if (!detail.isNullOrBlank()) append(" (").append(detail).append(')')
        }
    }

    /** One message for a batch: a title, then one line per event (the same ones counted once). */
    fun message(events: List<NotifyEvent>, rules: NotifyRules): String {
        val lines = events.map { line(it, rules) }.groupingBy { it }.eachCount()
        val body = lines.entries.take(MAX_LINES).joinToString("\n") { (l, n) -> if (n > 1) "• $l ×$n" else "• $l" }
        val more = lines.size - MAX_LINES
        return Texts.get("search.notify.title") + "\n" + body + if (more > 0) "\n" + Texts.get("search.notify.more", more) else ""
    }

    private const val MAX_NAME = 120
    private const val MAX_LINES = 30
}
