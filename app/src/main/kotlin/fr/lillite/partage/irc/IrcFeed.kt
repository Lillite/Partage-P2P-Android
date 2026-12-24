package fr.lillite.partage.irc

import fr.lillite.partage.search.irc.AnnounceFilter
import fr.lillite.partage.search.irc.AutodlTracker
import fr.lillite.partage.search.irc.IrcAnnounceClient

/**
 * LF-21 and LF-22: one source of IRC announces: an autodl definition (the user's own file, picked
 * with the system's picker), the IRC server it is read on, the user's values of the definition's
 * settings (passkey, authkey…: sealed, never shown again, never logged), and what is done with an
 * announce (filters, adding it at once or not, paused, category).
 */
data class IrcFeed(
    val id: String,
    val enabled: Boolean = true,
    /** The definition as read from its file; parsed again at each start (never trusted as it was). */
    val definition: String,
    val host: String,
    val port: Int = 6697,
    val tls: Boolean = true,
    val nick: String,
    val nickServPassword: String = "",
    val serverPassword: String = "",
    val channels: List<String>,
    val announcers: List<String>,
    /** Raw IRC lines sent after the welcome, before joining (an invitation asked to a bot, for example). */
    val perform: List<String> = emptyList(),
    /** The definition's settings, by name (authkey, passkey, torrent_pass, cookie…). */
    val options: Map<String, String> = emptyMap(),
    val match: String = "",
    val except: String = "",
    val categories: String = "",
    val minSizeMb: Long? = null,
    val maxSizeMb: Long? = null,
    val autoAdd: Boolean = true,
    val startPaused: Boolean = false,
    val category: String = "",
) {
    /** The definition read once per value of this source (a copy reads it again), or the reason it cannot be. */
    private val parsed: Result<AutodlTracker> by lazy { runCatching { AutodlTracker.parse(definition) } }

    fun tracker(): Result<AutodlTracker> = parsed

    /** The name shown: the definition's long name, else its server. */
    fun title(): String = tracker().getOrNull()?.longName?.ifBlank { null } ?: host

    fun filter() = AnnounceFilter(
        match = AnnounceFilter.list(match),
        except = AnnounceFilter.list(except),
        categories = AnnounceFilter.list(categories),
        minSize = minSizeMb?.let { it * MIB },
        maxSize = maxSizeMb?.let { it * MIB },
    )

    fun config() = IrcAnnounceClient.Config(
        host = host,
        port = port,
        tls = tls,
        nick = nick,
        nickServPassword = nickServPassword,
        channels = channels,
        announcers = announcers,
        perform = perform,
        serverPassword = serverPassword,
    )

    /** What must be filled before the source can start: the definition's settings left empty. */
    fun missing(): List<String> {
        val t = tracker().getOrNull() ?: return emptyList()
        return t.settings.filter { it.type == "textbox" && it.defaultValue.isEmpty() && options[it.name].isNullOrEmpty() }.map { it.name }
    }

    companion object {
        private const val MIB = 1024L * 1024L

        /** IRC limits a nickname to 30 characters on most networks (NICKLEN). */
        const val MAX_NICK = 30

        /** A new source from a definition: its first server, channels and announcers, ready to fill. */
        fun from(id: String, definition: String, nick: String): Result<IrcFeed> = runCatching {
            val t = AutodlTracker.parse(definition)
            val s = t.servers.first()
            IrcFeed(
                id = id,
                enabled = false,
                definition = definition,
                host = s.name,
                nick = nick.take(MAX_NICK),
                channels = s.channels,
                announcers = s.announcers,
                category = t.shortName,
            )
        }

        /** Settings whose value is a secret: masked in the screen, never in the log. */
        fun isSecret(s: AutodlTracker.Setting): Boolean =
            s.tag in setOf("passkey", "authkey", "torrent_pass", "cookie") || s.name.contains("key", ignoreCase = true) ||
                s.name.contains("pass", ignoreCase = true) || s.name.contains("cookie", ignoreCase = true)
    }
}
